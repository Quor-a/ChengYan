# 04 · AI 工具与 MCP（v2.0）

## 1. 两套形态

| 形态 | 工具粒度 | 入口 |
|---|---|---|
| **PC / 服务端** | 55 个细粒度工具（`script.exec`、`http.request`、`capture.entries` …） | `cli.py ai` / MCP stdio / HTTP |
| **Android 端** | 1 个工具 `seltranbox`，动作走 `action` | `ToolCatalog` / `ToolDispatch` |

两者共享同一套能力语义与脚本包格式。

---

## 2. 55 个工具分组（PC）

### 脚本 / 固定脚本包（8）

| 工具 | 作用 |
|---|---|
| `script.exec` | 直接跑一段 JS（可用 `files` 多文件），自动打包执行，返回 stdout/state/产物全文 |
| `script.runPackage` | 跑一个已存在的 `.sbox` |
| `package.new` | 生成脚本包模板目录 |
| `package.pack` | 目录 → `.sbox`（签名可选、无体积上限） |
| `package.buildFromFiles` | **内存文件表 → `.sbox`**（AI 自写脚本包主入口） |
| `package.verify` / `package.info` / `package.unpack` | 校验 / 看清单 / 解包 |

### 运行实例（5）

`run.ps` `run.stop` `run.logs` `run.clean` `run.info`

### HTTP / WebSocket（6）

`http.request` `http.fetch` `http.check` `http.robots` `http.download` `ws.exchange`

### HTML / 爬虫（11）

`html.select` `html.extract` `html.links` `html.table` `html.text` `html.regex`
`crawler.fetch` `crawler.crawl` `crawler.export` `data.export` `tools.list`

### 抓包 / HAR（10，含 `har.entries`）

`capture.start` `capture.stop` `capture.status` `capture.entries` `capture.export`
`capture.clear` `capture.mitm` `capture.har` `har.summary` `har.entries`

### Shell / 文件 / 调度 / 元（15）

`shell.exec`
`files.read` `files.write` `files.list` `files.info` `files.delete` `files.mkdir` `files.copy` `files.move`
`schedule.add` `schedule.list` `schedule.remove` `schedule.enable`
`debug.status` `session.info`

---

## 3. 三种接入方式

### 3.1 MCP（stdio）

```bash
python runtime/cli.py ai serve
```

`mcp-config.example.json`：

```json
{
  "mcpServers": {
    "seltranbox": {
      "command": "python",
      "args": ["/abs/path/seltranbox/runtime/cli.py", "ai", "serve"]
    }
  }
}
```

支持方法：`initialize` `notifications/initialized` `ping` `tools/list` `tools/call`
`shutdown` `resources/list` `prompts/list`；支持 JSON-RPC batch。

**结果不截断** —— 抓包 HAR 与完整响应正文原样回给 Agent。

### 3.2 HTTP

```bash
python runtime/cli.py ai serve-http --bind 0.0.0.0:8765
```

```
GET  /health                      → {ok, name, version, tools, unrestricted}
GET  /tools?format=mcp|openai     → 工具定义
GET  /session?sessionId=…         → 会话信息
POST /invoke  {"name":"…","arguments":{…},"sessionId":"可选"}
POST /batch   {"calls":[{"name":…,"arguments":{…}}, …]}
POST /rpc     任意 MCP JSON-RPC 消息
```

无鉴权、无体积上限、`Access-Control-Allow-Origin: *`。

### 3.3 命令行

```bash
python cli.py ai tools
python cli.py ai schemas
python cli.py ai call http.request --args '{"url":"https://example.com"}'
python cli.py ai info
python cli.py ai test            # 跑 tests/
```

### 3.4 Python 内嵌

```python
import sys; sys.path.insert(0, "seltranbox/runtime")
from aitools import Session, call

s = Session()
r = call("script.exec", {
    "code": "console.log(net.get('https://example.com').status)",
    "timeoutMs": 60000,
}, s)
print(r["result"]["stdout"])
```

---

## 4. `session`：会话与工作目录

一次 Agent 任务 = 一个 `Session`（`AgentSession` 的别名）。它只负责「东西放哪」：

```python
s.dir          # .seltranbox/ai/<sessionId>
s.har_path     # <dir>/out/capture.har
s.ca_path      # <dir>/ca/ca.pem
s.resolve(p)   # 绝对路径原样；相对路径落 <dir>/out/
s.child_ctx()  # 派生上下文（只覆盖工程性参数，不做能力收紧）
s.as_dict()    # sessionId/workDir/openMode/unrestricted/capabilities/network/har/ca/toolCalls
```

多轮调用之间可以互相引用：这次 `http.request` 落的 HAR，下一次 `har.entries` 直接读到；
`capture.start` 起的代理，下一次 `capture.stop` 停掉。

---

## 5. `dispatch.call` 契约

```python
call(name, arguments, session) -> {"ok": True,  "result": …}
                              -> {"ok": False, "error": {"code": "…", "message": "…"}}
```

- **永不向 Agent 抛异常栈**，一律结构化
- 未知工具 → `E_UNKNOWN_TOOL`
- 长结果**不截断**（不设 500KB 上限）
- `additionalProperties: true`：工具层不拒绝任何额外参数，旧限制参数
  （`allowHosts` / `respectRobots` / `maxPages` / `redactHeaders`）传了也只是透传，不触发任何拒绝

批量：

```python
call_many([{"name": "session.info", "arguments": {}},
           {"name": "http.check",   "arguments": {"url": "https://x"}}], session)
```

---

## 6. Android 端：单工具 `seltranbox`

定义在 `com.seltran.net.SeltranBoxTools`，注册进 `ToolCatalog`（来源 `scriptbox`，属于
`BASE_SOURCES`，恒下发）与 `ToolDispatch`（IO 线程分发）。

动作表：

```
write pack unpack info list run exec
http fetch download
select extract links table text regex crawl export
capture.start capture.stop capture.status capture.entries capture.export capture.clear
capture.ca har.summary
shell files.read files.write files.list files.delete files.mkdir
status apis
```

示例（模型实际会这样调）：

```json
{ "action": "exec", "code": "console.log(net.get('https://example.com').status)" }

{ "action": "write", "id": "com.me.spider", "name": "我的爬虫",
  "files": { "main.js": "const r = net.get('https://a.com');\nfiles.write('out/a.html', r.body);" } }

{ "action": "run", "src": "com.me.spider", "timeoutMs": 0 }

{ "action": "crawl", "url": "https://a.com", "select": "h1", "depth": 2,
  "maxPages": 0, "out": "rows.jsonl" }

{ "action": "capture.start", "port": 0 }
```

约束：端侧引擎是 Rhino，**没有 Node 的 `fs` / `require('fs')`**；
文件请用 `files.*`，模块请用 `require('./lib/x')`（包内相对路径）。
`ui.*` / `input.*` / `screen.*` 在端侧由 Accessibility 与 MediaProjection 支撑（见 doc 05）。

---

## 7. 工具定义导出到别处

```python
from aitools import to_mcp, to_openai, to_android_tools, to_json
to_json("mcp")        # MCP tools/list JSON
to_json("openai")     # OpenAI function calling JSON
to_android_tools()    # [{name, description, parameters}] 精简版
```

`SPC`：`SERVER_NAME = "seltranbox"`、`SERVER_VERSION = "2.0.0"`、`TOOL_COUNT = 55`。
