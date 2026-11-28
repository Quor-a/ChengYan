package com.chengyan.app.data

import android.content.Context

/**
 * APK 插件架构：插件 = 独立安装的普通 APK，在 AndroidManifest 的 <application> 上声明
 * meta-data "com.chengyan.plugin"（value=插件显示名，可选 android:description）。
 * 澄言启动时扫描已装插件，AI 侧 plugin 工具可 list/launch（拉起插件入口 Activity）。
 * 安装：设置 › 插件 › 选择 APK 文件 → 系统安装器（用户确认），装完自动出现在列表。
 */
object PluginManager {

    const val META_KEY = "com.chengyan.plugin"

    data class Plugin(val pkg: String, val name: String, val version: String, val launchIntent: android.content.Intent?)

    fun list(ctx: Context): List<Plugin> {
        val pm = ctx.packageManager
        val out = mutableListOf<Plugin>()
        // 已安装应用扫描（GET_META_DATA 一次拉全）
        val pkgs = pm.getInstalledPackages(android.content.pm.PackageManager.GET_META_DATA)
        for (p in pkgs) {
            val meta = p.applicationInfo?.metaData ?: continue
            if (!meta.containsKey(META_KEY)) continue
            val name = meta.getString(META_KEY)?.takeIf { it.isNotBlank() } ?: p.applicationInfo.loadLabel(pm).toString()
            val launch = pm.getLaunchIntentForPackage(p.packageName)
            out.add(Plugin(p.packageName, name, p.versionName ?: "", launch))
        }
        return out.sortedBy { it.name }
    }

    fun launch(ctx: Context, pkg: String): String {
        val p = list(ctx).find { it.pkg == pkg } ?: return "未找到插件 $pkg（可能未安装）"
        val intent = p.launchIntent ?: return "插件 $pkg 无可启动入口"
        runCatching { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { return "启动失败：${it.message}" }
        return "已启动插件「${p.name}」"
    }
}
