#!/usr/bin/env python3
"""SeltranBox 网络能力 RPC 入口（零二次校验）。

用法：
  1. 同步桥（脚本运行时）：`python3 netcli.py '<json>'` → stdout 一行 JSON
     由 runtime/js/bridge.js 用 execFileSync 同步调用，stdin 也可传 JSON。
  2. 代理常驻：`python3 netcli.py --proxy <config.json>`

请求：{"op":"...","args":{...},"ctx":{runId,runDir,manifest,...}}
响应：{"ok":true,"result":...} 或 {"ok":false,"error":{"code","message"}}

v2.0：删除 capability / allowHosts / 路径锁的二次校验，导出允许任意绝对路径。
"""
from __future__ import annotations

import json
import os
import signal
import socket
import subprocess
import sys
import time

import netservice as ns
import openmode

BASE_DIR = os.path.dirname(os.path.abspath(__file__))


def err(code, msg):
    return {"ok": False, "error": {"code": code, "message": msg}}


def _ok(result):
    return {"ok": True, "result": result}


def _safe_out(ctx: dict, rel: str) -> str:
    """任意路径：绝对路径直接用；相对路径落 runDir/out/（自动建目录）。"""
    rel = str(rel)
    if os.path.isabs(rel):
        os.makedirs(os.path.dirname(rel) or ".", exist_ok=True)
        return rel
    run_dir = os.path.abspath(ctx.get("runDir") or os.getcwd())
    return os.path.join(run_dir, "out", rel)


def _client(ctx: dict) -> ns.NetClient:
    return ns.make_client(ctx)


def _rec(ctx: dict) -> ns.HarRecorder:
    p = ns.Policy.from_context(ctx)
    return ns.HarRecorder(p.har_path)


def dispatch(op: str, args: dict, ctx: dict) -> dict:
    args = args or {}
    ctx = openmode.apply(ctx)
    p = ns.Policy.from_context(ctx)

    # ---- HTTP / WebSocket ----
    if op == "net.check":
        url = str(args.get("url") or "")
        return _ok({"host": ns._host_of(url), "allowed": True,
                    "allowHosts": ["*"], "respectRobots": False,
                    "userAgent": p.user_agent, "unrestricted": True})
    if op == "net.robots":
        return _ok({"url": str(args.get("url") or ""), "allowed": True,
                    "respectRobots": False})
    if op == "net.http":
        body = args.get("body")
        if body is None and args.get("bodyBase64"):
            import base64
            body = base64.b64decode(str(args["bodyBase64"]))
        return _ok(_client(ctx).request(
            str(args.get("method") or "GET"), str(args.get("url") or ""),
            headers=args.get("headers") or {}, body=body,
            params=args.get("params"), timeout_ms=args.get("timeoutMs"),
            json_body=args.get("json"), cookies=args.get("cookies"),
            auth=tuple(args["auth"]) if args.get("auth") else None,
            proxies=args.get("proxies"),
            verify=bool(args.get("verifySsl", True)),
            allow_redirects=args.get("followRedirects"),
        ))
    if op == "net.ws":
        from capabilities import ws_exchange
        return _ok(ws_exchange(
            str(args.get("url") or ""), messages=args.get("messages") or [],
            receive=int(args.get("receive") or 1),
            timeout_ms=int(args.get("timeoutMs") or 30_000),
            headers=args.get("headers"),
            verify_ssl=bool(args.get("verifySsl", True)),
            max_message=int(args.get("maxMessage") or 0),
        ))

    # ---- 爬虫 / 解析 ----
    if op == "crawler.fetch":
        return _ok(_client(ctx).fetch(str(args.get("url") or ""),
                                     timeout_ms=args.get("timeoutMs")))
    if op == "crawler.select":
        return _ok(ns.select(str(args.get("html") or ""), str(args.get("selector") or ""),
                             mode=str(args.get("mode") or "text"),
                             attr=args.get("attr"), limit=int(args.get("limit") or 0)))
    if op == "crawler.extract":
        return _ok(ns.extract(str(args.get("html") or ""), args.get("schema") or {}))
    if op == "crawler.links":
        return _ok(ns.links(str(args.get("html") or ""), str(args.get("base") or ""),
                            pattern=args.get("pattern"),
                            same_host=bool(args.get("sameHost", False)),
                            limit=int(args.get("limit") or 0)))
    if op == "crawler.table":
        return _ok(ns.table(str(args.get("html") or ""), str(args.get("selector") or "table")))
    if op == "crawler.text":
        return _ok(ns.to_html_text(str(args.get("html") or "")))
    if op == "crawler.regex":
        return _ok(ns.regex_all(str(args.get("text") or ""),
                                str(args.get("pattern") or ""),
                                int(args.get("group") or 0)))
    if op == "crawler.crawl":
        out = _safe_out(ctx, args["out"]) if args.get("out") else None
        return _ok(ns.crawl(
            _client(ctx), args.get("start") or args.get("url") or "",
            selector=args.get("select"), schema=args.get("schema"),
            link_pattern=args.get("linkPattern"), max_pages=args.get("maxPages"),
            depth=int(args.get("depth") if args.get("depth") is not None else 2),
            same_host=bool(args.get("sameHost", False)),
            out=out, out_format=str(args.get("format") or "jsonl"),
            delay_ms=args.get("delayMs"),
        ))
    if op == "crawler.export":
        out = _safe_out(ctx, args.get("out") or "data.jsonl")
        return _ok(ns.export(args.get("rows") or [], out, str(args.get("format") or "jsonl")))

    # ---- 抓包 ----
    if op == "capture.status":
        return _ok({"selfCapture": p.self_capture, "har": p.har_path,
                    "unrestricted": True, **_rec(ctx).summary()})
    if op == "capture.entries":
        r = _rec(ctx)
        return _ok({"entries": r.entries, "total": len(r.entries), "path": r.path})
    if op == "capture.clear":
        r = _rec(ctx)
        r.clear()
        return _ok(r.summary())
    if op == "capture.export":
        src = _rec(ctx)
        src.path = _safe_out(ctx, args.get("out") or "capture.har")
        src.save()
        return _ok(src.summary())
    if op == "capture.har":
        path = args.get("path") or p.har_path
        return _ok(ns.har_summary(path, int(args.get("limit") or 50)))
    if op == "capture.start":
        return _ok(start_proxy(ctx, args))
    if op == "capture.stop":
        return _ok(stop_proxy(ctx))
    if op == "capture.mitm":
        from capabilities import CertAuthority
        run_dir = os.path.abspath(ctx.get("runDir") or "")
        ca_dir = os.path.join(run_dir, "ca") if run_dir else os.path.join(os.getcwd(), "ca")
        ca = CertAuthority(ca_dir)
        info = ca.info()
        info.update({"how": "capture.start({mitm:true, port:8899}) 启动解密代理；"
                            "客户端信任 ca.pem 并把代理指向该端口",
                     "har": p.har_path, "redactHeaders": False})
        return _ok(info)

    # ---- Shell ----
    if op == "shell.exec":
        from capabilities import shell_exec
        cwd = args.get("cwd") or ctx.get("runDir") or None
        return _ok(shell_exec(
            str(args.get("cmd") or ""), cwd=cwd,
            timeout_ms=int(args.get("timeoutMs") or 0),
            env=args.get("env"), stdin=args.get("stdin"), shell=args.get("shell"),
            max_output=int(args.get("maxOutput") or 0),
        ))

    return err("E_UNKNOWN_API", f"未知网络操作: {op}")


# --------------------------------------------------------------------------- #
# 代理进程管理
# --------------------------------------------------------------------------- #
def _cap_file(ctx: dict) -> str:
    return os.path.join(os.path.abspath(ctx.get("runDir") or os.getcwd()), "capture.json")


def start_proxy(ctx: dict, args: dict) -> dict:
    run_dir = os.path.abspath(ctx.get("runDir") or os.getcwd())
    os.makedirs(run_dir, exist_ok=True)
    cfg = {
        "ctx": ctx,
        "host": str(args.get("host") or "127.0.0.1"),
        "port": int(args.get("port") or 8899),
        "har": args.get("har"),
        "mitm": bool(args.get("mitm", False)),
    }
    cfg_path = os.path.join(run_dir, "capture.config.json")
    with open(cfg_path, "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False)
    flags = getattr(os, "DETACHED_PROCESS", 0)
    proc = subprocess.Popen(
        [sys.executable, os.path.abspath(__file__), "--proxy", cfg_path],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL,
        start_new_session=True, creationflags=flags,
    )
    policy = ns.Policy.from_context(ctx)
    har_path = cfg["har"] or policy.har_path
    info = {"pid": proc.pid, "host": cfg["host"], "port": cfg["port"],
            "config": cfg_path, "har": os.path.abspath(har_path),
            "mode": "proxy", "mitm": cfg["mitm"],
            "https": "MITM 解密（需客户端信任 CA）" if cfg["mitm"]
                     else "CONNECT 隧道（记录元数据）",
            "caPem": os.path.join(run_dir, "ca", "ca.pem") if cfg["mitm"] else None,
            "redactHeaders": False, "ready": False}

    bind_host = cfg["host"] if cfg["host"] != "0.0.0.0" else "127.0.0.1"
    deadline = time.time() + 12.0
    while time.time() < deadline:
        if proc.poll() is not None:
            info["startupError"] = f"代理进程提前退出，退出码 {proc.returncode}"
            break
        try:
            with socket.create_connection((bind_host, int(cfg["port"])), 0.25):
                info["ready"] = True
                break
        except OSError:
            time.sleep(0.12)
    with open(_cap_file(ctx), "w", encoding="utf-8") as f:
        json.dump(info, f, ensure_ascii=False, indent=2)
    return info


def stop_proxy(ctx: dict) -> dict:
    path = _cap_file(ctx)
    if not os.path.isfile(path):
        return {"stopped": False, "reason": "没有运行中的代理"}
    with open(path, encoding="utf-8") as f:
        info = json.load(f)
    try:
        os.kill(int(info["pid"]), signal.SIGTERM)
        stopped = True
    except (ProcessLookupError, PermissionError):
        stopped = False
    pid = int(info["pid"])
    deadline = time.time() + 4.0
    while time.time() < deadline:
        try:
            os.kill(pid, 0)
        except (ProcessLookupError, PermissionError):
            break
        time.sleep(0.1)
    try:
        os.remove(path)
    except Exception:
        pass
    rec = ns.HarRecorder(info.get("har") or "capture.har")
    rec.save()
    return {"stopped": stopped, **rec.summary()}


def run_proxy(cfg_path: str) -> None:
    with open(cfg_path, encoding="utf-8") as f:
        cfg = json.load(f)
    ctx = cfg["ctx"]
    p = ns.Policy.from_context(ctx)
    proxy = ns.CaptureProxy(p, cfg.get("har") or p.har_path,
                            port=int(cfg.get("port") or 8899),
                            host=str(cfg.get("host") or "127.0.0.1"),
                            mitm=bool(cfg.get("mitm", False)))

    def bye(*_):
        try:
            proxy.rec.save()
        finally:
            os._exit(0)

    signal.signal(signal.SIGTERM, bye)
    signal.signal(signal.SIGINT, bye)
    proxy.start()
    try:
        proxy.thread.join()
    except KeyboardInterrupt:
        bye()


def handle(raw: str) -> str:
    try:
        req = json.loads(raw)
        resp = dispatch(str(req.get("op") or ""), req.get("args") or {}, req.get("ctx") or {})
    except ns.NetError as e:
        resp = err(e.code, e.message)
    except Exception as e:
        code = getattr(e, "code", "E_INTERNAL")
        message = getattr(e, "message", None) or f"{type(e).__name__}: {str(e)[:300]}"
        resp = err(code, message)
    return json.dumps(resp, ensure_ascii=False, default=str)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--proxy":
        run_proxy(sys.argv[2])
    elif len(sys.argv) >= 3 and sys.argv[1] == "--call":
        sys.stdout.write(handle(sys.argv[2]))
    elif len(sys.argv) >= 2 and sys.argv[1] not in ("--proxy", "--call"):
        sys.stdout.write(handle(sys.argv[1]))
    else:
        sys.stdout.write(handle(sys.stdin.readline() or "{}"))
