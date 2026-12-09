cmake_minimum_required(VERSION 3.18.1)
project("seltran_native")

# ───────────────────────────────────────────────────────────────────
# 1) libpty.so —— 终端（Compose TerminalScreen）用的 PTY 封装
# ───────────────────────────────────────────────────────────────────
add_library(pty SHARED pty.c)
target_link_libraries(pty log)

# ───────────────────────────────────────────────────────────────────
# 2) libseltran_pty.so —— shell 服务端（app_process）用的 PTY 封装
#
# 和上面那个是**两个不同的东西**，不要合并：
#   · 上面 libpty：跑在 App 进程里，给界面上的终端用；
#   · 下面 seltran_pty：跑在 uid=2000 的 app_process 服务端里，
#     由 server/PtyNative.java 用绝对路径 System.load 加载；
#     服务端进程拿不到 App 的 nativeLibraryDir，所以运行期要把它
#     连同 dex 一起搬到 /data/local/tmp（见 shell/ShellUidServer.kt）。
#
# 两个库同名会互相覆盖，因此库名带前缀区分。
# ───────────────────────────────────────────────────────────────────
add_library(seltran_pty SHARED
        shellserver/seltran_pty.c
        shellserver/seltran_pty_jni.c)
target_link_libraries(seltran_pty log)
