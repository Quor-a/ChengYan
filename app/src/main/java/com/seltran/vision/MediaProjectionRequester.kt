package com.seltran.vision

import android.os.Handler
import android.os.Looper

/**
 * 屏幕捕获（MediaProjection）授权请求的全局闸门。
 *
 * 痛点：系统授权弹窗只能由 Activity 的 `ActivityResultLauncher` 发起，而想发起的调用方
 * 往往在工具层 / 服务层（AI 工具 `enable_screen_capture`、抓帧失败后的自动重试），
 * 它们拿不到 Activity 引用。
 *
 * 解法：
 * 1. 宿主 Activity（[com.seltran.MainActivity]）在 `onCreate` 里调 [attach]，把真正的
 *    "launch 授权 Intent"逻辑注册进 [request]；
 * 2. 任何组件想发起授权，直接调 [request]（不是字段），内部统一兜底切主线程 ——
 *    `ActivityResultLauncher.launch` 有"必须在主线程"的硬约束；
 * 3. 没注册（Activity 还没创建过，例如纯后台进程）时 [available] 为 false，
 *    调用方据此给出「请先打开 App 主界面」这种人话，而不是静默失败。
 */
object MediaProjectionRequester {

    /** 由宿主 Activity 注入：实际触发系统授权弹窗的 lambda。 */
    @Volatile
    var launcher: (() -> Unit)? = null

    /** 是否已经注册了可用的发起器。 */
    val available: Boolean get() = launcher != null

    /** 请求屏幕捕获授权（弹系统对话框）。非主线程调用自动切主线程。 */
    fun request(): Boolean {
        val r = launcher ?: return false
        if (Looper.myLooper() == Looper.getMainLooper()) r()
        else Handler(Looper.getMainLooper()).post(r)
        return true
    }
}
