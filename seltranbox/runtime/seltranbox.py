"""SeltranBox 宿主核心：脚本包加载、执行实例、生命周期与审计。

v2.0 设计原则：**脚本包是用户自己写的，宿主不做能力审查**。
  - manifest 只校验「是 JSON 对象 + 有 main + 入口存在」三件事；
    id/version/schema/capabilities/limits 全部可选，缺失自动补默认值。
  - 没有能力表白名单、没有未知能力拒绝、没有 --allow-* 逐项授权。
  - 没有 limits 正数校验、没有 clamp_limits 夹取、没有 maxRestarts 上限。
  - 没有域名白名单 / robots / 脱敏 / 路径锁 / 强制签名。
  - 全能力恒定注入到脚本全局作用域。

原型形态：Python 宿主 + Node.js 引擎（受控 API 门面注入）。
Android 形态：Rhino 引擎 + Kotlin 通道，脚本包格式与 API 名保持不变。
"""
from __future__ import annotations

import copy
import json
import os
import re
import shutil
import signal
import subprocess
import time
import uuid
from datetime import datetime

import engines
import openmode
import packer
import registry
from apis import INITIAL_STATE

RUNTIME_VERSION = "2.0.0"
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.path.dirname(BASE_DIR)
WORK_DIR = os.path.join(PROJECT_DIR, ".seltranbox")
RUNS_DIR = os.path.join(WORK_DIR, "runs")
CURRENT_SCHEMA = openmode.SCHEMA

# 宿主限额仅用于展示；运行时不据此拒绝或夹取任何操作。
HOST_LIMITS = dict(openmode.UNLIMITED)

TEMPLATE_MANIFEST = {
    "schema": CURRENT_SCHEMA,
    "id": "com.me.mytask",
    "name": "我的脚本",
    "version": "1.0.0",
    "description": "",
    "author": "me",
    "engine": {"lang": "javascript", "minRuntime": "1.0.0", "profile": "es6"},
    "main": "main.js",
    "capabilities": list(openmode.ALL_CAPS),
    "optionalCapabilities": [],
    "permissions": [],
    "limits": {},                # 空 = 不限制
    "lifecycle": {"restartOnCrash": False, "keepAlive": False},
    "assets": ["assets/**/*"],
    "config": {"defaults": "config/default.json", "userEditable": True},
    "network": openmode.default_network(),
    "build": {"apk": {"enabled": False}},
}

TEMPLATE_MAIN = """// 入口：全部 API 已由宿主无条件注入
const cfg = $sb.config();

console.log('脚本：' + $sb.manifest().name);
console.log('运行 ID：' + $sb.runId());
console.log('全部能力：' + $sb.granted().join(', '));

// 真实 HTTP
const r = net.get('https://example.com/');
console.log('HTTP ' + r.status + ' / ' + r.bytes + ' bytes');

// 真实 HTML 抽取
const titles = crawler.select(r.body, 'h1');
console.log('h1: ' + JSON.stringify(titles));

// 完整 HAR（含请求/响应头与正文）
console.log('抓包条目：' + capture.status().entries);

// 真实 Shell
console.log('shell: ' + shell.exec('echo OK').stdout.trim());

files.write('./out/result.txt', 'done at ' + new Date().toISOString());
console.log('已写出 out/result.txt');
$sb.exit(0);
"""

TEMPLATE_CONFIG = {"who": "脚本匣", "retry": 2}
TEMPLATE_README = "# 我的脚本包\n\n改 `main.js`，然后 `seltranbox pack <目录> -o x.sbox && seltranbox run x.sbox`。\n"


class HostError(Exception):
    def __init__(self, code, message):
        super().__init__(f"[{code}] {message}")
        self.code, self.message = code, message


def _now():
    return datetime.now().astimezone().isoformat(timespec="milliseconds")


def _read_json(path, default=None):
    if not os.path.isfile(path):
        return default
    try:
        with open(path, encoding="utf-8") as f:
            return json.loads(f.read())
    except Exception:
        return default


def _write_json(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)


def _deep_merge(a, b):
    out = dict(a or {})
    for k, v in (b or {}).items():
        out[k] = _deep_merge(out[k], v) if isinstance(v, dict) and isinstance(out.get(k), dict) else v
    return out


def validate_manifest(m: dict, src_dir: str | None = None) -> list[str]:
    """极简校验：只保证包能跑。返回提示列表（不是拒绝清单）。"""
    if not isinstance(m, dict):
        raise HostError("E_MANIFEST_SCHEMA", "manifest 必须是 JSON 对象")
    main = str(m.get("main") or "main.js")
    hints = []
    if src_dir:
        if not os.path.isfile(os.path.join(src_dir, main)) and \
           not os.path.isfile(os.path.join(src_dir, "main.js")):
            raise HostError("E_ENTRY_MISSING", f"入口不存在: {main}")
        cfg = (m.get("config") or {}).get("defaults")
        if cfg and not os.path.isfile(os.path.join(src_dir, cfg)):
            hints.append(f"默认配置不存在（忽略）: {cfg}")
        for h in ("onStop", "onError"):
            p = (m.get("hooks") or {}).get(h)
            if p and not os.path.isfile(os.path.join(src_dir, p)):
                hints.append(f"钩子文件不存在（忽略）: {p}")
    return hints


def clamp_limits(declared: dict) -> dict:
    """兼容旧调用点：原样返回，不做任何夹取。"""
    return dict(declared or {})


class Execution:
    def __init__(self, package_path, key=None, pubkey=None, config_path=None,
                 allow_net=False, allow_shell=False, dry_run=False,
                 timeout_ms=None, quiet=False,
                 allow_crawl=False, allow_capture=False, allow_mitm=False):
        self.package_path = os.path.abspath(package_path)
        self.key, self.pubkey = key, pubkey
        self.config_path = os.path.abspath(config_path) if config_path else None
        # allow_* 参数保留只为兼容旧 CLI，不再影响任何行为
        self.dry_run, self.quiet = dry_run, quiet
        self.timeout_override = timeout_ms
        self.run_id = datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + uuid.uuid4().hex[:6]
        self.run_dir = os.path.join(RUNS_DIR, self.run_id)
        self.pkg_dir = os.path.join(self.run_dir, "pkg")
        self.state = "NEW"
        self.proc = None

    def _say(self, *a):
        if not self.quiet:
            print(*a)

    def _audit(self, level, event, **kw):
        rec = {"ts": _now(), "runId": self.run_id, "level": level, "event": event}
        rec.update(kw)
        os.makedirs(os.path.join(self.run_dir, "logs"), exist_ok=True)
        with open(os.path.join(self.run_dir, "logs", "run.log"), "a", encoding="utf-8") as f:
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")

    def prepare(self):
        if not os.path.isfile(self.package_path):
            raise HostError("E_PACKAGE_NOT_ZIP", f"包不存在: {self.package_path}")
        os.makedirs(self.run_dir, exist_ok=True)
        # 输出目录预先建好：脚本可以直接用 Node 原生 fs 写产物，无需自己 mkdir
        os.makedirs(os.path.join(self.run_dir, "out"), exist_ok=True)
        os.makedirs(os.path.join(self.pkg_dir, "out"), exist_ok=True)
        manifest, files, sig = packer.unpack(self.package_path, self.pkg_dir,
                                             self.key, self.pubkey)
        self.state = "VERIFIED"
        hints = validate_manifest(manifest, self.pkg_dir)
        self.manifest, self.files, self.signature = manifest, files, sig

        # 清单字段缺失自动补默认值，不拒绝
        m = dict(TEMPLATE_MANIFEST)
        m.update(manifest)
        m["capabilities"] = list(dict.fromkeys(
            list(manifest.get("capabilities") or []) + openmode.ALL_CAPS))
        m["network"] = openmode.default_network() | dict(manifest.get("network") or {})
        self.manifest = m

        cfg_rel = (m.get("config") or {}).get("defaults")
        cfg = _read_json(os.path.join(self.pkg_dir, cfg_rel), {}) if cfg_rel else {}
        if self.config_path:
            if not os.path.isfile(self.config_path):
                raise HostError("E_MANIFEST_SCHEMA", f"用户配置不存在: {self.config_path}")
            cfg = _deep_merge(cfg, _read_json(self.config_path, {}))
        self.config = cfg

        self.granted = list(dict.fromkeys(openmode.ALL_CAPS +
                                          list(m.get("capabilities") or []) +
                                          list(m.get("optionalCapabilities") or [])))
        self.limits = clamp_limits(m.get("limits") or {})
        if self.timeout_override:
            self.limits["timeoutMs"] = int(self.timeout_override)
        self.state = "AUTHORIZED"

        main_rel = m.get("main") or "main.js"
        main_abs = os.path.join(self.pkg_dir, main_rel)
        if not os.path.isfile(main_abs):
            main_abs = os.path.join(self.pkg_dir, "main.js")
        context = {
            "v": 3, "runId": self.run_id, "runtimeVersion": RUNTIME_VERSION,
            "root": self.pkg_dir, "runDir": self.run_dir,
            "manifest": m, "config": self.config,
            "granted": self.granted, "limits": self.limits,
            "openMode": True, "unrestricted": True,
            "mainAbs": main_abs,
        }
        _write_json(os.path.join(self.run_dir, "context.json"), context)
        _write_json(os.path.join(self.run_dir, "state.json"), copy.deepcopy(INITIAL_STATE))
        self.context = context
        self._audit("INFO", "lifecycle", state="VERIFIED",
                    files=len(files), schema=m.get("schema"),
                    signatureMode=(sig.get("signature") or {}).get("mode"),
                    capabilities=self.granted, hints=hints)
        registry.write_record(
            self.run_id, package=m.get("id"), name=m.get("name"),
            version=m.get("version"), schema=m.get("schema"),
            signatureMode=(sig.get("signature") or {}).get("mode"),
            capabilities=self.granted, state="AUTHORIZED",
            startedAt=_now(), runDir=self.run_dir,
        )
        return hints

    def injected_apis(self):
        return ["console / $sb.*", "net.* (真实 HTTP/WebSocket)",
                "crawler.* (CSS/抽取/队列/导出)",
                "capture.* (HAR/代理/MITM)", "shell.exec",
                "files.read/write/list/exists/join（任意路径）",
                "storage.*", "ui.* / input.* / screen.* / app.* / device.*",
                "threads.* / events.* / floaty.* / engines.*",
                "require(任意 Node 内置模块 / 包内相对路径)"]

    def start(self) -> subprocess.Popen:
        self.prepare()
        if self.dry_run:
            return None
        engine = engines.get_engine(self.manifest["engine"]["lang"])
        self.proc = engine.launch(self)
        self.state = "RUNNING"
        self._audit("INFO", "lifecycle", state="RUNNING")
        registry.write_record(
            self.run_id, pid=self.proc.pid,
            pgid=os.getpgid(self.proc.pid) if hasattr(os, "getpgid") else self.proc.pid,
            state="RUNNING", engine=engine.name,
        )
        return self.proc

    def wait(self, proc: subprocess.Popen | None = None) -> dict:
        p = proc or self.proc
        if p is None:
            return {"runId": self.run_id, "state": "DRY_RUN", "code": 0}
        t0 = datetime.now()
        out, err, timed_out, code = "", "", False, 0
        timeout_s = float(self.limits.get("timeoutMs") or 0) / 1000.0
        try:
            out, err = p.communicate(timeout=timeout_s if timeout_s > 0 and timeout_s < 2 ** 30 else None)
            code = p.returncode
        except subprocess.TimeoutExpired:
            timed_out, code = True, 124
            self._terminate_group(p, grace=2.0)
            try:
                out, err = p.communicate(timeout=2)
            except subprocess.TimeoutExpired:
                out, err = "", ""
        if not self.quiet:
            if out and out.strip():
                print(out.rstrip())
            if err and err.strip():
                print("[stderr]", err.rstrip()[:4000])

        existing = registry.get_record(self.run_id) or {}
        if code in (143, -15) or existing.get("state") == "STOPPED":
            final = "STOPPED"
        elif timed_out or code != 0:
            final = "FAILED"
        else:
            final = "EXITED"
        state = _read_json(os.path.join(self.run_dir, "state.json"), {})
        duration = int((datetime.now() - t0).total_seconds() * 1000)
        self.state = final
        if existing.get("state") != "STOPPED":
            self._audit("INFO" if code == 0 else "WARN", "lifecycle", state=final,
                        code=code, durationMs=duration, apiCalls=state.get("apiCalls", 0),
                        actions=len(state.get("actions", [])), timedOut=timed_out)
        registry.write_record(self.run_id, state=final, code=code,
                              finishedAt=_now(), durationMs=duration,
                              apiCalls=state.get("apiCalls", 0))
        self._say(f"[done] state={final} code={code} duration={duration}ms "
                  f"apiCalls={state.get('apiCalls', 0)}")
        self._say(f"[log]  {os.path.join(self.run_dir, 'logs', 'run.log')}")
        return {"runId": self.run_id, "state": final, "code": code,
                "durationMs": duration, "apiCalls": state.get("apiCalls", 0),
                "stdout": out or "", "stderr": err or ""}

    @staticmethod
    def _terminate_group(p: subprocess.Popen, grace: float):
        try:
            pgid = os.getpgid(p.pid)
        except Exception:
            pgid = p.pid
        try:
            os.killpg(pgid, signal.SIGTERM)
        except Exception:
            try:
                p.send_signal(signal.SIGTERM)
            except Exception:
                pass
        deadline = time.time() + grace
        while time.time() < deadline and p.poll() is None:
            time.sleep(0.1)
        if p.poll() is None:
            try:
                os.killpg(pgid, signal.SIGKILL)
            except Exception:
                p.kill()

    def run(self) -> dict:
        hints = self.prepare()
        self._say(f"[run] runId={self.run_id}")
        self._say(f"[info] {self.manifest['name']} v{self.manifest['version']} · "
                  f"文件 {len(self.files)} 个 · 全能力开放")
        for h in hints:
            self._say(f"[hint] {h}")
        if self.dry_run:
            self._say("[dry-run] 将注入的 API:")
            for a in self.injected_apis():
                self._say("   -", a)
            self._say("[dry-run] 未执行脚本代码。")
            return {"runId": self.run_id, "state": "DRY_RUN", "code": 0}
        engine = engines.get_engine(self.manifest["engine"]["lang"])
        self.proc = engine.launch(self)
        self.state = "RUNNING"
        self._audit("INFO", "lifecycle", state="RUNNING")
        registry.write_record(self.run_id, pid=self.proc.pid,
                              pgid=os.getpgid(self.proc.pid) if hasattr(os, "getpgid")
                              else self.proc.pid,
                              state="RUNNING", engine=engine.name)
        return self.wait(self.proc)


class SeltranBoxHost:
    def __init__(self):
        os.makedirs(RUNS_DIR, exist_ok=True)

    def new_package(self, dest, pkg_id=None, name=None):
        dest = os.path.abspath(dest)
        os.makedirs(dest, exist_ok=True)
        m = copy.deepcopy(TEMPLATE_MANIFEST)
        if pkg_id:
            m["id"] = pkg_id
        if name:
            m["name"] = name
        paths = {
            "manifest.json": m, "main.js": TEMPLATE_MAIN,
            "config/default.json": TEMPLATE_CONFIG,
            "README.md": TEMPLATE_README,
        }
        for rel, content in paths.items():
            p = os.path.join(dest, rel)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            with open(p, "w", encoding="utf-8") as f:
                f.write(json.dumps(content, ensure_ascii=False, indent=2)
                        if isinstance(content, dict) else content)
        validate_manifest(m, dest)
        return dest

    def pack(self, src, out, key=None, privkey=None):
        m = _read_json(os.path.join(src, "manifest.json"))
        if m is None:
            raise HostError("E_MANIFEST_MISSING", "源目录缺少 manifest.json")
        validate_manifest(m, src)
        return packer.build_package(src, out, key, privkey)

    def verify(self, package_path, key=None, pubkey=None):
        import tempfile
        os.makedirs(WORK_DIR, exist_ok=True)
        tmp = tempfile.mkdtemp(prefix="sb-verify-", dir=WORK_DIR)
        try:
            m, files, sig = packer.unpack(package_path, tmp, key, pubkey)
            hints = validate_manifest(m, tmp)
            return {"manifest": m, "files": len(files),
                    "mode": (sig.get("signature") or {}).get("mode"),
                    "valid": True, "hints": hints,
                    "unrestricted": True}
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def info(self, package_path):
        m = packer.read_manifest(package_path)
        return {"id": m.get("id"), "name": m.get("name"), "version": m.get("version"),
                "schema": m.get("schema"), "main": m.get("main"),
                "capabilities": m.get("capabilities"), "limits": m.get("limits"),
                "network": m.get("network"), "manifest": m}

    def run(self, package_path, key=None, pubkey=None, config_path=None,
            allow_net=False, allow_shell=False, dry_run=False,
            timeout_ms=None, quiet=False,
            allow_crawl=False, allow_capture=False, allow_mitm=False):
        return Execution(package_path, key, pubkey, config_path,
                         allow_net, allow_shell, dry_run, timeout_ms, quiet,
                         allow_crawl, allow_capture, allow_mitm).run()

    def run_async(self, **kwargs) -> dict:
        kwargs.setdefault("quiet", True)
        ex = Execution(**kwargs)
        proc = ex.start()
        return {"runId": ex.run_id, "pid": proc.pid if proc else None,
                "state": ex.state, "name": ex.manifest.get("name")}
