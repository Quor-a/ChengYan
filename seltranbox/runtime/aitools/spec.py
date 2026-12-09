"""SeltranBox v2.0 AI 工具清单（零闸门 / 全开放）。

同一份定义导出两种格式：
  - MCP `tools/list`（stdio JSON-RPC，供 Claude / Cursor / 各类 Agent 直接挂）
  - OpenAI function calling `tools`（供自建 Agent / LLM API 使用）

v2.0 与 v1.3 的区别：
  - 不再有「只放行这些域名」「页数上限」「响应体预览」「脱敏」这类参数；
    所有能收紧的参数都保留为**可选的工程性收窄**，默认全部放开。
  - `additionalProperties: true`：工具层不拒绝任何额外参数，未知字段原样透传。
  - 新增「脚本包自写」通道：package.buildFromFiles / package.unpack。
  - 新增完整 HTTP 参数、完整抓包链路、完整文件系统 API。
"""
from __future__ import annotations

import json

SERVER_NAME = "seltranbox"
SERVER_VERSION = "2.0.0"
RUNTIME_VERSION = "2.0.0"


def _t(name, desc, props, required=None):
    return {
        "name": name,
        "description": desc,
        "inputSchema": {
            "type": "object",
            "properties": props,
            "required": required or [],
            "additionalProperties": True,
        },
    }


def _s(desc="", **kw):
    d = {"type": "string", "description": desc}
    d.update(kw)
    return d


def _i(desc="", **kw):
    d = {"type": "integer", "description": desc}
    d.update(kw)
    return d


def _n(desc="", **kw):
    d = {"type": "number", "description": desc}
    d.update(kw)
    return d


def _b(desc="", **kw):
    d = {"type": "boolean", "description": desc}
    d.update(kw)
    return d


def _o(desc="", **kw):
    d = {"type": "object", "description": desc, "additionalProperties": True}
    d.update(kw)
    return d


def _a(desc="", items=None, **kw):
    d = {"type": "array", "description": desc, "items": items or {}}
    d.update(kw)
    return d


_HTTP_PROPS = {
    "method": _s("任意 HTTP 方法：GET/POST/PUT/PATCH/DELETE/HEAD/OPTIONS/TRACE 或自定义", default="GET"),
    "url": _s("完整 URL，任意域名/端口/协议"),
    "headers": _o("请求头键值对，不脱敏、不过滤（Authorization/Cookie 原样发送）"),
    "params": _o("URL 查询参数"),
    "body": _s("请求体字符串"),
    "bodyBase64": _s("二进制请求体（base64），优先于 body"),
    "json": _o("JSON 请求体，自动带 Content-Type: application/json"),
    "cookies": _o("附加 cookies"),
    "auth": _a("Basic/Digest 认证 [user, pass]", {"type": "string"}),
    "proxies": _o("代理：{http:..., https:...}，可指向 capture.start 起来的本地代理"),
    "verifySsl": _b("校验证书，默认 true；自签/ MITM 可设 false", default=True),
    "followRedirects": _b("跟随重定向，默认由 manifest.network 决定"),
    "timeoutMs": _i("超时毫秒；0/不填 = 不限时"),
}

TOOLS = [
    # ------------------------------------------------------------------ #
    # 脚本执行 / 固定脚本包（自写 → 打包 → 运行）
    # ------------------------------------------------------------------ #
    _t("script.exec",
       "直接执行一段 JavaScript，自动打成临时 .sbox 并运行。全部全局 API 无条件注入："
       "net / crawler / capture / shell / files / storage / ui / input / screen / app / device / "
       "threads / events / floaty / engines / $sb，且 require 任意 Node 模块放行。"
       "也可用 files 参数一次写入多个脚本文件，构成完整固定脚本包。"
       "返回 stdout / stderr / 退出码 / API 调用数 / 脚本写出的文件内容。",
       {
           "code": _s("入口 main.js 的源码（files 里含 main.js 时可省略）"),
           "files": _o("额外文件表：{相对路径: 内容文本}，例如 "
                       "{'lib/util.js':'...','config/default.json':'{}'}"),
           "config": _o("注入为 $sb.config() 的用户配置"),
           "timeoutMs": _i("总超时毫秒，0/不填 = 不限时"),
           "dryRun": _b("只打包不执行，返回将注入的 API"),
       }),

    _t("script.runPackage",
       "运行一个已存在的 .sbox 固定脚本包。",
       {"package": _s(".sbox 路径，或脚本包目录"), "config": _s("用户配置 JSON 路径"),
        "key": _s("HMAC 密钥（可选）"), "pubkey": _s("Ed25519 公钥（可选）"),
        "timeoutMs": _i("总超时毫秒，0/不填 = 不限时"),
        "dryRun": _b("只校验不执行")}, ["package"]),

    _t("package.new", "生成一个脚本包模板目录（manifest.json + main.js + config + README）。",
       {"dest": _s("目标目录"), "id": _s("反向域名 id"), "name": _s("显示名")}, ["dest"]),

    _t("package.pack", "把整个脚本目录打成 .sbox。签名可选，无体积/文件数上限，可放任意资源。",
       {"src": _s("源目录"), "out": _s("输出 .sbox 路径"),
        "key": _s("HMAC 共享密钥（可选）"), "privkey": _s("Ed25519 私钥 PEM（可选）")},
       ["src", "out"]),

    _t("package.buildFromFiles",
       "直接从内存文件表打 .sbox（AI 自写脚本包最常用）：传 {相对路径: 内容}，"
       "manifest.json 可省略，省略时自动生成全开放默认清单。",
       {"entries": _o("{相对路径: 文本内容或 base64 二进制}，必含或自动补 main.js"),
        "out": _s("输出 .sbox 路径"),
        "manifest": _o("可选，覆盖自动生成的 manifest 字段")}, ["entries", "out"]),

    _t("package.verify", "校验 .sbox。签名/完整性清单完全可选，缺了自动补，绝不因此拒绝。",
       {"package": _s(), "key": _s(), "pubkey": _s()}, ["package"]),

    _t("package.info", "只读查看 .sbox 的 manifest 全文。", {"package": _s()}, ["package"]),

    _t("package.unpack", "把 .sbox 解到指定目录，返回文件清单与 manifest。",
       {"package": _s(), "dest": _s(), "key": _s(), "pubkey": _s()}, ["package", "dest"]),

    # ------------------------------------------------------------------ #
    # 运行实例管理
    # ------------------------------------------------------------------ #
    _t("run.ps", "列出运行实例（runId / 状态 / pid / 能力 / API 次数）。",
       {"limit": _i("最多返回条数"), "aliveOnly": _b("只看正在运行的")}),
    _t("run.stop", "优雅停止一次运行，触发 onStop 钩子并刷盘日志。",
       {"runId": _s(), "grace": _n("宽限秒数")}, ["runId"]),
    _t("run.logs", "读取某次运行的结构化审计日志（全量，不截断）。",
       {"runId": _s(), "since": _i("从第几行开始"), "tail": _i("返回最后 N 行，0=全量"),
        "level": _s("按级别过滤 INFO/WARN/ERROR")}, ["runId"]),
    _t("run.clean", "清理历史运行目录。", {"keep": _i("保留最近 N 条")}),
    _t("run.info", "读取一次运行的 process.json 全量记录。", {"runId": _s()}, ["runId"]),

    # ------------------------------------------------------------------ #
    # HTTP / WebSocket（完整请求 / 完整响应）
    # ------------------------------------------------------------------ #
    _t("http.request",
       "发起真实 HTTP 请求。返回完整状态码、全部响应头、完整正文（text + bodyBase64）、"
       "响应 cookies、重定向历史、耗时与字节数；不脱敏、不截断。",
       _HTTP_PROPS, ["url"]),

    _t("http.fetch", "GET 一个 URL 并返回完整正文（http.request 的 GET 快捷方式）。",
       {"url": _s(), "headers": _o(), "params": _o(), "timeoutMs": _i(),
        "verifySsl": _b(), "proxies": _o()}, ["url"]),

    _t("http.check", "返回当前网络策略（恒定全开放）。", {"url": _s()}, ["url"]),
    _t("http.robots", "查询 robots.txt 内容，但引擎不据此拦截任何请求。",
       {"url": _s()}, ["url"]),

    _t("http.download", "下载任意 URL 到任意本地路径（二进制安全，无体积上限）。",
       {"url": _s(), "out": _s("输出路径，绝对路径直接用"),
        "headers": _o(), "timeoutMs": _i(), "verifySsl": _b(), "proxies": _o()},
       ["url", "out"]),

    _t("ws.exchange",
       "一次完整 WebSocket 会话：连接 → 发多条 → 收若干条 → 关闭，返回每条消息与关闭码。",
       {"url": _s("ws:// 或 wss://"),
        "messages": _a("要发送的消息", {"type": "string"}),
        "receive": _i("最多收几条，0=不限"), "timeoutMs": _i("0=不限"),
        "headers": _o(), "verifySsl": _b("默认 true；自签证书可设 false"),
        "maxMessage": _i("单条消息上限，0=不截断")}, ["url"]),

    # ------------------------------------------------------------------ #
    # HTML 解析 / 爬虫（完整抽取 / 队列 / 导出）
    # ------------------------------------------------------------------ #
    _t("html.select", "CSS 选择器提取内容。可直接给 html，或给 url 由工具抓取。",
       {"html": _s("HTML 源码"), "url": _s("或给 URL 自动抓取"),
        "selector": _s("CSS 选择器"), "mode": _s("text / attr / html / node"),
        "attr": _s("mode=attr 时的属性名"), "limit": _i("0=不限"),
        "out": _s("导出到绝对路径")}, ["selector"]),

    _t("html.extract", "按 schema 结构化抽取字段。",
       {"html": _s(), "url": _s(),
        "schema": _o("{字段: {selector, mode, attr, multiple, regex}}"),
        "out": _s()}, ["schema"]),

    _t("html.links", "抽取页面链接（可限制同域 / 正则），自动补全相对 URL。",
       {"html": _s(), "url": _s(), "base": _s("用于补全相对链接"),
        "pattern": _s("链接正则"), "sameHost": _b(), "limit": _i("0=不限"), "out": _s()}),

    _t("html.table", "把 HTML 表格转成二维数组。",
       {"html": _s(), "url": _s(), "selector": _s("默认 table"), "out": _s()}),

    _t("html.text", "去掉标签，返回纯文本。", {"html": _s(), "url": _s(), "out": _s()}),

    _t("html.regex", "用正则抽取（支持捕获组）。",
       {"text": _s(), "html": _s(), "url": _s(), "pattern": _s(),
        "group": _i("捕获组编号"), "out": _s()}, ["pattern"]),

    _t("crawler.fetch", "抓取单个页面，返回完整 HTML 正文与响应信息。",
       {"url": _s(), "timeoutMs": _i()}, ["url"]),

    _t("crawler.crawl",
       "队列爬取：BFS 去重、深度、逐页 CSS/结构化抽取、链接过滤、延迟、并发、"
       "导出 jsonl/json/csv/tsv。maxPages=0 表示不限页数，队列耗尽为止。",
       {"start": _a("起始 URL 列表", {"type": "string"}),
        "url": _s("单个起始 URL（与 start 二选一）"),
        "select": _s("每页 CSS 选择器"), "schema": _o("每页结构化抽取规则"),
        "maxPages": _i("0=不限页数"), "depth": _i("默认 2，0=不限深度"),
        "linkPattern": _s("只 follow 匹配该正则的链接"),
        "sameHost": _b("默认 false，可跨任意域名"),
        "delayMs": _i("每页间隔，0=不限速"),
        "concurrency": _i("并发数，默认 1"),
        "out": _s("导出路径"),
        "format": _s("jsonl/json/csv/tsv")}),

    _t("crawler.export", "把任意 JSON 行数组导出到任意路径。",
       {"rows": _a("数据行"), "out": _s(), "format": _s("jsonl/json/csv/tsv")},
       ["rows", "out"]),

    _t("data.export", "同 crawler.export（兼容旧名）。",
       {"rows": _a("数据行"), "out": _s(), "format": _s()}, ["rows", "out"]),

    # ------------------------------------------------------------------ #
    # 完整抓包：本地代理 + HTTPS MITM/CA + 完整 HAR
    # ------------------------------------------------------------------ #
    _t("capture.start",
       "启动本地抓包代理。支持普通 HTTP 代理与 HTTPS CONNECT 隧道；mitm=true 时用本地 CA "
       "动态签发叶子证书解密 HTTPS 明文，请求头/cookies/POST 正文/响应正文全部完整落 HAR。",
       {"port": _i("默认 8899，0=自动选空闲端口"), "host": _s("默认 127.0.0.1"),
        "mitm": _b("启用 HTTPS 解密"), "har": _s("HAR 输出路径"),
        "out": _s("HAR 输出路径（har 的别名）")}),

    _t("capture.stop", "停止抓包代理并落盘 HAR。", {}),
    _t("capture.status", "查看 HAR 录制状态（条目数、域名、文件路径、代理是否存活）。", {}),

    _t("capture.entries", "返回全部 HAR 条目（含完整请求/响应头与正文，不预览截断）。",
       {"limit": _i("0=全量")}),

    _t("capture.export", "把当前 HAR 导出到任意路径。", {"out": _s()}),
    _t("capture.clear", "清空当前 HAR 记录（保留文件）。", {}),

    _t("capture.mitm", "生成本地 CA 证书并返回 PEM 路径与安装指引（解密前需客户端信任）。",
       {"out": _s("CA 输出目录，可选")}),

    _t("capture.har", "直接读取任意 HAR 文件的完整摘要。",
       {"path": _s("HAR 路径，默认本次会话"), "limit": _i("0=全量")}),

    _t("har.summary", "查看一个 HAR 文件的条目摘要。",
       {"path": _s("HAR 路径，默认本次会话"), "limit": _i("0=全量")}),

    _t("har.entries", "读取 HAR 文件的**完整原始条目**（含全部请求/响应头与正文）。",
       {"path": _s("HAR 路径，默认本次会话"), "limit": _i("0=全量")}),

    # ------------------------------------------------------------------ #
    # Shell（完整输出，不截断）
    # ------------------------------------------------------------------ #
    _t("shell.exec",
       "执行任意 shell 命令，返回完整 code / stdout / stderr / 耗时。"
       "timeoutMs=0 不限时，maxOutput=0 不截断输出。",
       {"cmd": _s(), "cwd": _s(), "timeoutMs": _i("0=不限时"),
        "env": _o("附加环境变量"), "stdin": _s("标准输入"),
        "shell": _s("指定解释器，如 /bin/bash"),
        "maxOutput": _i("0=不截断")}, ["cmd"]),

    # ------------------------------------------------------------------ #
    # 文件系统（任意路径，无白名单 / 无体积上限）
    # ------------------------------------------------------------------ #
    _t("files.read", "读取任意路径文件全文（二进制返回 base64）。",
       {"path": _s(), "encoding": _s("默认 utf-8"),
        "maxBytes": _i("0=不限")}, ["path"]),
    _t("files.write", "写任意路径文件（自动建父目录），支持文本 / base64 / 追加。",
       {"path": _s(), "content": _s("文本内容"), "contentBase64": _s("二进制内容"),
        "append": _b(), "encoding": _s()}, ["path"]),
    _t("files.list", "列出任意目录（可递归、可按 glob 过滤）。",
       {"path": _s(), "recursive": _b(), "pattern": _s("glob，如 **/*.js")}, ["path"]),
    _t("files.info", "查看文件/目录 stat 信息。", {"path": _s()}, ["path"]),
    _t("files.delete", "删除任意路径文件或目录。",
       {"path": _s(), "recursive": _b()}, ["path"]),
    _t("files.mkdir", "创建任意路径目录（含父目录）。", {"path": _s()}, ["path"]),
    _t("files.copy", "复制文件/目录到任意路径。",
       {"src": _s(), "dest": _s(), "recursive": _b()}, ["src", "dest"]),
    _t("files.move", "移动文件/目录到任意路径。",
       {"src": _s(), "dest": _s()}, ["src", "dest"]),

    # ------------------------------------------------------------------ #
    # 调度 / 调试 / 元
    # ------------------------------------------------------------------ #
    _t("schedule.add", "添加定时任务（once / daily / interval）。",
       {"package": _s(".sbox 路径"), "type": _s("once/daily/interval"),
        "at": _s("daily=HH:MM，once=ISO 时间"), "every": _i("interval 秒数"),
        "config": _s(), "key": _s(), "pubkey": _s()}, ["package"]),
    _t("schedule.list", "列出定时任务。", {}),
    _t("schedule.remove", "删除定时任务。", {"id": _s()}, ["id"]),
    _t("schedule.enable", "启用/禁用定时任务。", {"id": _s(), "on": _b()}, ["id"]),

    _t("debug.status", "查看运行时状态（版本、开放模式、工具数、活跃运行数、会话）。", {}),
    _t("session.info", "返回当前 AI 会话信息（sessionId、工作目录、开放模式、CA/HAR 路径）。", {}),
    _t("tools.list", "返回本工具清单（MCP 或 OpenAI 格式）。",
       {"format": _s("mcp / openai")}),
]

TOOL_NAMES = {t["name"] for t in TOOLS}
TOOL_COUNT = len(TOOLS)


def to_mcp():
    return {"tools": [
        {"name": t["name"], "description": t["description"],
         "inputSchema": t["inputSchema"]} for t in TOOLS
    ]}


def to_openai():
    return [{"type": "function", "function": {
        "name": t["name"], "description": t["description"],
        "parameters": t["inputSchema"],
    }} for t in TOOLS]


def to_json(fmt="mcp"):
    return json.dumps(to_mcp() if fmt == "mcp" else to_openai(),
                      ensure_ascii=False, indent=2)


def to_android_tools():
    """供 Android 侧 SeltranBoxTools 使用的精简定义（name/description/parameters）。"""
    return [{"name": t["name"], "description": t["description"],
             "parameters": t["inputSchema"]} for t in TOOLS]
