package com.chengyan.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 自启动：开机完成 / 应用被更新后自动拉起保活前台服务。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { KeepAliveService.start(context) }
        }
    }
}
