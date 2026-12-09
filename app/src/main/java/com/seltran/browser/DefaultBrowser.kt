package com.seltran.browser

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * 「把内置浏览器设为手机默认浏览器」。
 *
 * 前提是 AndroidManifest 里给 MainActivity 挂了 ACTION_VIEW + CATEGORY_DEFAULT +
 * CATEGORY BROWSABLE + http/https 的 intent-filter —— 系统只把具备这三条的 App
 * 列进「默认浏览器」候选。这一块已经补好，见 manifest 注释。
 *
 * 路径分三层，逐层兜底：
 *   1. API 29+ 的 RoleManager.ROLE_BROWSER —— 官方正规通道，会直接弹系统确认框；
 *   2. 「默认应用」设置页 —— 用户自己挑；
 *   3. 系统设置首页 —— 兜底。
 */
object DefaultBrowser {

    /** 本应用当前是否已是系统默认浏览器（判不出就返回 false）。 */
    fun isDefault(ctx: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = ctx.getSystemService(RoleManager::class.java) ?: return false
            rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && rm.isRoleHeld(RoleManager.ROLE_BROWSER)
        } else {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            val resolve = ctx.packageManager.resolveActivity(intent, 0)
            resolve?.activityInfo?.packageName == ctx.packageName
        }
    }.getOrDefault(false)

    /** 拉起系统设置，让用户把本应用设为默认浏览器。 */
    fun request(ctx: Context) {
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = ctx.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                    ctx.startActivity(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
                    return
                }
            }
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }.isSuccess
        if (!ok) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }
}
