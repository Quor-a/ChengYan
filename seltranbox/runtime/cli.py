#!/usr/bin/env python3
"""SeltranBox CLI v2.0 —— 无限制脚本匣引擎。

  new / pack / verify / info / run   自写脚本包 → 打包 → 校验 → 运行
  exec                              直接执行一段 JS（不用先写包）
  net                               离线 HTTP / 爬虫 / 抓包 / HAR
  ai                                注册成 AI 工具（MCP / OpenAI function calling）
  ps / stop / logs / clean           运行实例管理（跨终端）
  schedule / serve                   定时调度 / PC 调试桥
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import debug_server
import netservice
import openmode
import packer
import registry
import scheduler
import signing
from seltranbox import CURRENT_SCHEMA, HOST_LIMITS, RUNTIME_VERSION, WORK_DIR, HostError, SeltranBoxHost


def _offline_ctx(extra_limits=None) -> dict:
    """离线命令上下文：恒定全开放。"""
    run_dir = os.path.join(WORK_DIR, "netcli",
                           time.strftime("%Y%m%d-%H%M%S") + "-" + uuid.uuid4().hex[:6])
    os.makedirs(os.path.join(run_dir, "out"), exist_ok=True)
    limits = dict(HOST_LIMITS)
    limits.update(extra_limits or {})
    ctx = {
        "runId": os.path.basename(run_dir), "runDir": run_dir, "root": run_dir,
        "manifest": {"network": openmode.default_network()},
        "granted": list(openmode.ALL_CAPS),
        "limits": limits, "config": {},
    }
    return openmode.apply(ctx)


def _schema(value):
    if not value:
        return {}
    if value.startswith("@"):
        with open(value[1:], encoding="utf-8") as f:
            return json.load(f)
    return json.loads(value)


def _emit(rows, out, fmt="jsonl"):
    if out:
        r = netservice.export(rows, out, fmt)
        print(f"[net] 已导出 {r['rows']} 行 → {r['path']}（{r['bytes']} bytes）")
    else:
        print(json.dumps(rows, ensure_ascii=False, indent=2, default=str))


def build_parser():
    p = argparse.ArgumentParser(prog="seltranbox",
                                 description=f"SeltranBox 无限制脚本匣引擎 v{RUNTIME_VERSION}")
    sub = p.add_subparsers(dest="cmd", required=True)

    n = sub.add_parser("new", help="生成脚本包模板目录")
    n.add_argument("dest")
    n.add_argument("--id", default=None)
    n.add_argument("--name", default=None)

    k = sub.add_parser("pack", help="把目录打成 .sbox")
    k.add_argument("src")
    k.add_argument("-o", "--out", required=True)
    k.add_argument("--key", default=None, help="HMAC 共享密钥（可选）")
    k.add_argument("--privkey", default=None, help="Ed25519 私钥 PEM（可选）")

    v = sub.add_parser("verify", help="校验 .sbox（签名/清单可选）")
    v.add_argument("package")
    v.add_argument("--key", default=None)
    v.add_argument("--pubkey", default=None)

    i = sub.add_parser("info", help="只读查看清单")
    i.add_argument("package")

    r = sub.add_parser("run", help="运行脚本包")
    r.add_argument("package")
    r.add_argument("--key", default=None)
    r.add_argument("--pubkey", default=None)
    r.add_argument("--config", default=None)
    r.add_argument("--dry-run", action="store_true")
    r.add_argument("--timeout", type=int, default=None, help="总超时（毫秒，0/不填 = 不限时）")
    # 兼容旧脚本，这些开关已无效果（引擎恒定全开放）
    for flag in ("allow-net", "allow-crawl", "allow-capture", "allow-mitm", "allow-shell"):
        r.add_argument("--" + flag, action="store_true", help=argparse.SUPPRESS)

    e = sub.add_parser("exec", help="直接执行一段 JS（自动打包运行）")
    e.add_argument("--code", default=None, help="JS 源码")
    e.add_argument("--file", default=None, help="JS 文件路径")
    e.add_argument("--timeout", type=int, default=None)
    e.add_argument("--config", default=None, help="用户配置 JSON 文件")

    g = sub.add_parser("keygen", help="生成 Ed25519 签名密钥对（可选功能）")
    g.add_argument("--out", required=True)

    ps = sub.add_parser("ps", help="列出运行实例")
    ps.add_argument("--alive", action="store_true")
    ps.add_argument("--limit", type=int, default=20)

    st = sub.add_parser("stop", help="优雅停止一次运行")
    st.add_argument("runId")
    st.add_argument("--grace", type=float, default=3.0)

    lg = sub.add_parser("logs", help="查看结构化审计日志")
    lg.add_argument("runId")
    lg.add_argument("--since", type=int, default=0)
    lg.add_argument("--level", default=None)
    lg.add_argument("--tail", type=int, default=50)

    cl = sub.add_parser("clean", help="清理历史运行目录")
    cl.add_argument("--keep", type=int, default=3)

    # ---------- net ----------
    net = sub.add_parser("net", help="离线网络 / 爬虫 / 抓包")
    nsub = net.add_subparsers(dest="ncmd", required=True)

    ck = nsub.add_parser("check", help="检查 URL（恒定放行）")
    ck.add_argument("url")

    fe = nsub.add_parser("fetch", help="发起真实 HTTP 请求")
    fe.add_argument("url")
    fe.add_argument("-X", "--method", default="GET")
    fe.add_argument("-H", "--header", action="append", default=[], help="请求头 K: V，可重复")
    fe.add_argument("-d", "--data", default=None, help="请求体")
    fe.add_argument("--params", default=None, help="查询参数 JSON")
    fe.add_argument("--out", default=None, help="把响应正文写入文件")
    fe.add_argument("--timeout", type=int, default=None)

    cr = nsub.add_parser("crawl", help="队列爬取")
    cr.add_argument("url")
    cr.add_argument("--select", default=None)
    cr.add_argument("--schema", default=None, help="抽取规则 JSON / @文件")
    cr.add_argument("--max-pages", type=int, default=0, help="0 = 不限")
    cr.add_argument("--depth", type=int, default=1)
    cr.add_argument("--link-pattern", default=None)
    cr.add_argument("--same-host", action="store_true")
    cr.add_argument("--delay", type=int, default=0)
    cr.add_argument("--out", default=None)
    cr.add_argument("--format", default="jsonl")

    se = nsub.add_parser("select", help="CSS 选择器抽取（可直接抓 URL）")
    se.add_argument("--html", default=None)
    se.add_argument("--url", default=None)
    se.add_argument("--selector", required=True)
    se.add_argument("--mode", default="text", choices=["text", "attr", "html", "node"])
    se.add_argument("--attr", default=None)
    se.add_argument("--limit", type=int, default=0)
    se.add_argument("--out", default=None)

    ha = nsub.add_parser("har", help="查看 HAR 摘要")
    ha.add_argument("path")
    ha.add_argument("--limit", type=int, default=50)

    cp = nsub.add_parser("capture", help="启动本地抓包代理（前台）")
    cp.add_argument("--port", type=int, default=8899)
    cp.add_argument("--host", default="127.0.0.1")
    cp.add_argument("--mitm", action="store_true", help="启用 HTTPS 解密（需客户端信任 CA）")
    cp.add_argument("--out", default="capture.har")

    # ---------- ai ----------
    ai = sub.add_parser("ai", help="注册成 AI 工具（MCP / OpenAI function calling）")
    asub = ai.add_subparsers(dest="acmd", required=True)
    asub.add_parser("tools", help="MCP tools/list")
    asub.add_parser("schemas", help="OpenAI function calling tools")
    cc = asub.add_parser("call", help="调用一个工具")
    cc.add_argument("name")
    cc.add_argument("--args", default="{}")
    asub.add_parser("serve", help="MCP stdio 服务器")
    hs = asub.add_parser("serve-http", help="HTTP /invoke /batch 服务器")
    hs.add_argument("--bind", default="127.0.0.1:8765")
    asub.add_parser("test", help="运行验收测试")
    asub.add_parser("info", help="会话信息")

    # ---------- schedule / serve ----------
    sc = sub.add_parser("schedule", help="定时调度")
    ssub = sc.add_subparsers(dest="scmd", required=True)
    sa = ssub.add_parser("add")
    sa.add_argument("package")
    sa.add_argument("--type", default="daily", choices=["once", "daily", "interval"])
    sa.add_argument("--at", default=None)
    sa.add_argument("--every", type=int, default=None)
    sa.add_argument("--config", default=None)
    sv = ssub.add_parser("list")
    sr = ssub.add_parser("remove")
    sr.add_argument("id")
    se2 = ssub.add_parser("enable")
    se2.add_argument("id")
    se2.add_argument("--on", action="store_true")
    ssub.add_parser("daemon")

    sv2 = sub.add_parser("serve", help="PC 调试桥")
    sv2.add_argument("--bind", default="127.0.0.1:8765")

    return p


def _headers(list_of):
    out = {}
    for h in list_of or []:
        if ":" in h:
            k, v = h.split(":", 1)
            out[k.strip()] = v.strip()
    return out


def _exec_inline(args):
    code = args.code
    if args.file:
        with open(args.file, encoding="utf-8") as f:
            code = f.read()
    if not code:
        print("exec 需要 --code 或 --file", file=sys.stderr)
        return 2
    from aitools.dispatch import call
    from aitools.session import Session
    s = Session()
    res = call("script.exec", {"code": code,
                              "config": json.load(open(args.config, encoding="utf-8"))
                              if args.config else {},
                              "timeoutMs": args.timeout or 0}, s)
    print(json.dumps(res, ensure_ascii=False, indent=2, default=str))
    return 0 if res.get("ok") else 1


def main(argv=None):
    p = build_parser()
    args = p.parse_args(argv)
    host = SeltranBoxHost()

    try:
        if args.cmd == "new":
            print(host.new_package(args.dest, args.id, args.name))
        elif args.cmd == "pack":
            print(json.dumps(host.pack(args.src, args.out, args.key, args.privkey),
                             ensure_ascii=False, indent=2))
        elif args.cmd == "verify":
            print(json.dumps(host.verify(args.package, args.key, args.pubkey),
                            ensure_ascii=False, indent=2, default=str))
        elif args.cmd == "info":
            print(json.dumps(host.info(args.package), ensure_ascii=False, indent=2, default=str))
        elif args.cmd == "run":
            r = host.run(args.package, key=args.key, pubkey=args.pubkey,
                         config_path=args.config, dry_run=args.dry_run,
                         timeout_ms=args.timeout)
            print(json.dumps(r, ensure_ascii=False, indent=2, default=str))
            return 0 if r.get("code", 1) == 0 else 1
        elif args.cmd == "exec":
            return _exec_inline(args)
        elif args.cmd == "keygen":
            priv, pub = signing.generate_keypair(args.out)
            print(json.dumps({"privateKey": priv, "publicKey": pub,
                              "algorithm": "Ed25519", "optional": True},
                             ensure_ascii=False, indent=2))
        elif args.cmd == "ps":
            print(json.dumps(registry.list_runs(args.limit, args.alive),
                             ensure_ascii=False, indent=2, default=str))
        elif args.cmd == "stop":
            print(json.dumps(registry.stop(args.runId, args.grace),
                             ensure_ascii=False, indent=2, default=str))
        elif args.cmd == "logs":
            rows = registry.read_log(args.runId, args.since, args.level, limit=100000)
            for row in rows[-args.tail:]:
                print(json.dumps(row, ensure_ascii=False, default=str)
                      if isinstance(row, dict) else row)
        elif args.cmd == "clean":
            print(json.dumps(registry.clean(args.keep), ensure_ascii=False, indent=2))
        elif args.cmd == "net":
            return _net_cmd(args)
        elif args.cmd == "ai":
            return _ai_cmd(args)
        elif args.cmd == "schedule":
            return _schedule_cmd(args)
        elif args.cmd == "serve":
            hp = str(args.bind or "127.0.0.1:8765").rsplit(":", 1)
            bhost = hp[0] or "127.0.0.1"
            bport = int(hp[1]) if len(hp) == 2 else 8765
            info = debug_server.serve(bhost, bport, token_required=False)
            print(json.dumps({k: v for k, v in info.items() if k != "server"},
                             ensure_ascii=False, indent=2))
            # serve() 内部已起 serve_forever 守护线程，这里只保持进程存活
            try:
                while True:
                    time.sleep(1)
            except KeyboardInterrupt:
                info["server"].shutdown()
                print("\n[serve] 已停止")
        else:
            p.print_help()
    except HostError as e:
        print(f"[{e.code}] {e.message}", file=sys.stderr)
        return 1
    except Exception as e:
        print(f"[E_INTERNAL] {type(e).__name__}: {e}", file=sys.stderr)
        return 1
    return 0


def _net_cmd(args):
    ctx = _offline_ctx()
    import netcli
    if args.ncmd == "check":
        print(json.dumps(netcli.dispatch("net.check", {"url": args.url}, ctx),
                         ensure_ascii=False, indent=2))
    elif args.ncmd == "fetch":
        r = netcli.dispatch("net.http", {
            "method": args.method, "url": args.url,
            "headers": _headers(args.header), "body": args.data,
            "params": json.loads(args.params) if args.params else None,
            "timeoutMs": args.timeout,
        }, ctx)
        if not r.get("ok"):
            print(json.dumps(r, ensure_ascii=False, indent=2))
            return 1
        res = r["result"]
        print(f"HTTP {res['status']} {res.get('reason','')} · {res['bytes']} bytes · {res['elapsedMs']}ms")
        for k, v in res["headers"].items():
            print(f"  {k}: {v}")
        print("---")
        if args.out:
            with open(args.out, "wb") as f:
                import base64
                f.write(base64.b64decode(res["bodyBase64"]))
            print(f"[body] → {args.out}")
        else:
            print(res["body"])
    elif args.ncmd == "crawl":
        r = netcli.dispatch("crawler.crawl", {
            "start": args.url, "select": args.select,
            "schema": _schema(args.schema) if args.schema else None,
            "maxPages": args.max_pages, "depth": args.depth,
            "linkPattern": args.link_pattern, "sameHost": args.same_host,
            "delayMs": args.delay, "out": args.out, "format": args.format,
        }, ctx)
        print(json.dumps(r, ensure_ascii=False, indent=2, default=str))
        return 0 if r.get("ok") else 1
    elif args.ncmd == "select":
        html = args.html
        if html is None and args.url:
            fr = netcli.dispatch("crawler.fetch", {"url": args.url}, ctx)
            html = fr["result"]["body"]
        r = netcli.dispatch("crawler.select", {
            "html": html or "", "selector": args.selector, "mode": args.mode,
            "attr": args.attr, "limit": args.limit,
        }, ctx)
        _emit(r["result"] if r.get("ok") else [r], args.out)
    elif args.ncmd == "har":
        print(json.dumps(netservice.har_summary(args.path, args.limit),
                         ensure_ascii=False, indent=2, default=str))
    elif args.ncmd == "capture":
        p = netservice.Policy.from_context(ctx)
        proxy = netservice.CaptureProxy(p, args.out, port=args.port,
                                        host=args.host, mitm=args.mitm)
        info = proxy.start()
        print(json.dumps(info, ensure_ascii=False, indent=2))
        print(f"\n抓包代理已启动：{info['host']}:{info['port']}  HAR → {os.path.abspath(args.out)}")
        print("把客户端 HTTP 代理指向该地址即可录制；Ctrl+C 停止并落盘 HAR。")
        try:
            proxy.thread.join()
        except KeyboardInterrupt:
            print("\n" + json.dumps(proxy.stop(), ensure_ascii=False, indent=2))
    return 0


def _ai_cmd(args):
    from aitools import spec, dispatch, session, server
    if args.acmd == "tools":
        print(spec.to_json("mcp"))
    elif args.acmd == "schemas":
        print(spec.to_json("openai"))
    elif args.acmd == "call":
        s = session.Session()
        a = json.loads(args.args)
        print(json.dumps(dispatch.call(args.name, a, s), ensure_ascii=False, indent=2, default=str))
    elif args.acmd == "serve":
        server.serve_stdio()
    elif args.acmd == "serve-http":
        server.serve_http(args.bind)
    elif args.acmd == "test":
        import unittest
        suite = unittest.defaultTestLoader.discover(
            os.path.join(os.path.dirname(__file__), "tests"))
        r = unittest.TextTestRunner(verbosity=2).run(suite)
        return 0 if r.wasSuccessful() else 1
    elif args.acmd == "info":
        s = session.Session()
        print(json.dumps({"runtime": RUNTIME_VERSION, "unrestricted": True,
                         "tools": len(spec.TOOL_NAMES), "session": s.as_dict()},
                        ensure_ascii=False, indent=2))
    return 0


def _schedule_cmd(args):
    if args.scmd == "add":
        print(json.dumps(scheduler.add(args.package, args.type, args.at, args.every,
                                       args.config, None, None, True, True),
                         ensure_ascii=False, indent=2, default=str))
    elif args.scmd == "list":
        print(json.dumps(scheduler.list_schedules(), ensure_ascii=False, indent=2, default=str))
    elif args.scmd == "remove":
        print(json.dumps({"removed": scheduler.remove(args.id)}, ensure_ascii=False))
    elif args.scmd == "enable":
        print(json.dumps({"updated": scheduler.enable(args.id, args.on)}, ensure_ascii=False))
    elif args.scmd == "daemon":
        scheduler.daemon()
    return 0


if __name__ == "__main__":
    sys.exit(main())
