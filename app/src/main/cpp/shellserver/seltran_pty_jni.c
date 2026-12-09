/*
 * seltran_pty_jni.c —— JNI 包装，把纯 C 的 seltran_pty_* 转发给 Java。
 *
 * ── 两编译路径 ──
 *   Android : 用 NDK 的 <jni.h>，产出 libseltran_pty.so（build_android.sh）
 *   Host    : 本环境没有 JDK headers，用 jni_stub.h 做 -fsyntax-only
 *             语法检查（不链接、不产出），保证至少不是语法错的死代码。
 *
 * ★ 纯 C 核心在 seltran_pty.c，已由 harness.c 真 dlopen 真跑验证过；
 *   这层只是薄转发，不重复实现任何 PTY 逻辑。
 */
#if defined(SELTRAN_HOST_STUB)
#include "jni_stub.h"
#else
#include <jni.h>
#endif

#include "seltran_pty.h"
#include <stdlib.h>
#include <string.h>

#define CLS "com/seltran/server/PtyNative"

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nProbe(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    return (jint) seltran_pty_probe();
}

JNIEXPORT jlong JNICALL
Java_com_seltran_server_PtyNative_nOpen(JNIEnv *env, jclass cls,
                                       jstring cmd, jint rows, jint cols) {
    (void) cls;
    const char *c = (*env)->GetStringUTFChars(env, cmd, NULL);
    if (c == NULL) return (jlong) 0;
    char err[256];
    seltran_pty_session *s = seltran_pty_open(c, (int) rows, (int) cols,
                                            err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, cmd, c);
    if (s == NULL) return (jlong) 0;
    return (jlong) (intptr_t) s;
}

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nRead(JNIEnv *env, jclass cls,
                                       jlong h, jbyteArray buf) {
    (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    if (s == NULL || buf == NULL) return -1;
    jsize n = (*env)->GetArrayLength(env, buf);
    if (n <= 0) return 0;
    char *tmp = (char *) malloc((size_t) n);
    if (tmp == NULL) return -1;
    int r = seltran_pty_read(s, tmp, (size_t) n);
    if (r > 0) (*env)->SetByteArrayRegion(env, buf, 0, r, (jbyte *) tmp);
    free(tmp);
    return (jint) r;
}

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nWrite(JNIEnv *env, jclass cls,
                                        jlong h, jbyteArray buf) {
    (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    if (s == NULL || buf == NULL) return -1;
    jsize n = (*env)->GetArrayLength(env, buf);
    if (n <= 0) return 0;
    jbyte *p = (*env)->GetByteArrayElements(env, buf, NULL);
    if (p == NULL) return -1;
    int w = seltran_pty_write(s, p, (size_t) n);
    (*env)->ReleaseByteArrayElements(env, buf, p, JNI_ABORT);
    return (jint) w;
}

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nResize(JNIEnv *env, jclass cls,
                                         jlong h, jint rows, jint cols) {
    (void) env; (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    return s ? (jint) seltran_pty_resize(s, (int) rows, (int) cols) : -1;
}

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nSignal(JNIEnv *env, jclass cls,
                                         jlong h, jint sig) {
    (void) env; (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    return s ? (jint) seltran_pty_signal(s, (int) sig) : -1;
}

JNIEXPORT jint JNICALL
Java_com_seltran_server_PtyNative_nStatus(JNIEnv *env, jclass cls, jlong h) {
    (void) env; (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    return s ? (jint) seltran_pty_status(s) : -1;
}

JNIEXPORT jlong JNICALL
Java_com_seltran_server_PtyNative_nPid(JNIEnv *env, jclass cls, jlong h) {
    (void) env; (void) cls;
    seltran_pty_session *s = (seltran_pty_session *) (intptr_t) h;
    return s ? (jlong) seltran_pty_pid(s) : -1;
}

JNIEXPORT void JNICALL
Java_com_seltran_server_PtyNative_nClose(JNIEnv *env, jclass cls, jlong h) {
    (void) env; (void) cls;
    seltran_pty_close((seltran_pty_session *) (intptr_t) h);
}
