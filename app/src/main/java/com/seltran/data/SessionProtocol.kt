package com.seltran.data

/**
 * 终端会话协议 —— 独立设计的哨兵退出码方案。
 *
 * 常驻 shell 里，宿主写入一条命令后必须知道「它什么时候跑完、退出码是多少」。
 * 不猜提示符（PS1 会变、程序输出会伪装成提示符），而是宿主自己注入一个
 * 带序号的退出码标记，命令完成后由 shell 打印出来。
 *
 * 协议：
 *   写入  <cmd>\n __cy_rc=$? ; printf '\n__CY_DONE_<id>_<salt>_<rc>__\n' "$__cy_rc"\n
 *   读回  ...业务输出...\n__CY_DONE_<id>_<salt>_<rc>__\n
 *   <id> 是递增序号（防历史输出误匹配），<salt> 是每次随机盐，<rc> 是命令真实退出码。
 */
object SessionProtocol {

    private val MARKER = Regex("""__CY_DONE_(\d+)_(\w+)_(-?\d+)__""")

    /**
     * 构造写入 PTY 的命令行。
     *
     * 🔴 哨兵必须写在**独立的一行**，不能像旧实现那样用 `;` 拼在命令末尾。
     *    旧写法 `"$cmd ; __cy_rc=$? ; printf …\n"` 对多行输入是致命的：
     *      · heredoc：`cat >f <<'EOF' … EOF` 的终止符必须独占一行，
     *        拼上 `; __cy_rc=$?` 之后终止符失效 → shell 停在 PS2 等输入 → 标记永远不来
     *        → busy 永远是 true，会话被锁死 10 分钟（用户看到的「上一条命令尚未完成」）。
     *      · 多行脚本最后一行是 `}` / `fi` / `done` 时同理。
     *    新写法把命令原样写完（只去掉尾部换行），再换行执行哨兵：
     *    在 shell 里这等价于「上一条命令跑完后取 $?」，对单行、多行、heredoc 都成立。
     *
     * salt 为本次命令随机数：防止业务输出恰好含 __CY_DONE_<当前id>_<数字>__ 被误判为完成标记。
     */
    fun wrap(cmd: String, id: Long, salt: String): String {
        // 只去尾部换行/空白：命令体原样保留（多行缩进、heredoc 内容都不能动）
        val body = cmd.trimEnd('\n', '\r', ' ', '\t')
        return body +
            "\n__cy_rc=\$? ; printf '\\n__CY_DONE_${id}_${salt}_%d__\\n' \"\$__cy_rc\"\n"
    }

    /**
     * 从累积输出里找指定序号+盐的完成标记，返回退出码；没有则返回 null。
     * 累积扫描（不是只看最新一块）：标记可能被 PTY 拆到多次 read。
     */
    fun exitCodeOf(output: String, id: Long, salt: String): Int? {
        var found: Int? = null
        MARKER.findAll(output).forEach { m ->
            if (m.groupValues[1].toLongOrNull() == id && m.groupValues[2] == salt) {
                found = m.groupValues[3].toIntOrNull()
            }
        }
        return found
    }

    /** 显示用：剥掉哨兵命令的回显行（PTY ECHO 会把注入的 printf 原样吐回）。 */
    fun stripMarkers(output: String): String {
        if (!output.contains("__CY_DONE_") && !output.contains("__cy_rc=") &&
            !output.contains("SELFTRAN_SHELL_OK")) return output
        val sb = StringBuilder(output.length)
        output.lineSequence().forEach { raw ->
            val line = raw.trimEnd('\r')
            if (!line.contains("__CY_DONE_") && !line.contains("__cy_rc=") &&
                !line.contains("SELFTRAN_SHELL_OK")) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        return sb.toString()
    }
}
