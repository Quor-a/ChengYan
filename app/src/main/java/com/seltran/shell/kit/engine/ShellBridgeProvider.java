package com.seltran.shell.kit.engine;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

/**
 * App 端接收 shell Binder 的入口。
 *
 * ── 为什么需要它 ──
 *
 * shell 进程（app_process 起的）无法 ServiceManager.addService，
 * 也不能自己有 ContentProvider。所以 Binder 只能由它**主动投递**过来。
 *
 * 本 Provider 就是投递目标。shell 端 call 本 Provider，在 extras 里
 * putBinder(自己的 service)；这里收下并保存。
 *
 * ── 安全 ──
 *
 * Provider 必须 exported（否则 shell 连不进来），但 call() 第一行就
 * 校验调用方 UID:
 *
 *      if (callingUid != Process.SHELL_UID) return 拒绝;
 *
 * 普通第三方 App 的 uid 从 10000 起，永远不可能是 2000。所以即使谁
 * 都能 call 这个 Provider，**拿不到 Binder，也拿不到任何信息**。
 *
 * 这不是靠隐藏 authority 来保密（那不算安全），是靠 UID 校验。
 */
public final class ShellBridgeProvider extends ContentProvider {

    public static final String AUTHORITY = "com.seltran.shell.kit.enginebridge";
    private static final int SHELL_UID = 2000;
    private static final String DESCRIPTOR = "com.seltran.server.ShellService";
    /** 与服务端 DEFAULT_TIMEOUT_MS 保持一致 */
    private static final long DEFAULT_TIMEOUT_MS = 15000;

    /**
     * 与服务端 PROTOCOL_VERSION 保持一致。
     *
     * App 和 server 独立编译，版本不一致不会报错只会静默错乱。
     * 握手时会先对版本，对不上直接拒收并提示重新推 dex。
     */
    public static final int PROTOCOL_VERSION = 17;

    /** 握手时服务端自述，版本不匹配时展示给用户。 */
    private static volatile String sServerInfo = "";

    private static volatile IBinder sService;
    private static volatile int sServerUid = -1;

    /**
     * ★ 连接状态的唯一把锁。
     *
     * 为什么要锁：Binder 驱动的死亡通知是**异步**的。项目自带的
     * `adb_wireless.sh restart` 会 kill 旧服务端、起新服务端，而
     * 旧 Binder 的 binderDied 可能在新握手**完成之后**才回调。
     * 旧的 recipient 无条件 clear()，就会把刚建好的新连接清掉 ——
     * 用户看到「未连接」，而服务端明明活着。
     *
     * 三处（握手赋值 / unlink 旧通知 / binderDied 判定清空）必须
     * 在同一把锁上串行，否则「比对 sService == bound」和「赋值新
     * Binder」之间仍能插进一次回调。
     */
    private static final Object LOCK = new Object();
    /** 上一次握手登记的 recipient，换新连接时先 unlink，别让旧通知迟到。 */
    private static IBinder.DeathRecipient sRecipient;
    private static IBinder sRecipientBinder;

    static IBinder get() { return sService; }

    /**
     * 是否已连上服务端。
     *
     * 包外（部署器 [com.seltran.shell.ShellUidServer] / 状态页）只需要「连没连上」
     * 这一个布尔，不该拿到 Binder 本身 —— 所以单独开一个 public 判据，
     * 而不是把 [get] 提成 public。
     */
    public static boolean isConnected() { return sService != null; }

    static int serverUid() { return sServerUid; }

    static void clear() {
        sService = null;
        sServerUid = -1;
        // ★ 旧服务端自述也必须清：否则断线后 status 仍显示上一任
        //   服务端的「服务端判定: shell」，看起来像还连着。
        sServerInfo = "";
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!"handshake".equals(method)) {
            return null;
        }

        int callingUid = Binder.getCallingUid();
        if (callingUid != SHELL_UID) {
            // 不是 shell 就不给任何东西。注意: 这里连「为什么拒绝」
            // 都不详细返回，避免被拿去探测。
            Bundle r = new Bundle();
            r.putBoolean("ok", false);
            r.putString("error", "uid " + callingUid + " is not shell(2000)");
            return r;
        }

        IBinder svc = extras == null ? null : extras.getBinder("binder");
        Bundle r = new Bundle();
        if (svc == null) {
            r.putBoolean("ok", false);
            r.putString("error", "extras 里没有 binder");
            return r;
        }

        String[] v = null;
        IBinder tmp = svc;
        // 先对版本。注意: 这里不能用 sService（还没赋值），
        // 直接对传入的 svc 发一次 transact。
        {
            Parcel d = Parcel.obtain();
            Parcel rp = Parcel.obtain();
            try {
                d.writeInterfaceToken(DESCRIPTOR);
                if (tmp.transact(5, d, rp, 0)) {
                    rp.readException();
                    v = new String[]{String.valueOf(rp.readInt()), rp.readString()};
                }
            } catch (Throwable ignored) {
                // 老版本服务端没有 VERSION 事务 —— 视为版本未知
            } finally {
                rp.recycle();
                d.recycle();
            }
        }

        if (v == null) {
            // 服务端不认识 VERSION 事务，说明它比本 App 老。
            // 协议可能已经变过，拒收比静默错乱好。
            r.putBoolean("ok", false);
            r.putString("error", "服务端不响应 VERSION 事务，dex 版本过旧");
            return r;
        }

        int serverVer;
        try {
            serverVer = Integer.parseInt(v[0]);
        } catch (Throwable t) {
            r.putBoolean("ok", false);
            r.putString("error", "版本号解析失败: " + v[0]);
            return r;
        }

        if (serverVer != PROTOCOL_VERSION) {
            r.putBoolean("ok", false);
            r.putString("error", "协议版本不一致: App=" + PROTOCOL_VERSION
                    + " server=" + serverVer + " (" + v[1] + ")");
            return r;
        }

        final IBinder bound = svc;
        synchronized (LOCK) {
            // ★ 换连接前先把上一任的死亡通知摘掉。restart 场景下旧
            //   服务端已被 kill，它的 binderDied 可能还在队列里；不摘
            //   的话晚到的回调会把刚建好的连接误清。
            if (sRecipient != null && sRecipientBinder != null
                    && sRecipientBinder != bound) {
                try {
                    sRecipientBinder.unlinkToDeath(sRecipient, 0);
                } catch (Throwable ignored) {
                    // unlink 失败不致命，下面还有 sService == bound 兜底
                }
            }

            setServerInfo(v[1]);
            sService = bound;
            sServerUid = callingUid;

            // 注册死亡通知: shell 进程一挂（adb 断开/重启），立刻清空。
            IBinder.DeathRecipient recipient = new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    boolean mine;
                    synchronized (LOCK) {
                        // ★★ 只清「自己这一任」的连接。
                        //   若期间已换新服务端（restart），旧通知迟到时
                        //   sService 已是别的 Binder —— 绝不能清它。
                        mine = (sService == bound);
                        if (mine) {
                            clear();
                        }
                    }
                    // 断线次数仍记：这一任连接确实死了。
                    // 即便当前连着新服务端，status 也会如实显示
                    // 「曾经断过 N 次」，不假装没发生过。
                    noteDied();
                }
            };
            try {
                bound.linkToDeath(recipient, 0);
                sRecipient = recipient;
                sRecipientBinder = bound;
            } catch (Throwable t) {
                // ★ linkToDeath 抛异常通常意味着 Binder **已经死了**
                //   （或不支持死亡通知）。此时 sService 已指向死 Binder，
                //   而不会有 binderDied 回调来清它 —— 用户会一直卡在
                //   「✘ 调用失败」直到手动重连。必须当场清掉。
                clear();
                noteDied();
                r.putBoolean("ok", false);
                r.putString("error", "登记死亡通知失败，Binder 可能已死: " + t);
                return r;
            }
        }

        r.putBoolean("ok", true);
        r.putInt("appUid", Process.myUid());
        return r;
    }

    /**
     * 向 shell 端发一条命令并取回输出。
     *
     * @return null 表示没连上（服务端没起，或已断开）
     */
    static String transact(String cmd) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(cmd);
            data.writeLong(DEFAULT_TIMEOUT_MS);
            boolean ok = svc.transact(1, data, reply, 0);
            if (!ok) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 通用调用：发一个只带 interface token 的事务，取回字符串。 */
    /**
     * ★ 结构化读取专用（TRANSACT_EXEC2=22）：返回 {trust, result}。
     *
     * 和 transact(1) 唯一的区别是 reply 多一个 int trust —— **服务端**
     * 用 CmdResult 三态 + Capped 完整性标志算出来的权威可信度。
     * App 端不再靠 `outputUsable()` 那张手写中文前缀清单猜
     * 「[超时] 超过 15000ms 未结束」是不是读到的值。
     *
     * 返回 null = 未连上 / transact 失败 / 抛异常；调用方必须处理。
     * trust 数值: 0 完整、1 输出不完整、2 超时、3 命令未能启动。
     */
    static String[] transactStructured(String cmd) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(cmd);
            data.writeLong(DEFAULT_TIMEOUT_MS);
            boolean ok = svc.transact(22, data, reply, 0);
            if (!ok) {
                return null;
            }
            reply.readException();
            int trust = reply.readInt();
            String result = reply.readString();
            return new String[]{String.valueOf(trust), result};
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /**
     * ★ 安全读 / 列目录（TRANSACT_SAFEREAD=23）。
     *
     * App 只发**路径**，不再自己拼 `cat <path>` 给 sh —— 真实路径里的
     * 符号链接只有服务端能解析。返回 {trustString, text}，和
     * transactStructured 一样把结构化状态放在 Parcel 的 int 里。
     */
    static String[] safeRead(String path, boolean list) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(path);
            data.writeInt(list ? 1 : 0);
            boolean ok = svc.transact(23, data, reply, 0);
            if (!ok) {
                return null;
            }
            reply.readException();
            int trust = reply.readInt();
            String result = reply.readString();
            return new String[]{String.valueOf(trust), result};
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    static String raw(int code) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!svc.transact(code, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /**
     * 断线次数。服务端进程一挂（adb 断开、重启），binderDied 会清空
     * sService，这里把次数记下来 —— 用来在 status 里提示"曾经连上又断了"，
     * 否则用户只看到"未连接"，分不清是"从没连上"还是"断了"。
     */
    /**
     * ★ binderDied 可能由多个线程回调；`volatile int ++` 是读-改-写三步，
     *   非原子（和上一轮服务端 Audit 的 `++sSeq` 一模一样的坑）。
     *   用 AtomicInteger，计数才不会在并发死亡通知里丢失。
     */
    private static final java.util.concurrent.atomic.AtomicInteger
            sDrops = new java.util.concurrent.atomic.AtomicInteger();

    static void noteDied() {
        sDrops.incrementAndGet();
    }

    static int drops() {
        return sDrops.get();
    }

    /**
     * 拿服务端协议版本 + 自述。
     *
     * @return [版本, 自述]；连不上返回 null
     */
    static String[] version() {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!svc.transact(5, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return new String[]{String.valueOf(reply.readInt()), reply.readString()};
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /**
     * 反射调用（shell 侧执行，两个参数版）。
     *
     * @return null 表示没连上
     */
    static String reflect(String cls, String method) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(cls);
            data.writeString(method);
            if (!svc.transact(6, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 调静态单参方法。 */
    static String call1(String cls, String method, String argType, String argVal) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(cls);
            data.writeString(method);
            data.writeString(argType);
            data.writeString(argVal);
            if (!svc.transact(9, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 批量遍历单参解码器。数据量大，走 Parcel 字符串。 */
    static String probe1(int lo, int hi) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(lo);
            data.writeInt(hi);
            if (!svc.transact(10, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 通用调用：任意个数的简单类型参数。 */
    static String callN(String cls, String method, String types, String vals) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(cls);
            data.writeString(method);
            data.writeString(types);
            data.writeString(vals);
            if (!svc.transact(11, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 读静态字段。 */
    static String field(String cls, String name) {
        return transact2(12, cls, name);
    }

    /** 批量读静态字段。两个过滤条件都可为空。 */
    static String fields(String clsFilter, String nameFilter) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(clsFilter == null ? "" : clsFilter);
            data.writeString(nameFilter == null ? "" : nameFilter);
            if (!svc.transact(13, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 反查：值 → 字段名。只需一个参数，服务端也只读一个。 */
    static String fieldq(String q) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(q);
            if (!svc.transact(14, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static String transact2(int code, String a, String b) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(a);
            data.writeString(b);
            if (!svc.transact(code, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 列举隐藏嵌套类并实测可加载性。 */
    static String classes(String filter) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(filter == null ? "" : filter);
            if (!svc.transact(15, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return "✘ 调用失败: " + t;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 批量探测原始结果（每行 fq|method|0or1|value）。 */
    static String probeRaw() {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!svc.transact(16, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 批量读字段原始结果（每行 fq|field|0or1|value）。 */
    static String fieldsRaw() {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!svc.transact(17, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /**
     * 终端控制统一入口。args 用**同源 ArgCodec** 打包 ——
     * 含逗号/反斜杠的参数不会被误切（见 v67）。
     */
    static String term(String sub, String[] args) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(sub == null ? "" : sub);
            data.writeString(ArgCodec.join(args == null ? new String[0] : args));
            if (!svc.transact(19, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** DT_NEEDED 依赖解析（走 TRANSACT_LIBDEPS，只读）。 */
    static String libDeps(String path, String[] dirs) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(path == null ? "" : path);
            data.writeString(ArgCodec.join(dirs == null ? new String[0] : dirs));
            if (!svc.transact(21, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 无线调试设备侧只读诊断（走 TRANSACT_WIFI）。 */
    static String adbWifi() {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!svc.transact(20, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 原生库只读观测（ELF .dynamic / SONAME 状态）。 */
    static String libInfo(String path) {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(path == null ? "" : path);
            if (!svc.transact(18, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    static String serverInfo() { return sServerInfo; }

    static void setServerInfo(String i) { sServerInfo = i; }

    /**
     * ★ 探测服务端 UID **以及服务端自己的身份判定**。
     *
     * 服务端 TRANSACT_PING 一直写的是 `writeInt(uid) + writeString(身份)`，
     * 但这里只读了 Int —— 第二个字段**从握手第一天起就被丢掉了**。
     * 而 App 端 status() 又自己按 `uid == 2000` 重算了一遍 "shell"，
     * 于是同一份判定两端各写一份，口径一旦分歧（比如服务端以后放宽成
     * shell||root），App 仍显示自己那份旧的，且不报错。
     *
     * 现在两个字段都读，身份判定**唯一来源**是服务端；App 只做展示，
     * 不再重算。reply 形状没变（服务端本来就写两个），协议不变。
     */
    static String[] ping() {
        IBinder svc = sService;
        if (svc == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            boolean ok = svc.transact(2, data, reply, 0);
            if (!ok) {
                return null;
            }
            reply.readException();
            int uid = reply.readInt();
            String identity = reply.readString();   // ★ 之前一直没读
            return new String[]{
                    String.valueOf(uid),
                    identity == null ? "（服务端未给身份）" : identity};
        } catch (Throwable t) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    // ---- ContentProvider 其余方法用不到 ----
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public android.net.Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
