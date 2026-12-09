package com.seltran.ui.components

import android.graphics.Color as AColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.seltran.data.VisualFences
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper3

/**
 * 可视化小卡片（Seltran 版）。
 * 形态定死为一件事：**单块、只读、看完即走、内联在消息流里的仪表盘小组件**。
 * 它不属于动态 UI 组件、不属于弹窗、不属于网页预览 —— 那三样各有各的出口。
 * 卡壳统一（圆角 16、纸面、细描边、卡头 emoji + 标题 + 副标题 + 点缀色圆点），
 * 卡体是 AI 自由写的 HTML：只在 [VisualHtmlBody] 里注入 Seltran 的配色变量与防超屏样式，
 * 所以「AI 没见过的场景」也能画出来，不需要任何白名单。
 */
@Composable
fun VisualCardView(
    card: VisualFences.VisualCard,
    modifier: Modifier = Modifier,
    onExpand: (() -> Unit)? = null,
) {
    val accent = VisualFences.parseColor(card.accent)?.let { Color(it) } ?: AccentInk
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Paper3)
            .border(0.5.dp, Line, RoundedCornerShape(16.dp)),
    ) {
        if (card.title.isNotBlank() || card.subtitle.isNotBlank() || card.emoji.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 13.dp, end = 12.dp, top = 11.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (card.emoji.isNotBlank()) {
                    Text(card.emoji, fontSize = 15.sp)
                    Spacer(Modifier.width(8.dp))
                } else {
                    Box(Modifier.width(3.dp).height(13.dp).background(accent, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(8.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (card.title.isNotBlank()) {
                        Text(
                            card.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (card.subtitle.isNotBlank()) {
                        Text(
                            card.subtitle, fontSize = 10.5.sp, color = Ink4,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onExpand != null) {
                    Text(
                        "全屏",
                        fontSize = 10.5.sp, color = Ink3,
                        modifier = Modifier.clickable { onExpand() }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
        VisualHtmlBody(
            html = card.html,
            accent = accent,
            fixedHeightDp = card.heightDp,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 卡体 HTML 渲染：一个自撑高度的 WebView（不滚内部条，交给消息流滚）。
 * 与 Markdown 里 ```html 预览的区别：
 *  - 底色透明、字色走 Seltran 墨色，长在纸面卡片里而不另起一块深色块；
 *  - 注入 `--card / --border / --muted / --primary / --accent` 变量，AI 写卡体时可以直接用；
 *  - 强制 `img/svg/table{max-width:100%}`，一张大图/宽表不会把卡片撑出屏幕；
 *  - 高度靠 title 回传（`H<px>`）自动贴合，封顶 640dp，超出就内部滚动（避免一屏只放得下一张卡）。
 */
@Composable
fun VisualHtmlBody(
    html: String,
    accent: Color = AccentInk,
    fixedHeightDp: Int? = null,
    modifier: Modifier = Modifier,
    scrollInside: Boolean = true,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    var hPx by remember(html) { mutableIntStateOf(if (fixedHeightDp != null) 0 else 160) }
    val doc = remember(html, accent) { wrapCardHtml(html, accent) }
    val targetDp = fixedHeightDp?.dp ?: with(density) { hPx.coerceIn(56, 640).toDp() }
    AndroidView(
        factory = { c ->
            android.webkit.WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                setBackgroundColor(AColor.TRANSPARENT)
                // 只有超长内容才允许内部滚动：否则整条消息会被一张卡撑成几屏
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onReceivedTitle(view: android.webkit.WebView?, title: String?) {
                        val t = title?.trim().orEmpty().removePrefix("H")
                        t.toIntOrNull()?.let { px -> view?.post { if (px > hPx) hPx = px } }
                    }
                }
                tag = doc.hashCode()
                loadDataWithBaseURL("https://seltran.local/", doc, "text/html", "utf-8", null)
            }
        },
        update = { wv ->
            if (wv.tag != doc.hashCode()) {
                wv.tag = doc.hashCode()
                wv.loadDataWithBaseURL("https://seltran.local/", doc, "text/html", "utf-8", null)
            }
        },
        modifier = modifier
            .then(if (fixedHeightDp != null) Modifier.height(targetDp) else Modifier.heightIn(min = 44.dp, max = 640.dp).height(targetDp)),
    )
}

/** 卡体 HTML 包成完整文档：注入 Seltran 配色变量 + 防超屏样式 + 高度回报。 */
internal fun wrapCardHtml(code: String, accent: Color): String {
    val hex = "#%06X".format(0xFFFFFF and accent.toArgb())
    val body = if (code.contains("<html", true) || code.trimStart().startsWith("<!doctype", true)) {
        code
    } else {
        """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<style>
:root{--card:#F2F3F5;--border:rgba(23,25,28,.12);--muted:#6E737B;--primary:#24272C;--accent:$hex;--ink:#17191C}
html,body{margin:0;padding:0;background:transparent;color:var(--ink);
font-family:-apple-system,"PingFang SC","Noto Sans SC",system-ui,sans-serif;font-size:12.5px;line-height:1.5;
word-wrap:break-word;-webkit-text-size-adjust:100%}
/**
 *{box-sizing:border-box}
 */
img,svg,video,canvas{max-width:100%;height:auto;display:block}
table{max-width:100%;border-collapse:collapse;font-size:12px}
td,th{padding:4px 6px;border-bottom:1px solid var(--border);text-align:left}
pre{white-space:pre-wrap;word-break:break-all;margin:0}
</style></head><body>$code</body></html>"""
    }
    val probe = """
<script>
(function(){
  function report(){
    try{
      var h = Math.max(document.body?document.body.scrollHeight:0,
                       document.documentElement?document.documentElement.scrollHeight:0);
      if (h > 0) document.title = 'H' + Math.ceil(h + 2);
    }catch(e){}
  }
  window.addEventListener('load', report);
  setTimeout(report,200); setTimeout(report,600); setTimeout(report,1400); setTimeout(report,2400);
})();
</script>"""
    return body.replace("</body>", probe + "</body>").let {
        if (it.contains(probe)) it else it + probe
    }
}
