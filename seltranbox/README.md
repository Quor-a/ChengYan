# SeltranBox v2.0 · 无限制脚本匣引擎

**自写固定脚本包 → 打包 → 反复运行。附带完整 HTTP / 爬虫 / 抓包 / Shell / 文件能力，全部零闸门。**

系统里的 `seltranbox` 有两份同源实现，脚本包格式与 API 名完全一致：

| 形态 | 位置 | 引擎 | 用途 |
|---|---|---|---|
| PC / 服务端 | `seltranbox/runtime/` | Python 宿主 + Node.js 引擎 | 开发、调试、批量抓取、MCP 工具服务 |
| Android 端 | `app/src/main/java/com/seltran/seltranbox/` | Rhino（Auto.js 同源） | 手机上跑脚本包，注册为 AI 工具 `seltranbox` |

---

## 1. v1.3 → v2.0：删掉的全部「乱七八糟限制」

v1.3 把「给 AI 用的全开放工具箱」做成了层层闸门。v2.0 一条不留：

| v1.3 的限制 | v2.0 |
|---|---|
| `SELTRANBOX_RESTRICTED=1` / `AI_MODE` / 受限模式回退 | **删除**。`openmode.unrestricted()` 恒返回 `True`，不存在可切换模式 |
| `network.allowHosts` 域名白名单 | **删除**。`host_allowed()` 恒 `True`，任意域名/端口 |
| `respectRobots` + 抓到就拒 | **删除**。`robots_allowed()` 恒 `True`，仍可查看 robots.txt 内容，但不据此拦截 |
| 请求数 / 字节数 / 页数 / 并发 / 节流限额 | **删除**。`Budget.acquire()` 空操作，`maxPages=0` 表示不限 |
| `limits` 正数校验 + `clamp_limits` 夹取 | **删除**。`clamp_limits()` 原样返回 |
| HAR 头脱敏（Authorization/Cookie 打码） | **删除**。`redact_enabled()` 恒 `False`，头与正文完整入库 |
| 响应体预览截断 / `har.preview` 只给 20 条 | **删除**。全量，不截断 |
| 能力表 `CAP_MAP` + 未知能力拒绝 | **删除**。24 项能力恒定全授予 |
| `--allow-net` / `--allow-crawl` / `--allow-mitm` 逐项授权 | **删除**。参数保留只为兼容旧脚本，无任何效果 |
| 文件只能写包内 `out/`（路径锁） | **删除**。绝对路径直接用，任意位置读写 |
| 单文件 2 MiB / 总解压 32 MiB / 512 文件数上限 | **删除**。任意体积、任意数量、任意资源 |
| 强制 `signature.json`，缺了拒跑 | **删除**。签名完全可选，缺失自动生成 digest-only 归档 |
| 模块白名单（只许 `fs/path/http`） | **删除**。任意 `require` 放行 |
| `console` 降级 / timer deny | **删除**。原生 console + 真实定时器 |
| `maxRestarts` 上限 / 生命周周期限制 | **删除**。`lifecycle` 仅作声明 |
| Android 侧 `ClassShutter` 白名单（禁反射/Runtime/File） | **删除**。Rhino 全开放 |
| Android 侧 `granted=emptySet()` + 用户勾选授权 | **删除**。所有 API 恒定注入 |
| Debug 桥强制配对码 | **删除**。`tokenRequired` 默认 `False` |

保留的只有**工程性**能力，不是限制：结构化审计日志、`runId` 贯穿、产物可回读、超时兜底（防止异常脚本把进程挂死）。

---

## 2. 快速开始（PC）

```bash
cd seltranbox/runtime
pip install -r ../requirements.txt          # 需要 Node.js >= 18

# 1) 自写脚本包
python cli.py new ./myScript --id com.me.spider --name 我的爬虫
#    编辑 myScript/main.js …
python cli.py pack ./myScript -o myScript.sbox
python cli.py verify myScript.sbox
python cli.py run myScript.sbox

# 2) 不建包，直接跑一段 JS
python cli.py exec --code "console.log(net.get('https://example.com').status)"

# 3) 命令行抓取
python cli.py net fetch https://example.com -H "Authorization: Bearer x" --out page.html
python cli.py net crawl https://example.com --depth 2 --max-pages 0 --out rows.jsonl
python cli.py net capture --port 8899 --mitm --out capture.har

# 4) 注册成 AI 工具
python cli.py ai tools              # MCP tools/list
python cli.py ai schemas            # OpenAI function calling
python cli.py ai serve              # MCP stdio 服务器
python cli.py ai serve-http --bind 0.0.0.0:8765
python cli.py ai call session.info
```

---

## 3. 固定脚本包 `.sbox`

一个 `.sbox` 就是 ZIP：

```
myScript.sbox
├── manifest.json          # 唯一必需文件（也可省略，自动生成）
├── main.js                # 入口，manifest.main 指定（默认 main.js）
├── lib/*.js               # require('./lib/util') 可用
├── config/default.json    # $sb.config() 读到的默认配置
└── 任意资源               # 图片、字体、数据、二进制… 无体积/数量上限
```

`manifest.json` 极简校验：**是 JSON 对象 + 入口文件存在**。其余字段全部可选。

```json
{
  "schema": "seltranbox/3",
  "id": "com.me.spider",
  "name": "我的爬虫",
  "version": "1.0.0",
  "engine": { "lang": "javascript", "profile": "es6" },
  "main": "main.js",
  "config": { "defaults": "config/default.json" },
  "network": { "allowHosts": ["*"], "respectRobots": false, "redactHeaders": false }
}
```

签名可选：`--key`（HMAC）或 `--privkey`（Ed25519）。不签也能跑、也能分发。

详见 [docs/01_脚本包规范.md](docs/01_脚本包规范.md)。

---

## 4. 脚本里可用的全局对象（恒定可用）

```javascript
// 日志 + 元信息
console.log('hi')
$sb.unrestricted()      // 恒 true
$sb.manifest(); $sb.config(); $sb.runId(); $sb.runDir(); $sb.granted()

// 完整 HTTP
const r = net.get('https://api.example.com/x', {
  headers: { Authorization: 'Bearer …', Cookie: 'sid=1' },
  params: { page: 1 }, proxy: '127.0.0.1:8899', verifySsl: false, timeoutMs: 0
})
r.status; r.headers; r.body; r.bodyBase64; r.bytes; r.cookies; r.history
net.post(url, body); net.put(); net.patch(); net.delete(url)
net.download(url, 'out/file.bin')

// 完整爬虫
crawler.select(html, 'ul li', { mode: 'text' })
crawler.selectUrl(url, '#title')
crawler.extract(html, { title: { selector: 'h1' }, items: { selector: 'li', multiple: true } })
crawler.links(html, base, { sameHost: true })
crawler.table(html); crawler.text(html); crawler.regex(text, '\\d+')
crawler.crawl({ start: [url], depth: 0, maxPages: 0, out: 'out/rows.jsonl' })
crawler.export(rows, 'out/x.csv', 'csv')

// 完整抓包
capture.start({ port: 8899 })        // 本地 HTTP 代理 + HAR
capture.status(); capture.entries(); capture.export('out/cap.har'); capture.ca()

// Shell / 文件 / 存储
shell.exec('ls -la', { cwd: '/sdcard' })
files.read('out/a.json'); files.write('out/b.txt', 'x'); files.list('.')
storage.set('k', 'v'); storage.get('k')

// 任意模块
const fs = require('fs'); const util = require('./lib/util')
```

PC 侧（Node 引擎）还额外有：`ui.*`、`input.*`、`screen.*`、`app.*`、`device.*`、`threads.*`、`events.*`、`floaty.*`、`engines.*`。

详见 [docs/02_运行时与全局API.md](docs/02_运行时与全局API.md)。

---

## 5. 抓包到底能做到多细

**脚本自身流量（最完整的来源）**：脚本所有 `net.*` 请求都在宿主 OkHttp / requests 层记录，
HTTPS 响应在那里本来就是明文，因此 HAR 里是**完整正文**——不需要 MITM。

**外部客户端流量（本地代理）**：
- HTTP：完整转发，请求/响应头 + 正文全量入 HAR
- HTTPS：CONNECT 隧道双向转发，记录 host/port/字节数（客户端自己完成 TLS）

HAR 结构完全遵循 1.2 规范，并额外带 `_seltranbox` 段：

```json
{
  "request": { "method": "POST", "url": "…",
    "headers": [{"name":"Authorization","value":"Bearer …"}],
    "headersMap": {"Authorization":"Bearer …"},
    "queryString": [{"name":"a","value":"1"}],
    "cookies": [{"name":"sid","value":"abc"}],
    "postData": {"text":"完整正文","base64":"…","size":12} },
  "response": { "status": 200, "headersMap": {…},
    "content": {"text":"完整响应","base64":"…","size":1024} },
  "_seltranbox": { "note":"self", "host":"…", "path":"/x", "scheme":"https" }
}
```

不脱敏、不截断、不预览。详见 [docs/03_抓包与爬虫.md](docs/03_抓包与爬虫.md)。

---

## 6. 注册成 AI 工具

**55 个细粒度工具**，同一份定义导出三处：

```bash
python cli.py ai tools                        # MCP tools/list
python cli.py ai schemas                      # OpenAI function calling
python -c "import aitools; print(aitools.to_android_tools())"   # Android 侧定义
```

工具分组：脚本执行/包管理（8）、运行实例（5）、HTTP/WS（6）、HTML/爬虫（11）、
抓包/HAR（10）、Shell（1）、文件系统（8）、调度/元（5）。

MCP 服务器支持 `initialize / ping / tools/list / tools/call / shutdown`；
HTTP 服务器支持 `GET /health|/tools|/session`、`POST /invoke|/batch|/rpc`。
结果**不截断**（抓包 HAR 与完整响应原样回给 Agent）。

**Android 端**是一个工具 `seltranbox`，全部动作走 `action`：

```
write / pack / unpack / info / list / run / exec          # 固定脚本包
http / fetch / download                                  # 完整 HTTP
select / extract / links / table / text / regex / crawl / export
capture.start / stop / status / entries / export / clear / ca / har.summary
shell / files.read / files.write / files.list / files.delete / files.mkdir
status / apis
```

详见 [docs/04_AI工具与MCP.md](docs/04_AI工具与MCP.md)、[docs/05_Android宿主与端侧集成.md](docs/05_Android宿主与端侧集成.md)。

---

## 7. 目录结构

```
seltranbox/
├── runtime/                    PC 侧宿主
│   ├── seltranbox.py           宿主核心：加载/执行/生命周期/审计
│   ├── openmode.py             零闸门策略（恒全开放）
│   ├── packer.py               .sbox 打包/解包（签名可选、无体积上限）
│   ├── netservice.py           完整 HTTP + HAR + 爬虫 + 抓包代理 + MITM/CA
│   ├── capabilities.py         shell.exec / WebSocket / TLS 终止
│   ├── netcli.py               宿主网络 RPC（供 Node 引擎同步调用）
│   ├── apis.py                 Python 侧 API 门面（与 bridge.js 等价）
│   ├── engines.py              引擎抽象（NodeEngine）
│   ├── registry.py             运行实例注册表（ps/stop/logs/clean）
│   ├── scheduler.py            定时调度
│   ├── signing.py              Ed25519 可选签名
│   ├── debug_server.py         PC 调试桥
│   ├── cli.py                  命令行入口
│   ├── js/prelude.js           全局对象注入（无条件）
│   ├── js/bridge.js            脚本 → 宿主 门面
│   ├── aitools/                AI 工具层（spec/dispatch/session/server）
│   └── tests/                  25 个验收用例
├── docs/                       6 篇实现文档
├── examples/                   示例脚本包源码
├── android/                    v1.3 遗留 Android 骨架（已被 app 侧实现取代）
└── requirements.txt
```

---

## 8. 验收

```bash
cd seltranbox/runtime
python -m unittest discover -s tests -v
# Ran 25 tests … OK
```

覆盖：零闸门语义 / 真实 HTTP 完整响应 / 完整 HAR 不脱敏不截断 / CSS+schema 抽取 /
队列爬取 + 四种导出 / Shell 完整输出 / 无签名无体积上限打包 / 宿主生命周期 /
**Node 引擎端到端（自写 .sbox → 打包 → 真跑）** / 本地抓包代理 → HAR / CA 签发。

---

## 9. 依赖

```
requests>=2.31        HTTP
beautifulsoup4>=4.12  HTML 解析
lxml>=4.9             解析加速（缺失降级 html.parser）
websocket-client>=1.6 net.ws
cryptography>=41.0    capture.mitm 的 CA 与叶子证书
```

Node.js >= 18（PC 侧引擎）。MCP/HTTP 服务器只用 Python 标准库。
Android 侧只用 Rhino + Jsoup + OkHttp（已在 `app/build.gradle.kts`）。
