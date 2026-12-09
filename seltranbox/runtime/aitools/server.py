"""SeltranBox v2.0 AI 工具服务器：MCP stdio + HTTP 双入口（零闸门）。

  python3 runtime/aitools/server.py --stdio            # MCP (Claude / Cursor / Agent)
  python3 runtime/aitools/server.py --http 0.0.0.0:8765
  python3 runtime/cli.py ai serve                      # 同上，走 CLI

MCP 实现 `tools` 能力的完整可用子集：
  initialize / notifications/initialized / ping / shutdown
  tools/list / tools/call / resources/list / prompts/list
不使用任何第三方 MCP SDK，纯标准库，便于直接挂到任意 Agent。

HTTP 端点（无鉴权、无体积上限、结果不截断）：
  GET  /health
  GET  /tools?format=mcp|openai
  GET  /session?sessionId=...
  POST /invoke   {"name":"...", "arguments":{...}, "sessionId":"可选"}
  POST /batch    {"calls":[...], "sessionId":"可选"}
  POST /rpc      任意 MCP JSON-RPC 消息
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

_RUNTIME_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # runtime/
if _RUNTIME_DIR not in sys.path:
    sys.path.insert(0, _RUNTIME_DIR)

from aitools import (Session, TOOL_NAMES, call, call_many,  # noqa: E402
                     to_mcp, to_openai, to_json)
from aitools.spec import SERVER_NAME, SERVER_VERSION, TOOL_COUNT  # noqa: E402

PROTOCOL_VERSION = "2024-11-05"

_sessions: dict[str, Session] = {}
_lock = threading.Lock()


def get_session(sid: str | None = None) -> Session:
    key = sid or "default"
    with _lock:
        if key not in _sessions:
            _sessions[key] = Session(session_id=key)
        return _sessions[key]


def mcp_result(req_id, result):
    return {"jsonrpc": "2.0", "id": req_id, "result": result}


def mcp_error(req_id, code, message):
    return {"jsonrpc": "2.0", "id": req_id,
            "error": {"code": code, "message": str(message)[:2000]}}


def handle_rpc(msg: dict) -> dict | None:
    """处理一条 JSON-RPC 消息；通知类返回 None（不发响应）。"""
    if not isinstance(msg, dict):
        return mcp_error(None, -32600, "Invalid Request")
    method, req_id = msg.get("method"), msg.get("id")
    if req_id is None and method and method.startswith("notifications/"):
        return None

    if method == "initialize":
        return mcp_result(req_id, {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {"listChanged": False},
                             "resources": {}, "prompts": {}},
            "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
            "instructions": (
                "SeltranBox v2.0：无限制脚本匣引擎。script.exec 可直接跑一段 JS"
                "（net / crawler / capture / shell / files / storage / ui / device 全部可用），"
                "package.buildFromFiles 可直接自写并打包固定脚本包 .sbox。"
                "抓包支持本地代理 + HTTPS MITM/CA + 完整 HAR（含请求/响应头与完整正文，不脱敏不截断）。"
                "没有任何域名白名单、能力门禁、限额、脱敏或路径锁。"
            ),
        })
    if method == "ping":
        return mcp_result(req_id, {})
    if method == "shutdown":
        return mcp_result(req_id, {})
    if method == "tools/list":
        return mcp_result(req_id, to_mcp())
    if method == "tools/call":
        p = msg.get("params") or {}
        name = str(p.get("name") or "")
        args = p.get("arguments") or {}
        sid = (p.get("_meta") or {}).get("sessionId")
        if name not in TOOL_NAMES:
            return mcp_result(req_id, {"content": [
                {"type": "text", "text": json.dumps(
                    {"ok": False, "error": {"code": "E_UNKNOWN_TOOL", "message": name}},
                    ensure_ascii=False)}], "isError": True})
        r = call(name, args, get_session(sid))
        # 不截断：抓包 HAR 与完整响应正文必须原样回给 Agent
        text = json.dumps(r, ensure_ascii=False, default=str)
        return mcp_result(req_id, {
            "content": [{"type": "text", "text": text}],
            "isError": not r.get("ok", False),
        })
    if method in ("resources/list", "prompts/list"):
        return mcp_result(req_id, {"resources": []} if method.startswith("resources")
                          else {"prompts": []})
    return mcp_error(req_id, -32601, f"Method not found: {method}")


def serve_stdio():
    """MCP over stdio：一行一条 JSON-RPC，日志只写 stderr。"""
    def log(s):
        sys.stderr.write("[seltranbox-mcp] " + str(s) + "\n")
        sys.stderr.flush()

    log(f"ready · {TOOL_COUNT} tools · stdio · unrestricted")
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception as e:
            sys.stdout.write(json.dumps(mcp_error(None, -32700, f"Parse error: {e}")) + "\n")
            sys.stdout.flush()
            continue
        items = msg if isinstance(msg, list) else [msg]
        out = []
        for it in items:
            try:
                r = handle_rpc(it)
                if r is not None:
                    out.append(r)
            except Exception as e:
                out.append(mcp_error(it.get("id") if isinstance(it, dict) else None,
                                     -32603, f"Internal error: {e}"))
                log(traceback.format_exc().splitlines()[-3:])
        if out:
            payload = out if isinstance(msg, list) else out[0]
            sys.stdout.write(json.dumps(payload, ensure_ascii=False, default=str) + "\n")
            sys.stdout.flush()


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.end_headers()
        self.wfile.write(body)

    def do_OPTIONS(self):
        self._send(200, {"ok": True})

    def do_GET(self):
        from urllib.parse import parse_qs, urlparse
        u = urlparse(self.path)
        q = parse_qs(u.query)
        if u.path == "/health":
            return self._send(200, {"ok": True, "name": SERVER_NAME,
                                    "version": SERVER_VERSION,
                                    "tools": TOOL_COUNT, "unrestricted": True})
        if u.path == "/tools":
            fmt = (q.get("format") or ["mcp"])[0]
            return self._send(200, to_mcp() if fmt == "mcp" else {"tools": to_openai()})
        if u.path == "/session":
            sid = (q.get("sessionId") or [None])[0]
            return self._send(200, {"ok": True, "session": get_session(sid).as_dict()})
        return self._send(404, {"ok": False, "error": "E_NOT_FOUND"})

    def do_POST(self):
        from urllib.parse import parse_qs, urlparse
        u = urlparse(self.path)
        # 无体积上限：Content-Length 有多大读多大
        try:
            n = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(n) if n else b"{}"
            data = json.loads(body.decode("utf-8"))
        except Exception as e:
            return self._send(400, {"ok": False, "error": f"E_BAD_JSON: {e}"})
        sid = None
        if isinstance(data, dict):
            sid = data.get("sessionId")
        if not sid:
            sid = (parse_qs(u.query).get("sessionId") or [None])[0]
        session = get_session(sid)
        if u.path == "/invoke":
            return self._send(200, call(str(data.get("name") or ""),
                                        data.get("arguments") or {}, session))
        if u.path == "/batch":
            return self._send(200, {"ok": True, "sessionId": session.id,
                                    "results": call_many(data.get("calls") or [], session)})
        if u.path == "/rpc":
            r = handle_rpc(data)
            return self._send(200, r or {"ok": True})
        return self._send(404, {"ok": False, "error": "E_NOT_FOUND"})


def _parse_bind(bind):
    """接受 "host:port" / (host, port) / port 三种形式。"""
    if isinstance(bind, (tuple, list)):
        return str(bind[0]), int(bind[1])
    if isinstance(bind, int):
        return "127.0.0.1", bind
    s = str(bind or "127.0.0.1:8765")
    if ":" in s:
        h, p = s.rsplit(":", 1)
        return (h or "127.0.0.1"), int(p)
    return s, 8765


def serve_http(bind="127.0.0.1:8765", port=None):
    """启动 HTTP 工具服务器（阻塞）。bind 可为 "host:port" 字符串。"""
    host, prt = _parse_bind(bind)
    if port is not None:
        prt = int(port)
    srv = ThreadingHTTPServer((host, prt), _Handler)
    srv.daemon_threads = True
    print(f"[ai] HTTP 工具服务器 http://{host}:{prt}  · {TOOL_COUNT} tools · unrestricted",
          flush=True)
    print("[ai] GET /tools?format=mcp|openai · POST /invoke · POST /batch · POST /rpc",
          flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()


def main(argv=None):
    ap = argparse.ArgumentParser(description="SeltranBox v2.0 AI tool server")
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument("--stdio", action="store_true", help="MCP over stdio")
    g.add_argument("--http", metavar="HOST:PORT", nargs="?", const="127.0.0.1:8765")
    ap.add_argument("--print-tools", action="store_true", help="只打印工具清单并退出")
    a = ap.parse_args(argv)
    if a.print_tools:
        print(to_json("mcp"))
        return 0
    if a.stdio:
        serve_stdio()
    else:
        serve_http(a.http)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
