/*
 * seltran_pty.c —— PTY 会话核心。
 *
 * 用 forkpty()（libutil）一次性拿到 master fd + fork + setsid +
 * TIOCSCTTY + dup2(slave, 0/1/2)。手写 openpty + login_tty 等价，
 * 但 forkpty 更不容易漏掉控制终端那几步 —— 少了 TIOCSCTTY，
 * 子进程的 isatty(0) 会是 0，交互式程序（vi / top / sh 提示符）
 * 全部退化成非交互模式，且**不报错**，最难查。
 */
#define _GNU_SOURCE
#include "seltran_pty.h"

#include <errno.h>
#include <fcntl.h>
#include <pty.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

struct seltran_pty_session {
    int   master;
    pid_t pid;
    int   rows, cols;
    int   reaped;        /* 是否已经 waitpid 回收 */
    int   exit_status;   /* 回收后的原始 status */
};

int seltran_pty_probe(void) { return 0x50545931; }  /* "PTY1" */
const char *seltran_pty_soname(void) { return "libseltran_pty.so.1"; }

static void seterr(char *err, size_t sz, const char *msg) {
    if (err && sz) {
        snprintf(err, sz, "%s: %s", msg, strerror(errno));
    }
}

seltran_pty_session *seltran_pty_open(const char *cmd, int rows, int cols,
                                    char *err, size_t errsz) {
    if (err && errsz) err[0] = '\0';
    if (cmd == NULL || cmd[0] == '\0') {
        if (err && errsz) snprintf(err, errsz, "空命令");
        errno = EINVAL;
        return NULL;
    }
    if (rows <= 0) rows = 24;
    if (cols <= 0) cols = 80;

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;

    int master = -1;
    pid_t pid = forkpty(&master, NULL, NULL, &ws);
    if (pid < 0) {
        seterr(err, errsz, "forkpty 失败");
        return NULL;
    }

    if (pid == 0) {
        /* ── 子进程 ──
         * forkpty 已经: setsid()、ioctl(TIOCSCTTY)、dup2(slave,0/1/2)。
         * 这里只需要清掉继承来的信号掩码、设环境变量，再 exec。
         */
        sigset_t set;
        sigemptyset(&set);
        sigprocmask(SIG_SETMASK, &set, NULL);
        signal(SIGPIPE, SIG_DFL);
        setenv("TERM", "xterm-256color", 1);
        setenv("PS1", "$ ", 1);
        execl("/bin/sh", "sh", "-c", cmd, (char *) NULL);
        /* exec 失败必须 _exit，不能 return —— 否则子进程会继续跑
         * 父进程的代码，出现两个"服务端"，极难查。 */
        _exit(127);
    }

    /* ── 父进程 ── */
    seltran_pty_session *s = (seltran_pty_session *)
            calloc(1, sizeof(seltran_pty_session));
    if (s == NULL) {
        kill(pid, SIGKILL);
        int st; waitpid(pid, &st, 0);
        close(master);
        seterr(err, errsz, "calloc 失败");
        return NULL;
    }
    s->master = master;
    s->pid = pid;
    s->rows = rows;
    s->cols = cols;
    s->reaped = 0;

    /* master 设非阻塞：read 没数据时返回 -1/EAGAIN，不把 transact 卡死。 */
    int fl = fcntl(master, F_GETFL, 0);
    if (fl >= 0) fcntl(master, F_SETFL, fl | O_NONBLOCK);

    return s;
}

int seltran_pty_fd(seltran_pty_session *s)   { return s ? s->master : -1; }
pid_t seltran_pty_pid(seltran_pty_session *s) { return s ? s->pid : (pid_t) -1; }
int seltran_pty_rows(seltran_pty_session *s)  { return s ? s->rows : 0; }
int seltran_pty_cols(seltran_pty_session *s)  { return s ? s->cols : 0; }

int seltran_pty_read(seltran_pty_session *s, void *buf, size_t n) {
    if (!s || !buf || n == 0) { errno = EINVAL; return -1; }
    ssize_t r = read(s->master, buf, n);
    if (r < 0) {
        /* EAGAIN / EIO 都不是"会话结束"：
         * Linux 上 slave 全部关闭时 master read 会返回 EIO，
         * 这其实等价于 EOF，调用方应按 0 处理而不是报错。 */
        if (errno == EAGAIN || errno == EWOULDBLOCK) return -1;
        if (errno == EIO) return 0;
        return -1;
    }
    return (int) r;
}

int seltran_pty_write(seltran_pty_session *s, const void *buf, size_t n) {
    if (!s || !buf || n == 0) { errno = EINVAL; return -1; }
    ssize_t w = write(s->master, buf, n);
    return (int) (w < 0 ? -1 : w);
}

int seltran_pty_resize(seltran_pty_session *s, int rows, int cols) {
    if (!s) { errno = EINVAL; return -1; }
    if (rows <= 0) rows = 24;
    if (cols <= 0) cols = 80;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    if (ioctl(s->master, TIOCSWINSZ, &ws) < 0) return -1;
    s->rows = rows;
    s->cols = cols;
    /* 光改内核里的窗口大小不够，前台程序得收到 SIGWINCH 才会重画。 */
    pid_t pgrp = tcgetpgrp(s->master);
    if (pgrp > 0) kill(-pgrp, SIGWINCH);
    return 0;
}

int seltran_pty_signal(seltran_pty_session *s, int sig) {
    if (!s || sig <= 0) { errno = EINVAL; return -1; }
    /* ★ 必须发给**进程组**（负 pid），不是单个 pid。
     *   Ctrl-C 的语义是"打断前台作业组"，只 kill 领头进程的话，
     *   pipeline 里的其它成员会变成孤儿继续跑。 */
    pid_t pgrp = tcgetpgrp(s->master);
    if (pgrp > 0) {
        if (kill(-pgrp, sig) == 0) return 0;
    }
    return kill(s->pid, sig);
}

int seltran_pty_status(seltran_pty_session *s) {
    if (!s) return -1;
    if (s->reaped) {
        if (WIFEXITED(s->exit_status)) return WEXITSTATUS(s->exit_status);
        if (WIFSIGNALED(s->exit_status)) return 128 + WTERMSIG(s->exit_status);
        return -1;
    }
    int st = 0;
    pid_t r = waitpid(s->pid, &st, WNOHANG);
    if (r == 0) return -1;                 /* 仍在运行 */
    if (r < 0) return -1;
    s->reaped = 1;
    s->exit_status = st;
    if (WIFEXITED(st)) return WEXITSTATUS(st);
    if (WIFSIGNALED(st)) return 128 + WTERMSIG(st);
    return -1;
}

void seltran_pty_close(seltran_pty_session *s) {
    if (!s) return;
    if (!s->reaped) {
        /* 先温和挂断，再给一次回收机会，最后才 KILL ——
         * 直接 SIGKILL 会让子进程来不及清理临时文件。 */
        seltran_pty_signal(s, SIGHUP);
        int st = 0;
        pid_t r = waitpid(s->pid, &st, WNOHANG);
        if (r == 0) {
            seltran_pty_signal(s, SIGTERM);
            r = waitpid(s->pid, &st, WNOHANG);
        }
        if (r == 0) {
            kill(s->pid, SIGKILL);
            waitpid(s->pid, &st, 0);
        }
    }
    if (s->master >= 0) close(s->master);
    free(s);
}
