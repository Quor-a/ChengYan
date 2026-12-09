package com.seltran.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.seltran.net.UpdateChecker
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Card
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper2
import kotlinx.coroutines.launch
import java.io.File

/**
 * 「检查更新」页 —— 与关于页分开，因为这里会有一段**会变的状态机**，
 * 塞进关于页会把版本号和协议入口挤下去（1.9.76 那次「整屏被开源占了」的翻版）。
 *
 * 状态机只有四条路径，和 [UpdateChecker.Result] 一一对应：
 * ```
 *   点检查 ─┬─ 已是最新 ─→ 一行回执
 *           ├─ 有新版本 ─→ 版本卡 + 更新说明 + 下载并安装
 *           ├─ 暂无发布 ─→ 中性说明（仓库刚重建时是这一种）
 *           └─ 失败     ─→ 原因 + 重试
 * ```
 * 关键在于「暂无发布」和「失败」不在同一个分支里：
 * 前者不需要用户做任何事，后者才需要重试。
 */
@Composable
fun UpdateContent() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pm = ctx.packageManager
    val current = remember {
        runCatching { pm.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    }

    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateChecker.Result?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(-1) }
    var installMsg by remember { mutableStateOf("") }

    fun openUrl(url: String) {
        if (url.isBlank()) return
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun check() {
        if (checking) return
        checking = true
        result = null
        installMsg = ""
        scope.launch {
            result = UpdateChecker.check(current)
            checking = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 2.dp),
    ) {
        // ── 当前版本 ──
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Card) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("当前版本", fontSize = 12.sp, color = Ink3)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "v$current",
                        fontSize = 20.sp, color = Ink, fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                PillButton(
                    text = when {
                        checking -> "检查中…"
                        result == null -> "检查更新"
                        else -> "重新检查"
                    },
                    enabled = !checking,
                    primary = true,
                    onClick = { check() },
                )
            }
        }

        if (checking) {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.8.dp, color = Accent)
                Spacer(Modifier.width(10.dp))
                Text("正在向 GitHub 查询最新发布…", fontSize = 12.sp, color = Ink3)
            }
        }

        // ── 四种结论 ──
        when (val r = result) {
            null -> {}

            is UpdateChecker.Result.UpToDate -> HintCard(
                "已是最新",
                "v${r.current} 就是当前发布的最新正式版。有新版本时这里会出现下载入口。",
                accent = false,
            )

            is UpdateChecker.Result.NoRelease -> HintCard(
                "还没有发布版本",
                "仓库里暂时没有标记为 latest 的 Release。这不影响使用——等发版后这里会显示版本说明与下载入口。",
                accent = false,
            )

            is UpdateChecker.Result.Failed -> HintCard(
                "检查失败",
                r.reason + "\n检查走的是 GitHub 公开接口，网络不通或触发限流时会出现这个提示，稍后重试即可。",
                accent = false,
            )

            is UpdateChecker.Result.Available -> {
                val rel = r.release
                Spacer(Modifier.height(16.dp))
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Card) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                rel.tag,
                                fontSize = 17.sp, color = AccentInk, fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f),
                            )
                            Text(
                                listOfNotNull(rel.dateText.takeIf { it.isNotBlank() }, rel.sizeText.takeIf { it.isNotBlank() })
                                    .joinToString(" · "),
                                fontSize = 10.5.sp, color = Ink4,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("发现新版本，可直接下载安装（同一签名，覆盖安装不丢数据）", fontSize = 11.5.sp, color = Ink3)

                        if (rel.notes.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text("更新说明", fontSize = 11.sp, color = Ink4)
                            Spacer(Modifier.height(5.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Paper2,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                // 更新说明可能很长（Release body 是完整 md），限高内部滚动，
                                // 否则一个长 CHANGELOG 会把下载按钮顶到屏幕外。
                                Text(
                                    rel.notes.trim(),
                                    fontSize = 11.5.sp, color = Ink2, lineHeight = 17.sp,
                                    modifier = Modifier
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState())
                                        .padding(11.dp),
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        if (rel.apkUrl.isBlank()) {
                            Text(
                                "这条发布没有附带 APK，去 GitHub 页面查看。",
                                fontSize = 11.5.sp, color = Ink3,
                            )
                            Spacer(Modifier.height(8.dp))
                            PillButton("在浏览器打开", true, true) { openUrl(rel.pageUrl) }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PillButton(
                                    text = when {
                                        downloading && progress in 0..100 -> "下载中 $progress%"
                                        downloading -> "下载中…"
                                        else -> "下载并安装"
                                    },
                                    enabled = !downloading,
                                    primary = true,
                                ) {
                                    downloading = true
                                    progress = -1
                                    installMsg = ""
                                    scope.launch {
                                        runCatching {
                                            val f = UpdateChecker.download(ctx, rel) { p -> progress = p }
                                            downloading = false
                                            installMsg = installApk(ctx, f)
                                        }.onFailure {
                                            downloading = false
                                            installMsg = "下载失败：${it.message ?: "未知原因"}"
                                        }
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                PillButton("发布页", true, false) { openUrl(rel.pageUrl) }
                            }
                            if (downloading) {
                                Spacer(Modifier.height(10.dp))
                                if (progress >= 0) {
                                    LinearProgressIndicator(
                                        progress = { progress / 100f },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = Accent,
                                        trackColor = Paper2,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = Accent,
                                        trackColor = Paper2,
                                    )
                                }
                            }
                            if (rel.digest.isBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "这条发布没有提供 SHA256 摘要，安装前请自行确认来源。",
                                    fontSize = 10.sp, color = Ink4, lineHeight = 14.sp,
                                )
                            }
                        }

                        if (installMsg.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(installMsg, fontSize = 11.5.sp, color = Ink2, lineHeight = 17.sp)
                        }
                    }
                }
            }
        }

        // ── 说明 ──
        Spacer(Modifier.height(20.dp))
        Text(
            "检查更新只发送一次请求到 GitHub 公开接口（api.github.com），不带设备标识、不上报统计；" +
                "下载的安装包会校验 SHA256 后再交给系统安装器。当前发布渠道只有 GitHub Releases，" +
                "没有自建更新服务器。",
            fontSize = 10.5.sp, color = Ink4, lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun HintCard(title: String, body: String, accent: Boolean) {
    Spacer(Modifier.height(16.dp))
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (accent) AccentSoft else Card,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, fontSize = 13.5.sp, color = Ink, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(5.dp))
            Text(body, fontSize = 11.5.sp, color = Ink3, lineHeight = 17.sp)
        }
    }
}

/** 小胶囊按钮：整站没有 Material Button，统一用这个，避免和玻璃卡片打架。 */
@Composable
private fun PillButton(
    text: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .background(
                when {
                    !enabled -> Paper2
                    primary -> AccentSoft
                    else -> Paper2
                },
                RoundedCornerShape(10.dp),
            )
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = if (primary) FontWeight.Medium else FontWeight.Normal,
            color = when {
                !enabled -> Ink4
                primary -> AccentInk
                else -> Ink2
            },
        )
    }
}

/**
 * 交给系统安装器。返回一句给界面看的回执。
 *
 * 两种前置条件必须分开处理：
 *  · Android 8+ 需要「安装未知应用」授权，没授权时直接跳授权页 —— 不跳的话
 *    startActivity 会静默失败，用户以为按钮坏了；
 *  · APK 在 cacheDir，必须走 FileProvider（`content://`），直接传 `file://` 在
 *    Android 7+ 会抛 FileUriExposedException。
 */
private fun installApk(ctx: Context, apk: File): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
        runCatching {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        return "已打开「安装未知应用」授权页。允许本应用安装后，回到这里再点一次「下载并安装」。"
    }
    return runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
        )
        "已交给系统安装器，确认后覆盖安装（数据保留）。"
    }.getOrElse { "无法拉起安装器：${it.message}" }
}
