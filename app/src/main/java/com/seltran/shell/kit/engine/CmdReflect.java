package com.seltran.shell.kit.engine;

import android.os.IBinder;
import android.os.Parcel;

import com.seltran.shell.kit.Fwk;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * reflect —— 在不重新编译的前提下，直接探索任意 framework 类。
 *
 * 这是整个 shell 里最"探索性"的一条命令：
 * 想试某个 @hide 方法，不用改代码、不用装新包，直接在这里敲。
 */
public final class CmdReflect implements Shell.Command {

    /** 上次 new 出来的对象，供 instance 调用复用 */
    private static Object sLastObject;

    public String name() { return "reflect"; }
    public String desc() { return "★ 反射调用任意 framework 类（探索隐藏 API 不用重新编译）"; }
    public String usage() {
        return "reflect cls <类名> [前缀]       列出类的全部方法签名\n"
             + "reflect fields <类名> [前缀]     列出静态字段（并尽力读出值）\n"
             + "reflect get <类名> <字段名>      ★ 读单个字段（静态/实例都行）\n"
             + "reflect set <类名> <字段名> <值>   写静态字段（多数 @hide 字段会被拦）\n"
             + "reflect call <类名> <方法> [参数…]   ★ 只调静态方法（非静态见下方说明）\n"
             + "reflect new <类名> [参数…]        构造对象并存起来\n"
             + "reflect inst <方法> [参数…]       调上次构造出的对象的方法\n"
             + "\n"
             + "★ reflect call **只认静态方法**。\n"
             + "  想调实例方法必须先 reflect new 造对象、再 reflect inst；\n"
             + "  直接 call 一个实例方法会报「找不到匹配的静态方法」——\n"
             + "  那不是方法不存在，是少了前面两步。\n"
             + "\n"
             + "参数编码（与 binder call / parcel make 同一套）:\n"
             + ArgTypes.help() + "\n"
             + "          裸数字默认 int，非数字默认 String\n"
             + "\n"
             + "例:\n"
             + "  reflect cls android.os.SystemProperties get\n"
             + "  reflect call android.os.SystemProperties get s:ro.build.id\n"
             + "  reflect get android.os.Build VERSION\n"
             + "  reflect fields android.provider.Settings$Global AIRPLANE\n"
             + "  reflect new android.os.Build$VERSION_CODES\n"
             + "\n"
             + "前提: hidden API 限制需已解除（见 hidden status）。\n"
             + "      Android 14+ release 包不保证能解除，本工程默认 debug 构建。\n"
             + "      Android 14+ 的 ReflectionGuard 还会**单独拦字段读写**：\n"
             + "      此时 reflect fields 只能列出名字、读不出值（会标 <被拦>），\n"
             + "      这是平台行为，不是命令坏了 —— 取值请改走 dumpsys / binder call。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        switch (sub) {
            case "cls": {
                String cn = Shell.need(argv, 1, usage());
                return listMethods(cn, argv.length > 2 ? argv[2] : null)
                        + hiddenHint(cn);
            }
            case "fields":
                return listFields(Shell.need(argv, 1, usage()),
                        argv.length > 2 ? argv[2] : null);
            case "get":
                return getField(Shell.need(argv, 1, usage()),
                        Shell.need(argv, 2, usage()));
            case "set":
                return setField(Shell.need(argv, 1, usage()),
                        Shell.need(argv, 2, usage()),
                        Shell.need(argv, 3, usage()));
            case "call":
                return callStatic(Shell.need(argv, 1, usage()),
                        Shell.need(argv, 2, usage()), argv, 3);
            case "new": {
                String cn = Shell.need(argv, 1, usage());
                Object o = construct(cn, argv, 2);
                sLastObject = o;
                return "✔ 已构造: " + cn + "\n  对象: " + o
                     + "\n  之后可用 reflect inst <方法> 调它的方法";
            }
            case "inst": {
                if (sLastObject == null) {
                    return "✘ 还没有构造对象，先跑 reflect new <类名>";
                }
                return callInstance(Shell.need(argv, 1, usage()), argv, 2);
            }
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  类加载
    // ==================================================================

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            // 简单类名时，用生成的映射表补全包名
            String fq = ClassPkg.fqcn(name);
            if (fq != null) {
                try {
                    return Class.forName(fq);
                } catch (Throwable ignored) { }
            }
            throw new Shell.CmdException("找不到类: " + name
                    + (fq != null ? "\n  映射表里有 " + fq + "，但当前进程加载不到" : "")
                    + "\n  注意嵌套类要用 $ 连接，如 android.provider.Settings$Global"
                    + "\n  用 hide classes 看收录了哪些类");
        }
    }

    // ==================================================================
    //  列出方法
    // ==================================================================

    private static String listMethods(String clsName, String prefix) {
        Class<?> c = load(clsName);
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(clsName).append(" ──\n");
        int n = 0;
        for (Method m : c.getDeclaredMethods()) {
            if (prefix != null && !m.getName().startsWith(prefix)) continue;
            sb.append("  ")
              .append(Modifier.isStatic(m.getModifiers()) ? "static " : "       ")
              .append(m.getReturnType().getSimpleName())
              .append(" ").append(m.getName()).append("(");
            Class<?>[] ps = m.getParameterTypes();
            for (int i = 0; i < ps.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(ps[i].getSimpleName());
            }
            sb.append(")\n");
            n++;
        }
        return n == 0 ? "无匹配方法" : sb.insert(0, "共 " + n + " 个:\n").toString();
    }

    // ==================================================================
    //  列出并读取字段
    // ==================================================================

    private static String listFields(String clsName, String prefix) {
        Class<?> c = load(clsName);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        int blocked = 0;
        String firstErr = null;
        for (Field f : c.getDeclaredFields()) {
            if (prefix != null && !f.getName().startsWith(prefix)) continue;
            String type = f.getType().getSimpleName();
            Object val = null;
            String err = null;
            try {
                f.setAccessible(true);
                val = Modifier.isStatic(f.getModifiers()) ? f.get(null) : "(实例字段)";
            } catch (Throwable t) {
                err = t.getClass().getSimpleName();
                blocked++;
                if (firstErr == null) firstErr = err;
            }
            String vs;
            if (err != null) vs = "<" + err + ">";
            else if (val instanceof Object[]) vs = java.util.Arrays.toString((Object[]) val);
            else vs = String.valueOf(val);
            if (vs.length() > 60) vs = vs.substring(0, 60) + "…";
            sb.append(String.format("  %-42s %-12s %s%n", f.getName(), type, vs));
            n++;
        }
        if (n == 0) return "无匹配字段";
        if (blocked > 0) {
            // 🔴 这一条以前完全没有说明：Android 14+ 的 ReflectionGuard
            //    只允许列名、不允许取值，输出里全是一片 <IllegalAccessException>，
            //    用户会以为命令坏了。这里把「为什么」和「怎么办」直接写出来。
            sb.append("\n  ⚠ ").append(blocked).append("/").append(n)
              .append(" 个字段读不出值（").append(firstErr).append("）\n")
              .append("    Android 14+ 的 ReflectionGuard 会拦**字段读写**，但允许列名 ——\n")
              .append("    所以「列得出来、取不到值」本身就是正常结果，不是命令坏了。\n")
              .append("    要拿这些值，走不依赖反射的通道：\n")
              .append("      · dumpsys <服务>           （服务端自己打印）\n")
              .append("      · sysprop get <属性名>     （属性类常量）\n")
              .append("      · binder call / cmd        （手写 Parcel，不经过反射）\n");
        }
        return sb.insert(0, "共 " + n + " 个:\n").toString();
    }

    // ==================================================================
    //  单字段读写（hide 的提示里引用了 reflect get，之前根本没有这个子命令）
    // ==================================================================

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }

    private static String getField(String clsName, String fieldName) {
        Class<?> c = load(clsName);
        Field f = findField(c, fieldName);
        if (f == null) {
            StringBuilder sb = new StringBuilder("✘ " + clsName + " 里没有字段 " + fieldName + "\n");
            StringBuilder near = new StringBuilder();
            for (Field x : c.getDeclaredFields()) {
                if (x.getName().toLowerCase().contains(fieldName.toLowerCase())) {
                    near.append("  ").append(x.getName()).append("\n");
                }
            }
            if (near.length() > 0) sb.append("  名字相近的:\n").append(near);
            sb.append("  列全部字段: reflect fields ").append(clsName);
            return sb.toString();
        }
        boolean isStatic = Modifier.isStatic(f.getModifiers());
        Object target = null;
        if (!isStatic) {
            // 实例字段：有上次 new 出来的同类型对象才读得了
            if (sLastObject == null || !c.isAssignableFrom(sLastObject.getClass())) {
                return "✘ " + fieldName + " 是**实例字段**，需要先造对象：\n"
                     + "    reflect new " + clsName + " [参数…]\n"
                     + "    reflect get " + clsName + " " + fieldName;
            }
            target = sLastObject;
        }
        try {
            f.setAccessible(true);
            Object v = f.get(target);
            return "✔ " + fieldName + " = " + fmt(v)
                 + "\n  （" + f.getType().getSimpleName() + (isStatic ? "，静态" : "，实例") + "）";
        } catch (Throwable t) {
            Throwable root = t.getCause() != null ? t.getCause() : t;
            return "✘ 读 " + fieldName + " 失败: " + root.getClass().getSimpleName()
                 + (root.getMessage() == null ? "" : ": " + root.getMessage())
                 + "\n  Android 14+ 的 ReflectionGuard 会拦字段读；换 dumpsys / sysprop / binder call 取同一个值。";
        }
    }

    private static String setField(String clsName, String fieldName, String value) {
        Class<?> c = load(clsName);
        Field f = findField(c, fieldName);
        if (f == null) return "✘ " + clsName + " 里没有字段 " + fieldName;
        if (!Modifier.isStatic(f.getModifiers())) {
            return "✘ " + fieldName + " 是实例字段，本命令只写静态字段。";
        }
        Object parsed = parseValue(value);
        try {
            f.setAccessible(true);
            f.set(null, convert(parsed, f.getType()));
            return "✔ 已写入 " + fieldName + " = " + value
                 + "\n  ⚠ 改的是**当前进程里的类静态值**，不影响系统行为，也不持久化。\n"
                 + "    要真正改系统状态请用 settings / cmd / exec。";
        } catch (Throwable t) {
            Throwable root = t.getCause() != null ? t.getCause() : t;
            return "✘ 写 " + fieldName + " 失败: " + root.getClass().getSimpleName()
                 + (root.getMessage() == null ? "" : ": " + root.getMessage())
                 + "\n  final 字段和 ReflectionGuard 覆盖的字段都写不了，这是平台行为。";
        }
    }

    // ==================================================================
    //  静态方法调用
    // ==================================================================

    private static String callStatic(String clsName, String method,
                                     String[] argv, int argStart) {
        Class<?> c = load(clsName);
        Object[] args = buildArgs(argv, argStart);
        List<Method> cands = match(c, method, args, true);
        if (cands.isEmpty()) {
            // 常见误踩：方法是实例方法。旧版只说「找不到匹配的静态方法」，
            // 用户以为方法不存在，其实只是少了两步（new + inst）。
            boolean hasInstance = !match(c, method, args, false).isEmpty()
                    || !matchAnyArgs(c, method, false).isEmpty();
            StringBuilder msg = new StringBuilder();
            msg.append("✘ 没有可用的**静态**方法: ").append(method)
              .append("（参数 ").append(args.length).append(" 个）\n");
            if (hasInstance) {
                msg.append("  ⚠ 这个类里有同名**实例方法** —— reflect call 只调静态方法，不是方法不存在。\n")
                  .append("    正确顺序:\n")
                  .append("      reflect new ").append(clsName).append(" [构造参数…]\n")
                  .append("      reflect inst ").append(method).append(" [参数…]\n");
            }
            msg.append("  看真实签名: reflect cls ").append(clsName)
              .append(" ").append(method);
            return msg.toString();
        }
        StringBuilder sb = new StringBuilder();
        for (Method m : cands) {
            try {
                m.setAccessible(true);
                Object r = m.invoke(null, coerce(m, args));
                sb.append("✔ ").append(m.getName()).append(" → ").append(fmt(r)).append("\n");
                return sb.toString();   // 第一个跑通的即可
            } catch (Throwable t) {
                Throwable root = t.getCause() != null ? t.getCause() : t;
                sb.append("✘ ").append(root.getClass().getSimpleName())
                  .append(": ").append(root.getMessage()).append("\n");
            }
        }
        return sb.toString();
    }

    // ==================================================================
    //  构造 + 实例方法调用
    // ==================================================================

    private static Object construct(String clsName, String[] argv, int argStart) {
        Class<?> c = load(clsName);
        Object[] args = buildArgs(argv, argStart);
        for (Constructor<?> ctor : c.getDeclaredConstructors()) {
            if (ctor.getParameterTypes().length != args.length) continue;
            try {
                ctor.setAccessible(true);
                return ctor.newInstance(coerceCtor(ctor, args));
            } catch (Throwable ignored) { }
        }
        throw new Shell.CmdException("找不到匹配的构造函数（参数 " + args.length + " 个）");
    }

    private static String callInstance(String method, String[] argv, int argStart) {
        Object obj = sLastObject;
        Object[] args = buildArgs(argv, argStart);
        List<Method> cands = match(obj.getClass(), method, args, false);
        if (cands.isEmpty()) {
            return "✘ 找不到方法: " + method + "（参数 " + args.length + " 个）";
        }
        for (Method m : cands) {
            try {
                m.setAccessible(true);
                Object r = m.invoke(obj, coerce(m, args));
                return "✔ " + m.getName() + " → " + fmt(r);
            } catch (Throwable t) {
                Throwable root = t.getCause() != null ? t.getCause() : t;
                return "✘ " + root.getClass().getSimpleName() + ": " + root.getMessage();
            }
        }
        return "✘ 全部重载都调用失败";
    }

    // ==================================================================
    //  参数构造与类型转换
    // ==================================================================

    private static Object[] buildArgs(String[] argv, int start) {
        List<Object> out = new ArrayList<>();
        for (int i = start; i < argv.length; i++) {
            out.add(parseValue(argv[i]));
        }
        return out.toArray();
    }

    /** 按 spec 解析成一个 Java 值 */
    private static Object parseValue(String spec) {
        return ArgTypes.parse(spec);
    }


    /** 找出参数个数匹配、且类型可转换的所有重载 */
    private static List<Method> match(Class<?> c, String name, Object[] args,
                                      boolean isStatic) {
        List<Method> out = new ArrayList<>();
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            if (Modifier.isStatic(m.getModifiers()) != isStatic) continue;
            if (m.getParameterTypes().length != args.length) continue;
            out.add(m);
        }
        return out;
    }

    /** 同名方法，不看参数个数（只用于判断「存在实例方法」这类提示） */
    private static List<Method> matchAnyArgs(Class<?> c, String name, boolean isStatic) {
        List<Method> out = new ArrayList<>();
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            if (Modifier.isStatic(m.getModifiers()) != isStatic) continue;
            out.add(m);
        }
        return out;
    }

    /** 按目标方法签名把参数转成正确类型 */
    private static Object[] coerce(Method m, Object[] args) {
        Class<?>[] ps = m.getParameterTypes();
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = convert(args[i], ps[i]);
        }
        return out;
    }

    private static Object[] coerceCtor(Constructor<?> ctor, Object[] args) {
        Class<?>[] ps = ctor.getParameterTypes();
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = convert(args[i], ps[i]);
        }
        return out;
    }

    private static Object convert(Object v, Class<?> target) {
        if (v == null) return null;
        if (target.isAssignableFrom(v.getClass())) return v;
        try {
            if (target == int.class) return ((Number) v).intValue();
            if (target == long.class) return ((Number) v).longValue();
            if (target == float.class) return ((Number) v).floatValue();
            if (target == double.class) return ((Number) v).doubleValue();
            if (target == boolean.class) {
                return v instanceof Boolean ? v : ((Number) v).intValue() != 0;
            }
            if (target == String.class) return String.valueOf(v);
        } catch (Throwable ignored) { }
        return v;
    }

    private static String fmt(Object r) {
        if (r == null) return "null";
        if (r instanceof Object[]) return java.util.Arrays.toString((Object[]) r);
        if (r instanceof IBinder) return "IBinder@" + r;
        if (r instanceof Parcel) return "Parcel(" + ((Parcel) r).dataSize() + " 字节)";
        return String.valueOf(r);
    }

    /**
     * 列完方法后附一段「这个类在隐藏 API 索引里有哪些成员」的提示。
     *
     * 用处：`reflect cls X` 只看得见当前运行时真实存在的公开/可反射方法；
     * 索引里还有一批 @hide 成员（含签名细节），照抄就能 `reflect call`，
     * 不用猜参数个数。索引没有这个类时返回空串，不打扰输出。
     */
    private static String hiddenHint(String clsName) {
        try {
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(clsName);
            if (es == null || es.isEmpty()) {
                // 简单类名容错
                for (String c : HiddenApiIndex.classes()) {
                    if (c.equalsIgnoreCase(clsName)) {
                        es = HiddenApiIndex.of(c);
                        clsName = c;
                        break;
                    }
                }
            }
            if (es == null || es.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            sb.append("\n── 隐藏 API 索引：").append(clsName)
              .append(" 共 ").append(es.size()).append(" 个成员 ──\n");
            sb.append("  照下面签名直接调，参数个数已收录：\n");
            int n = 0;
            for (HiddenApiIndex.Entry e : es) {
                if (n >= 5) break;
                if (e.kind == HiddenApiIndex.Kind.FIELD) {
                    sb.append("    reflect get ").append(clsName).append(" ").append(e.name).append("\n");
                } else {
                    sb.append("    reflect call ").append(clsName).append(" ").append(e.name).append("\n");
                }
                n++;
            }
            if (es.size() > n) {
                sb.append("    … 其余 ").append(es.size() - n).append(" 个用 `hide ").append(clsName).append("` 看\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            // 提示是附加信息，不能因为它把命令本身搞挂
            return "";
        }
    }
}
