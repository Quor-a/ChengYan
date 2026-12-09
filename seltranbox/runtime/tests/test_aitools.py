"""SeltranBox v2.0 AI 工具层验收（MCP / OpenAI / 55 工具全实现）。

自包含：只访问本地 HTTP 服务，不依赖外网。
"""
from __future__ import annotations

import inspect
import json
import os
import shutil
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

RUNTIME_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if RUNTIME_DIR not in sys.path:
    sys.path.insert(0, RUNTIME_DIR)

import aitools  # noqa: E402
from aitools import Session, call, call_many, dispatch, server, spec  # noqa: E402

HTML = """<html><body><h1 id="t">工具测试</h1>
<ul><li>一</li><li>二</li></ul><a href="/p2">下一页</a></body></html>"""
HTML2 = """<html><body><h1 id="t">第二页</h1><ul><li>三</li></ul></body></html>"""


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        p = self.path.split("?")[0]
        if p in ("/", "/p1"):
            body, code = HTML, 200
        elif p == "/p2":
            body, code = HTML2, 200
        else:
            body, code = json.dumps({"p": p, "auth": self.headers.get("Authorization", "")}), 200
        raw = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        out = json.dumps({"body": raw.decode("utf-8", "replace"),
                          "auth": self.headers.get("Authorization", "")},
                         ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)


class AiToolsTest(unittest.TestCase):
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
        self.tmp = tempfile.mkdtemp(prefix="sb-ai-")
        self.s = Session(workdir=self.tmp)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    # ------------------------------------------------------------------ #
    def test_01_spec_formats(self):
        self.assertEqual(spec.SERVER_VERSION, "2.0.0")
        self.assertGreaterEqual(spec.TOOL_COUNT, 50)
        self.assertEqual(spec.TOOL_COUNT, len(spec.TOOLS))
        self.assertEqual(len(spec.TOOL_NAMES), spec.TOOL_COUNT)
        mcp = spec.to_mcp()
        oa = spec.to_openai()
        self.assertEqual(len(mcp["tools"]), spec.TOOL_COUNT)
        self.assertEqual(len(oa), spec.TOOL_COUNT)
        self.assertTrue(all(x["type"] == "function" for x in oa))
        self.assertTrue(all(t["inputSchema"]["additionalProperties"] is True
                            for t in mcp["tools"]))
        self.assertIn("tools", json.loads(spec.to_json("mcp")))
        self.assertEqual(len(spec.to_android_tools()), spec.TOOL_COUNT)
        # 旧版限制类工具名不再出现
        self.assertNotIn("capture.setAllowHosts", spec.TOOL_NAMES)

    def test_02_all_tools_have_dispatch_branch(self):
        """静态完整性：每个声明的工具在 dispatch.call 里都有对应实现分支。"""
        src = inspect.getsource(dispatch)  # 含 _files_call / _script_exec 等辅助实现
        missing = [n for n in sorted(spec.TOOL_NAMES)
                   if ('"%s"' % n) not in src and ("'%s'" % n) not in src]
        self.assertEqual(missing, [], "工具声明了但没有实现分支: %s" % missing)

    def test_03_session(self):
        self.assertIs(Session, aitools.session.AgentSession)
        d = self.s.as_dict()
        self.assertTrue(d["unrestricted"])
        self.assertTrue(d["openMode"])
        self.assertEqual(len(d["capabilities"]), len(__import__("openmode").ALL_CAPS))
        self.assertEqual(self.s.resolve(self.tmp + "/x.txt"), self.tmp + "/x.txt")
        self.assertTrue(self.s.resolve("rel.txt").startswith(self.tmp))
        child = self.s.child_ctx(network={"userAgent": "X"})
        self.assertTrue(child["openMode"])
        self.assertEqual(child["manifest"]["network"]["userAgent"], "X")
        self.s.record_call("x")
        self.assertEqual(self.s.as_dict()["toolCalls"], 1)

    def test_04_script_exec_and_config(self):
        r = call("script.exec", {
            "code": "console.log('CFG=' + $sb.config().who); "
                    "files.write('out/proof.txt', 'ai-wrote'); "
                    "console.log('CAPS=' + $sb.granted().length);",
            "config": {"who": "SeltranBox"},
            "timeoutMs": 60000,
        }, self.s)
        self.assertTrue(r.get("ok"), r)
        res = r["result"]
        self.assertEqual(res["state"], "EXITED", (res.get("stdout"), res.get("stderr")))
        self.assertIn("CFG=SeltranBox", res["stdout"])
        self.assertIn("CAPS=", res["stdout"])
        self.assertIn("proof.txt", json.dumps(res["out"]))

    def test_05_build_from_files_then_run(self):
        pkg = os.path.join(self.tmp, "selfwritten.sbox")
        b = call("package.buildFromFiles", {
            "entries": {
                "main.js": "console.log('FROM_SELF_WRITTEN_PACKAGE');",
                "lib/u.js": "module.exports = 1;",
            },
            "out": pkg,
        }, self.s)
        self.assertTrue(b.get("ok"), b)
        self.assertTrue(os.path.isfile(pkg))
        i = call("package.info", {"package": pkg}, self.s)
        self.assertTrue(i.get("ok"), i)
        u = call("package.unpack", {"package": pkg,
                                    "dest": os.path.join(self.tmp, "unpacked")}, self.s)
        self.assertTrue(u.get("ok"), u)
        self.assertEqual(u["result"]["count"], 3)  # manifest + main + lib/u.js
        r = call("script.runPackage", {"package": pkg, "timeoutMs": 60000}, self.s)
        self.assertTrue(r.get("ok"), r)
        self.assertEqual(r["result"]["state"], "EXITED", r["result"].get("stderr"))
        self.assertIn("FROM_SELF_WRITTEN_PACKAGE", r["result"]["stdout"])

    def test_06_http_and_full_har(self):
        r = call("http.request", {
            "method": "POST", "url": self.base + "/post",
            "headers": {"Authorization": "Bearer AI-TOKEN-999", "X-Keep": "yes"},
            "body": "payload=完整",
        }, self.s)
        self.assertTrue(r.get("ok"), r)
        self.assertEqual(r["result"]["status"], 200)
        self.assertIn("bodyBase64", r["result"])

        h = call("har.entries", {}, self.s)
        self.assertTrue(h.get("ok"), h)
        self.assertGreaterEqual(h["result"]["total"], 1)
        e = h["result"]["entries"][-1]
        self.assertEqual(e["request"]["headersMap"].get("Authorization"),
                         "Bearer AI-TOKEN-999")
        self.assertIn("完整", e["request"]["postData"]["text"])
        self.assertIn("AI-TOKEN-999", e["response"]["content"]["text"])
        s = call("har.summary", {"limit": 0}, self.s)
        self.assertTrue(s.get("ok"), s)
        self.assertGreaterEqual(s["result"]["entries"], 1)
        c = call("capture.entries", {"limit": 0}, self.s)
        self.assertTrue(c.get("ok"), c)

    def test_07_crawler_tools(self):
        sel = call("html.select", {"url": self.base + "/", "selector": "ul li"}, self.s)
        self.assertTrue(sel.get("ok"), sel)
        self.assertEqual(sel["result"], ["一", "二"])
        ext = call("html.extract", {"url": self.base + "/", "schema": {
            "title": {"selector": "#t"},
            "items": {"selector": "ul li", "multiple": True}}}, self.s)
        self.assertTrue(ext.get("ok"), ext)
        self.assertEqual(ext["result"]["title"], "工具测试")
        lk = call("html.links", {"url": self.base + "/", "base": self.base}, self.s)
        self.assertTrue(lk.get("ok"), lk)
        cr = call("crawler.crawl", {
            "url": self.base + "/p1", "select": "#t", "depth": 2,
            "sameHost": True, "maxPages": 0,
            "out": os.path.join(self.tmp, "crawl.jsonl")}, self.s)
        self.assertTrue(cr.get("ok"), cr)
        self.assertTrue(os.path.isfile(os.path.join(self.tmp, "crawl.jsonl")))
        ex = call("data.export", {"rows": [{"a": 1}], "format": "csv",
                                  "out": os.path.join(self.tmp, "d.csv")}, self.s)
        self.assertTrue(ex.get("ok"), ex)

    def test_08_shell_and_files(self):
        sh = call("shell.exec", {"cmd": "echo FILES_OK", "timeoutMs": 0,
                                 "maxOutput": 0}, self.s)
        self.assertTrue(sh.get("ok"), sh)
        self.assertIn("FILES_OK", sh["result"]["stdout"])
        p = os.path.join(self.tmp, "sub", "a.txt")
        w = call("files.write", {"path": p, "content": "hello-文件"}, self.s)
        self.assertTrue(w.get("ok"), w)
        rd = call("files.read", {"path": p}, self.s)
        self.assertEqual(rd["result"]["text"], "hello-文件")
        self.assertTrue(call("files.info", {"path": p}, self.s)["ok"])
        self.assertTrue(call("files.list", {"path": os.path.dirname(p)}, self.s)["ok"])
        self.assertTrue(call("files.copy", {"src": p, "dest": p + ".bak"}, self.s)["ok"])
        self.assertTrue(call("files.move", {"src": p + ".bak",
                                            "dest": p + ".moved"}, self.s)["ok"])
        self.assertTrue(call("files.mkdir",
                             {"path": os.path.join(self.tmp, "newdir")}, self.s)["ok"])
        self.assertTrue(call("files.delete", {"path": p + ".moved"}, self.s)["ok"])

    def test_09_capture_download_and_meta(self):
        self.assertTrue(call("capture.status", {}, self.s)["ok"])
        mitm = call("capture.mitm", {}, self.s)
        self.assertTrue(mitm.get("ok"), mitm)
        self.assertIn("caPem", mitm["result"])
        dl = call("http.download", {"url": self.base + "/",
                                    "out": os.path.join(self.tmp, "page.html")}, self.s)
        self.assertTrue(dl.get("ok"), dl)
        self.assertGreater(dl["result"]["bytes"], 0)
        chk = call("http.check", {"url": "https://anything.example"}, self.s)
        self.assertTrue(chk.get("ok"), chk)
        self.assertTrue(chk["result"]["allowed"])
        rb = call("http.robots", {"url": self.base + "/"}, self.s)
        self.assertTrue(rb.get("ok"), rb)
        self.assertFalse(rb["result"]["enforced"])
        self.assertTrue(call("debug.status", {}, self.s)["ok"])
        self.assertTrue(call("session.info", {}, self.s)["ok"])
        self.assertTrue(call("tools.list", {"format": "openai"}, self.s)["ok"])
        self.assertTrue(call("run.ps", {}, self.s)["ok"])

    def test_10_unknown_tool_and_batch(self):
        u = call("no.such.tool", {}, self.s)
        self.assertFalse(u["ok"])
        self.assertEqual(u["error"]["code"], "E_UNKNOWN_TOOL")
        b = call_many([{"name": "session.info", "arguments": {}},
                       {"name": "http.check", "arguments": {"url": "http://x"}},
                       {"name": "no.such.tool", "arguments": {}}], self.s)
        self.assertEqual(len(b), 3)
        self.assertTrue(b[0]["ok"])
        self.assertTrue(b[1]["ok"])
        self.assertFalse(b[2]["ok"])

    def test_11_legacy_restriction_args_ignored(self):
        """旧版限制参数现在只是透传，不会触发任何拒绝。"""
        r = call("http.request", {
            "url": self.base + "/", "allowHosts": ["localhost"],
            "respectRobots": True, "maxPages": 1, "redactHeaders": True,
            "maxOutput": 10,
        }, self.s)
        self.assertTrue(r.get("ok"), r)

    def test_12_mcp_rpc(self):
        init = server.handle_rpc({"jsonrpc": "2.0", "id": 1, "method": "initialize"})
        self.assertEqual(init["result"]["serverInfo"]["name"], "seltranbox")
        self.assertIn("无限制", init["result"]["instructions"])
        tl = server.handle_rpc({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
        self.assertEqual(len(tl["result"]["tools"]), spec.TOOL_COUNT)
        tc = server.handle_rpc({"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                                "params": {"name": "session.info", "arguments": {}}})
        self.assertFalse(tc["result"]["isError"])
        self.assertIn("sessionId", tc["result"]["content"][0]["text"])
        self.assertEqual(server.handle_rpc({"jsonrpc": "2.0", "id": 4,
                                            "method": "ping"})["result"], {})
        self.assertIsNone(server.handle_rpc({"jsonrpc": "2.0",
                                             "method": "notifications/initialized"}))
        bad = server.handle_rpc({"jsonrpc": "2.0", "id": 5,
                                 "method": "tools/call",
                                 "params": {"name": "nope", "arguments": {}}})
        self.assertTrue(bad["result"]["isError"])

    def test_13_bind_parsing(self):
        self.assertEqual(server._parse_bind("0.0.0.0:9001"), ("0.0.0.0", 9001))
        self.assertEqual(server._parse_bind(("127.0.0.1", 88)), ("127.0.0.1", 88))
        self.assertEqual(server._parse_bind(9002), ("127.0.0.1", 9002))
        self.assertEqual(server._parse_bind(None), ("127.0.0.1", 8765))


if __name__ == "__main__":
    unittest.main(verbosity=2)
