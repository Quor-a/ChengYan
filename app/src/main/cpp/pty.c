#include <jni.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <fcntl.h>
#include <signal.h>
#include <sys/wait.h>
#include <sys/ioctl.h>
#include <android/log.h>
#include <termios.h>

#ifdef __linux__
#include <pty.h>
#elif __APPLE__
#include <util.h>
#endif

#define TAG "SeltranPty"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)

JNIEXPORT jintArray JNICALL
Java_com_seltran_data_Pty_00024Companion_createSubprocess(JNIEnv *env, jobject thiz,
                                                                          jobjectArray cmdarray,
                                                                          jobjectArray envarray,
                                                                          jstring workingDir) {
    int master_fd;
    pid_t pid;

    struct termios tt;
    memset(&tt, 0, sizeof(tt));
    tt.c_iflag = ICRNL | IXON | IXANY;
    tt.c_oflag = OPOST | ONLCR;
    tt.c_lflag = ISIG | ICANON | ECHO | ECHOE | ECHOK | ECHONL | IEXTEN;
    tt.c_cflag = CS8 | CREAD;
    tt.c_cc[VINTR]    = 'C' - '@';
    tt.c_cc[VQUIT]    = '\\' - '@';
    tt.c_cc[VERASE]   = 0x7f; // DEL
    tt.c_cc[VKILL]    = 'U' - '@';
    tt.c_cc[VEOF]     = 'D' - '@';
    tt.c_cc[VSTOP]    = 'S' - '@';
    tt.c_cc[VSUSP]    = 'Z' - '@';
    tt.c_cc[VSTART]   = 'Q' - '@';
    tt.c_cc[VMIN]     = 1;
    tt.c_cc[VTIME]    = 0;

    struct winsize ws;
    ws.ws_row = 40;
    ws.ws_col = 100;
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;

    pid = forkpty(&master_fd, NULL, &tt, &ws);

    if (pid < 0) {
        LOGE("forkpty failed");
        return NULL;
    }

    if (pid == 0) { // Child process
        const char *cwd = (*env)->GetStringUTFChars(env, workingDir, 0);
        if (chdir(cwd) != 0) {
            LOGE("chdir to %s failed", cwd);
            _exit(1);
        }
        (*env)->ReleaseStringUTFChars(env, workingDir, cwd);

        int env_len = (*env)->GetArrayLength(env, envarray);
        char **envp = (char **) malloc(sizeof(char *) * (env_len + 1));
        for (int i = 0; i < env_len; i++) {
            jstring j_env_str = (jstring) (*env)->GetObjectArrayElement(env, envarray, i);
            const char *env_str = (*env)->GetStringUTFChars(env, j_env_str, 0);
            envp[i] = strdup(env_str);
            (*env)->ReleaseStringUTFChars(env, j_env_str, env_str);
        }
        envp[env_len] = NULL;
        
        int cmd_len = (*env)->GetArrayLength(env, cmdarray);
        char **argv = (char **) malloc(sizeof(char *) * (cmd_len + 1));
        for (int i = 0; i < cmd_len; i++) {
            jstring j_cmd_str = (jstring) (*env)->GetObjectArrayElement(env, cmdarray, i);
            const char *cmd_str = (*env)->GetStringUTFChars(env, j_cmd_str, 0);
            argv[i] = strdup(cmd_str);
            (*env)->ReleaseStringUTFChars(env, j_cmd_str, cmd_str);
        }
        argv[cmd_len] = NULL;

        execvpe(argv[0], argv, envp);

        // execvpe should not return
        LOGE("execvpe failed");
        _exit(1);
    } else { // Parent process
        jintArray result = (*env)->NewIntArray(env, 2);
        if (result == NULL) {
            return NULL; // out of memory error thrown
        }
        jint fill[2];
        fill[0] = pid;
        fill[1] = master_fd;
        (*env)->SetIntArrayRegion(env, result, 0, 2, fill);
        return result;
    }
}

JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_waitFor(JNIEnv *env, jobject thiz, jint pid) {
    int status;
    waitpid(pid, &status, 0);
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    return -1;
}

/**
 * JNI 符号自检：返回固定魔数。
 * 用途只有一条 —— 包名/类名改动后，若 C 侧符号没跟着改，这里会抛 UnsatisfiedLinkError，
 * 终端启动前就能报出「原生库不可用」，而不是让 forkpty 的失败被吞成一句 -10。
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_jniSelfTest(JNIEnv *env, jobject thiz) {
    return 42;
}

/**
 * 杀整个进程组。forkpty→login_tty→setsid 使子进程成为 session/group leader，
 * pgid == pid，kill(-pid) 会同时命中 proot 及其在 Alpine 里拉起的全部 sh/子进程。
 * 这是进程泄漏（每次 restart 残留一组 proot+sh）的根治点：只 SIGHUP proot 本人
 * 杀不掉被 reparent 的孙进程。
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_killGroup(JNIEnv *env, jclass clazz, jint pid, jint sig) {
    return kill(-(pid_t)pid, sig);
}

/**
 * 带超时的 waitpid（WNOHANG 轮询）：>=0=已退出(退出码)，-1=错误/已不存在，-2=仍活着。
 *
 * 🔴 旧实现是 `while (waited < timeoutMs)` —— timeoutMs=0 时循环体一次都不执行，
 *    直接 return -2（仍活着）。而 Pty.isAlive() 恰恰用 0 做「立即探活」，于是
 *    **永远不会真的调用 waitpid**：proot 早就退出也报「活着」，ensure() 复用死会话，
 *    命令写进已关闭的 PTY 石沉大海。自检里那个 ptyAlive=true 因此一直是假的。
 *    改成 do-while，保证至少探一次。
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_waitPidTimeout(JNIEnv *env, jclass clazz, jint pid, jint timeoutMs) {
    int status;
    int waited = 0;
    do {
        pid_t r = waitpid((pid_t)pid, &status, WNOHANG);
        if (r == (pid_t)pid) return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
        if (r < 0) return -1;   /* ECHILD：已被回收或非本进程子进程 */
        if (timeoutMs <= 0) return -2;
        usleep(20000);
        waited += 20;
    } while (waited < timeoutMs);
    return -2;
}

/**
 * 获取 PTY 的终端属性
 * 返回值：
 *  bit 0: ICANON - canonical mode (line-buffered input)
 *  bit 1: ECHO - echo input characters
 *  bit 2: ISIG - generate signals for special characters
 *  bit 3: IEXTEN - enable extended input processing
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_getTerminalFlags(JNIEnv *env, jobject thiz, jint fd) {
    struct termios tt;
    if (tcgetattr(fd, &tt) != 0) {
        LOGE("tcgetattr failed for fd %d", fd);
        return -1;
    }
    
    jint flags = 0;
    if (tt.c_lflag & ICANON) flags |= 0x01;
    if (tt.c_lflag & ECHO)   flags |= 0x02;
    if (tt.c_lflag & ISIG)   flags |= 0x04;
    if (tt.c_lflag & IEXTEN) flags |= 0x08;
    
    LOGD("Terminal flags for fd %d: ICANON=%d, ECHO=%d, ISIG=%d, IEXTEN=%d",
         fd,
         (flags & 0x01) != 0,
         (flags & 0x02) != 0,
         (flags & 0x04) != 0,
         (flags & 0x08) != 0);
    
    return flags;
}

/**
 * 检查 PTY 是否有未读数据（用于检测程序是否在等待输入）
 * 返回值：可读字节数，-1 表示错误
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_00024Companion_getAvailableBytes(JNIEnv *env, jobject thiz, jint fd) {
    int available = 0;
    if (ioctl(fd, FIONREAD, &available) != 0) {
        LOGE("ioctl FIONREAD failed for fd %d", fd);
        return -1;
    }
    return available;
}

/**
 * 设置 PTY 窗口大小
 * 参数：
 *   fd - PTY master 文件描述符
 *   rows - 行数
 *   cols - 列数
 * 返回值：0 表示成功，-1 表示失败
 */
JNIEXPORT jint JNICALL
Java_com_seltran_data_Pty_setPtyWindowSize(JNIEnv *env, jobject thiz, jint fd, jint rows, jint cols) {
    struct winsize ws;
    ws.ws_row = rows;
    ws.ws_col = cols;
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;
    
    if (ioctl(fd, TIOCSWINSZ, &ws) != 0) {
        LOGE("ioctl TIOCSWINSZ failed for fd %d: rows=%d, cols=%d", fd, rows, cols);
        return -1;
    }
    
    LOGD("PTY window size set to %dx%d for fd %d", rows, cols, fd);
    return 0;
} 