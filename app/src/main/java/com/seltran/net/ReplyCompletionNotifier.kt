package com.seltran.net

import android.content.Context
import com.seltran.data.Proactive

/**
 * AI 回复完成通知 —— 把「系统弹窗」接进对话框。
 *
 * ## 为什么以前没有
 *
 * [NotifyTools] 是一个**给 AI 调用的工具**：只有模型自己输出 `notify` 工具调用时才会弹。
 * 但「AI 回完了」是宿主自己的事件，模型不会、也不该为此发一条工具调用 ——
 * 于是用户切到后台 / 息屏等回复时，App 一声不吭。这里补的就是这条宿主侧链路。
 *
 * ## 触发点
 *
 * [com.seltran.ui.ChatViewModel] 的流式收尾（`finally` → NonCancellable）：
 * 本轮真正结束、没有被新一轮接管、不是用户主动停止、也没有被自动故障转移重发时，
 * 才调 [onReplyFinished]。失败也通知（用户在后台时更需要知道「没成」）。
 *
 * ## 前台 / 后台
 *
 * - 前台：轻量卡片，8 秒自动收起、不响铃、不亮屏 —— 用户本来就在看，
 *   但保留「弹得出来」这个可验证事实，避免开关开了却以为没做。
 * - 后台 / 息屏：60 秒、响铃、点亮屏幕，走 popup 的系统弹窗通道。
 *
 * 前台状态复用 [Proactive.appVisible]（MainActivity onStart/onStop 维护），
 * 不另起一套生命周期回调，免得两处状态不一致。
 *
 * ## 线程
 *
 * [NotifyTools.execute] 内部会在权限缺失时跑特权 shell（可能十几秒），
 * 所以**必须在 IO 线程调用**；本类不自己切线程，由调用方决定，避免暗藏阻塞。
 */
object ReplyCompletionNotifier {

    private const val PREF = "seltran_reply_notify"
    private const val KEY_MODE = "mode"
    private const val NOTIFY_KEY = "seltran_reply_done"

    enum class Mode(val label: String, val desc: String) {
        OFF("关闭", "AI 回复完成时什么都不弹"),
        BACKGROUND("仅后台", "只在你切出 App / 息屏时弹，前台不打扰"),
        ALWAYS("总是", "每次回复完成都弹（前台用小卡片，后台亮屏）"),
    }

    fun mode(ctx: Context): Mode {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_MODE, Mode.ALWAYS.name) ?: Mode.ALWAYS.name
        return runCatching { Mode.valueOf(raw) }.getOrDefault(Mode.ALWAYS)
    }

    fun setMode(ctx: Context, m: Mode) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, m.name).apply()
    }

    /**
     * 一轮 AI 回复真正结束时调用。
     *
     * @param foreground 调用这一刻 App 是否在前台（由调用方取 [Proactive.appVisible] 快照，
     *                   不要在 IO 线程里再读一次 —— 那时用户可能已经切回来了）。
     * @return [NotifyTools.execute] 的结果文本，仅用于日志 / 调试。
     */
    fun onReplyFinished(
        ctx: Context,
        conversationTitle: String,
        reply: String,
        isError: Boolean,
        foreground: Boolean,
    ): String {
        val m = mode(ctx)
        if (m == Mode.OFF) return "完成通知已关闭"
        if (m == Mode.BACKGROUND && foreground) return "前台，按「仅后台」跳过"

        val title = if (isError) "AI 回复失败" else "AI 回复已完成"
        val short = digest(reply)
        val where = conversationTitle.trim().ifBlank { "当前对话" }
        val body = buildString {
            append("「").append(where.take(30)).append("」\n")
            append(if (short.isBlank()) "点开查看完整回复" else short)
            if (isError) append("\n（可点开查看错误详情或重试）")
        }

        // 前台轻量、后台完整。popup 是真正的系统弹窗（悬浮窗卡片），
        // 息屏时 NotifyTools 还会叠一条「直拉全屏提醒页」的兜底。
        val timeout = if (foreground) 8 else 60
        val sound = !foreground
        val wake = !foreground

        val args = buildString {
            append('{')
            append("\"title\":").append(jsonString(title)).append(',')
            append("\"body\":").append(jsonString(body)).append(',')
            append("\"mode\":\"popup\",")
            append("\"sound\":").append(sound).append(',')
            append("\"wake\":").append(wake).append(',')
            append("\"timeoutSec\":").append(timeout).append(',')
            append("\"openChat\":true,")
            append("\"key\":").append(jsonString(NOTIFY_KEY))
            append('}')
        }
        val popup = runCatching { NotifyTools.execute(ctx, "notify", args) }
            .getOrElse { "系统弹窗发送异常：${it.message}" }

        // 非前台再补一条「锁屏通知」。悬浮窗卡片走窗口通道，
        // 锁屏/横幅走通知渠道，是两套机制：只发前者时，系统设置里把
        // 「锁屏」「横幅」都勾上，锁屏上依然什么都不会出现。
        val lock = if (!foreground) {
            runCatching {
                ReplyNotifier.notifyReply(
                    ctx,
                    if (isError) "Seltran · 回复失败" else "Seltran · 回复完成",
                    body,
                )
            }.getOrElse { "锁屏通知异常：${it.message}" }
        } else {
            "前台，锁屏通知按「仅离开软件时」语义跳过"
        }
        return "$popup\n$lock"
    }

    /** 设置页「试一下」：不等 AI，直接按「后台回复完成」的效果弹一条。 */
    fun preview(ctx: Context): String {
        val args = buildString {
            append('{')
            append("\"title\":").append(jsonString("AI 回复已完成（测试）")).append(',')
            append("\"body\":").append(jsonString("「新对话」\n这是一条模拟的回复完成通知，能看见就说明对话框到系统弹窗这条链通了。")).append(',')
            append("\"mode\":\"popup\",")
            append("\"sound\":true,\"wake\":true,\"timeoutSec\":15,")
            append("\"openChat\":true,")
            append("\"key\":").append(jsonString(NOTIFY_KEY))
            append('}')
        }
        return runCatching { NotifyTools.execute(ctx, "notify", args) }
            .getOrElse { "测试通知发送异常：${it.message}" }
    }

    /** 摘一段能给人看的正文：围栏（ui-card / a2ui / JSON）和 Markdown 标记全去掉。 */
    private fun digest(raw: String, limit: Int = 140): String {
        var s = raw
        // 整段 ```...``` 一次抹掉：AI 的卡片/工具输出不该占满一张弹窗
        s = Regex("(?s)```.*?```").replace(s, " ")
        s = s.lineSequence()
            .filterNot { it.trimStart().startsWith("```") }
            .joinToString(" ")
        s = Regex("[*_#>`|\\[\\]]").replace(s, " ")
        s = Regex("\\s+").replace(s, " ").trim()
        return if (s.length > limit) s.take(limit) + "…" else s
    }

    /** 手写 JSON 字符串转义：通知文案里含中文、换行、引号、反斜杠都不能破结构。 */
    private fun jsonString(s: String): String = buildString {
        append('"')
        s.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}
