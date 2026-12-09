package com.seltran.shell.kit.engine;

import android.os.IBinder;

import com.seltran.shell.kit.HiddenApi;
import com.seltran.shell.kit.SysServices;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * iface —— 路线 A：把 Binder 转成类型化的 AIDL 接口对象再调。
 *
 * ── 补上缺的那一半 ──
 *
 * 项目里一直主推 transact（路线 B，手写 Parcel），因为它不依赖反射、
 * 全版本通吃。但它有个硬伤：**只能传基础类型**。
 *
 * 而 3246 个方法里有 1334 个参数含复杂类型（Parcelable / List /
 * 自定义 AIDL 接口）。这类参数必须构造真正的 Java 对象才能传——
 * 这正是路线 A（asInterface）存在的意义。
 *
 * 路线 A 在 SysServices 的注释里写了很久，但一直没有对应的命令。
 * 这条把它补上。
 *
 * ── 两条路线怎么选 ──
 *
 *   binder call   手写 Parcel，不依赖反射，只能传 i/l/f/d/s/b
 *   iface call    转接口对象，能传真正的 Java 对象，需 hidden 已解除
 */
public final class CmdIface implements Shell.Command {

    /**
     * 已绑定的接口对象：服务名 → {接口对象, 接口类名}
     *
     * synchronizedMap：命令可能在后台线程执行（watch / propwatch 会并发调 exec），
     * 而用户同时还能敲命令，所以这里存在并发写入。
     */
    private static final Map<String, Bound> BOUND =
            java.util.Collections.synchronizedMap(new LinkedHashMap<>());

    private static final class Bound {
        final Object obj;
        final String iface;
        final String stubClass;

        Bound(Object obj, String iface, String stubClass) {
            this.obj = obj;
            this.iface = iface;
            this.stubClass = stubClass;
        }
    }

    public String name() { return "iface"; }
    public String desc() { return "★ 路线 A：转类型化接口对象再调（能传复杂类型参数）"; }
    public String usage() {
        return "iface bind <服务名> [接口类名]     绑定一个服务为接口对象\n"
             + "iface list                       查看已绑定的\n"
             + "iface methods [服务名]             列出方法的完整 Java 签名\n"
             + "iface call <服务名> <方法> <参数…>  调用\n"
             + "iface unbind <服务名>              解绑\n"
             + "\n"
             + "── 和 binder call 的区别 ──\n"
             + "  binder call   手写 Parcel；不依赖反射；只能传 i/l/f/d/s/b\n"
             + "  iface call    转接口对象；需 hidden 已解除；能传真正的 Java 对象\n"
             + "\n"
             + "关键差别在复杂类型。3246 个方法里 1334 个参数含\n"
             + "Parcelable / List / 自定义接口 —— 这些只能走这条路线。\n"
             + "\n"
             + "── 参数怎么写 ──\n"
             + "参数编码（与 binder call 同一套，含数组）:\n"
             + ArgTypes.help() + "\n"
             + "  复杂类型: 用 null 占位（写 nul:），或传已有的接口对象名\n"
             + "\n"
             + "  复杂类型如果需要非 null 的真实对象，得先自行构造。\n"
             + "  本命令做不到凭空造 Parcelable —— 那需要知道它的字段名和\n"
             + "  构造方式，用 reflect 逐个 set 更现实。\n"
             + "\n"
             + "── 前置条件 ──\n"
             + "需要 HiddenApi.bypass() 成功（$Stub 类在隐藏 API 黑名单里）。\n"
             + "用 hidden status 确认；失败就退回 binder call。\n"
             + "\n"
             + "例:\n"
             + "  iface bind package\n"
             + "  iface methods package getPackageInfo\n"
             + "  iface call package getPackageInfo s:com.android.settings i:0 i:0";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "bind": {
                String svc = Shell.need(argv, 1, usage());
                String iface = argv.length > 2 ? argv[2] : CmdsCore.ifaceOf(svc);
                if (iface == null) {
                    return "✘ 推断不出 " + svc + " 的接口名\n"
                         + "  请显式给出，如: iface bind " + svc
                         + " android.hardware.usb.IUsbManager\n"
                         + "  或用 binder ifaces 看收录了哪些。";
                }
                IBinder b = SysServices.getService(svc);
                if (b == null) return "✘ 拿不到服务: " + svc;
                Object obj = HiddenApi.asInterface(iface, b);
                if (obj == null) {
                    return "✘ asInterface 失败: " + iface + "\n"
                         + "  常见原因: hidden 未解除（$Stub 在黑名单里）。\n"
                         + "  用 hidden status 确认。\n"
                         + "  退回方案: binder call（手写 Parcel，但只能传基础类型）";
                }
                BOUND.put(svc, new Bound(obj, iface, iface));
                StringBuilder sb = new StringBuilder();
                sb.append("✔ 已绑定 ").append(svc).append(" → ").append(iface).append("\n");
                sb.append(Shell.kv("实际类", obj.getClass().getName()));
                sb.append(Shell.kv("方法数", obj.getClass().getMethods().length));
                sb.append("\n下一步:\n  iface methods ").append(svc)
                  .append("\n  iface call ").append(svc).append(" <方法> <参数…>");
                return sb.toString();
            }

            case "list": {
                if (BOUND.isEmpty()) {
                    return "（还没有绑定）\n  例: iface bind package";
                }
                StringBuilder sb = new StringBuilder(
                        "已绑定 " + BOUND.size() + " 个:\n\n");
                synchronized (BOUND) {
                for (Map.Entry<String, Bound> e : BOUND.entrySet()) {
                    sb.append(String.format("  %-14s %-34s %s%n",
                            e.getKey(), e.getValue().iface,
                            e.getValue().obj.getClass().getSimpleName()));
                }
                }
                return sb.toString();
            }

            case "methods": {
                String svc = Shell.need(argv, 1, usage());
                String filter = argv.length > 2 ? argv[2] : null;
                Bound bd = BOUND.get(svc);
                if (bd == null) {
                    return "✘ 未绑定: " + svc + "\n  先 iface bind " + svc;
                }
                return listMethods(bd, filter);
            }

            case "call": {
                String svc = Shell.need(argv, 1, usage());
                String method = Shell.need(argv, 2, usage());
                Bound bd = BOUND.get(svc);
                if (bd == null) {
                    return "✘ 未绑定: " + svc + "\n  先 iface bind " + svc;
                }
                return call(bd, svc, method, argv);
            }

            case "unbind": {
                String svc = Shell.need(argv, 1, usage());
                return BOUND.remove(svc) == null
                        ? "未绑定: " + svc
                        : "✔ 已解绑: " + svc;
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  列出方法（完整 Java 签名，比 sig 更详细）
    // ==================================================================

    private static String listMethods(Bound bd, String filter) {
        Method[] ms = bd.obj.getClass().getMethods();
        List<Method> hit = new ArrayList<>();
        for (Method m : ms) {
            if (filter != null && !m.getName().toLowerCase()
                    .contains(filter.toLowerCase())) continue;
            hit.add(m);
        }
        hit.sort(Comparator.comparing(Method::getName));

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(bd.iface).append(" 的方法");
        if (filter != null) sb.append("（含 \"").append(filter).append("\"）");
        sb.append(" ").append(hit.size()).append(" 个 ──\n\n");

        int n = 0;
        for (Method m : hit) {
            if (n++ >= 40) {
                sb.append("  … 其余 ").append(hit.size() - n + 1)
                  .append(" 个，加关键字过滤\n");
                break;
            }
            sb.append("  ").append(signature(m)).append("\n");
        }
        sb.append("\n  这里给的是**真实 Java 签名**（含完整类型名），\n")
          .append("  比 sig 命令的简写码更详细。参数类型照着这个填。");
        return sb.toString();
    }

    private static String signature(Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append(shortName(m.getReturnType())).append(" ");
        sb.append(m.getName()).append("(");
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(shortName(ps[i]));
        }
        sb.append(")");
        return sb.toString();
    }

    private static String shortName(Class<?> c) {
        String n = c.getName();
        int dot = n.lastIndexOf('.');
        // 数组
        if (n.startsWith("[")) return n;
        return dot > 0 ? n.substring(dot + 1) : n;
    }

    // ==================================================================
    //  调用
    // ==================================================================

    private static String call(Bound bd, String svc, String method, String[] argv) {
        int argCount = argv.length - 3;
        // 找匹配的方法（按参数个数）
        Method target = null;
        List<Method> candidates = new ArrayList<>();
        for (Method m : bd.obj.getClass().getMethods()) {
            if (m.getName().equals(method)
                    && m.getParameterTypes().length == argCount) {
                candidates.add(m);
            }
        }
        if (candidates.isEmpty()) {
            // 也许参数个数不对，把所有同名方法列出来
            StringBuilder sb = new StringBuilder();
            sb.append("✘ 找不到 ").append(method).append("/").append(argCount).append("\n");
            List<Method> sameName = new ArrayList<>();
            for (Method m : bd.obj.getClass().getMethods()) {
                if (m.getName().equals(method)) sameName.add(m);
            }
            if (sameName.isEmpty()) {
                sb.append("  ").append(bd.iface).append(" 里没有这个方法。\n");
            } else {
                sb.append("  同名方法有:\n");
                for (Method m : sameName) sb.append("    ").append(signature(m)).append("\n");
            }
            sb.append("\n  用 iface methods ").append(svc).append(" 看全部。");
            return sb.toString();
        }
        target = candidates.get(0);

        // 按真实参数类型构造实参
        Class<?>[] types = target.getParameterTypes();
        Object[] args = new Object[argCount];
        for (int i = 0; i < argCount; i++) {
            args[i] = convert(argv[i + 3], types[i]);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(signature(target)).append(" ──\n");
        sb.append(Shell.kv("实参", Arrays.toString(args)));

        try {
            target.setAccessible(true);
            Object r = target.invoke(bd.obj, args);
            sb.append(Shell.kv("返回", r == null ? "null" : safeStr(r)));
            if (r != null) {
                sb.append(Shell.kv("返回类型", r.getClass().getName()));
            }
            sb.append("\n✔ 调用成功");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            sb.append("\n✘ 调用失败: ").append(root.getClass().getSimpleName());
            if (root.getMessage() != null) {
                sb.append("\n  ").append(root.getMessage());
            }
            String rn = root.getClass().getSimpleName();
            if ("SecurityException".equals(rn)) {
                sb.append("\n\n  这是服务端按 UID 拒绝 —— 不是参数问题。\n")
                  .append("  该方法需要 signature / privileged 级权限。\n")
                  .append("  用 perm 或 diag 看权限档位。");
            }
        }
        return sb.toString();
    }

    /** 按目标类型把字符串转成实参 */
    private static Object convert(String spec, Class<?> type) {
        // 带类型前缀的
        int colon = spec.indexOf(':');
        if (colon > 0) {
            String p = spec.substring(0, colon);
            String v = spec.substring(colon + 1);
            // 类型码统一走 ArgTypes，和 binder/reflect/parcel 同一套口径
            switch (p) {
                case "i": case "l": case "f": case "d": case "s": case "b":
                case "n": case "nul": case "null":
                case "iarr": case "larr": case "farr": case "sarr":
                    return ArgTypes.parse(spec);
                default: break;
            }
        }
        // 无前缀：按目标类型推断
        if (type == int.class || type == Integer.class) {
            return spec.isEmpty() ? 0 : Integer.parseInt(spec);
        }
        if (type == long.class || type == Long.class) {
            return spec.isEmpty() ? 0L : Long.parseLong(spec);
        }
        if (type == float.class || type == Float.class) {
            return spec.isEmpty() ? 0f : Float.parseFloat(spec);
        }
        if (type == double.class || type == Double.class) {
            return spec.isEmpty() ? 0d : Double.parseDouble(spec);
        }
        if (type == boolean.class || type == Boolean.class) {
            return "1".equals(spec) || "true".equals(spec);
        }
        if (type == String.class) return spec;
        if ("null".equals(spec)) return null;
        // 复杂类型：只能给 null。非 null 需要真实对象，本命令造不出来。
        return null;
    }

    private static String safeStr(Object o) {
        try {
            String s = String.valueOf(o);
            return s.length() > 400 ? s.substring(0, 400) + "…" : s;
        } catch (Throwable t) {
            return "(toString 抛异常)";
        }
    }
}
