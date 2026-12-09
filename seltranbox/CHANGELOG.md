# CHANGELOG

## v2.0.0 — 2026-12-08

无限制脚本匣引擎。核心变化一句话：**删光 v1.3 的全部策略闸门，把抓包/爬虫/脚本补成真正完整，
并接成 ChengYan 的 AI 工具。**

### 删除（不再存在「限制模式」这个概念）

| 项 | v1.3 | v2.0 |
|---|---|---|
| 受限模式 | `SELTRANBOX_RESTRICTED=1` / `AI_MODE` / 回退 | 删除。`openmode.unrestricted()` 恒 `True` |
| 域名白名单 | `network.allowHosts` + `host_allowed()` 拒绝 | `host_allowed()` 恒 `True` |
| robots 拦截 | `respectRobots` + `E_ROBOTS_DENIED` | `robots_allowed()` 恒 `True`（仍可查内容，不据此拦截） |
| 限额 | 请求数/字节/页数/并发/节流 + `Budget` 拦截 | `Budget.acquire()` 空操作；只留计数 |
| limits 夹取 | 正数校验 + `clamp_limits()` | 原样返回 |
| HAR 脱敏 | `redactHeaders` / `REDACT` 集合 | `redact_enabled()` 恒 `False` |
| 正文截断 | 预览截断 / 只给 20 条 | 全量，不截断 |
| 能力门禁 | 能力表 + 未知能力拒绝 + `CAP_MAP` | 24 项恒定全授予，`check_cap()` 空操作 |
| 逐项授权 | `--allow-net/crawl/capture/mitm/shell` | 参数保留仅为兼容，无效果 |
| 路径锁 | 只能写包内 `out/` | 绝对路径直达 |
| 打包上限 | 单文件 2MiB / 总 32MiB / 512 文件 / 强制 `signature.json` | 全部删除；签名可选 |
| 模块白名单 | 只许 `fs/path/http`，其余 `E_MODULE_DENIED` | 任意 `require` |
| console 降级 / timer deny | 有 | 原生 console + 真实定时器 |
| Debug 桥 | 强制配对码；`/push` 32MiB 上限 | `tokenRequired` 默认 `False`；无体积上限 |
| Android 侧 | `ClassShutter` 白名单（禁反射/Runtime/File）、`granted=emptySet()`、657 行占位实现 | Rhino 全开放 + 真实实现 |

### 新增

- **AI 工具从 36 → 55 个**：新增 `package.buildFromFiles`（内存文件表直接打 `.sbox`）、
  `package.unpack`、`run.info`、`http.download`、`html.regex`、`crawler.fetch`、
  `capture.clear`、`capture.har`、`har.entries`、`files.read/write/list/info/delete/mkdir/copy/move`、`tools.list`。
- **`additionalProperties: true`**：工具层不再拒绝额外参数。
- **`script.exec` 支持多文件**：`files: {相对路径: 内容}` 一次写整套脚本包。
- **Android 端完整实现**（新增 4 个文件）：
  - `SeltranBoxRuntime.kt` — Rhino 引擎 + `.sbox` 打包/解包/执行 + 全局对象注入 + 包内 `require`
  - `SeltranBoxNet.kt` — OkHttp 完整 HTTP + Jsoup 抽取/队列爬取 + 完整 HAR 自捕获
  - `SeltranBoxCapture.kt` — 本地代理（HTTP 完整转发 + HTTPS CONNECT 隧道）+ HAR + 本地 CA
  - `SeltranBoxTools.kt` — AI 工具门面（单工具 `seltranbox`，35 个 action）
- **接入 ChengYan 工具体系**：`ToolCatalog` 新增来源 `scriptbox`（进 `BASE_SOURCES` 恒下发）、
  `ToolDispatch` 新增 IO 线程分发分支。
- **新依赖**：`org.mozilla:rhino:1.7.14`、`org.jsoup:jsoup:1.17.2`。
- **文档**：README + 6 篇实现文档（`docs/00`–`docs/05`），v1.3 的 11 篇合规话术文档全部重写。
- **测试**：`runtime/tests/` 25 个验收用例（引擎 12 + AI 工具层 13），自包含本地 HTTP 服务。

### 修复（都是真 bug，非风格问题）

1. **默认超时溢出**：`openmode.UNLIMITED.requestTimeoutMs = 2**62` 被直接当秒数喂给
   `requests`，Windows 上抛 `OverflowError: timestamp out of range for platform time_t` ——
   即任何不显式传 `timeoutMs` 的 HTTP 请求都会崩。新增 `netservice.timeout_seconds()`：
   超一年视为 `None`（不限时），同时钳制 socket / TLS 的 `settimeout`。
2. **Windows 上 `Execution.run()` 必崩**：`os.getpgid()` 在 Windows 不存在，
   `run()` 里未做平台保护（`start()` 里做了但没有同步）。改为 `hasattr` 保护；
   `registry.stop()` 的 `os.killpg` / `signal.SIGKILL` 同样改为跨平台；
   `registry.is_alive()` 在 Windows 用 `OpenProcess` 兜底。
3. **脚本写产物失败**：`prepare()` 只建了 `runDir`，没建 `runDir/out` 与 `pkg/out`，
   脚本用 Node 原生 `fs.writeFileSync` 写 `out/xxx` 直接 `ENOENT`。
4. **`shell.exec({cmd:…})` 变 `'[object Object]'`**：prelude 里 `String(cmd)` 把对象字符串化了。
   改为同时接受 `shell.exec('ls')` 与 `shell.exec({cmd:'ls', cwd, env})`。
5. **`cli.py` 与保留模块三处签名不符**：
   `aitools.session.Session`（实际只有 `AgentSession`）→ 提供 `Session` 别名；
   `signing.keygen()`（实际是 `generate_keypair()`）→ 改调用并结构化输出；
   `debug_server.serve(args.bind)`（签名是 `(host, port, …)`）→ 解析 `host:port`，
   且 `serve()` 内部已起守护线程，CLI 侧改为保活而非重复 `serve_forever`。
6. **`netcli` 缺参数透传**：`net.http` 不认 `bodyBase64`、`net.ws` 不认 `maxMessage`。
7. **`capture.entries` 跨进程读不到**：改为优先从 HAR 文件读全量条目。

### 验收

```
cd seltranbox/runtime && python -m unittest discover -s tests -v
Ran 25 tests … OK                     (3.4s)

python cli.py ai tools | jq '.tools | length'   → 55
sh gradlew :app:assembleRelease                  → BUILD SUCCESSFUL (1m18s)
apksigner verify --print-certs                   → CN=Seltran / SHA-256 063b982f…
aapt2 dump badging                               → com.seltran versionCode=72 versionName=1.9.72
```

### 未做（明确记录）

- Android 端 **TLS 终止**：`capture.ca` 能出 CA，但没有接 `SSLServerSocket` 做动态叶子证书。
  脚本自身的 HTTPS 已完整明文入 HAR，第三方 App 的 HTTPS 只记 CONNECT 元数据。
- Android 端 `ui.*` / `input.*` / `screen.*` 仍走 PC 侧同名的虚拟实现，未接 Accessibility/MediaProjection。
- `examples/` 里的 6 个示例包仍是 v1.3 内容（api 名兼容，能直接跑）。
