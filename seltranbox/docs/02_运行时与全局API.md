# 02 · 运行时与全局 API（v2.0）

## 1. 一次执行的完整链路

```
cli.py run pkg.sbox
  └─ SeltranBoxHost.run()
      └─ Execution.prepare()
          ├─ packer.unpack()                    解包到 runs/<runId>/pkg
          ├─ validate_manifest()                只校验「JSON 对象 + 入口存在」
          ├─ 补默认 manifest / 全能力授予
          ├─ 写 runs/<runId>/context.json       注入给脚本的上下文
          ├─ 建 runs/<runId>/out/               产物目录（脚本可直接写）
          └─ registry.write_record()            process.json（ps/stop/logs 用）
      └─ engines.get_engine("javascript").launch()
          └─ node __bootstrap__.js
              └─ prelude.js bootstrap(runDir)
                  ├─ 读 context.json
                  ├─ bridge.init(ctx)
                  ├─ installModuleHook()        任意 require 放行
                  ├─ installGlobals()           无条件注入全部全局对象
                  └─ require(mainAbs)           跑你的脚本
```

执行结束：`state ∈ {EXITED, FAILED, STOPPED, TIMEOUT, DRY_RUN}`，`code` 为退出码，
`apiCalls` 为脚本调了多少次宿主 API。

---

## 2. `context.json`（脚本可见的上下文）

```json
{
  "v": 3,
  "runId": "20261208-135500-a9c850",
  "runtimeVersion": "2.0.0",
  "root": ".seltranbox/runs/<runId>/pkg",
  "runDir": ".seltranbox/runs/<runId>",
  "manifest": { "…补齐后的完整清单…" },
  "config": { "…合并后的用户配置…" },
  "granted": ["log", "timer", "…24 项…"],
  "limits": { "timeoutMs": 0, "maxCrawlPages": 2147483648, "…" },
  "openMode": true,
  "unrestricted": true,
  "mainAbs": "…/pkg/main.js"
}
```

> `granted` / `limits` 只是**展示**。运行时不据此拒绝或夹取任何操作。

---

## 3. 全局对象全表

### 3.1 通用（PC 与 Android 都有）

| 对象 | 方法 | 说明 |
|---|---|---|
| `console` | `log/info/warn/error/debug` | 同时进 stdout 与结构化审计日志 `logs/run.log` |
| `$sb` | `manifest()` `config()` `context()` `runId()` `runDir()` `granted()` `limits()` `unrestricted()` `version()` `log()` `sleep(ms)` `exit(code)` `stop()` | `unrestricted()` 恒 `true` |
| `net` | `http(opts)` `request(m,u,o)` `get/post/put/patch/delete` `download(url,out)` `check(url)` `robots(url)` | 完整请求/响应，见 doc 03 |
| `crawler` | `fetch` `select` `selectUrl` `extract` `links` `table` `text` `regex` `crawl` `export` | 见 doc 03 |
| `capture` | `start` `stop` `status` `entries` `export` `clear` `har` `ca` `mitm` | 见 doc 03 |
| `shell` | `exec(cmd, opts)` | `timeoutMs:0` 不限时，`maxOutput:0` 不截断 |
| `files` | `read` `write` `readBinary` `writeBinary` `list` `exists` `info` `delete` `mkdir` `join` | 绝对路径直接用，无白名单 |
| `storage` | `get` `set` `remove` `keys` | 运行期内 KV（落 `state.json`） |
| `app` | `openUrl` `launch` `launchPackage` `currentPackage` | Android 上真实拉起 Intent |
| `device` | `info` | 型号 / SDK / 屏幕 |
| `require` | `require(relPath)` | 包内任意文件；PC 侧额外放行 Node 内置模块 |

### 3.2 PC 侧（Node 引擎）额外

| 对象 | 方法 |
|---|---|
| `ui` | `selector(sel)`(链式 `findOne/findAll/exists/click`) `findOne` `findAll` `exists` `click` `longClick` `setText` `scroll` |
| `input` | `tap` `swipe` `key` `type` `gesture` |
| `screen` | `capture` `findColor` `findImage` |
| `threads` | `start(fn)` |
| `events` | `on(name, fn)` `observe()` |
| `floaty` | `show(opts)` `close()` |
| `engines` | `execScript(path, opts)` |

> PC 侧这些是虚拟设备/虚拟控件树实现（原型）。Android 侧由 AccessibilityService 与
> MediaProjection 真实支撑（见 doc 05）。

---

## 4. 桥协议（脚本 ↔ 宿主）

PC 侧同步 RPC：prelude 里每个全局方法最终都调到 `bridge.call(api, args)`。
需要真实网络/Shell 的操作（`net.*` / `crawler.*` / `capture.*` / `shell.exec`）通过
`execFileSync(python, netcli.py)` 把 `{op, args, ctx}` 发给宿主，回来一行 JSON：

```json
{ "ok": true, "result": { … } }
{ "ok": false, "error": { "code": "E_NETWORK", "message": "…" } }
```

约束：`timeout: 0`（不限时）、`maxBuffer: 512MB`（不截断）。

Android 侧同一语义：`__native.call(name, argsJson)` 由 Kotlin `Bridge` 处理，
返回 JSON 字符串，prelude 里 `JSON.parse` 成对象。

**未知 API 一律 `E_UNKNOWN_API`**，不静默成功。

---

## 5. 生命周期钩子

```json
{ "hooks": { "onStop": "hooks/onStop.js", "onError": "hooks/onError.js" } }
```

- `onStop`：`SIGTERM` / `$sb.stop()` / 正常结束时调用（之后刷盘日志）
- `onError`：未捕获异常 / promise rejection 时调用，接收 `__seltranPayload = {message, name}`

```javascript
// hooks/onStop.js
console.log('stopping, flushing…')
files.write('out/lastRun.txt', new Date().toISOString())
```

---

## 6. 超时与停止

| 场景 | 行为 |
|---|---|
| `limits.timeoutMs = 0`（默认） | **不限时**，跑到脚本自己结束 |
| 指定 `timeoutMs` / `--timeout` | 到点 `SIGTERM` 进程组 → 2s 后 `SIGKILL` 兜底，`state=TIMEOUT, code=124` |
| `seltranbox stop <runId>` | `SIGTERM` → 等 `--grace` 秒 → `SIGKILL`，`state=STOPPED` |
| Android 侧 `timeoutMs > 0` | 单线程池 + `Future.get(timeout)`，超时标 `TIMEOUT` |

超时是**工程兜底**（防异常脚本把宿主挂死），不是能力限制。

---

## 7. 运行目录布局

```
.seltranbox/
├── runs/<runId>/
│   ├── pkg/                    解包后的脚本包
│   │   └── out/
│   ├── out/                    脚本产物（run() 返回值里的 out 全文来自这里）
│   ├── logs/run.log            结构化审计日志（一行一条 JSON）
│   ├── context.json
│   ├── state.json              kv / actions / apiCalls / nodes
│   └── process.json            pid / pgid / state / 时间戳
├── ai/<sessionId>/             AI 工具会话（scripts / out / ca）
├── netcli/<ts>-<rand>/         离线 net 命令的工作目录
├── schedules.json
└── ai/<sid>/out/capture.har    HAR 落盘（PC）
```

Android 侧：

```
filesDir/seltranbox/
├── packages/<id>/              脚本包源码目录
├── packages/<id>.sbox          打好的包
├── runs/<ts>/{pkg,out}/
├── out/                        工具动作的相对路径落点
├── capture.har
└── ca/{ca.pem,ca.key}
```

---

## 8. 审计日志

`logs/run.log` 一行一条 JSON，**不截断**：

```json
{"ts":"2026-12-08T13:55:00.123+08:00","runId":"…","level":"INFO","event":"lifecycle","state":"RUNNING"}
{"ts":"…","runId":"…","level":"INFO","event":"api","api":"net.http","args":{"url":"https://…"},"ok":true,"net":true}
{"ts":"…","runId":"…","level":"WARN","event":"api.rejected","api":"…","code":"E_…","message":"…"}
```

```bash
python cli.py logs <runId> --tail 50
python cli.py logs <runId> --level WARN
```

Android 侧脚本日志进 `stdout`（`run` 返回值里），工具调用结果直接回给模型。

---

## 9. 写脚本时最容易踩的三件事

1. **写文件前不用 mkdir**：`runDir/out` 与 `pkg/out` 在 `prepare()` 已建好，
   `files.write('out/a.txt', …)` 直接可用；Node 原生 `fs` 写 `process.env.SEL_RUN_DIR + '/out/x'` 也行。
2. **相对路径有两套基准**：`files.*` 相对 **包根**（`pkg/`），无前缀时写操作落 `runs/<runId>/out/`。
   绝对路径永远直达。
3. **`net.http` 默认不超时**：不想等给 `timeoutMs`；`verifySsl:false` 才能过自签证书。
