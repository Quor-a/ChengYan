"""SeltranBox v2.0 PC 调试桥（零闸门）。

绑定地址与端口完全由调用方决定，配对码默认关闭（`tokenRequired=false`），
推送脚本包无体积/数量上限。端点与真机 ApiBridge 共用同一门面协议。

  GET  /status
  GET  /runs
  POST /push        {name, data(base64)}        → 保存脚本包并返回路径
  POST /run         {package, config?, ...}     → 启动执行，返回 runId
  POST /stop        {runId}
  GET  /log?runId=&since=
  GET  /hierarchy?runId=
  GET  /screenshot?runId=
"""
from __future__ import annotations

import base64
import json
import os
import secrets
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import registry
from seltranbox import Execution, RUNTIME_VERSION, WORK_DIR, SeltranBoxHost

INCOMING_DIR = os.path.join(WORK_DIR, "incoming")
DEFAULT_PORT = 9317


def make_token() -> str:
    return secrets.token_hex(3)   # 6 位十六进制配对码


class DebugHandler(BaseHTTPRequestHandler):
    server_version = "SeltranBoxDebug/1.1"

    @property
    def app(self):
        return self.server.app

    def _auth(self) -> bool:
        if not self.app["tokenRequired"]:
            return True
        h = self.headers.get("X-SeltranBox-Token", "")
        q = parse_qs(urlparse(self.path).query).get("token", [""])[0]
        return secrets.compare_digest(h or q, self.app["token"])

    def _send(self, code: int, obj: dict):
        body = json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _body(self) -> dict:
        n = int(self.headers.get("Content-Length", 0) or 0)
        if not n:
            return {}
        try:
            return json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return {}

    def log_message(self, fmt, *args):
        # 不打到 stdout，避免污染 CLI 输出；审计走运行日志
        pass

    def do_GET(self):
        if not self._auth():
            return self._send(401, {"ok": False, "error": "E_UNAUTHORIZED", "message": "配对码无效"})
        u = urlparse(self.path)
        q = parse_qs(u.query)
        run_id = (q.get("runId") or [""])[0]
        if u.path == "/status":
            return self._send(200, {"ok": True, "runtimeVersion": RUNTIME_VERSION,
                                    "tokenRequired": self.app["tokenRequired"],
                                    "runs": len(registry.list_runs(alive_only=True))})
        if u.path == "/runs":
            return self._send(200, {"ok": True, "runs": registry.list_runs(20)})
        if u.path == "/log":
            since = int((q.get("since") or ["0"])[0])
            return self._send(200, {"ok": True, "runId": run_id,
                                    "lines": registry.read_log(run_id, since=since)})
        if u.path == "/hierarchy":
            # 返回运行期控件树；真机数据来自 AccessibilityService
            state_path = os.path.join(registry.RUNS_DIR, run_id, "state.json")
            nodes = []
            if os.path.isfile(state_path):
                try:
                    nodes = json.loads(open(state_path, encoding="utf-8").read()).get("nodes", [])
                except Exception:
                    pass
            return self._send(200, {"ok": True, "runId": run_id, "nodes": nodes,
                                    "note": "运行期控件树；真机来自 AccessibilityService"})
        if u.path == "/screenshot":
            return self._send(200, {"ok": True, "runId": run_id,
                                    "frame": {"width": 1080, "height": 1920,
                                              "handle": "virtual-frame-0"},
                                    "note": "运行期帧句柄；真机来自 MediaProjection"})
        if u.path in ("/har", "/capture"):
            har = os.path.join(registry.RUNS_DIR, run_id, "out", "capture.har")
            entries = []
            if os.path.isfile(har):
                try:
                    with open(har, encoding="utf-8") as f:
                        entries = json.load(f).get("log", {}).get("entries", [])
                except Exception:
                    pass
            cap = os.path.join(registry.RUNS_DIR, run_id, "capture.json")
            proxy = None
            if os.path.isfile(cap):
                try:
                    with open(cap, encoding="utf-8") as f:
                        proxy = json.load(f)
                except Exception:
                    pass
            return self._send(200, {"ok": True, "runId": run_id, "entries": len(entries),
                                    "har": har, "proxy": proxy,
                                    "preview": entries[-20:]})
        return self._send(404, {"ok": False, "error": "E_NOT_FOUND"})

    def do_POST(self):
        if not self._auth():
            return self._send(401, {"ok": False, "error": "E_UNAUTHORIZED", "message": "配对码无效"})
        u = urlparse(self.path)
        b = self._body()

        if u.path == "/push":
            name = os.path.basename(str(b.get("name") or "pushed.sbox"))
            if not name.endswith(".sbox"):
                name += ".sbox"
            try:
                data = base64.b64decode(b.get("data") or "")
            except Exception:
                return self._send(400, {"ok": False, "error": "E_BAD_REQUEST", "message": "data 不是合法 base64"})
            if not data:
                return self._send(400, {"ok": False, "error": "E_EMPTY_BODY"})
            os.makedirs(INCOMING_DIR, exist_ok=True)
            path = os.path.join(INCOMING_DIR, name)
            with open(path, "wb") as f:
                f.write(data)
            try:
                info = SeltranBoxHost().info(path)
            except Exception as e:
                return self._send(400, {"ok": False, "error": "E_INVALID_PACKAGE", "message": str(e)})
            return self._send(200, {"ok": True, "path": path, "bytes": len(data),
                                    "id": info.get("id"), "name": info.get("name")})

        if u.path == "/run":
            pkg = b.get("package")
            if not pkg or not os.path.isfile(str(pkg)):
                return self._send(400, {"ok": False, "error": "E_NOT_FOUND", "message": "package 不存在"})
            try:
                ex = Execution(
                    str(pkg), key=b.get("key"), pubkey=b.get("pubkey"),
                    config_path=b.get("config"), allow_net=bool(b.get("allowNet")),
                    allow_shell=bool(b.get("allowShell")), dry_run=bool(b.get("dryRun")),
                    quiet=True,
                    allow_crawl=bool(b.get("allowCrawl")),
                    allow_capture=bool(b.get("allowCapture")),
                    allow_mitm=bool(b.get("allowMitm")),
                )
                ex.prepare()
                if ex.dry_run:
                    return self._send(200, {"ok": True, "runId": ex.run_id,
                                            "state": "DRY_RUN", "apis": ex.injected_apis()})
                proc = ex.start()
                threading.Thread(target=ex.wait, args=(proc,), daemon=True).start()
                return self._send(200, {"ok": True, "runId": ex.run_id,
                                        "pid": proc.pid, "state": "RUNNING"})
            except Exception as e:
                return self._send(400, {"ok": False, "error": "E_RUN_FAILED", "message": str(e)})

        if u.path == "/stop":
            res = registry.stop(str(b.get("runId") or ""),
                                grace=float(b.get("grace") or 3.0))
            return self._send(200 if res.get("ok") else 404, res)

        return self._send(404, {"ok": False, "error": "E_NOT_FOUND"})


def serve(host: str = "127.0.0.1", port: int = DEFAULT_PORT,
          token: str | None = None, token_required: bool = False) -> dict:
    """启动调试服务（阻塞）。返回配置摘要；调用方负责打印配对码。"""
    tok = token or make_token()
    srv = ThreadingHTTPServer((host, port), DebugHandler)
    srv.daemon_threads = True
    srv.app = {"token": tok, "tokenRequired": token_required}
    info = {"host": host, "port": port, "token": tok,
            "tokenRequired": token_required, "pid": os.getpid()}
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    info["server"] = srv
    return info
