package com.seltran.voicepet.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 宠物的**桌面位置**与**活动模式**。
 *
 * 单独存 SharedPreferences 而不是 VoicePetPrefs 的 DataStore，理由只有一个：
 * 坐标会被物理循环以「落地/停下」为节拍反复写，DataStore 每次写都要 copy 整个偏好集并
 * suspend，高频写不合适。这里写的是一条位置记录，同步 apply 即可。
 *
 * （源实现在**每一帧**都写一次，25 次/秒，那是实打实的耗电和磁盘写放大。）
 */
object PetPlacement {

    private const val PREFS = "seltran_pet_place"

    private const val K_X = "x"
    private const val K_Y = "y"
    private const val K_MODE = "mode"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 上次落点。null 表示还没摆过，由调用方决定默认位置（右下角）。 */
    fun position(ctx: Context): Pair<Float, Float>? {
        val p = prefs(ctx)
        val x = p.getFloat(K_X, Float.NaN)
        val y = p.getFloat(K_Y, Float.NaN)
        return if (x.isNaN() || y.isNaN()) null else x to y
    }

    fun savePosition(ctx: Context, x: Float, y: Float) {
        prefs(ctx).edit().putFloat(K_X, x).putFloat(K_Y, y).apply()
    }

    /**
     * 活动模式：physics（落地走动）/ freeroam（自由漂浮）/ pinned（固定）。
     * 默认 physics —— 宠物站在桌面上会走动、能被扔，这才叫「漂浮在桌面」。
     */
    fun mode(ctx: Context): String =
        prefs(ctx).getString(K_MODE, PetFloat.MODE_PHYSICS) ?: PetFloat.MODE_PHYSICS

    fun setMode(ctx: Context, mode: String) =
        prefs(ctx).edit().putString(K_MODE, mode).apply()
}
