package com.chengyan.app

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 虚拟屏「探针页」—— 唯一目的：**证明这块屏是活的**。
 *
 * <h3>为什么需要它</h3>
 * 虚拟屏建好之后，屏上是**空的**（没有任何窗口）。用户打开「后台虚拟屏」看到一块黑，
 * 第一反应就是「根本没有屏」。要让它有画面，必须往这块屏里启动一个 Activity。
 *
 * 往别的 display 启动第三方 App 需要 `am start --display N`（要 Shizuku / ADB / Root）；
 * 但**启动自己的 Activity 不需要任何特权** —— `ActivityOptions.setLaunchDisplayId(displayId)`
 * 是 API 26 起的公开 API，App 自己就能把自己的页面拉到自建虚拟屏上。
 *
 * 于是这里给一块纯色 + 实时状态文字的轻量页面：建屏后自动启动它，
 * 屏立刻有内容、截图有内容、悬浮窗有内容，用户一看就知道「屏是真的」。
 *
 * 不导出、无 launcher 图标、不接受外部 Intent 参数篡改。
 */
class VScreenProbeActivity : Activity() {

    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var dot: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val displayId = if (Build.VERSION.SDK_INT >= 30) display?.displayId ?: -1 else -1

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0E1117.toInt()) }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        dot = TextView(this).apply {
            text = "●"
            textSize = 22f
            setTextColor(0xFF4ADE80.toInt())
            gravity = Gravity.CENTER
        }
        title = TextView(this).apply {
            text = "虚拟屏运行中"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        detail = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF9AA7C7.toInt())
            gravity = Gravity.CENTER
            setLineSpacing(6f, 1f)
        }
        col.addView(dot, LinearLayout.LayoutParams(-2, -2))
        col.addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 10 })
        col.addView(detail, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 10 })
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        refresh(displayId)
    }

    override fun onResume() {
        super.onResume()
        val id = if (Build.VERSION.SDK_INT >= 30) display?.displayId ?: -1 else -1
        refresh(id)
    }

    private fun refresh(displayId: Int) {
        val engine = runCatching { com.chengyan.app.net.VirtualScreenManager.currentEngine.label }
            .getOrDefault("未知")
        val size = runCatching {
            com.chengyan.app.net.VirtualScreenManager.frameWidth()
                .toString() + "x" + com.chengyan.app.net.VirtualScreenManager.frameHeight()
        }.getOrDefault("-")
        detail.text = buildString {
            append("displayId = ").append(displayId).append("    ").append(size).append('\n')
            append("引擎：").append(engine).append('\n')
            append("AI 正在这块屏上操作，你的主屏不受影响。")
        }
    }

    @Deprecated("仅拦截返回键，不退出虚拟屏")
    override fun onBackPressed() {
        // 探针页在后台虚拟屏上：按返回键不能把屏关掉，交给 AI 的 virtual_screen(destroy)。
        moveTaskToBack(true)
    }
}
