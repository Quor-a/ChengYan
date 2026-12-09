/*
 * seltran_pty.h —— 终端控制 native helper 的纯 C 接口。
 *
 * 这层**不依赖 JNI**：可以用 gcc 直接编成 .so，用 dlopen 真跑验证。
 * Android 侧的 JNI 包装在 seltran_pty_jni.c（需要 NDK 的 jni.h）。
 *
 * ── 为什么要有这一层 ──
 * Java / Android SDK 没有 PTY API。openpty / forkpty / TIOCSWINSZ /
 * TIOCSCTTY 全是 POSIX ioctl + libc，只能在 native 层做。
 * 所以「终端控制类 shell ADB」的交互式会话绕不开一个真实 .so。
 */
#ifndef SELTRAN_PTY_H
#define SELTRAN_PTY_H

#include <stddef.h>
#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct seltran_pty_session seltran_pty_session;

/** 开一个 PTY 会话：fork 子进程，setsid + TIOCSCTTY，再 exec sh -c cmd。
 *  失败返回 NULL，错误文本写进 err。 */
seltran_pty_session *seltran_pty_open(const char *cmd, int rows, int cols,
                                    char *err, size_t errsz);

/** master fd（供 select/poll 用；Java 侧不直接碰它） */
int     seltran_pty_fd(seltran_pty_session *s);
pid_t   seltran_pty_pid(seltran_pty_session *s);
int     seltran_pty_rows(seltran_pty_session *s);
int     seltran_pty_cols(seltran_pty_session *s);

/** 读写 master。返回字节数；0 = EOF；-1 = 出错或 EAGAIN。 */
int     seltran_pty_read(seltran_pty_session *s, void *buf, size_t n);
int     seltran_pty_write(seltran_pty_session *s, const void *buf, size_t n);

/** TIOCSWINSZ，同时发 SIGWINCH 给前台进程组。 */
int     seltran_pty_resize(seltran_pty_session *s, int rows, int cols);

/** 给会话的**进程组**发信号（不是只给 pid）—— Ctrl-C 必须这样才生效。 */
int     seltran_pty_signal(seltran_pty_session *s, int sig);

/** 非阻塞回收: -1=仍在运行, >=0=退出码, 128+n=被信号 n 终止。 */
int     seltran_pty_status(seltran_pty_session *s);

/** 关闭 master、发 SIGHUP、回收僵尸、释放结构体。 */
void    seltran_pty_close(seltran_pty_session *s);

/** 烟雾测试：dlopen 后能调到说明库真的加载了。 */
int     seltran_pty_probe(void);
const char *seltran_pty_soname(void);

#ifdef __cplusplus
}
#endif
#endif /* SELTRAN_PTY_H */
