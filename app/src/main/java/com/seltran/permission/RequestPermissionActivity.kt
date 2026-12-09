/*
 * 「XX 应用请求接入 Seltran」确认页 —— 对齐 Shizuku 的 RequestPermissionActivity。
 *
 * Shizuku 不是只把权限写进 manifest 就算完：客户端发
 * `${applicationId}.intent.action.REQUEST_PERMISSION`，Shizuku 弹一个确认页，
 * 用户点允许后按 **调用方 uid** 记一条授权，服务端 Binder 侧再按 uid 校验。
 * 只有 manifest 声明、没有这一步，权限就只是一个系统设置里看得见的开关，
 * 应用侧根本不会因此放行 —— 也就是「自定义权限声明没做出来」的那种状态。
 *
 * 安全：Activity 是 exported 的，任何应用都能发 Intent，所以
 *   · 只认 ACTION_REQUEST；
 *   · uid 不取自 Intent，而是用 PackageManager 按包名反查（对方无法伪造）；
 *   · 包名不存在 / 指向自己时直接按规则处理，不落库。
 */
package com.seltran.permission

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class RequestPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != SeltranApiPermission.ACTION_REQUEST) {
            finish()
            return
        }
        val pkg = intent?.getStringExtra(SeltranApiPermission.EXTRA_PACKAGE).orEmpty()
        val needExec = intent?.getBooleanExtra(SeltranApiPermission.EXTRA_EXEC, false) ?: false

        // 自家不用申请，也不该出现在授权列表里
        if (pkg == packageName) {
            result(true)
            return
        }
        val ai = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
        if (ai == null) {
            android.util.Log.w(TAG, "请求方包名不存在，拒绝：$pkg")
            result(false)
            return
        }
        val label = runCatching { packageManager.getApplicationLabel(ai).toString() }
            .getOrDefault(pkg)

        setContentView(buildCard(label, pkg, ai.uid, needExec))
    }

    private fun buildCard(label: String, pkg: String, uid: Int, needExec: Boolean): android.view.View {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        // 点遮罩不关：授权确认必须明确点按钮，避免误触放行
        root.setOnClickListener { }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFFFF"))
                cornerRadius = 18 * d
            }
            elevation = 12 * d
            setPadding(dp(22), dp(20), dp(22), dp(14))
        }

        fun text(s: String, size: Float, color: String, bold: Boolean = false) =
            TextView(this@RequestPermissionActivity).apply {
                text = s
                setTextColor(Color.parseColor(color))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
                if (bold) setTypeface(typeface, Typeface.BOLD)
            }

        card.addView(text("接入 Seltran", 18f, "#14171A", true))
        card.addView(text("应用请求使用 Seltran 的对外能力", 12f, "#7A8493").apply {
            setPadding(0, dp(6), 0, 0)
        })

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5F7FA"))
                cornerRadius = 10 * d
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(text(label, 14f, "#14171A", true))
        box.addView(text(pkg, 11f, "#6B7280").apply { setPadding(0, dp(3), 0, 0) })
        box.addView(text("uid $uid", 11f, "#6B7280"))
        card.addView(box, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) })

        card.addView(
            text(
                if (needExec)
                    "⚠ 该申请包含【执行特权命令】权限：对方可以经 Seltran 以 shell/root 身份执行命令。只在你确实信任这个应用时允许。"
                else
                    "允许后该应用可以查询 Seltran 的通道状态与能力快照，不能执行特权命令。",
                12f, if (needExec) "#B4232A" else "#4B5563",
            ).apply {
                setPadding(0, dp(14), 0, 0)
                setLineSpacing(3 * d, 1f)
            }
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, 0)
        }
        val deny = TextView(this).apply {
            text = "拒绝"
            setTextColor(Color.parseColor("#4B5563"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            setOnClickListener {
                SeltranApiPermission.revoke(this@RequestPermissionActivity, pkg)
                result(false)
            }
        }
        val allow = TextView(this).apply {
            text = "允许"
            setTextColor(Color.parseColor("#FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2C6BED"))
                cornerRadius = 10 * d
            }
            setPadding(dp(20), dp(9), dp(20), dp(9))
            setOnClickListener {
                val ok = SeltranApiPermission.grant(this@RequestPermissionActivity, pkg, needExec)
                result(ok)
            }
        }
        row.addView(deny)
        row.addView(allow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(10) })
        card.addView(row)

        root.addView(card, FrameLayout.LayoutParams(
            (300 * d).toInt(),
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))
        return root
    }

    private fun result(granted: Boolean) {
        setResult(
            if (granted) RESULT_OK else RESULT_CANCELED,
            Intent().putExtra(SeltranApiPermission.EXTRA_RESULT, granted),
        )
        finish()
    }

    private companion object {
        const val TAG = "SeltranApiPermRequest"
    }
}
