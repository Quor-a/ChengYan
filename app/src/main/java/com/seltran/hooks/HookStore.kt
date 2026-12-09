package com.seltran.hooks

import android.content.Context
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 钩子规则的持久化。
 *
 * 用 SharedPreferences + JSON（和 `SettingsStore` 的 DataStore 不同）：
 * 钩子会被**广播接收器**在进程刚起来、DataStore 还没初始化完的时候读取
 * （比如短信广播 → onReceive 立刻要判断规则），DataStore 是异步 Flow，
 * 那条路径上拿不到同步值。SharedPreferences 的 `getString` 是同步的，
 * 并且有内存缓存，正好适合"广播里立刻要一个答案"。
 */
object HookStore {

    private const val PREF = "seltran_hooks"
    private const val KEY_RULES = "rules"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 60

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val ruleList = ListSerializer(HookRule.serializer())
    private val eventList = ListSerializer(HookEvent.serializer())

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Synchronized
    fun all(ctx: Context): List<HookRule> {
        val raw = sp(ctx).getString(KEY_RULES, null) ?: return emptyList()
        return runCatching { json.decodeFromString(ruleList, raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(ctx: Context, rules: List<HookRule>) {
        runCatching { sp(ctx).edit().putString(KEY_RULES, json.encodeToString(ruleList, rules)).apply() }
    }

    @Synchronized
    fun add(ctx: Context, rule: HookRule): HookRule {
        val list = all(ctx).toMutableList()
        list.add(rule)
        save(ctx, list)
        return rule
    }

    @Synchronized
    fun update(ctx: Context, rule: HookRule) {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == rule.id }
        if (i >= 0) list[i] = rule else list.add(rule)
        save(ctx, list)
    }

    @Synchronized
    fun remove(ctx: Context, id: String) {
        save(ctx, all(ctx).filterNot { it.id == id })
    }

    @Synchronized
    fun setEnabled(ctx: Context, id: String, enabled: Boolean) {
        val list = all(ctx).toMutableList()
        list.firstOrNull { it.id == id }?.enabled = enabled
        save(ctx, list)
    }

    @Synchronized
    fun clear(ctx: Context) {
        sp(ctx).edit().remove(KEY_RULES).remove(KEY_EVENTS).apply()
    }

    // ── 触发记录 ────────────────────────────────────────────────

    @Synchronized
    fun events(ctx: Context): List<HookEvent> {
        val raw = sp(ctx).getString(KEY_EVENTS, null) ?: return emptyList()
        return runCatching { json.decodeFromString(eventList, raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun noteEvent(ctx: Context, e: HookEvent) {
        val list = (listOf(e) + events(ctx)).take(MAX_EVENTS)
        runCatching { sp(ctx).edit().putString(KEY_EVENTS, json.encodeToString(eventList, list)).apply() }
    }

    @Synchronized
    fun clearEvents(ctx: Context) {
        sp(ctx).edit().remove(KEY_EVENTS).apply()
    }
}
