package com.seltran.vision

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import java.lang.ref.WeakReference

/**
 * 屏幕捕获授权的 **Activity 侧宿主**（与 `BrowserHost` 同一套 attach 思路）。
 *
 * 为什么必须有它：`MediaProjectionManager.createScreenCaptureIntent()` 只能用
 * `ActivityResultLauncher` 发起，而工具层 / 服务层拿不到 Activity。所以：
 * - [MainActivity] 在 `onCreate` 里 `attach(this)`；
 * - 注册的 launcher 收到结果后交给 [ScreenCaptureService]（Android 14+ 的合规路径）；
 * - 同时把"发起授权"这个动作注册进 [MediaProjectionRequester]，让任意层都能触发。
 *
 * 持有的是 [WeakReference]，Activity 销毁后不会造成泄漏；`launch` 前判活，
 * 已销毁就返回 false 让人话提示「请先打开主界面」，而不是抛
 * `IllegalStateException: LifecycleOwner … is attempting to register`。
 */
object ScreenCaptureHost {

    private var hostRef: WeakReference<ComponentActivity>? = null
    private var launcher: ActivityResultLauncher<Intent>? = null

    /** 在 `MainActivity.onCreate` 里调用一次（每次 Activity 重建都要重新调）。 */
    fun attach(activity: ComponentActivity) {
        hostRef = WeakReference(activity)
        launcher = runCatching {
            activity.registerForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val data = result.data
                if (result.resultCode == Activity.RESULT_OK && data != null) {
                    ScreenCaptureService.start(activity.applicationContext, result.resultCode, data)
                } else {
                    runCatching {
                        Toast.makeText(
                            activity.applicationContext,
                            "已取消屏幕捕获授权；没有它 AI 只能靠特权通道截图",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }.getOrNull()
        MediaProjectionRequester.launcher = { requestConsent() }
    }

    /**
     * 弹系统授权框。
     *
     * @return false = 当前没有可用的 Activity（纯后台进程 / 界面已销毁），调用方应提示用户先打开 App
     */
    fun requestConsent(): Boolean {
        val activity = hostRef?.get() ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val l = launcher ?: return false
        return runCatching {
            l.launch(ScreenCaptureController.createConsentIntent(activity))
            true
        }.getOrElse {
            runCatching {
                Toast.makeText(
                    activity.applicationContext,
                    "无法弹出授权框：${it.message}",
                    Toast.LENGTH_LONG,
                ).show()
            }
            false
        }
    }

    /** 当前是否可能弹出授权框（有活着的 Activity 且已注册 launcher）。 */
    fun available(): Boolean {
        val activity = hostRef?.get() ?: return false
        return launcher != null && !activity.isFinishing && !activity.isDestroyed
    }
}
