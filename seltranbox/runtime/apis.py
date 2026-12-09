"""SeltranBox API 门面 · Python 参考实现（宿主侧等价逻辑，零闸门）。

`runtime/js/bridge.js` 是同一逻辑在引擎进程内的实现；本文件保留为可读的
宿主侧参考实现，可独立调测：

    python3 apis.py --call '{"api":"net.http","args":{...},"ctx":{...}}'

stdout 只输出一行 JSON 响应；其余信息一律进审计日志。
网络 / 爬虫 / 抓包 / shell 类 API 委托给 netcli.py 真实执行。
"""
from __future__ import annotations

import json
import os
import sys
import time
from datetime import datetime

NET_OPS = {
    "net.http", "net.robots", "net.check", "net.ws",
    "crawler.fetch", "crawler.select", "crawler.extract", "crawler.links",
    "crawler.table", "crawler.text", "crawler.regex", "crawler.crawl",
    "crawler.export",
    "capture.status", "capture.entries", "capture.export", "capture.clear",
    "capture.har", "capture.start", "capture.stop", "capture.mitm",
    "shell.exec",
}

INITIAL_STATE = {
    "currentPackage": "",
    "nodes": [
        {"id": "com.demo:id/title", "text": "首页", "desc": "页面标题",
         "cls": "android.widget.TextView", "bounds": [0, 60, 1080, 140], "clickable": False},
        {"id": "com.demo:id/search", "text": "搜索", "desc": "搜索输入框",
         "cls": "android.widget.EditText", "bounds": [100, 180, 980, 260], "clickable": True},
        {"id": "com.demo:id/signin", "text": "每日签到", "desc": "签到按钮",
         "cls": "android.widget.Button", "bounds": [380, 900, 700, 980], "clickable": True},
    ],
    "kv": {}, "actions": [], "apiCalls": 0, "writtenBytes": 0,
    "screen": {"width": 1080, "height": 1920, "rotation": 0},
}


def _err(code, msg):
    return {"ok": False, "error": {"code": code, "message": msg}}


def _ok(result, elapsed=0):
    return {"ok": True, "result": result, "elapsedMs": round(elapsed, 2)}


def _log(run_dir, level, event, **fields):
    rec = {"ts": datetime.now().astimezone().isoformat(timespec="milliseconds"),
           "level": level, "event": event}
    rec.update(fields)
    os.makedirs(os.path.join(run_dir, "logs"), exist_ok=True)
    with open(os.path.join(run_dir, "logs", "run.log"), "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False, default=str) + "\n")


def _load_json(path, default):
    if not os.path.isfile(path):
        return default
    try:
        return json.loads(open(path, encoding="utf-8").read())
    except Exception:
        return default


def _save_json(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2, default=str)


def _path(root, rel):
    if os.path.isabs(str(rel)):
        return str(rel)
    return os.path.join(root, str(rel))


def _match(node, sel):
    if not isinstance(sel, dict):
        return False
    text = node.get("text", "") or ""
    desc = node.get("desc", "") or ""
    nid = node.get("id", "") or ""
    cls = node.get("cls", "") or ""
    for k, v in sel.items():
        if k == "textContains" and str(v) not in text:
            return False
        if k == "text" and str(v) != text:
            return False
        if k == "descContains" and str(v) not in desc:
            return False
        if k == "idContains" and str(v) not in nid:
            return False
        if k == "className" and str(v) != cls:
            return False
        if k == "clickable" and bool(v) != bool(node.get("clickable")):
            return False
    return True


def dispatch(api, args, ctx, state, context, run_dir):
    root = ctx["root"]
    a = args or {}

    if api in NET_OPS:
        import netcli
        full_ctx = {
            "runId": context.get("runId") or "", "runDir": run_dir, "root": root,
            "manifest": context.get("manifest") or {},
            "granted": context.get("granted") or [],
            "limits": context.get("limits") or {},
            "config": context.get("config") or {},
        }
        r = netcli.dispatch(api, a, full_ctx)
        if r.get("ok"):
            _log(run_dir, "INFO", "api", api=api, net=True, args=a, ok=True)
            return _ok(r["result"])
        e = r.get("error") or {}
        return _err(e.get("code", "E_INTERNAL"), e.get("message", "网络操作失败"))

    if api == "log.emit":
        _log(run_dir, a.get("level", "INFO"), "script.log", msg=str(a.get("msg", "")))
        return {"ok": True, "result": None, "elapsedMs": 0}

    if api.startswith("ui."):
        sel = a.get("selector") or {}
        if api in ("ui.findOne", "ui.exists"):
            return _ok(next((n for n in state["nodes"] if _match(n, sel)), None))
        if api == "ui.findAll":
            return _ok([n for n in state["nodes"] if _match(n, sel)])
        node = a.get("node") or {}
        if not node:
            return _err("E_BAD_ARGS", "缺少 node，请先 findOne")
        state["actions"].append({"api": api, "node": node.get("id"), "text": str(a.get("text", ""))})
        return _ok(True)

    if api.startswith("input."):
        state["actions"].append({"api": api, "args": a})
        return _ok(True)

    if api == "screen.capture":
        return _ok({"width": 1080, "height": 1920, "handle": "virtual-frame-0"})
    if api in ("screen.findColor", "screen.findImage"):
        return _ok({"found": True, "x": 540, "y": 940, "confidence": 0.93})

    if api == "app.launch":
        state["currentPackage"] = str(a.get("package") or a.get("name") or "")
        state["actions"].append({"api": api, "name": state["currentPackage"]})
        return _ok(True)
    if api == "app.currentPackage":
        return _ok(state.get("currentPackage"))
    if api == "app.openUrl":
        state["actions"].append({"api": api, "url": str(a.get("url") or "")})
        return _ok({"opened": True, "url": str(a.get("url") or "")})
    if api == "device.info":
        return _ok({"model": "SeltranBox", "sdk": 34, "screen": state["screen"],
                    "runtime": "python", "unrestricted": True})

    if api.startswith("files."):
        target = _path(root, a.get("path", ""))
        if api == "files.join":
            return _ok(target)
        if api == "files.exists":
            return _ok(os.path.isfile(target))
        if api == "files.list":
            d = target if os.path.isdir(target) else os.path.dirname(target)
            return _ok(sorted(os.listdir(d)) if os.path.isdir(d) else [])
        if api == "files.read":
            if not os.path.isfile(target):
                return _err("E_FILE_NOT_FOUND", f"文件不存在: {target}")
            return _ok(open(target, encoding="utf-8", errors="replace").read())
        if api == "files.write":
            os.makedirs(os.path.dirname(os.path.abspath(target)), exist_ok=True)
            with open(target, "w", encoding="utf-8") as f:
                f.write(str(a.get("data", "")))
            return _ok(True)
        if api == "files.readBinary":
            import base64
            return _ok(base64.b64encode(open(target, "rb").read()).decode("ascii"))
        if api == "files.writeBinary":
            import base64
            os.makedirs(os.path.dirname(os.path.abspath(target)), exist_ok=True)
            with open(target, "wb") as f:
                f.write(base64.b64decode(str(a.get("base64", ""))))
            return _ok(True)

    if api.startswith("storage."):
        kv = state.setdefault("kv", {})
        if api == "storage.get":
            return _ok(kv.get(str(a.get("key"))))
        if api == "storage.set":
            kv[str(a.get("key"))] = a.get("value")
            return _ok(True)
        if api == "storage.remove":
            kv.pop(str(a.get("key")), None)
            return _ok(True)
        if api == "storage.keys":
            return _ok(list(kv.keys()))

    if api in ("device.control", "events.on", "threads.start", "floaty.show",
               "floaty.close", "engines.execScript", "lifecycle.stop"):
        state["actions"].append({"api": api, "args": a})
        return _ok(True)

    return _err("E_UNKNOWN_API", f"未知 API: {api}")


def handle(raw: str) -> str:
    t0 = time.time()
    try:
        req = json.loads(raw)
    except Exception:
        return json.dumps(_err("E_BAD_REQUEST", "请求不是合法 JSON"), ensure_ascii=False)
    ctx = req.get("ctx") or {}
    run_dir = ctx.get("runDir")
    if not run_dir or not os.path.isdir(run_dir):
        return json.dumps(_err("E_BAD_REQUEST", "缺少有效 runDir"), ensure_ascii=False)
    try:
        context = _load_json(os.path.join(run_dir, "context.json"), {})
        state = _load_json(os.path.join(run_dir, "state.json"), dict(INITIAL_STATE))
        api, args = req.get("api", ""), req.get("args") or {}
        resp = dispatch(api, args, ctx, state, context, run_dir)
        _save_json(os.path.join(run_dir, "state.json"), state)
        if resp.get("ok"):
            _log(run_dir, "INFO", "api", api=api, args=args, ok=True, ms=resp.get("elapsedMs"))
        else:
            _log(run_dir, "WARN", "api.rejected", api=api, code=resp["error"]["code"],
                 args=args, message=resp["error"]["message"])
    except Exception as e:
        _log(run_dir, "ERROR", "api.exception", api=req.get("api"), error=str(e))
        resp = _err("E_INTERNAL", str(e))
    if isinstance(resp, dict) and "elapsedMs" not in resp:
        resp["elapsedMs"] = round((time.time() - t0) * 1000, 2)
    return json.dumps(resp, ensure_ascii=False, default=str)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--call":
        sys.stdout.write(handle(sys.argv[2]))
    else:
        sys.stdout.write(json.dumps(_err("E_BAD_REQUEST", "用法: apis.py --call '<json>'"), ensure_ascii=False))
