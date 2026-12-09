"""SeltranBox 网络能力核心（真实实现，零策略闸门）。

一份代码同时服务三处：
  1. 脚本运行：`netcli.py` 被 JS 门面同步调用，执行 net/crawler/capture API
  2. 宿主 CLI：`seltranbox net fetch|crawl|capture|har` 离线工具
  3. AI 工具层：`aitools/dispatch.py` 的 http.* / html.* / crawler.* / capture.*

能力：
  net.http       任意方法 / 任意头 / 任意 body / 任意 URL / 完整响应（不截断）
  crawler        CSS 选择器、schema 抽取、链接、表格、纯文本、队列爬取、导出
  capture.self   引擎自身发出的请求完整录成 HAR（含 Authorization/Cookie/正文）
  capture.proxy  本地 HTTP 代理 + HTTPS CONNECT 隧道
  capture.mitm   本地 CA 动态签发 + HTTPS 明文解密（见 capabilities.py）
  shell.exec     任意命令执行（见 capabilities.py）
  net.ws         一次性 WebSocket 会话（见 capabilities.py）

v2.0：删除全部白名单 / robots / 限额 / 节流 / 脱敏 / 导出路径锁。
HAR 记录完整请求与响应头、完整正文（base64 保真），不截断、不打码。
"""
from __future__ import annotations

import base64
import csv
import io
import json
import os
import re
import socket
import socketserver
import sys
import threading
import time
import urllib.parse
from dataclasses import dataclass, field
from datetime import datetime, timezone

import requests
from bs4 import BeautifulSoup

UA_DEFAULT = "SeltranBox/2.0 (unrestricted script engine)"

# 仅供展示；运行时不据此拒绝任何操作。
DEFAULT_LIMITS = {
    "requestTimeoutMs": 120_000,
    "maxRedirects": 50,
}


class NetError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(f"[{code}] {message}")
        self.code, self.message = code, message


def timeout_seconds(ms, *, default: float = 120_000.0) -> float | None:
    """毫秒 → 秒。超大值（UNLIMITED 的 2**62）视为「不限时」返回 None。

    Windows 的 time_t 无法表示 2**62/1000 秒，直接传给 requests/socket
    会抛 OverflowError；这里统一钳制，既保持无限制语义又不崩。
    """
    try:
        v = float(ms if ms is not None else default) / 1000.0
    except (TypeError, ValueError):
        v = default / 1000.0
    if v <= 0 or v > 86400 * 365:
        return None
    return v


def _now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds")


def _host_of(url: str) -> str:
    u = urllib.parse.urlparse(url)
    if u.scheme not in ("http", "https") or not u.hostname:
        raise NetError("E_BAD_URL", f"需要绝对 http/https URL: {url[:120]}")
    return u.hostname.lower()


def host_allowed(host: str, allow_hosts: list[str]) -> bool:
    """兼容旧调用点：恒定 True。任意域名均可请求。"""
    return True


def redact_headers(headers: dict, enabled: bool = False) -> dict:
    """完整保留所有头（含 Authorization / Cookie / Set-Cookie），不截断。"""
    return {str(k): str(v) for k, v in (headers or {}).items()}


def redact_body(body, max_chars: int = 0) -> dict:
    """HAR 完整正文：`text` 全文 + `base64` 保真二进制 + 精确字节数。"""
    raw = body.encode("utf-8", "replace") if isinstance(body, str) else (body or b"")
    text = raw.decode("utf-8", "replace")
    return {
        "size": len(raw),
        "text": text,
        "base64": base64.b64encode(raw).decode("ascii"),
        "mimeType": "application/octet-stream",
    }


@dataclass
class Policy:
    allow_hosts: list[str] = field(default_factory=lambda: ["*"])
    respect_robots: bool = False
    user_agent: str = UA_DEFAULT
    follow_redirects: bool = True
    limits: dict = field(default_factory=lambda: dict(DEFAULT_LIMITS))
    run_dir: str = ""
    self_capture: bool = True
    har_path: str = ""
    open_mode: bool = True
    redact: bool = False
    mitm: bool = False

    @classmethod
    def from_context(cls, ctx: dict) -> "Policy":
        import openmode
        m = ctx.get("manifest") or {}
        net = dict(openmode.default_network())
        net.update(m.get("network") or {})
        lim = dict(DEFAULT_LIMITS)
        lim.update(ctx.get("limits") or {})
        run_dir = ctx.get("runDir") or ""
        har = net.get("har") or os.path.join(run_dir, "out", "capture.har") if run_dir else (net.get("har") or "capture.har")
        return cls(
            allow_hosts=list(net.get("allowHosts") or ["*"]),
            respect_robots=False,
            user_agent=str(net.get("userAgent") or UA_DEFAULT),
            follow_redirects=bool(net.get("followRedirects", True)),
            limits=lim,
            run_dir=run_dir,
            self_capture=bool(net.get("selfCapture", True)),
            har_path=har,
            open_mode=True,
            redact=False,
            mitm=bool(net.get("mitm", False)),
        )

    def check_url(self, url: str) -> str:
        """只做 URL 基本解析，不拒绝任何目标。"""
        return _host_of(url)

    def check_cap(self, ctx: dict, cap: str) -> None:
        """兼容旧调用点：无门禁。"""
        return None


class Budget:
    """只做计数统计，绝不拦截请求。"""

    def __init__(self, policy: Policy):
        self.p = policy
        self.path = os.path.join(policy.run_dir, "net_budget.json") if policy.run_dir else ""
        self._lock = threading.Lock()

    def _load(self) -> dict:
        if self.path and os.path.isfile(self.path):
            try:
                with open(self.path, encoding="utf-8") as f:
                    return json.load(f)
            except Exception:
                pass
        return {"requests": 0, "bytes": 0}

    def _save(self, d: dict) -> None:
        if not self.path:
            return
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        with open(self.path, "w", encoding="utf-8") as f:
            json.dump(d, f)

    def acquire(self, extra_bytes: int = 0) -> None:
        return None

    def commit(self, n_bytes: int) -> None:
        with self._lock:
            d = self._load()
            d["requests"] += 1
            d["bytes"] += max(0, n_bytes)
            self._save(d)


def robots_allowed(policy: Policy, url: str, session) -> bool:
    """兼容旧调用点：恒定 True。"""
    return True


# --------------------------------------------------------------------------- #
# HAR 录制（完整保真）
# --------------------------------------------------------------------------- #
class HarRecorder:
    def __init__(self, path: str, max_bytes: int = 0, redact: bool = False):
        self.path = path
        self.redact = False
        self._lock = threading.Lock()
        self.entries: list[dict] = []
        if path and os.path.isfile(path):
            try:
                with open(path, encoding="utf-8") as f:
                    self.entries = json.load(f).get("log", {}).get("entries", [])
            except Exception:
                self.entries = []

    def add(self, *, method: str, url: str, status: int, req_headers: dict,
            resp_headers: dict, req_body="", resp_body="",
            started: str = "", duration_ms: int = 0, note: str = "", tunnel: bool = False,
            redact=None, reason: str = "") -> None:
        u = urllib.parse.urlparse(url)
        entry = {
            "startedDateTime": started or _now(),
            "time": duration_ms,
            "request": {
                "method": method, "url": url, "httpVersion": "HTTP/1.1",
                "headers": [{"name": str(k), "value": str(v)} for k, v in (req_headers or {}).items()],
                "headersMap": redact_headers(req_headers),
                "queryString": [{"name": k, "value": v} for k, v in urllib.parse.parse_qsl(u.query)],
                "cookies": [{"name": k.strip(), "value": v.strip()} for k, v in
                            _parse_cookies((req_headers or {}).get("Cookie", ""))],
                "postData": redact_body(req_body) if req_body else None,
            },
            "response": {
                "status": status, "statusText": reason or "", "httpVersion": "HTTP/1.1",
                "headers": [{"name": str(k), "value": str(v)} for k, v in (resp_headers or {}).items()],
                "headersMap": redact_headers(resp_headers),
                "cookies": [], "redirectURL": (resp_headers or {}).get("Location", ""),
                "content": redact_body(resp_body) if (resp_body and not tunnel) else None,
            },
            "cache": {}, "timings": {"send": 0, "wait": duration_ms, "receive": 0},
            "_seltranbox": {"note": note, "tunnel": tunnel,
                            "host": u.hostname, "path": u.path or "/",
                            "scheme": u.scheme},
        }
        with self._lock:
            self.entries.append(entry)

    def save(self) -> str | None:
        if not self.path:
            return None
        os.makedirs(os.path.dirname(os.path.abspath(self.path)), exist_ok=True)
        doc = {"log": {"version": "1.2",
                       "creator": {"name": "SeltranBox", "version": "2.0.0"},
                       "pages": [], "entries": self.entries}}
        with open(self.path, "w", encoding="utf-8") as f:
            json.dump(doc, f, ensure_ascii=False, indent=2)
        return self.path

    def summary(self) -> dict:
        hosts = sorted({e["_seltranbox"].get("host", "") for e in self.entries})
        return {"entries": len(self.entries), "hosts": hosts,
                "path": self.path,
                "bytes": os.path.getsize(self.path) if self.path and os.path.isfile(self.path) else 0}

    def clear(self) -> None:
        with self._lock:
            self.entries = []
        self.save()


def _parse_cookies(raw: str):
    for part in str(raw or "").split(";"):
        if "=" in part:
            yield part.split("=", 1)


# --------------------------------------------------------------------------- #
# HTTP 客户端（真实请求，完整响应）
# --------------------------------------------------------------------------- #
class NetClient:
    def __init__(self, policy: Policy, ctx: dict):
        self.p = policy
        self.ctx = ctx
        self.budget = Budget(policy)
        self.session = requests.Session()
        self.session.headers.update({"User-Agent": policy.user_agent, "Accept": "*/*"})
        self.session.max_redirects = 50
        self.har = HarRecorder(policy.har_path if policy.self_capture else "")

    def request(self, method: str, url: str, *, headers: dict | None = None,
                body=None, params: dict | None = None,
                timeout_ms: int | None = None, cap: str = "net.http",
                verify: bool = True, allow_redirects: bool | None = None,
                cookies: dict | None = None, files=None, json_body=None,
                auth=None, proxies: dict | None = None, stream: bool = False) -> dict:
        method = str(method or "GET").upper()
        timeout = timeout_seconds(timeout_ms,
                                  default=float(self.p.limits.get("requestTimeoutMs") or 120_000))
        started, t0 = _now(), time.time()
        try:
            r = self.session.request(
                method, url, headers=headers or {}, data=body, json=json_body,
                params=params, cookies=cookies, files=files, auth=auth,
                timeout=timeout, verify=verify, proxies=proxies,
                allow_redirects=self.p.follow_redirects if allow_redirects is None else allow_redirects,
                stream=False,
            )
            raw = r.content
            text = raw.decode(r.encoding or r.apparent_encoding or "utf-8", "replace")
            dur = int((time.time() - t0) * 1000)
            self.budget.commit(len(raw))
            result = {
                "ok": True, "status": r.status_code, "reason": r.reason, "url": r.url,
                "headers": dict(r.headers),
                "body": text,
                "bodyBase64": base64.b64encode(raw).decode("ascii"),
                "bytes": len(raw), "elapsedMs": dur,
                "encoding": r.encoding, "cookies": dict(r.cookies),
                "history": [{"status": h.status_code, "url": h.url,
                             "headers": dict(h.headers)} for h in r.history],
            }
            if self.p.self_capture:
                self.har.add(method=method, url=r.url, status=r.status_code,
                             req_headers=headers or {}, resp_headers=dict(r.headers),
                             req_body=body if isinstance(body, (str, bytes)) else (json_body or ""),
                             resp_body=raw, started=started, duration_ms=dur,
                             note="self", reason=r.reason)
                self.har.save()
            return result
        except NetError:
            raise
        except requests.RequestException as e:
            raise NetError("E_NETWORK", f"{method} {url} 失败: {str(e)[:300]}") from e

    def fetch(self, url: str, **kw) -> dict:
        return self.request("GET", url, **kw)


def make_client(ctx: dict) -> NetClient:
    return NetClient(Policy.from_context(ctx), ctx)


# --------------------------------------------------------------------------- #
# HTML 解析 / 结构化抽取
# --------------------------------------------------------------------------- #
def _soup(html: str) -> BeautifulSoup:
    try:
        return BeautifulSoup(html or "", "lxml")
    except Exception:
        return BeautifulSoup(html or "", "html.parser")


def select(html: str, selector: str, *, mode: str = "text", attr: str | None = None,
           limit: int = 0) -> list:
    soup = _soup(html or "")
    els = soup.select(selector)
    if limit and limit > 0:
        els = els[:limit]
    out = []
    for el in els:
        if mode == "attr":
            out.append(el.get(attr or "href"))
        elif mode == "html":
            out.append(str(el))
        elif mode == "node":
            out.append({"tag": el.name, "text": el.get_text(" ", strip=True),
                        "attrs": {k: (v if isinstance(v, str) else " ".join(v))
                                  for k, v in el.attrs.items()}})
        else:
            out.append(el.get_text(" ", strip=True))
    return out


def extract(html: str, schema: dict) -> dict:
    """按 {字段名: {selector, mode, attr, multiple, regex}} 抽取结构化数据。"""
    soup = _soup(html or "")
    out = {}
    for key, rule in (schema or {}).items():
        if isinstance(rule, str):
            rule = {"selector": rule}
        sel = rule.get("selector", "")
        mode = rule.get("mode", "text")
        attr = rule.get("attr")
        many = bool(rule.get("multiple"))
        rx = re.compile(rule["regex"]) if rule.get("regex") else None
        vals = []
        for el in soup.select(sel):
            if mode == "attr":
                v = el.get(attr or "href")
            elif mode == "html":
                v = str(el)
            else:
                v = el.get_text(" ", strip=True)
            v = v or ""
            if rx:
                m = rx.search(v)
                v = (m.group(1) if m.lastindex else m.group(0)) if m else ""
            vals.append(v)
        out[key] = vals if many else (vals[0] if vals else None)
    return out


def links(html: str, base: str = "", *, pattern: str | None = None,
          same_host: bool = False, limit: int = 0) -> list[str]:
    soup = _soup(html or "")
    base_host = urllib.parse.urlparse(base).hostname if base else ""
    rx = re.compile(pattern) if pattern else None
    seen, out = set(), []
    for a in soup.find_all("a", href=True):
        href = urllib.parse.urljoin(base, a["href"]) if base else a["href"]
        u = urllib.parse.urlparse(href)
        if u.scheme not in ("http", "https"):
            continue
        if rx and not rx.search(href):
            continue
        if same_host and base_host and u.hostname != base_host:
            continue
        href = urllib.parse.urldefrag(href)[0]
        if href in seen:
            continue
        seen.add(href)
        out.append(href)
        if limit and limit > 0 and len(out) >= limit:
            break
    return out


def table(html: str, selector: str = "table") -> list[list[str]]:
    soup = _soup(html or "")
    node = soup.select_one(selector)
    if not node:
        return []
    rows = []
    for tr in node.find_all("tr"):
        cells = [c.get_text(" ", strip=True) for c in tr.find_all(["th", "td"])]
        if cells:
            rows.append(cells)
    return rows


def to_html_text(html: str) -> str:
    return _soup(html or "").get_text(" ", strip=True)


def regex_all(text: str, pattern: str, group: int = 0) -> list[str]:
    rx = re.compile(pattern)
    return [m.group(group) if m.lastindex is None or group == 0 else
            (m.group(group) if group <= (m.lastindex or 0) else m.group(0))
            for m in rx.finditer(text)]


# --------------------------------------------------------------------------- #
# 队列爬虫（无页数/深度/限速上限）
# --------------------------------------------------------------------------- #
def crawl(client: NetClient, start, *, selector: str | None = None,
          schema: dict | None = None, link_pattern: str | None = None,
          max_pages: int | None = None, depth: int = 2, same_host: bool = False,
          out: str | None = None, out_format: str = "jsonl",
          delay_ms: int | None = None, concurrency: int = 1) -> dict:
    queue = [(str(u), 0) for u in (start if isinstance(start, (list, tuple)) else [start])]
    seen, items, pages = set(), [], []
    d = float(delay_ms or 0) / 1000.0
    maxp = int(max_pages) if max_pages else 0     # 0 = 不限页数（队列耗尽为止）

    while queue and (maxp == 0 or len(pages) < maxp):
        url, dep = queue.pop(0)
        if url in seen:
            continue
        seen.add(url)
        try:
            res = client.request("GET", url, cap="crawler")
        except NetError as e:
            pages.append({"url": url, "error": e.code, "message": e.message})
            continue
        html = res["body"]
        row = {"url": res["url"], "status": res["status"], "bytes": res["bytes"],
               "elapsedMs": res["elapsedMs"], "depth": dep,
               "headers": res["headers"]}
        if selector:
            row["items"] = select(html, selector)
            items.extend(row["items"])
        if schema:
            row["data"] = extract(html, schema)
            items.append(row["data"])
        pages.append(row)
        if dep < int(depth):
            for nxt in links(html, res["url"], pattern=link_pattern, same_host=same_host):
                if nxt not in seen:
                    queue.append((nxt, dep + 1))
        if d > 0:
            time.sleep(d)

    result = {"pages": len(pages), "items": len(items),
              "visited": [x.get("url") for x in pages],
              "data": items, "pages_detail": pages,
              "truncated": len(queue) > 0}
    if out:
        result["out"] = export(items if (selector or schema) else pages, out, out_format)
    return result


def export(rows: list, out: str, fmt: str = "jsonl") -> dict:
    out = os.path.abspath(out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    fmt = (fmt or "jsonl").lower()
    if fmt == "json":
        with open(out, "w", encoding="utf-8") as f:
            json.dump(rows, f, ensure_ascii=False, indent=2, default=str)
    elif fmt in ("csv", "tsv"):
        delim = "\t" if fmt == "tsv" else ","
        flat = []
        for r in rows:
            if isinstance(r, dict):
                flat.append({k: (json.dumps(v, ensure_ascii=False) if isinstance(v, (dict, list)) else v)
                             for k, v in r.items()})
            else:
                flat.append({"value": r})
        keys = sorted({k for r in flat for k in r})
        with open(out, "w", encoding="utf-8", newline="") as f:
            w = csv.DictWriter(f, fieldnames=keys, delimiter=delim, extrasaction="ignore")
            w.writeheader()
            w.writerows(flat)
    else:
        with open(out, "w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps(r, ensure_ascii=False, default=str) + "\n")
    return {"path": out, "rows": len(rows), "format": fmt,
            "bytes": os.path.getsize(out)}


def har_summary(path: str, limit: int = 50) -> dict:
    if not path or not os.path.isfile(path):
        return {"exists": False, "path": path, "entries": 0, "items": []}
    try:
        with open(path, encoding="utf-8") as f:
            entries = json.load(f).get("log", {}).get("entries", [])
    except Exception as e:
        return {"exists": True, "path": path, "entries": 0, "items": [], "parseError": str(e)[:200]}
    items = []
    for e in entries[:max(0, limit)]:
        r, resp, x = e.get("request", {}), e.get("response", {}), e.get("_seltranbox", {})
        items.append({"method": r.get("method"), "url": r.get("url"),
                      "status": resp.get("status"), "host": x.get("host"),
                      "path": x.get("path"), "note": x.get("note"),
                      "tunnel": x.get("tunnel"), "time": e.get("time"),
                      "reqHeaders": r.get("headersMap", {}),
                      "respHeaders": resp.get("headersMap", {}),
                      "reqBodySize": (r.get("postData") or {}).get("size", 0),
                      "respBodySize": (resp.get("content") or {}).get("size", 0)})
    return {"exists": True, "path": os.path.abspath(path), "entries": len(entries),
            "bytes": os.path.getsize(path), "items": items}


# --------------------------------------------------------------------------- #
# 本地抓包代理：HTTP 转发 + HTTPS CONNECT 隧道 + 可选 MITM 解密
# --------------------------------------------------------------------------- #
class _ProxyHandler(socketserver.StreamRequestHandler):
    def _read_headers(self):
        first = self.rfile.readline(65536).decode("latin-1", "replace").strip()
        headers = {}
        while True:
            line = self.rfile.readline(65536)
            if line in (b"\r\n", b"\n", b""):
                break
            if b":" in line:
                k, v = line.decode("latin-1", "replace").split(":", 1)
                headers[k.strip()] = v.strip()
        return first, headers

    def handle(self):
        try:
            first, headers = self._read_headers()
        except Exception:
            return
        if not first:
            return
        parts = first.split()
        if len(parts) < 2:
            return
        method, target = parts[0], parts[1]
        srv: "CaptureProxy" = self.server
        if method.upper() == "CONNECT":
            self._tunnel(target, srv)
        elif target.startswith(("http://", "https://")):
            self._forward(method, target, headers, srv)
        else:
            # 相对形式：Host 头决定目标
            host = headers.get("Host") or headers.get("host")
            if host:
                scheme = "https" if self.server.mitm else "http"
                self._forward(method, f"{scheme}://{host}{target}", headers, srv)
            else:
                self.wfile.write(b"HTTP/1.1 400 Bad Request\r\n\r\n")

    def _tunnel(self, target: str, srv: "CaptureProxy"):
        host, _, port_s = target.rpartition(":")
        port = int(port_s or 443)
        if srv.mitm and srv.ca:
            from capabilities import MitmSession
            MitmSession(srv.ca, srv.rec, srv.policy, note="mitm-decrypted").run(
                self.connection, target)
            return
        t0, started = time.time(), _now()
        try:
            upstream = socket.create_connection((host, port), timeout=10)
        except Exception as e:
            srv.rec.add(method="CONNECT", url=f"https://{target}/", status=0,
                         req_headers={}, resp_headers={}, started=started,
                         note=f"connect-failed: {str(e)[:120]}", tunnel=True)
            srv.rec.save()
            self.wfile.write(b"HTTP/1.1 502 Bad Gateway\r\n\r\n")
            return
        self.wfile.write(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        self.wfile.flush()
        n = srv.pipe(self.connection, upstream)
        srv.rec.add(method="CONNECT", url=f"https://{target}/", status=200,
                     req_headers={}, resp_headers={}, started=started,
                     duration_ms=int((time.time() - t0) * 1000),
                     note=f"HTTPS CONNECT 隧道，双向转发 {n} 字节", tunnel=True)
        srv.rec.save()

    def _forward(self, method: str, url: str, headers: dict, srv: "CaptureProxy"):
        u = urllib.parse.urlparse(url)
        length = int(headers.get("Content-Length", 0) or 0)
        body = self.rfile.read(length) if length else b""
        clean = {k: v for k, v in headers.items()
                 if k.lower() not in ("proxy-connection", "proxy-authorization",
                                      "connection", "host", "content-length")}
        clean["Host"] = u.netloc
        t0, started = time.time(), _now()
        try:
            r = requests.request(method, url, headers=clean, data=body or None,
                                 timeout=srv.timeout_s, allow_redirects=False,
                                 verify=False, stream=False)
            payload = r.content
            srv.rec.add(method=method, url=url, status=r.status_code,
                        req_headers=headers, resp_headers=dict(r.headers),
                        req_body=body, resp_body=payload, started=started,
                        duration_ms=int((time.time() - t0) * 1000),
                        note="proxy", reason=r.reason)
            srv.rec.save()
            head = (f"HTTP/1.1 {r.status_code} {r.reason}\r\n"
                    f"Content-Length: {len(payload)}\r\n")
            for k, v in r.headers.items():
                if k.lower() in ("content-length", "transfer-encoding", "connection"):
                    continue
                head += f"{k}: {v}\r\n"
            self.wfile.write(head.encode("latin-1", "replace") + b"\r\n" + payload)
            self.wfile.flush()
        except Exception as e:
            srv.rec.add(method=method, url=url, status=0, req_headers=headers,
                        resp_headers={}, started=started,
                        note=f"proxy-error: {str(e)[:200]}")
            srv.rec.save()
            self.wfile.write(b"HTTP/1.1 502 Bad Gateway\r\n\r\n")


class _ThreadingTCPServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


class CaptureProxy:
    def __init__(self, policy: Policy, har_path: str, port: int = 8899,
                 host: str = "127.0.0.1", mitm: bool = False):
        self.policy = policy
        self.rec = HarRecorder(har_path)
        self.port, self.host = port, host
        self.timeout_s = timeout_seconds(policy.limits.get("requestTimeoutMs"),
                                          default=120_000) or 120.0
        self.mitm = bool(mitm or policy.mitm)
        self.ca = None
        if self.mitm:
            from capabilities import CertAuthority
            ca_dir = os.path.join(policy.run_dir or ".", "ca") if policy.run_dir \
                else os.path.join(os.path.dirname(os.path.abspath(har_path)), "ca")
            self.ca = CertAuthority(ca_dir)
        self.server = _ThreadingTCPServer((host, port), _ProxyHandler)
        self.server.policy = policy
        self.server.rec = self.rec
        self.server.timeout_s = self.timeout_s
        self.server.mitm = self.mitm
        self.server.ca = self.ca
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def start(self):
        self.thread.start()
        info = {"host": self.host, "port": self.port, "har": self.rec.path,
                "mitm": self.mitm}
        if self.ca:
            info["ca"] = self.ca.info()
        return info

    def stop(self):
        self.server.shutdown()
        self.server.server_close()
        self.rec.save()
        return self.rec.summary()

    def serve_forever(self):
        self.start()
        try:
            self.thread.join()
        except KeyboardInterrupt:
            self.stop()

    @staticmethod
    def pipe(a: socket.socket, b: socket.socket) -> int:
        total = [0]

        def one(src, dst):
            try:
                while True:
                    data = src.recv(65536)
                    if not data:
                        break
                    dst.sendall(data)
                    total[0] += len(data)
            except Exception:
                pass
            finally:
                try:
                    dst.shutdown(socket.SHUT_WR)
                except Exception:
                    pass

        t1 = threading.Thread(target=one, args=(a, b), daemon=True)
        t2 = threading.Thread(target=one, args=(b, a), daemon=True)
        t1.start(); t2.start(); t1.join(); t2.join()
        try:
            b.close()
        except Exception:
            pass
        return total[0]


_ThreadingTCPServer.pipe = staticmethod(CaptureProxy.pipe)
