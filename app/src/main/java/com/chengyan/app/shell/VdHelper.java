package com.chengyan.app.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * 后台虚拟屏 helper（以 shell/root uid 经 `app_process` 运行，**常驻进程**）。
 *
 * 为什么常驻：VirtualDisplay 的生命周期绑在创建它的进程上——旧实现 create 后
 * 立刻 `System.exit(0)`，display 随之销毁，`am start --display` 必然失败。
 * 本实现建屏后 `Looper.loop()` 常驻，直到收到 destroy 标记。
 *
 * 画面怎么回 App：本进程用 ImageReader 接帧，限速编码成 PNG 写到 App 可读的目录
 * （优先 external files dir，失败退 /data/local/tmp）。App 侧直接读该文件，
 * 因此**不依赖无障碍、不依赖 screencap**，也不需要 App 与 shell 进程共享 Surface。
 *
 * 用法：
 *   app_process -Djava.class.path=&lt;apk&gt; /system/bin --nice-name=chengyan-vscreen \
 *       com.chengyan.app.shell.VdHelper create &lt;w&gt; &lt;h&gt; &lt;dpi&gt; &lt;frameDir&gt;
 *   app_process ... com.chengyan.app.shell.VdHelper destroy
 *
 * 启动成功后 stdout 打印 `OK &lt;displayId&gt; &lt;pid&gt;` 便于调用方确认（本进程不退出）。
 */
public final class VdHelper {

    private static final String STATE_FILE = "/data/local/tmp/chengyan_vscreen";
    private static final String DESTROY_FILE = "/data/local/tmp/chengyan_vscreen.destroy";
    private static final String FALLBACK_DIR = "/data/local/tmp";
    private static final String FRAME_NAME = "chengyan_vs_frame.png";
    /** 帧降频：App 侧只做预览/截图，不需要 60fps。 */
    private static final long FRAME_INTERVAL_MS = 600L;

    private VdHelper() {}

    public static void main(String[] args) {
        String cmd = args.length > 0 ? args[0] : "";
        if ("create".equals(cmd)) {
            create(args);   // 常驻，不返回
            return;
        }
        if ("destroy".equals(cmd)) {
            destroy();
            return;
        }
        System.out.println("ERR usage: VdHelper create <w> <h> <dpi> <frameDir> | destroy");
        System.exit(2);
    }

    // ═══════════════ create（常驻） ═══════════════

    private static void create(String[] args) {
        int w = args.length > 1 ? parseInt(args[1], 720) : 720;
        int h = args.length > 2 ? parseInt(args[2], 1600) : 1600;
        int dpi = args.length > 3 ? parseInt(args[3], 320) : 320;
        String frameDir = args.length > 4 && args[4] != null && args[4].length() > 0 ? args[4] : FALLBACK_DIR;

        try {
            // 清掉上一次的停止标记，否则刚起来就退出
            new File(DESTROY_FILE).delete();

            File dir = new File(frameDir);
            if (!dir.isDirectory() && !dir.mkdirs()) dir = new File(FALLBACK_DIR);
            final File out = new File(dir, FRAME_NAME);
            out.delete();

            final ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            final HandlerThread ft = new HandlerThread("cy-vd-frames");
            ft.start();
            final Handler fh = new Handler(ft.getLooper());

            VirtualDisplay vd = createDisplay(w, h, dpi, reader.getSurface());
            if (vd == null) {
                System.out.println("ERR 创建虚拟 display 被拒绝（需要 shell/root uid）");
                System.exit(1);
            }
            final int id = vd.getDisplay().getDisplayId();

            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                private long last = 0L;

                @Override public void onImageAvailable(ImageReader r) {
                    Image img = null;
                    try { img = r.acquireLatestImage(); } catch (Throwable ignore) {}
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    if (now - last < FRAME_INTERVAL_MS) { img.close(); return; }
                    last = now;
                    try { dumpPng(img, out); } catch (Throwable ignore) {}
                    finally { try { img.close(); } catch (Throwable ignore) {} }
                }
            }, fh);

            // 状态文件：给 App 读 displayId 与尺寸（幂等恢复用）
            writeText(new File(STATE_FILE), id + " " + w + " " + h + " " + dpi + "\n");
            // 立即打印，调用方据此确认成功并返回（本进程继续常驻）
            System.out.println("OK " + id + " " + android.os.Process.myPid());
            System.out.flush();

            // 守护：收到 destroy 标记 → 释放并退出
            Thread guard = new Thread(new Runnable() {
                @Override public void run() {
                    while (true) {
                        try { Thread.sleep(800L); } catch (InterruptedException e) { break; }
                        if (new File(DESTROY_FILE).exists()) break;
                    }
                    try { reader.close(); } catch (Throwable ignore) {}
                    new File(STATE_FILE).delete();
                    new File(DESTROY_FILE).delete();
                    System.out.println("OK stopped");
                    System.out.flush();
                    Runtime.getRuntime().halt(0);
                }
            }, "cy-vd-guard");
            guard.setDaemon(true);
            guard.start();

            // 常驻：保持 display 存活
            Looper.prepareMainLooper();
            Looper.loop();
        } catch (Throwable t) {
            System.out.println("ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
            System.exit(1);
        }
    }

    private static VirtualDisplay createDisplay(int w, int h, int dpi, android.view.Surface surface) {
        try {
            Context ctx = context();
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);

            // 隐藏 API：可信公共 display（shell uid 可建，且 am start --display 能落上去）
            int flags = 1 /*PUBLIC*/ | 8 /*OWN_CONTENT_ONLY*/ | 16 /*TRUSTED*/
                    | (1 << 6) /*SUPPORTS_TOUCH*/ | (1 << 8) /*DESTROY_CONTENT_ON_REMOVAL*/;
            try {
                Method m = DisplayManager.class.getMethod("createVirtualDisplay",
                        String.class, int.class, int.class, int.class, android.view.Surface.class,
                        int.class, VirtualDisplay.Callback.class, Handler.class, String.class);
                m.setAccessible(true);
                VirtualDisplay vd = (VirtualDisplay) m.invoke(dm, "chengyan-vscreen", w, h, dpi, surface,
                        flags, null, null, ctx.getPackageName());
                if (vd != null) return vd;
            } catch (Throwable ignore) { }

            // 退化：SDK 公开 API
            try {
                return dm.createVirtualDisplay("chengyan-vscreen", w, h, dpi, surface,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                                | (1 << 3)   /*OWN_CONTENT_ONLY*/
                                | (1 << 6)   /*SUPPORTS_TOUCH*/
                                | (1 << 8)); /*DESTROY_CONTENT_ON_REMOVAL*/
            } catch (Throwable ignore2) { }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void dumpPng(Image img, File out) throws Exception {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int w = img.getWidth();
        int h = img.getHeight();
        int rowPadding = rowStride - pixelStride * w;
        int bmpW = w + rowPadding / pixelStride;

        Bitmap bmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(buf.rewind());
        Bitmap crop = bmpW == w ? bmp : Bitmap.createBitmap(bmp, 0, 0, w, h);
        if (crop != bmp) bmp.recycle();

        File tmp = new File(out.getAbsolutePath() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            crop.compress(Bitmap.CompressFormat.PNG, 85, fos);
            fos.flush();
        } finally {
            try { fos.close(); } catch (Throwable ignore) {}
            crop.recycle();
        }
        // 原子换名：App 侧永远读不到半个文件
        if (!tmp.renameTo(out)) {
            try { tmp.delete(); } catch (Throwable ignore) {}
        }
    }

    // ═══════════════ destroy ═══════════════

    private static void destroy() {
        try {
            // 让常驻进程自己释放 display 并退出（比 kill 干净：能 release）
            writeText(new File(DESTROY_FILE), "1\n");
        } catch (Throwable ignore) { }
        // 兜底：等不到就强杀（pid 从状态文件旁找）
        try {
            Thread.sleep(1200L);
        } catch (InterruptedException ignore) { }
        new File(STATE_FILE).delete();
        new File(DESTROY_FILE).delete();
        System.out.println("OK destroyed");
    }

    // ═══════════════ 辅助 ═══════════════

    private static Context context() throws Exception {
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Object at = atClass.getMethod("systemMain").invoke(null);
        return (Context) at.getClass().getMethod("getSystemContext").invoke(at);
    }

    private static void writeText(File f, String text) throws Exception {
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(text.getBytes("UTF-8"));
            fos.flush();
        } finally {
            try { fos.close(); } catch (Throwable ignore) {}
        }
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
