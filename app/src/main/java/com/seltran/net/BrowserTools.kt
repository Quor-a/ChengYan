package com.seltran.net

import com.seltran.browser.BrowserAutomation
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 内置浏览器 —— **整个浏览器能力只注册这一个工具**。
 * 用户裁定：「不管有多少个动作，一个工具调用，不要多个」。所以这里不拆成
 * `browser_open` / `browser_click` / `browser_cert` 一堆，而是 `browser(actions=[…])`：
 * **一次调用、一串动作、一次返回**。
 * 好处不只是少几个注册项：
 * 1. 一次往返完成"切证书 → 打开内网站点 → 认证 → 读正文"，省掉每步一次模型往返；
 * 2. 动作有先后语义，中途失败会把失败步与已完成步一起回报，模型知道停在哪；
 * 3. 返回体里带最终页面快照 + TLS 策略 + 当前客户端证书，一般不需要补一次"读页面"。
 * 渲染内核固定为系统 WebView（Blink）—— 换兼容性的手段是 UA / 证书 / TLS 策略这三个动作，
 * 不是换内核。
 */
object BrowserTools {

    const val BROWSER = "browser"

    private val OWNED = setOf(BROWSER)

    private val OPS = listOf(
        "open", "click", "type", "press", "scroll", "wait", "read",
        "links", "forms", "info", "js", "ready", "back", "forward", "reload", "stop",
        "tab", "cert", "tls", "cookie", "cache", "ua", "auth", "download", "net",
        // 抓包 / 控制台 / 抓取 / 表格 / 开发者工具
        "capture", "console", "crawl", "table", "devtools", "find",
    )

    fun owns(name: String): Boolean = name in OWNED

    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", BROWSER)
                put(
                    "description",
                    "驱动 App 内置浏览器（系统 WebView 渲染，用户能同时看到页面）。浏览器该有的网络能力都在这里：" +
                        "证书（含 mTLS 客户端证书）、TLS 校验策略、Cookie、缓存、UA、HTTP 认证、下载。" +
                        "\n\n【一次调用做完一整段操作（重要）】所有步骤都塞进 actions 数组，按顺序执行，" +
                        "**不要**每点一个按钮就调用一次本工具。" +
                        "\n例：actions=[{op:\"open\",url:\"https://intranet.example.com\"}," +
                        "{op:\"auth\",do:\"set\",host:\"intranet.example.com\",user:\"me\",password:\"***\"}," +
                        "{op:\"reload\"},{op:\"read\",chars:3000}]" +
                        "\n\n【页面 op】" +
                        "\n· open{url}：导航。url 可以是完整网址、裸域名，或一句搜索词（自动变 Bing 搜索）。" +
                        "\n· click{selector|text}：按 CSS 选择器或**可见文字**点击。" +
                        "\n· type{selector,value,enter}：写入输入框（兼容 React/Vue 受控组件）；enter=true 提交。" +
                        "\n· press{selector,value}：写入并回车。" +
                        "\n· scroll{dy|selector}：滚动页面或把元素滚进视野。" +
                        "\n· wait{selector|ms}：等元素出现或固定等待。" +
                        "\n· read{selector?,chars?,mode?}：读正文；mode=\"main\" 只取正文（剥掉导航/侧栏/页脚，" +
                        "读文章与公告时用它，别用默认整页）。links{filter?,limit?}/forms{limit?}/info：看链接/表单/当前页。" +
                        "\n· find{text}：在页面里找一段字，回传命中片段与最近的元素选择器（先 find 再 click 最稳）。" +
                        "\n· js{script}：执行 JS 并**拿到返回值**（`document.title` 这种表达式、" +
                        "`return ...` 写法、多语句都可以；出错会回 why 而不是空结果）。" +
                        "\n· ready{timeout_ms}：只等页面静下来（不跳转），慢站连读之前先来一发。" +
                        "back/forward/reload/stop：历史与加载。" +
                        "\n· tab{tab:\"new|close|next|prev|list\",url?}：标签页管理。tab:\"new\" 会**即刻成为当前标签**，" +
                        "之后的 open/read/js 都作用在它上面；切标签后工具会等新页面静下来再回话，" +
                        "所以紧接着的 js/read 拿到的就是新标签的内容。" +
                        "\n\n【证书与 TLS（用户和 AI 改的是同一份状态）】" +
                        "\n· cert{do}：do=\"list\" 看现有证书与当前生效的是哪张；" +
                        "do=\"import\"{p12_base64 或 path,password,name} 导入并**立即启用** PKCS12 客户端证书；" +
                        "do=\"select\"{id 或 name} 直接换用另一张；do=\"remove\"{id}；do=\"none\" 停用；" +
                        "do=\"system\"{alias?} 用系统证书（不带 alias 时会打开面板请用户点一下，Android 不允许程序静默选系统证书）。" +
                        "\n· tls{do}：do=\"status\"；do=\"policy\"{value:\"strict|prompt|trust_all\"} 改服务端证书校验策略；" +
                        "do=\"trust\"{host} 只信任这一台主机（自签站点的正确做法）；do=\"untrust\"{host}；" +
                        "do=\"pending\" 看待确认的证书警告；do=\"allow\"/\"deny\"{id?} 替用户做决定。" +
                        "\n\n【网络】" +
                        "\n· cookie{do:\"list|clear\",url?}；cache{do:\"clear|site\"}。" +
                        "\n· ua{value:\"mobile|desktop|custom\",ua?}：切 UA 并自动重载（站点给 App 阉割页时切 desktop）。" +
                        "\n· auth{do:\"set|remove|list\",host,user,password}：HTTP Basic/Digest 认证凭据。" +
                        "\n· download{url}：把这个地址交给系统下载器。" +
                        "\n· net：联网状态（连接类型/是否可达外网/代理）+ 最近下载。" +
                        "\n\n【抓数据（v1.9.81 新增，跑在真实页面里，带登录态）】" +
                        "\n· capture{do}：抓包。do=\"list\" 看最近请求（method/status/类型/耗时/URL），" +
                        "do=\"detail\"{id} 看某条的请求头/请求体/响应体，do=\"curl\"{id} 生成可粘进终端的 cURL，" +
                        "do=\"har\" 导出 HAR，do=\"clear\" 清空。filter 可按 URL 片段过滤，limit 控制条数。" +
                        "页面里的 fetch/XHR 会被自动 hook（有响应体）；document/图片/脚本只有请求侧信息。" +
                        "\n· console{do:\"list\"}：页面 console.log 与未捕获异常，排查“点了没反应”先看它。" +
                        "\n· crawl{item,fields,next,pages,limit,delay_ms,scroll,wait,url}：列表页抓取。" +
                        "fields 可写成 \"title=h3\" 或 [{name:\"link\",selector:\"a\",attr:\"href\"}]；" +
                        "attr 为空取文字，href/src 自动转绝对地址。它会真的翻页（点 next），pages/limit 有硬上限。" +
                        "\n· table{selector,limit}：把 <table> 读成行列 JSON（价格表/赛程/对账单）。" +
                        "\n· devtools{tab}：把开发者工具面板叫到前台（net/console/elements/storage/crawl/info），" +
                        "用户能亲眼看抓到的请求。" +
                        "\n\n【规则】" +
                        "\n1. open / click / 回车之后工具会**自己等新页面就绪**，但慢站仍可再 wait{selector}。" +
                        "若 open 回「跳转没有发生」或超时，说明还停在上一页 —— **别接着 read**（读到的会是旧内容），" +
                        "先 ready{timeout_ms} 或重发一次 open。" +
                        "\n2. ok=false 会带 why（如「未找到元素」「证书不受信任，已拦截」），照 why 换选择器、" +
                        "切 UA、或按 tls/cert 动作处理证书，不要把同一批动作原样重发。" +
                        "\n3. 站点要客户端证书而你没配时，结果的 mTLS 提示会说明；用 cert import/select 补上再 reload。" +
                        "\n4. 返回体的 page 字段就是最终页面快照，够用就别再补一次 read。"
                )
                put("parameters", buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonArray("actions") {
                            add(buildJsonObject {
                                put("type", "object")
                                putJsonObject("properties") {
                                    putJsonObject("op") {
                                        put("type", "string")
                                        putJsonArray("enum") { OPS.forEach { add(JsonPrimitive(it)) } }
                                        put("description", "动作类型，见工具说明")
                                    }
                                    putJsonObject("url") { put("type", "string"); put("description", "open/download 用：网址或搜索词") }
                                    putJsonObject("selector") { put("type", "string"); put("description", "CSS 选择器") }
                                    putJsonObject("text") { put("type", "string"); put("description", "click 用：可见文字；也可作 open 的搜索词") }
                                    putJsonObject("value") { put("type", "string"); put("description", "type/press 写入内容；tls policy 的策略值；ua 的模式") }
                                    putJsonObject("enter") { put("type", "boolean"); put("description", "type 后是否回车提交") }
                                    putJsonObject("script") {
                                        put("type", "string")
                                        put("description", "js 用：脚本。取值的写法（三种都支持）：document.title / " +
                                            "return document.querySelectorAll('.x').length / var a=1; a+1")
                                    }
                                    putJsonObject("chars") { put("type", "integer"); put("description", "read 最多取多少字符，默认 4000") }
                                    putJsonObject("dy") { put("type", "integer"); put("description", "scroll 纵向像素，默认 600") }
                                    putJsonObject("ms") { put("type", "integer"); put("description", "wait 固定等待毫秒") }
                                    putJsonObject("timeout_ms") { put("type", "integer"); put("description", "open/wait/ua 的超时毫秒") }
                                    putJsonObject("tab") { put("type", "string"); put("description", "new/close/next/prev/list") }
                                    putJsonObject("do") {
                                        put("type", "string")
                                        put("description", "cert/tls/cookie/cache/auth 的子动作，例如 list/import/select/policy/trust/clear/set")
                                    }
                                    putJsonObject("id") {
                                        put("type", "string")
                                        put("description", "cert 用：证书标识或名称；tls allow/deny 也可传挑战编号")
                                    }
                                    putJsonObject("host") { put("type", "string"); put("description", "tls trust/untrust 与 auth 用：主机名") }
                                    putJsonObject("user") { put("type", "string"); put("description", "auth 用：账号") }
                                    putJsonObject("password") { put("type", "string"); put("description", "auth 与 PKCS12 导入用：口令") }
                                    putJsonObject("p12_base64") {
                                        put("type", "string")
                                        put("description", "cert import 用：PKCS12 文件的 base64 内容（与 path 二选一）")
                                    }
                                    putJsonObject("path") { put("type", "string"); put("description", "cert import 用：设备上的 .p12/.pfx 路径") }
                                    putJsonObject("name") { put("type", "string"); put("description", "cert import/select 用：证书显示名") }
                                    putJsonObject("alias") { put("type", "string"); put("description", "cert system 用：系统证书别名") }
                                    putJsonObject("ua") { put("type", "string"); put("description", "ua custom 用：完整 UA 字符串") }
                                    putJsonObject("filter") {
                                        put("type", "string")
                                        put("description", "capture list 用：只保留 URL 包含该片段的记录；links 用：只留匹配的链接文字/地址")
                                    }
                                    putJsonObject("mode") {
                                        put("type", "string")
                                        put("description", "read 用：main = 只取正文（剥掉导航/页脚）")
                                    }
                                    putJsonObject("limit") {
                                        put("type", "integer")
                                        put("description", "capture/crawl/table 用：条数上限")
                                    }
                                    putJsonObject("item") {
                                        put("type", "string")
                                        put("description", "crawl 用：条目容器的 CSS 选择器（每条记录一个元素）")
                                    }
                                    putJsonObject("list") {
                                        put("type", "string")
                                        put("description", "crawl 用：列表容器的选择器（可选，缩小查找范围）")
                                    }
                                    putJsonObject("fields") {
                                        put("description", "crawl 用：字段定义。字符串数组（title=h3 / link=a@href）或对象数组 {name,selector,attr}")
                                        put("type", "array")
                                        putJsonArray("items") { add(JsonPrimitive("string")) }
                                    }
                                    putJsonObject("next") {
                                        put("type", "string")
                                        put("description", "crawl 用：下一页按钮的选择器（留空只抓当前页）")
                                    }
                                    putJsonObject("pages") {
                                        put("type", "integer")
                                        put("description", "crawl 用：最多翻几页（1-50）")
                                    }
                                    putJsonObject("delay_ms") {
                                        put("type", "integer")
                                        put("description", "crawl 用：每页之间的间隔毫秒（默认 700）")
                                    }
                                    putJsonObject("scroll") {
                                        put("type", "integer")
                                        put("description", "crawl 用：每页先滚动几次触发懒加载")
                                    }
                                    putJsonObject("wait") {
                                        put("type", "string")
                                        put("description", "crawl 用：翻页后等这个元素出现再抽取（可选）")
                                    }
                                }
                                putJsonArray("required") { add(JsonPrimitive("op")) }
                            })
                        }
                    }
                    putJsonArray("required") { add(JsonPrimitive("actions")) }
                })
            }
        }
    )

    suspend fun execute(name: String, argumentsJson: String): String = when (name) {
        BROWSER -> BrowserAutomation.run(argumentsJson)
        else -> "未知浏览器工具：$name"
    }
}
