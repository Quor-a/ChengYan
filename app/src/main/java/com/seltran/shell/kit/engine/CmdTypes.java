package com.seltran.shell.kit.engine;

/**
 * types —— 参数类型码速查。
 *
 * 四个命令（binder call / iface call / reflect / parcel make）共用
 * 同一套类型码（ArgTypes），所以只需要一个地方查。
 *
 * 之前这四个命令各写一份解析，口径已经漂移了：
 * 数组只有 binder 支持、null 在 parcel 写 n: 在 iface 写 nul:。
 * 统一之后这条命令才能保证说的是实话。
 */
public final class CmdTypes implements Shell.Command {

    public String name() { return "types"; }
    public String desc() { return "参数类型码速查（binder/iface/reflect/parcel 通用）"; }
    public String usage() {
        return "types            列出全部参数类型码\n"
             + "types <码>       查某一个\n"
             + "\n"
             + "── 适用范围 ──\n"
             + "  binder call / iface call / reflect call / parcel make\n"
             + "  四个命令共用同一套（ArgTypes），口径一致\n"
             + "\n"
             + "例:\n"
             + "  types\n"
             + "  types iarr";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        if (argv.length > 0) {
            String want = argv[0];
            for (String c : ArgTypes.CODES) {
                if (c.equals(want)) {
                    return "  " + c + "\n\n" + ArgTypes.help();
                }
            }
            return "✘ 没有这个类型码: " + want + "\n  支持的: "
                 + String.join(" ", ArgTypes.CODES);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("── 参数类型码（四个命令通用）──\n\n");
        sb.append(ArgTypes.help()).append("\n\n");
        sb.append("全部码: ").append(String.join(" ", ArgTypes.CODES)).append("\n");
        sb.append("\n之前这四个命令各写一份解析，已经漂移:\n");
        sb.append("  数组只有 binder 支持，null 在 parcel 写 n: 在 iface 写 nul:\n");
        sb.append("现在统一到 ArgTypes，n: 和 nul: 都接受。\n");
        sb.append("\n  查某一个: types iarr");
        return sb.toString();
    }
}
