# SeltranBox Runtime v2.0.0

无限制脚本匣引擎的宿主层。这个目录是**引擎本体**，不含任何 UI、不含任何授权/白名单/限额逻辑。

- **不存在「限制模式」**：不要试图找 `SELTRANBOX_RESTRICTED`、`AI_MODE`、`--allow-net` 之类的开关，它们已全部删除。
- `openmode.unrestricted()` 恒返回 `True`，`host_allowed()` 恒返回 `True`，`Policy.check_cap()` 与 `Budget.acquire()` 是空操作。
- 唯一保留的是**工程安全**（不是策略限制）：总超时可兜底防挂死、审计日志可回读、进程可优雅停止。

---

## 三分钟跑起来

```bash
cd seltranbox/runtime

# 1. 直接跑一段 JS（自动打包 → 运行 → 收集产物）
python cli.py exec --code "log('hello'); files.write('out/a.txt','ok'); net.http({url:'https://example.com'})"

# 2. 生成模板目录 → 自己填代码 → 打包 → 运行
python cli.py new ../mybox
python cli.py pack ../mybox -o ../mybox.sbox
python cli.py run ../mybox.sbox

# 3. 注册成 AI 工具（MCP stdio）
python cli.py ai serve
```

依赖只有 `requests` + 标准库（`pip install -r ../requirements.txt`）。签名用的是纯 Python Ed25519（`signing.py`），不需要额外安装 `cryptography`。

---

## 模块地图

| 文件 | 行数 | 职责 | 关键点 |
|---|---:|---|---|
| `seltranbox.py` | 428 | 宿主生命周期：prepare / start / run / stop、`Execution`、`run_package()` | `RUNTIME_VERSION="2.0.0"`；`prepare()` 必须建 `run_dir/out` 与 `pkg_dir/out`，否则脚本写产物 ENOENT |
| `openmode.py` | 92 | 零闸门常量层 | `unrestricted()` / `ALL_CAPS`(24 项) / `UNLIMITED` / `apply()` / `redact_enabled()` |
| `netservice.py` | 727 | HTTP、HAR 1.2、CSS 抽取、队列爬取、导出、抓包代理 | **`timeout_seconds()` 是唯一的超时换算入口**，见下方「超时陷阱」 |
| `capabilities.py` | 363 | Shell、WebSocket、`CertAuthority`（根 CA + 按 host 签叶子）、`MitmSession`（动态 MITM） | Shell `timeout_ms=0` 不限时、`max_output=0` 不截断 |
| `netcli.py` | 310 | Node 侧真实能力下沉的落地进程 | `dispatch(op, args, ctx)`；`start_proxy` 等端口 ready 最多 12s |
| `packer.py` | 259 | `.sbox` 打包/解包 | 签名完全可选；缺失签名自动降级 digest-only；`_safe_member` 防 zip 穿越 |
| `engines.py` | 74 | 引擎注册表 | 只认 `manifest.engine.lang`；`NodeEngine` 注册 `javascript`/`js` |
| `js/prelude.js` | 255 | 注入脚本体面的全局对象 | `console` + 简写 `log/warn/error` + `$sb/ui/input/screen/app/device/files/storage/net/crawler/capture/shell/threads/events/floaty/engines` 无条件注入 |
| `js/bridge.js` | 247 | `$sb.call()` → 宿主能力桥 | `NET_OPS` 集合转发到 `netcli`；`maxBuffer: 512MB`、`timeout: 0` |
| `apis.py` | 245 | PC 侧能力实现（文件、存储、屏幕占位、事件、线程） | 与 Android 侧同名同参 |
| `registry.py` | 190 | 运行实例表（跨进程可查 `ps`/`stop`） | Windows 用 `ctypes.windll.kernel32.OpenProcess` 判活；无 `os.killpg` 时退化单 pid |
| `scheduler.py` | 195 | 定时调度（cron 式） | `schedule add/list/remove/enable/daemon` |
| `signing.py` | 86 | Ed25519 纯 Python + HMAC | `generate_keypair(outdir)` |
| `debug_server.py` | 197 | PC 调试桥（浏览器端推送包体） | 已删除 32MiB 上传上限；`token_required=False` 默认放行 |
| `cli.py` | 422 | 命令行入口 | 15 个顶层命令，见下 |
| `aitools/spec.py` | 335 | **55 个 AI 工具**的 schema 定义 | `SERVER_VERSION="2.0.0"`、`additionalProperties: True`、`to_mcp/to_openai/to_android_tools` |
| `aitools/session.py` | 113 | `AgentSession`（`Session` 为别名） | 隔离每次调用的 `har_path` / `ca_path` / `packages_dir` |
| `aitools/dispatch.py` | 495 | 工具名 → 实际执行 | `call()` **永不抛异常**；`_script_exec` 支持多文件 `files` + `config` + `dryRun` |
| `aitools/server.py` | 260 | MCP stdio + HTTP | `initialize/ping/shutdown/tools/list/tools/call/resources/list/prompts/list`；结果不截断 |

`__pycache__` 可以随时删。

---

## CLI 全命令

顶层：`new` `pack` `verify` `info` `run` `exec` `keygen` `ps` `stop` `logs` `clean` `net` `ai` `schedule` `serve`

```
new DEST [--id ID] [--name NAME]          生成脚本包模板目录（DEST 是位置参数，不是 -o）
pack SRC -o OUT [--key K] [--privkey PEM]
verify PKG [--key K] [--pubkey PEM]       校验（无签名也通过）
info PKG                                  只读查看清单
run PKG [--config C] [--dry-run] [--timeout MS] [--key K] [--pubkey P]
exec [--code JS|--file JS] [--config C] [--timeout MS]
keygen --out DIR                          生成 Ed25519 密钥对
ps                                        列出运行实例
stop RUNID                                优雅停止一次运行
logs RUNID [--since T] [--level L] [--tail N]     runId 是必填位置参数
clean [--keep N]
```

`net` 子命令：

```
net check URL                             检查 URL（恒定放行，用于自检）
net fetch URL [-X METHOD] [-H "K: V" ...] [-d BODY] [--params JSON] [--out FILE] [--timeout MS]
net crawl URL [--select SEL] [--schema JSON|@file] [--max-pages N] [--depth N]
              [--link-pattern RE] [--same-host] [--delay MS] [--out FILE] [--format FMT]
net select (--html HTML | --url URL) --selector SEL [--mode text|attr|html|node]
           [--attr A] [--limit N] [--out FILE]
net har PATH [--limit N]                  查看 HAR 摘要（PATH 必填）
net capture [--port P] [--host H] [--mitm] [--out FILE]
```

抓包结果落在 `--out` 指定的 HAR 文件；`--mitm` 才会解密 HTTPS（客户端需信任 CA，CA 路径见 `capture` 输出）。

`ai` 子命令：

```
ai tools                         MCP tools/list（55 个）
ai schemas [--format ...]        OpenAI function calling / MCP / json
ai call NAME [--args JSON]       调用一个工具
ai serve                         MCP stdio 服务器
ai serve-http [--bind host:port] HTTP /invoke /batch 服务器
ai test                          运行验收测试
ai info                          会话信息
```

`schedule` 子命令：
```
schedule add PKG [--type once|daily|interval] [--at AT] [--every SEC] [--config C]
schedule list | remove ID | enable ID | daemon
```

`serve [--bind host:port]`：PC 调试桥（默认 `127.0.0.1:8787`）

> CLI 里 `serve` 内部已起守护线程，命令末尾用 `while True: sleep(1)` 保活，**不要**再调一次 `serve_forever`（会打两遍）。

---

## 超时陷阱（改这块代码前必读）

`openmode.UNLIMITED` 里 `timeoutMs` / `requestTimeoutMs` 是 `2 ** 62`（约 1.4 亿年）。这个值**不能**直接除 1000 喂给 `requests` 或 `socket.settimeout()`：

```
OverflowError: timestamp out of range for platform time_t        # Windows 必崩
```

**唯一正确做法**是走 `netservice.timeout_seconds()`：

```python
def timeout_seconds(ms, *, default=120_000.0):
    v = float(ms if ms is not None else default) / 1000.0
    if v <= 0 or v > 86400 * 365:
        return None      # None = 真正不限时
    return v
```

已接入三处：`NetClient.request`、`CaptureProxy`、`MitmSession`；`capabilities.ws_exchange` 用 `timeout=None`。
新增任何网络调用都必须走这个函数，别再自己算。回归测试：`tests/test_seltranbox.py::test_02_http_full_response_default_timeout`。

---

## 脚本包约定（PC 与 Android 同源）

```
pkg.sbox            ← ZIP
├── manifest.json   ← 必需
├── main.js         ← manifest.main 指定，默认 main.js
└── ...             ← 任意其他文件，脚本内可直接读
```

- manifest 只校验两件事：**是 JSON 对象** + **入口文件存在**。名称、版本、权限、限额字段全部可选、全部不生效。
- `manifest.engine.lang` 决定用哪个引擎（`javascript`/`js` → `NodeEngine`）。没有其他门禁。
- 签名可选。有 HMAC/Ed25519 就验，没有就只算 digest。
- 同一个包在 Android 上由 Rhino 跑，API 名、参数、返回结构、HAR 结构全部一致。

详细规范见 `../docs/01_脚本包规范.md`，全局 API 见 `../docs/02_运行时与全局API.md`。

---

## 测试

```bash
cd seltranbox/runtime
python -m unittest discover -s tests -p "test_*.py"
```

当前 **25 例全过**（约 3.4s），覆盖：零闸门、默认超时回归、完整 HAR 不脱敏不截断、CSS + schema 抽取、队列爬取 + 四种导出、Shell 完整输出、3MiB 无签名打包、宿主生命周期、Node 端到端、本地抓包代理 → HAR、CA 签发、55 工具静态完整性（每个声明的工具在 `dispatch` 源码里都有分支）、MCP RPC、bind 解析。

`ai test` 与上面等价。
