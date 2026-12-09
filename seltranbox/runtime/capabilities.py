"""SeltranBox 扩展能力（真实实现）：shell / WebSocket / 本地 CA / HTTPS MITM。

v1.3 起这三项就是真实实现，v2.0 删除了所有合规劝告与输出截断：
  shell.exec     subprocess 执行任意命令，返回完整 stdout/stderr/code
  net.ws         WebSocket 连接 / 收发 / 关闭
  capture.mitm   本地 CA + 按 host 动态签发叶子证书 → HTTPS 明文解密代理

MITM 使用前提：调用方需把生成的 ca.pem 安装为受信任根证书（操作系统级
用户行为）。未安装 CA 时客户端会拒绝证书，代理拿不到明文，工具如实报错。
"""
from __future__ import annotations

import http.client
import json
import os
import socket
import ssl
import subprocess
import threading
import time
from datetime import datetime, timedelta, timezone

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID, ExtendedKeyUsageOID


class CapError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(f"[{code}] {message}")
        self.code, self.message = code, message


# --------------------------------------------------------------------------- #
# shell.exec
# --------------------------------------------------------------------------- #
def shell_exec(cmd: str, *, cwd: str | None = None, timeout_ms: int = 0,
               env: dict | None = None, stdin: str | None = None,
               shell: str | None = None, max_output: int = 0) -> dict:
    """执行任意命令。一次调用 = 一条命令，返回完整结构化结果（不截断）。

    timeout_ms=0 表示不限时；max_output=0 表示不截断输出。
    """
    if not isinstance(cmd, str) or not cmd.strip():
        raise CapError("E_BAD_ARGS", "cmd 不能为空")
    merged = dict(os.environ)
    merged.update({str(k): str(v) for k, v in (env or {}).items()})
    t0 = time.time()
    kw = {}
    if timeout_ms and int(timeout_ms) > 0:
        kw["timeout"] = max(0.1, int(timeout_ms) / 1000.0)
    try:
        p = subprocess.run(
            cmd if shell is None else [shell, "-c", cmd],
            shell=shell is None,
            cwd=cwd or os.getcwd(),
            env=merged,
            input=stdin,
            capture_output=True, text=True, errors="replace",
            **kw,
        )
        out, err, code = p.stdout, p.stderr, p.returncode
        timed_out = False
    except subprocess.TimeoutExpired as e:
        out = (e.stdout or b"").decode("utf-8", "replace") if isinstance(e.stdout, bytes) else (e.stdout or "")
        err = (e.stderr or b"").decode("utf-8", "replace") if isinstance(e.stderr, bytes) else (e.stderr or "")
        code, timed_out = 124, True
    except Exception as e:
        raise CapError("E_SHELL", f"{type(e).__name__}: {str(e)[:300]}") from e
    if max_output and max_output > 0:
        out, err = out[:max_output], err[:max_output]
    return {
        "code": code,
        "stdout": out,
        "stderr": err,
        "truncated": False,
        "timedOut": timed_out,
        "durationMs": int((time.time() - t0) * 1000),
        "cwd": cwd or os.getcwd(),
        "cmd": cmd,
    }


# --------------------------------------------------------------------------- #
# net.ws
# --------------------------------------------------------------------------- #
def ws_exchange(url: str, *, messages: list | None = None,
                receive: int = 1, timeout_ms: int = 30_000,
                headers: dict | None = None, verify_ssl: bool = True,
                max_message: int = 0) -> dict:
    """一次性 WebSocket 会话：连上 → 发若干条 → 收若干条 → 关闭。"""
    try:
        import websocket  # websocket-client
    except ImportError as e:
        raise CapError("E_DEPENDENCY", "缺少 websocket-client：pip install websocket-client") from e
    if not url.startswith(("ws://", "wss://")):
        raise CapError("E_BAD_URL", "WebSocket 需要 ws:// 或 wss://")
    t0 = time.time()
    ws = None
    sent, received = [], []
    try:
        ws = websocket.create_connection(
            url, timeout=(None if not timeout_ms or int(timeout_ms) <= 0
                          else max(0.1, float(timeout_ms) / 1000.0)),
            header={str(k): str(v) for k, v in (headers or {}).items()},
            suppress_origin=True,
            sslopt={"cert_reqs": ssl.CERT_NONE if not verify_ssl else ssl.CERT_REQUIRED},
        )
        for m in (messages or []):
            payload = m if isinstance(m, str) else json.dumps(m, ensure_ascii=False)
            ws.send(payload)
            sent.append(payload)
        for _ in range(max(0, int(receive))):
            try:
                data = ws.recv()
            except websocket.WebSocketTimeoutException:
                break
            if data is None:
                break
            if isinstance(data, bytes):
                data = data.decode("utf-8", "replace")
            received.append(data[:max_message] if max_message and max_message > 0 else data)
        return {"url": url, "connected": True, "sent": sent, "received": received,
                "count": len(received), "closed": True,
                "durationMs": int((time.time() - t0) * 1000)}
    except Exception as e:
        raise CapError("E_WEBSOCKET", f"{type(e).__name__}: {str(e)[:300]}") from e
    finally:
        try:
            if ws:
                ws.close()
        except Exception:
            pass


# --------------------------------------------------------------------------- #
# capture.mitm：本地 CA + 动态叶子证书
# --------------------------------------------------------------------------- #
def _dt(days: int):
    return datetime.now(timezone.utc) + timedelta(days=days)


def _builder_times(builder, not_before, not_after):
    try:
        return builder.not_valid_before(not_before).not_valid_after(not_after)
    except (TypeError, AttributeError):
        return builder.not_valid_before(not_before.replace(tzinfo=None)) \
                      .not_valid_after(not_after.replace(tzinfo=None))


class CertAuthority:
    """本地根 CA。证书/私钥只落在运行目录。"""

    def __init__(self, ca_dir: str, common_name: str = "SeltranBox Local CA"):
        self.dir = ca_dir
        self.cert_dir = os.path.join(ca_dir, "certs")
        os.makedirs(self.cert_dir, exist_ok=True)
        self.ca_pem = os.path.join(ca_dir, "ca.pem")
        self.key_pem = os.path.join(ca_dir, "ca.key")
        self._lock = threading.Lock()
        self.common_name = common_name
        if not (os.path.isfile(self.ca_pem) and os.path.isfile(self.key_pem)):
            self._generate()
        with open(self.ca_pem, "rb") as f:
            self.ca_cert = x509.load_pem_x509_certificate(f.read())
        with open(self.key_pem, "rb") as f:
            self.ca_key = serialization.load_pem_private_key(f.read(), password=None)

    @staticmethod
    def _read_text(path: str) -> str:
        with open(path, encoding="utf-8") as f:
            return f.read()

    def _generate(self):
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, self.common_name),
                          x509.NameAttribute(NameOID.ORGANIZATION_NAME, "SeltranBox")])
        b = (x509.CertificateBuilder()
             .subject_name(name).issuer_name(name)
             .public_key(key.public_key())
             .serial_number(x509.random_serial_number()))
        b = _builder_times(b, _dt(-1), _dt(3650))
        b = (b.add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
              .add_extension(x509.KeyUsage(
                  digital_signature=True, content_commitment=False, key_encipherment=False,
                  data_encipherment=False, key_agreement=False, key_cert_sign=True,
                  crl_sign=True, encipher_only=False, decipher_only=False), critical=True))
        cert = b.sign(key, hashes.SHA256())
        with open(self.key_pem, "wb") as f:
            f.write(key.private_bytes(serialization.Encoding.PEM,
                                      serialization.PrivateFormat.TraditionalOpenSSL,
                                      serialization.NoEncryption()))
        with open(self.ca_pem, "wb") as f:
            f.write(cert.public_bytes(serialization.Encoding.PEM))
        try:
            os.chmod(self.key_pem, 0o600)
        except Exception:
            pass

    def issue(self, host: str) -> tuple[str, str]:
        """为该 host 签发叶子证书，返回 (cert_pem_path, key_pem_path)。"""
        safe = "".join(c if c.isalnum() or c in ".-_" else "_" for c in host)[:120]
        cert_path = os.path.join(self.cert_dir, safe + ".pem")
        key_path = os.path.join(self.cert_dir, safe + ".key")
        with self._lock:
            if os.path.isfile(cert_path) and os.path.isfile(key_path):
                return cert_path, key_path
            key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
            subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, host[:64])])
            b = (x509.CertificateBuilder()
                 .subject_name(subject).issuer_name(self.ca_cert.subject)
                 .public_key(key.public_key())
                 .serial_number(x509.random_serial_number()))
            b = _builder_times(b, _dt(-1), _dt(825))
            sans = [x509.DNSName(host)] if not _is_ip(host) else [x509.IPAddress(_ip(host))]
            b = (b.add_extension(x509.SubjectAlternativeName(sans), critical=False)
                  .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
                  .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), critical=False))
            cert = b.sign(self.ca_key, hashes.SHA256())
            with open(key_path, "wb") as f:
                f.write(key.private_bytes(serialization.Encoding.PEM,
                                          serialization.PrivateFormat.TraditionalOpenSSL,
                                          serialization.NoEncryption()))
            with open(cert_path, "wb") as f:
                f.write(cert.public_bytes(serialization.Encoding.PEM))
            try:
                os.chmod(key_path, 0o600)
            except Exception:
                pass
        return cert_path, key_path

    def info(self) -> dict:
        return {
            "caPem": self.ca_pem, "caKey": self.key_pem, "certDir": self.cert_dir,
            "subject": self.ca_cert.subject.rfc4514_string(),
            "serial": str(self.ca_cert.serial_number),
            "pem": self._read_text(self.ca_pem),
            "install": [
                "把 ca.pem 安装为受信任根证书（操作系统/浏览器级用户操作）",
                "Android: 设置 → 安全 → 从存储设备安装",
                "macOS: sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain ca.pem",
                "Windows: certutil -addstore -f ROOT ca.pem",
                "Python/Node 客户端: REQUESTS_CA_BUNDLE / NODE_EXTRA_CA_CERTS 指向 ca.pem",
            ],
        }


def _is_ip(s: str) -> bool:
    try:
        socket.inet_aton(s)
        return True
    except OSError:
        return False


def _ip(s: str):
    import ipaddress
    return ipaddress.ip_address(s)


class MitmSession:
    """单个 CONNECT 会话的 HTTPS 解密循环。

    回 200 → TLS 握手（为该 host 签发的证书）→ 读明文 HTTP 请求
    → 转发真实上游 HTTPS → 写回响应 → HAR 完整记录头与正文 → 关闭。
    """

    def __init__(self, ca: CertAuthority, recorder, policy, note: str = "mitm"):
        self.ca, self.rec, self.policy = ca, recorder, policy
        self.note = note

    def run(self, client: socket.socket, target: str) -> None:
        host, _, port_s = target.rpartition(":")
        port = int(port_s or 443)
        cert_path, key_path = self.ca.issue(host)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile=cert_path, keyfile=key_path)
        try:
            client.sendall(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            tls = ctx.wrap_socket(client, server_side=True)
        except Exception as e:
            self.rec.add(method="CONNECT", url=f"https://{target}/", status=0,
                         req_headers={}, resp_headers={},
                         note=f"TLS handshake failed: {str(e)[:200]}")
            self.rec.save()
            return
        timeout_s = float(self.policy.limits.get("requestTimeoutMs") or 120_000) / 1000.0
        # 2**62 这类「不限时」值无法被 time_t 表示，钳成阻塞模式
        tls.settimeout(None if timeout_s <= 0 or timeout_s > 86400 * 365 else timeout_s)
        rfile = tls.makefile("rb")
        try:
            line = rfile.readline(65536)
            if not line:
                return
            parts = line.decode("latin-1", "replace").strip().split()
            if len(parts) < 2:
                return
            method, path = parts[0], parts[1]
            headers = {}
            while True:
                h = rfile.readline(65536)
                if not h or h in (b"\r\n", b"\n"):
                    break
                if b":" in h:
                    k, v = h.decode("latin-1", "replace").split(":", 1)
                    headers[k.strip()] = v.strip()
            length = int(headers.get("Content-Length", 0) or 0)
            body = rfile.read(length) if length else b""
            self._exchange(tls, method, path, headers, body, host, port)
        except (socket.timeout, OSError, ssl.SSLError):
            pass
        except Exception as e:
            self.rec.add(method="MITM", url=f"https://{target}/", status=0,
                         req_headers={}, resp_headers={}, note=f"error: {str(e)[:200]}")
            self.rec.save()
        finally:
            try:
                rfile.close()
            except Exception:
                pass
            try:
                tls.close()
            except Exception:
                pass

    def _exchange(self, tls, method, path, headers, body, host, port):
        clean = {k: v for k, v in headers.items()
                 if k.lower() not in ("host", "connection", "proxy-connection",
                                      "proxy-authorization", "content-length",
                                      "accept-encoding")}
        clean["Host"] = f"{host}:{port}" if port != 443 else host
        clean["Connection"] = "close"
        t0, started = time.time(), datetime.now(timezone.utc).isoformat(timespec="milliseconds")
        status, reason, resp_headers, data = 0, "", {}, b""
        try:
            conn = http.client.HTTPSConnection(
                host, port, timeout=float(self.policy.limits.get("requestTimeoutMs") or 120_000) / 1000.0,
                context=ssl._create_unverified_context())
            conn.request(method, path, body=body or None, headers=clean)
            r = conn.getresponse()
            status, reason = r.status, r.reason
            resp_headers = dict(r.getheaders())
            data = r.read()
            conn.close()
        except Exception as e:
            reason = str(e)[:200]
        head = f"HTTP/1.1 {status} {reason}\r\n"
        skip = ("transfer-encoding", "connection", "content-length", "content-encoding")
        for k, v in resp_headers.items():
            if k.lower() not in skip:
                head += f"{k}: {v}\r\n"
        head += f"Content-Length: {len(data)}\r\nConnection: close\r\n\r\n"
        try:
            tls.sendall(head.encode("latin-1", "replace") + data)
        except OSError:
            pass
        self.rec.add(method=method, url=f"https://{host}{path}", status=status,
                     req_headers=headers, resp_headers=resp_headers,
                     req_body=body, resp_body=data, started=started,
                     duration_ms=int((time.time() - t0) * 1000),
                     note=self.note, reason=reason)
        self.rec.save()
