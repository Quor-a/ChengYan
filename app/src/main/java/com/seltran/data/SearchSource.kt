package com.seltran.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 对话框的「搜索来源」—— 用户在输入栏选定「查资料时用什么」，两处共用这一份状态：
 *   · **搜索入口**：点输入栏的搜索键，按来源决定把词送进 web_search 工具还是内置浏览器；
 *   · **结果落点**：回复里的「来源胶囊」/ 链接，按来源决定开在内置浏览器还是系统浏览器。
 *
 * 取值：
 *   [WEB]     网页搜索（`web_search` 工具，结果在对话里出来源胶囊）
 *   [BROWSER] 内置浏览器（直接进内置浏览器搜索，可再设为系统默认浏览器）
 *   [OFF]     不主动搜索（只是普通对话，链接仍可点）
 */
object SearchSource {

    const val WEB = "web"
    const val BROWSER = "browser"
    const val OFF = "off"

    private const val PREF = "search_source"
    private const val KEY = "source"

    /** 当前来源（Compose 可观察，UI 直接读）。 */
    var current by mutableStateOf(WEB)
        private set

    fun init(ctx: Context) {
        runCatching {
            current = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, WEB) ?: WEB
        }
    }

    fun set(ctx: Context, value: String) {
        current = value
        runCatching {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, value).apply()
        }
    }

    fun label(value: String = current): String = when (value) {
        BROWSER -> "内置浏览器"
        OFF -> "不搜索"
        else -> "网页搜索"
    }

    /** 芯片上更短的标签。 */
    fun shortLabel(value: String = current): String = when (value) {
        BROWSER -> "浏览器"
        OFF -> "关"
        else -> "网页搜索"
    }
}
