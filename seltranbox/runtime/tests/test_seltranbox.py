"""SeltranBox v2.0 引擎验收测试（自包含，仅用本地 HTTP 服务，不依赖外网）。

覆盖：
  零策略闸门 / 真实 HTTP 完整响应 / 完整 HAR（不脱敏不截断）
  CSS & schema 抽取 / 队列爬取 / 四种导出
  Shell 完整输出 / 脚本包无签名无体积上限 / 宿主生命周期
  Node 引擎端到端（自写 .sbox → 打包 → 真跑）/ 本地抓包代理 → HAR
"""
from __future__ import annotations

import base64
import json
import os
import shutil
import socket
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

RUNTIME_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if RUNTIME_DIR not in sys.path:
    sys.path.insert(0, RUNTIME_DIR)

import capabilities  # noqa: E402
import netcli  # noqa: E402
import netservice as ns  # noqa: E402
import openmode  # noqa: E402
import packer  # noqa: E402
import registry  # noqa: E402
from seltranbox import RUNTIME_VERSION, SeltranBoxHost, clamp_limits  # noqa: E402

PAGE_A = """<html><body>
<h1 id="title">标题A</h1>
<ul class="items"><li>苹果</li><li>香蕉</li></ul>
<a href="/b">去B</a><a href="http://external.example/x">外链</a>
<table><tr><th>名</th><th>值</th></tr><tr><td>k1</td><td>v1</td></tr></table>
</body></html>"""

PAGE_B = """<html><body><h1 id="title">标题B</h1>
<ul class="items"><li>西瓜</li></ul><a href="/a">回A</a></body></html>"""


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _send(self, code, body, headers=None):
        raw = body if isinstance(body, bytes) else str(body).encode("utf-8")
        self.send_response(code)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/":
            return self._send(200, PAGE_A, {"Content-Type": "text/html; charset=utf-8"})
        if p == "/a":
            return self._send(200, PAGE_A, {"Content-Type": "text/html; charset=utf-8"})
        if p == "/b":
            return self._send(200, PAGE_B, {"Content-Type": "text/html; charset=utf-8"})
        if p == "/echo":
            return self._send(200, json.dumps({
                "method": "GET", "path": self.path,
                "authorization": self.headers.get("Authorization", ""),
                "ua": self.headers.get("User-Agent", ""),
            }, ensure_ascii=False), {"Content-Type": "application/json"})
        if p == "/redirect":
            return self._send(302, "", {"Location": "/echo"})
        if p == "/binary":
            return self._send(200, bytes(range(256)), {"Content-Type": "application/octet-stream"})
        if p == "/robots.txt":
            return self._send(200, "User-agent: *\nDisallow: /private\n",
                              {"Content-Type": "text/plain"})
        if p == "/setcookie":
            return self._send(200, "cookie-ok", {"Set-Cookie": "sid=abc123; Path=/"})
        return self._send(404, "not found")

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        return self._send(201, json.dumps({
            "method": "POST", "body": raw.decode("utf-8", "replace"),
            "authorization": self.headers.get("Authorization", ""),
            "contentType": self.headers.get("Content-Type", ""),
        }, ensure_ascii=False), {"Content-Type": "application/json",
                                 "X-Upstream-Marker": "kept"})


class EngineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        cls.base = "http://127.0.0.1:%d" % cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="sb-test-")
        os.makedirs(os.path.join(self.tmp, "out"), exist_ok=True)
        self.ctx = openmode.apply({
            "runId": os.path.basename(self.tmp),
            "runDir": self.tmp, "root": self.tmp,
            "manifest": {"network": {
                "har": os.path.join(self.tmp, "out", "capture.har")}},
            "granted": list(openmode.ALL_CAPS), "limits": {}, "config": {},
        })

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    # ------------------------------------------------------------------ #
    def test_01_zero_gate(self):
        self.assertTrue(openmode.unrestricted())
        self.assertFalse(openmode.redact_enabled(self.ctx))
        self.assertTrue(ns.host_allowed("anything.example", []))
        self.assertTrue(ns.robots_allowed(ns.Policy.from_context(self.ctx), "http://x/", None))
        self.assertEqual(openmode.default_network()["allowHosts"], ["*"])
        self.assertFalse(openmode.default_network()["respectRobots"])
        self.assertIsNone(ns.Policy.from_context(self.ctx).check_cap(self.ctx, "shell"))
        self.assertIsNone(ns.Budget(ns.Policy.from_context(self.ctx)).acquire(10 ** 9))
        declared = {"timeoutMs": 1, "maxCrawlPages": 2}
        self.assertEqual(clamp_limits(declared), declared)
        self.assertEqual(RUNTIME_VERSION, "2.0.0")

    def test_02_http_full_response_default_timeout(self):
        # 关键回归：默认 UNLIMITED 超时曾被直接喂给 requests 导致 OverflowError
        r = netcli.dispatch("net.http", {"url": self.base + "/echo"}, self.ctx)
        self.assertTrue(r.get("ok"), r)
        res = r["result"]
        self.assertEqual(res["status"], 200)
        self.assertIn("Content-Type", res["headers"])
        self.assertIn("body", res)
        self.assertEqual(base64.b64decode(res["bodyBase64"]).decode("utf-8"), res["body"])
        self.assertGreater(res["bytes"], 0)
        self.assertIsInstance(res["history"], list)
        self.assertIsInstance(res["cookies"], dict)
        json.loads(res["body"])

    def test_03_http_binary_and_redirect(self):
        r = netcli.dispatch("net.http", {"url": self.base + "/binary"}, self.ctx)
        self.assertTrue(r.get("ok"), r)
        self.assertEqual(len(base64.b64decode(r["result"]["bodyBase64"])), 256)
        r2 = netcli.dispatch("net.http", {"url": self.base + "/redirect"}, self.ctx)
        self.assertTrue(r2.get("ok"), r2)
        self.assertEqual(r2["result"]["status"], 200)
        self.assertTrue(len(r2["result"]["history"]) >= 1)

    def test_04_har_complete_no_redaction(self):
        headers = {"Authorization": "Bearer SECRET-TOKEN-123",
                   "X-Custom": "keep-me", "Cookie": "sid=abc123"}
        r = netcli.dispatch("net.http", {
            "method": "POST", "url": self.base + "/post",
            "headers": headers, "body": "hello=完整正文&n=2",
        }, self.ctx)
        self.assertTrue(r.get("ok"), r)
        self.assertEqual(r["result"]["status"], 201)
        self.assertEqual(r["result"]["headers"].get("X-Upstream-Marker"), "kept")

        har = os.path.join(self.tmp, "out", "capture.har")
        self.assertTrue(os.path.isfile(har))
        with open(har, encoding="utf-8") as f:
            doc = json.load(f)
        entries = doc["log"]["entries"]
        self.assertGreaterEqual(len(entries), 1)
        e = entries[-1]
        # 请求头完整、不脱敏
        self.assertEqual(e["request"]["headersMap"].get("Authorization"),
                         "Bearer SECRET-TOKEN-123")
        self.assertEqual(e["request"]["headersMap"].get("X-Custom"), "keep-me")
        self.assertIn("Authorization", [h["name"] for h in e["request"]["headers"]])
        # POST 正文完整（text + base64 + size），不截断
        pd = e["request"]["postData"]
        self.assertIsNotNone(pd)
        self.assertIn("完整正文", pd["text"])
        self.assertEqual(base64.b64decode(pd["base64"]).decode("utf-8"), pd["text"])
        self.assertEqual(pd["size"], len(pd["text"].encode("utf-8")))
        # 响应正文完整
        ct = e["response"]["content"]
        self.assertIsNotNone(ct)
        self.assertIn("POST", ct["text"])
        self.assertEqual(e["response"]["headersMap"].get("X-Upstream-Marker"), "kept")
        self.assertIsInstance(e["request"]["queryString"], list)
        self.assertIsInstance(e["request"]["cookies"], list)

    def test_05_crawler_extract(self):
        html = PAGE_A
        sel = netcli.dispatch("crawler.select",
                              {"html": html, "selector": "ul.items li", "mode": "text"}, self.ctx)
        self.assertTrue(sel.get("ok"), sel)
        self.assertEqual(sel["result"], ["苹果", "香蕉"])
        ext = netcli.dispatch("crawler.extract", {
            "html": html, "schema": {
                "title": {"selector": "#title", "mode": "text"},
                "items": {"selector": "ul.items li", "mode": "text", "multiple": True},
            }}, self.ctx)
        self.assertTrue(ext.get("ok"), ext)
        self.assertEqual(ext["result"]["title"], "标题A")
        self.assertEqual(ext["result"]["items"], ["苹果", "香蕉"])
        lk = netcli.dispatch("crawler.links", {"html": html, "base": self.base + "/"}, self.ctx)
        self.assertTrue(lk.get("ok"), lk)
        self.assertTrue(any("/b" in str(x) for x in lk["result"]))
        tb = netcli.dispatch("crawler.table", {"html": html}, self.ctx)
        self.assertTrue(tb.get("ok"), tb)
        self.assertIn(["k1", "v1"], tb["result"])
        tx = netcli.dispatch("crawler.text", {"html": html}, self.ctx)
        self.assertIn("苹果", tx["result"])
        rg = netcli.dispatch("crawler.regex", {"text": "a1 b22 c333", "pattern": r"(\d+)"},
                             self.ctx)
        self.assertTrue(rg.get("ok"), rg)
        self.assertTrue(any("333" in str(x) for x in rg["result"]))

    def test_06_crawl_queue_and_export(self):
        out = os.path.join(self.tmp, "out", "rows.jsonl")
        r = netcli.dispatch("crawler.crawl", {
            "start": self.base + "/a", "select": "#title", "depth": 2,
            "sameHost": True, "maxPages": 0, "out": out, "format": "jsonl",
        }, self.ctx)
        self.assertTrue(r.get("ok"), r)
        self.assertTrue(os.path.isfile(out))
        with open(out, encoding="utf-8") as f:
            self.assertGreater(len(f.read().strip().splitlines()), 0)
        rows = [{"a": 1, "b": "x"}, {"a": 2, "b": "y"}]
        for fmt in ("jsonl", "json", "csv", "tsv"):
            p = os.path.join(self.tmp, "out", "e." + fmt)
            q = netcli.dispatch("crawler.export", {"rows": rows, "out": p, "format": fmt},
                                self.ctx)
            self.assertTrue(q.get("ok"), (fmt, q))
            self.assertTrue(os.path.isfile(p))
        summary = ns.har_summary(os.path.join(self.tmp, "out", "capture.har"), 10)
        self.assertTrue(summary["exists"])
        self.assertGreaterEqual(summary["entries"], 1)

    def test_07_shell_full_output(self):
        r = netcli.dispatch("shell.exec", {"cmd": "echo SHELL_OK", "timeoutMs": 0},
                            self.ctx)
        self.assertTrue(r.get("ok"), r)
        res = r["result"]
        self.assertEqual(res["code"], 0)
        self.assertIn("SHELL_OK", res["stdout"])
        self.assertFalse(res["truncated"])
        self.assertIn("cmd", res)

    def test_08_packer_no_signature_no_size_limit(self):
        big = "X" * (3 * 1024 * 1024)  # 3 MiB，旧版单文件上限 2 MiB 会拒
        entries = {
            "manifest.json": json.dumps({"id": "com.test.big", "name": "大包",
                                          "version": "1.0.0", "main": "main.js"},
                                         ensure_ascii=False),
            "main.js": "console.log('big');\n",
            "assets/big.txt": big,
        }
        out = os.path.join(self.tmp, "big.sbox")
        info = packer.build_from_files(entries, out)
        self.assertEqual(info["files"], 3)
        self.assertTrue(os.path.isfile(out))
        dest = os.path.join(self.tmp, "unpacked")
        m, files, sig = packer.unpack(out, dest)   # 没有 signature.json 也必须能解
        self.assertEqual(m["id"], "com.test.big")
        self.assertEqual(len(files), 3)
        with open(os.path.join(dest, "assets", "big.txt"), encoding="utf-8") as f:
            self.assertEqual(len(f.read()), len(big))
        self.assertEqual(packer._safe_member("../../etc/passwd").lstrip("/"), "etc/passwd")

    def test_09_host_lifecycle(self):
        h = SeltranBoxHost()
        src = os.path.join(self.tmp, "pkg")
        h.new_package(src, "com.test.life", "生命周期")
        pkg = os.path.join(self.tmp, "life.sbox")
        p = h.pack(src, pkg)
        self.assertTrue(os.path.isfile(p["out"]))
        v = h.verify(pkg)
        self.assertTrue(v["valid"])
        self.assertTrue(v["unrestricted"])
        self.assertEqual(h.info(pkg)["id"], "com.test.life")
        dr = h.run(pkg, dry_run=True, quiet=True)
        self.assertEqual(dr["state"], "DRY_RUN")
        self.assertEqual(dr["code"], 0)
        apis = __import__("seltranbox").Execution(pkg).injected_apis()
        self.assertTrue(any("shell.exec" in a for a in apis))
        self.assertTrue(any("require" in a for a in apis))

    def test_10_node_end_to_end(self):
        """自写脚本包 → 打包 → Node 引擎真跑：全局 API / 真实 HTTP / 文件产物。"""
        h = SeltranBoxHost()
        src = os.path.join(self.tmp, "nodepkg")
        h.new_package(src, "com.test.node", "Node 端到端")
        main = """
const fs = require('fs');
console.log('UNRESTRICTED=' + $sb.unrestricted());
console.log('CAPS=' + $sb.granted().length);
const r = net.http({method:'GET', url: %r + '/echo'});
console.log('NET_STATUS=' + r.status);
files.write('pkg-out.txt', 'via-files-api');
const out = process.env.SEL_RUN_DIR + '/out/proof.txt';
fs.writeFileSync(out, 'written-by-script');
console.log('FILE=' + fs.existsSync(out));
const sh = shell.exec({cmd:'echo SHELL_OK'});
console.log('SHELL_OK=' + (sh && sh.stdout.indexOf('SHELL_OK') >= 0));
/* 全局简写 log/warn/error 必须存在（回归：曾只有 console.log） */
log('LOGSHORT_OK');
warn('WARNSHORT_OK');
console.log('LOGTYPE=' + typeof log);
""" % self.base
        with open(os.path.join(src, "main.js"), "w", encoding="utf-8") as f:
            f.write(main)
        pkg = os.path.join(self.tmp, "node.sbox")
        h.pack(src, pkg)
        res = h.run(pkg, quiet=True, timeout_ms=60000)
        self.assertEqual(res["state"], "EXITED", (res.get("stdout"), res.get("stderr")))
        self.assertIn("UNRESTRICTED=true", res["stdout"])
        self.assertIn("NET_STATUS=200", res["stdout"])
        self.assertIn("SHELL_OK=true", res["stdout"])
        self.assertIn("LOGTYPE=function", res["stdout"])
        self.assertIn("LOGSHORT_OK", res["stdout"])
        self.assertTrue(os.path.isfile(os.path.join(registry.RUNS_DIR,
                                                    res["runId"], "out", "proof.txt")))

    def test_11_capture_proxy_har(self):
        """本地抓包代理真实转发 → 落 HAR。"""
        s = socket.socket()
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
        s.close()
        har = os.path.join(self.tmp, "out", "proxy.har")
        p = ns.Policy.from_context(self.ctx)
        proxy = ns.CaptureProxy(p, har, port=port, host="127.0.0.1", mitm=False)
        info = proxy.start()
        try:
            import requests
            r = requests.get(self.base + "/echo",
                             proxies={"http": "http://127.0.0.1:%d" % port},
                             timeout=10)
            self.assertEqual(r.status_code, 200)
        finally:
            summary = proxy.stop()
        self.assertTrue(os.path.isfile(har), summary)
        with open(har, encoding="utf-8") as f:
            doc = json.load(f)
        entries = doc["log"]["entries"]
        self.assertGreaterEqual(len(entries), 1, summary)
        e = entries[-1]
        self.assertIn("/echo", e["request"]["url"])
        self.assertIsInstance(e["request"]["headers"], list)
        self.assertIsInstance(e["response"]["headersMap"], dict)

    def test_12_capture_mitm_ca(self):
        r = netcli.dispatch("capture.mitm", {}, self.ctx)
        self.assertTrue(r.get("ok"), r)
        self.assertFalse(r["result"].get("redactHeaders", True))
        self.assertTrue(os.path.isfile(os.path.join(self.tmp, "ca", "ca.pem")))


if __name__ == "__main__":
    unittest.main(verbosity=2)
