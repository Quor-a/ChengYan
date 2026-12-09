package com.seltran.shell.kit.engine;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.PowerManager;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import com.seltran.shell.kit.HiddenApi;
import com.seltran.shell.kit.SysServices;

import java.util.List;

/**
 * 设备与硬件命令组。
 *
 * 这一组的价值在于把「哪些硬件能力普通 App 真能拿到」这件事摊开来看：
 * 音频、振动、通知、壁纸这些大多是公开权限，普通 App 就能直接操控；
 * 而 USB 数据开关、温度详情这类则被 signature 权限挡着。
 */
public final class CmdsDevice {

    public static void register(Shell sh) {
        sh.register(new CmdUsb());
        sh.register(new CmdThermal());
        sh.register(new CmdClipboard());
        sh.register(new CmdWallpaper());
        sh.register(new CmdAudio());
        sh.register(new CmdStorage());
    }

    // ==================================================================
    //  usb — IUsbManager
    // ==================================================================

    static class CmdUsb implements Shell.Command {
        public String name() { return "usb"; }
        public String desc() { return "USB 状态与功能切换 [MANAGE_USB 为 signature]"; }
        public String usage() {
            return "usb functions       当前 USB 功能（位掩码）\n"
                 + "usb speed           当前 USB 速度\n"
                 + "usb hal             USB HAL 版本\n"
                 + "usb data <on|off>   开关 USB 数据传输\n"
                 + "\n"
                 + "权限: 读状态基本开放；写操作需要 MANAGE_USB(signature)\n"
                 + "\n"
                 + "USB 功能掩码对照（UsbManager.FUNCTION_*）:\n"
                 + "  0x000 无    0x001 MIDI   0x002 MTP   0x004 PTP\n"
                 + "  0x008 充电  0x010 ADB    0x020 RNDIS 0x040 PTP 等";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            Object usb = SysServices.asInterface("usb", "android.hardware.usb.IUsbManager");
            if (usb == null) {
                return "✘ 拿不到 IUsbManager（设备可能无 USB 主机模式，或隐藏 API 未解除）\n"
                     + "  可改用: binder call usb <方法名> —— 那条路不依赖反射";
            }
            switch (sub) {
                case "functions": {
                    Object v = HiddenApi.invoke(usb, "getCurrentFunctions", 0);
                    long fn = v instanceof Long ? (Long) v : ((Number) v).longValue();
                    return "当前功能掩码 = " + fn + " (0x" + Long.toHexString(fn) + ")";
                }
                case "speed": {
                    Object v = HiddenApi.invoke(usb, "getCurrentUsbSpeed", 0);
                    return String.valueOf(v);
                }
                case "hal": {
                    Object v = HiddenApi.invoke(usb, "getUsbHalVersion", 0);
                    return String.valueOf(v);
                }
                case "data": {
                    boolean on = Shell.needBool(argv, 1, usage());
                    HiddenApi.invoke(usb, "enableUsbData", 4, 0, on, 0, 0);
                    return "✔ USB 数据传输 → " + (on ? "开" : "关");
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  thermal — 温度与热状态
    // ==================================================================

    static class CmdThermal implements Shell.Command {
        public String name() { return "thermal"; }
        public String desc() { return "设备温度与热状态（PowerManager 公开 API）"; }
        public String usage() {
            return "thermal status      热状态等级\n"
                 + "thermal headroom    热余量(0.0~1.0，越接近 1 越接近降频)\n"
                 + "\n"
                 + "权限: 无需任何权限，普通 App 可读（API 29+/30+）。\n"
                 + "这是少数完全开放的硬件状态查询能力。\n"
                 + "\n"
                 + "热状态等级: 0=无 1=轻微 2=中等 3=严重 4=危急 5=紧急 6=关机";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            PowerManager pm = (PowerManager) sh.context()
                    .getSystemService(Context.POWER_SERVICE);
            if (pm == null) return "✘ 拿不到 PowerManager";
            if (sub.equals("status")) {
                return String.valueOf(pm.getCurrentThermalStatus());
            }
            if (sub.equals("headroom")) {
                return String.valueOf(pm.getThermalHeadroom(0));
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  clipboard — 剪切板
    // ==================================================================

    static class CmdClipboard implements Shell.Command {
        public String name() { return "clipboard"; }
        public String desc() { return "读写系统剪切板（Android 10+ 读受限）"; }
        public String usage() {
            return "clipboard set <文本>    写入剪切板\n"
                 + "clipboard get          读取剪切板\n"
                 + "\n"
                 + "权限说明（这是个很好的权限分层案例）:\n"
                 + "  · 写: 任何 App 都能写，无需权限\n"
                 + "  · 读: Android 10 起，只有「默认输入法」或「前台应用」能读\n"
                 + "        普通后台 App 读会拿到空——不是权限被拒，而是直接返回空值\n"
                 + "  所以后台偷读剪切板这条路，Google 已经堵死了。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            ClipboardManager cm = (ClipboardManager) sh.context()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return "✘ 拿不到 ClipboardManager";

            if (sub.equals("set")) {
                cm.setPrimaryClip(ClipData.newPlainText("seltran",
                        Shell.need(argv, 1, usage())));
                return "✔ 已写入剪切板";
            }
            if (sub.equals("get")) {
                ClipData cd = cm.getPrimaryClip();
                if (cd == null || cd.getItemCount() == 0) {
                    return "（空）\n"
                         + "注意: Android 10+ 后台 App 读剪切板会拿到空，\n"
                         + "      这是系统限制，不是本工具的 bug。";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    CharSequence t = cd.getItemAt(i).getText();
                    sb.append(t == null ? "(非文本)" : t).append("\n");
                }
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  wallpaper — 壁纸
    // ==================================================================

    static class CmdWallpaper implements Shell.Command {
        public String name() { return "wallpaper"; }
        public String desc() { return "壁纸信息查询"; }
        public String usage() {
            return "wallpaper info        壁纸尺寸提示与是否支持\n"
                 + "wallpaper id          当前壁纸 ID\n"
                 + "\n"
                 + "权限: 读信息基本开放；设置壁纸需要 SET_WALLPAPER(normal)\n"
                 + "      读取壁纸图像需要 READ_EXTERNAL_STORAGE";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            android.app.WallpaperManager wm = android.app.WallpaperManager
                    .getInstance(sh.context());
            switch (sub) {
                case "info": {
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("是否支持壁纸", wm.isWallpaperSupported()));
                    sb.append(Shell.kv("宽度提示", wm.getDesiredMinimumWidth()));
                    sb.append(Shell.kv("高度提示", wm.getDesiredMinimumHeight()));
                    return sb.toString();
                }
                case "id":
                    return String.valueOf(wm.getWallpaperId(
                            android.app.WallpaperManager.FLAG_SYSTEM));
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  audio — 音量与铃声模式
    // ==================================================================

    static class CmdAudio implements Shell.Command {
        public String name() { return "audio"; }
        public String desc() { return "音量与铃声模式（MODIFY_AUDIO_SETTINGS，普通 App 可用）"; }
        public String usage() {
            return "audio vol <流> [值]         读写音量，不给值就是读\n"
                 + "audio vol <流> max          该流最大音量\n"
                 + "audio ringer                铃声模式\n"
                 + "audio ringer <0|1|2>        设置铃声模式(0静音 1振动 2正常)\n"
                 + "\n"
                 + "流: music ring alarm notification system call\n"
                 + "\n"
                 + "权限: MODIFY_AUDIO_SETTINGS(normal，manifest 声明即可)。\n"
                 + "      Android 7+ 部分机型对通知流做了限制。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            AudioManager am = (AudioManager) sh.context()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "✘ 拿不到 AudioManager";

            if (sub.equals("ringer")) {
                if (argv.length > 1) {
                    am.setRingerMode(Integer.parseInt(argv[1]));
                    return "✔ 铃声模式 → " + argv[1];
                }
                return String.valueOf(am.getRingerMode());
            }

            if (sub.equals("vol")) {
                String stream = Shell.need(argv, 1, usage()).toLowerCase();
                int st = streamId(stream);
                if (argv.length > 2 && argv[2].equals("max")) {
                    return String.valueOf(am.getStreamMaxVolume(st));
                }
                if (argv.length > 2) {
                    am.setStreamVolume(st, Integer.parseInt(argv[2]), 0);
                    return "✔ " + stream + " 音量 → " + argv[2];
                }
                // 🔴 读值必须说清「0 是真静音还是读失败」。
                //    旧版直接 return String.valueOf(getStreamVolume(st))，
                //    返回值 0 既可能是真 0，也可能是任何异常被吞掉后的默认 ——
                //    分不清就会误判成"系统静音了"。
                try {
                    int cur = am.getStreamVolume(st);
                    int max = am.getStreamMaxVolume(st);
                    StringBuilder sb = new StringBuilder(String.valueOf(cur));
                    sb.append("    （流 ").append(stream).append("，范围 0-").append(max);
                    try {
                        boolean mute = am.isStreamMute(st);
                        sb.append(mute ? "，当前**静音**（mute=true）" : "，未静音");
                        if (mute && cur > 0) sb.append("；注意 mute 与 volume 是两套状态");
                    } catch (Throwable ignored) { }
                    if (cur == 0) {
                        sb.append("；0 是真实值（该流确实为 0），不是读取失败");
                    }
                    sb.append("）");
                    return sb.toString();
                } catch (Throwable t) {
                    Throwable root = t;
                    while (root.getCause() != null) root = root.getCause();
                    return "✘ 读 " + stream + " 音量失败: "
                         + root.getClass().getSimpleName()
                         + (root.getMessage() == null ? "" : ": " + root.getMessage())
                         + "\n  （这条是读取异常，不是「音量=0」，别当成静音）";
                }
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        private static int streamId(String name) {
            switch (name) {
                case "music": case "media": return AudioManager.STREAM_MUSIC;
                case "ring": case "ringtone": return AudioManager.STREAM_RING;
                case "alarm": return AudioManager.STREAM_ALARM;
                case "notification": case "notif": return AudioManager.STREAM_NOTIFICATION;
                case "system": return AudioManager.STREAM_SYSTEM;
                case "call": case "voice": return AudioManager.STREAM_VOICE_CALL;
                default: throw new Shell.CmdException("未知音频流: " + name
                        + "（music/ring/alarm/notification/system/call）");
            }
        }
    }

    // ==================================================================
    //  storage — 存储卷
    // ==================================================================

    static class CmdStorage implements Shell.Command {
        public String name() { return "storage"; }
        public String desc() { return "存储卷列表与容量"; }
        public String usage() {
            return "storage volumes     列出所有存储卷\n"
                 + "storage primary     主存储信息\n"
                 + "\n"
                 + "权限: 列存储卷无需权限；\n"
                 + "      查各应用占用需要 PACKAGE_USAGE_STATS(signature|appop)。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            StorageManager sm = (StorageManager) sh.context()
                    .getSystemService(Context.STORAGE_SERVICE);
            if (sm == null) return "✘ 拿不到 StorageManager";

            if (sub.equals("volumes")) {
                List<StorageVolume> vols = sm.getStorageVolumes();
                StringBuilder sb = new StringBuilder("共 " + vols.size() + " 个存储卷:\n");
                for (StorageVolume v : vols) {
                    sb.append("── ").append(v.getDescription(sh.context())).append("\n");
                    sb.append(Shell.kv("   路径", v.getDirectory()));
                    sb.append(Shell.kv("   UUID", v.getUuid()));
                    sb.append(Shell.kv("   可移除", v.isRemovable()));
                    sb.append(Shell.kv("   已挂载",
                            v.getState()));
                }
                return sb.toString();
            }
            if (sub.equals("primary")) {
                StorageVolume v = sm.getPrimaryStorageVolume();
                StringBuilder sb = new StringBuilder();
                sb.append(Shell.kv("描述", v.getDescription(sh.context())));
                sb.append(Shell.kv("路径", v.getDirectory()));
                sb.append(Shell.kv("可移除", v.isRemovable()));
                sb.append(Shell.kv("状态", v.getState()));
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    private CmdsDevice() {
    }
}
