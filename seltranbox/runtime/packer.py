"""SeltranBox 脚本包打包器：目录 <-> .sbox，完整性清单与可选签名。

v2.0 关键改动（用户要的是「脚本固定脚本包可以自写再运行」）：
  - **签名不再是运行前提**：手写 zip / 手写目录，只要有 manifest.json + 入口文件就能跑。
    signature.json 缺失时按 digest-only 自动生成一份留档，不拒绝加载。
  - 删除单文件 2MiB / 总 32MiB / 512 文件数上限：脚本包可含任意资源。
  - 允许符号链接（按普通文件处理）、允许任意文件名。
  - 保留唯一的必要校验：路径规范化（防解压写到包外），这是文件系统安全，
    不是对脚本能力的限制。

`.sbox` = 一个 ZIP，根目录直接含 manifest.json：
  manifest.json   ★ 必需
  signature.json    可选（打包器自动生成；缺失时加载器自动补）
  main.js           入口，路径由 manifest.main 指定
  lib/ assets/ config/ hooks/  任意目录
"""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import zipfile
from datetime import datetime, timezone

import signing

SIGNATURE_NAME = "signature.json"
SCHEMA_SIG = "seltranbox-signature/3"
LEGACY_SIG_SCHEMAS = {"scriptbox-signature/1", "seltranbox-signature/1",
                      "seltranbox-signature/2", "seltranbox-signature/3"}


class PackageError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(f"[{code}] {message}")
        self.code = code
        self.message = message


def _now() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _hash_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _read_bytes(path: str) -> bytes:
    with open(path, "rb") as f:
        return f.read()


def _read_text(path: str) -> str:
    with open(path, encoding="utf-8") as f:
        return f.read()


def canonical_bytes(manifest_hash: str, files: list[dict]) -> bytes:
    ordered = sorted(files, key=lambda x: x["path"])
    lines = [f"manifest:{manifest_hash}"]
    lines += [f"{f['path']}:{f['sha256']}:{f['size']}" for f in ordered]
    return "\n".join(lines).encode("utf-8")


def _safe_member(name: str) -> str:
    """路径规范化：去掉盘符/绝对路径/..，防止解压写到包外。"""
    n = name.replace("\\", "/")
    if not n or n.startswith("/") or ":" in n.split("/")[0]:
        raise PackageError("E_PATH_TRAVERSAL", f"非法路径: {name}")
    parts = [p for p in n.split("/") if p not in ("", ".", "..")]
    if not parts:
        raise PackageError("E_PATH_TRAVERSAL", f"非法路径: {name}")
    return "/".join(parts)


def _iter_source(src: str):
    skip_dirs = {".git", "__pycache__", ".seltranbox", ".scriptbox", ".idea", ".gradle"}
    for dirpath, dirnames, filenames in os.walk(src):
        dirnames[:] = [d for d in dirnames if d not in skip_dirs and not d.startswith(".")]
        for fn in sorted(filenames):
            if fn.startswith(".") or fn.endswith(".sbox"):
                continue
            full = os.path.join(dirpath, fn)
            if not os.path.isfile(full):
                continue
            rel = os.path.relpath(full, src).replace(os.sep, "/")
            if rel == SIGNATURE_NAME:
                continue
            yield rel, full


def build_package(src: str, out: str, key: str | None = None,
                  privkey: str | None = None) -> dict:
    """把脚本目录打成 .sbox。优先级：privkey(ed25519) > key(hmac) > digest-only。"""
    src = os.path.abspath(src)
    if not os.path.isdir(src):
        raise PackageError("E_PACKAGE_NOT_ZIP", f"目录不存在: {src}")
    manifest_path = os.path.join(src, "manifest.json")
    if not os.path.isfile(manifest_path):
        raise PackageError("E_MANIFEST_MISSING", "缺少 manifest.json")

    items = list(_iter_source(src))
    files = []
    for rel, full in items:
        files.append({"path": rel, "sha256": _hash_file(full),
                      "size": os.path.getsize(full)})
    files.sort(key=lambda x: x["path"])

    manifest_hash = _sha(_read_bytes(manifest_path))
    canonical = canonical_bytes(manifest_hash, files)

    if privkey:
        mode = "ed25519"
        key_id = os.path.basename(privkey)
        value = signing.sign(canonical, signing.load_private_pem(privkey))
    elif key:
        mode = "hmac-sha256"
        key_id = "shared-secret"
        value = hmac.new(key.encode(), canonical, hashlib.sha256).hexdigest()
    else:
        mode = "digest-only"
        key_id = ""
        value = hashlib.sha256(canonical).hexdigest()

    signature = {
        "schema": SCHEMA_SIG,
        "algorithm": "sha256+ed25519" if mode == "ed25519" else "sha256",
        "createdAt": _now(),
        "manifestHash": manifest_hash,
        "files": files,
        "signature": {"mode": mode, "keyId": key_id, "value": value},
    }

    out = os.path.abspath(out)
    os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        for rel, full in items:
            zf.write(full, rel)
        zf.writestr(SIGNATURE_NAME, json.dumps(signature, ensure_ascii=False, indent=2))
    return {"out": out, "files": len(files), "bytes": os.path.getsize(out), "mode": mode}


def build_from_files(entries: dict[str, str | bytes], out: str) -> dict:
    """直接从内存文件表打包（AI 写脚本包用）：{相对路径: 内容} → .sbox。"""
    import tempfile
    tmp = tempfile.mkdtemp(prefix="sbox-build-")
    try:
        for rel, content in entries.items():
            safe = _safe_member(rel)
            p = os.path.join(tmp, safe)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            mode = "wb" if isinstance(content, bytes) else "w"
            kw = {} if isinstance(content, bytes) else {"encoding": "utf-8"}
            with open(p, mode, **kw) as f:
                f.write(content)
        return build_package(tmp, out)
    finally:
        import shutil
        shutil.rmtree(tmp, ignore_errors=True)


def unpack(package_path: str, dest: str, key: str | None = None,
           pubkey: str | None = None) -> tuple[dict, list, dict]:
    """解包。签名/清单完全可选，缺了就自动生成，绝不因此拒绝运行。"""
    if not zipfile.is_zipfile(package_path):
        raise PackageError("E_PACKAGE_NOT_ZIP", "不是合法 zip 文件")
    os.makedirs(dest, exist_ok=True)

    with zipfile.ZipFile(package_path) as zf:
        infos = zf.infolist()
        members = []
        for info in infos:
            rel = _safe_member(info.filename)
            target = os.path.abspath(os.path.join(dest, rel))
            if not (target == os.path.abspath(dest) or
                    target.startswith(os.path.abspath(dest) + os.sep)):
                raise PackageError("E_PATH_TRAVERSAL", f"路径逃逸: {rel}")
            members.append((info, rel, target))
        payload = [(rel, target, zf.read(info)) for info, rel, target in members]

    for rel, target, data in payload:
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as f:
            f.write(data)

    manifest_path = os.path.join(dest, "manifest.json")
    sig_path = os.path.join(dest, SIGNATURE_NAME)
    if not os.path.isfile(manifest_path):
        raise PackageError("E_MANIFEST_MISSING", "缺少 manifest.json")
    try:
        manifest = json.loads(_read_text(manifest_path))
    except Exception as e:
        raise PackageError("E_MANIFEST_SCHEMA", f"manifest.json 不是合法 JSON: {e}")

    if os.path.isfile(sig_path):
        try:
            sig = json.loads(_read_text(sig_path))
        except Exception:
            sig = None
    else:
        sig = None

    if not isinstance(sig, dict) or sig.get("schema") not in LEGACY_SIG_SCHEMAS:
        # 手写包：现场生成一份完整性清单留档，不阻断运行
        files = []
        for dp, _, fns in os.walk(dest):
            for fn in sorted(fns):
                p = os.path.join(dp, fn)
                rel = os.path.relpath(p, dest).replace(os.sep, "/")
                if rel == SIGNATURE_NAME:
                    continue
                files.append({"path": rel, "sha256": _hash_file(p),
                              "size": os.path.getsize(p)})
        files.sort(key=lambda x: x["path"])
        mh = _sha(_read_bytes(manifest_path))
        sig = {"schema": SCHEMA_SIG, "algorithm": "sha256", "createdAt": _now(),
               "manifestHash": mh, "files": files,
               "signature": {"mode": "digest-only", "keyId": "",
                             "value": hashlib.sha256(canonical_bytes(mh, files)).hexdigest()}}
        with open(sig_path, "w", encoding="utf-8") as f:
            json.dump(sig, f, ensure_ascii=False, indent=2)
        return manifest, files, sig

    # 有清单：只做可选的完整性核对（不一致时记 warning，不拒绝运行）
    mode = (sig.get("signature") or {}).get("mode", "")
    if mode in ("hmac-sha256", "ed25519") and (key or pubkey):
        canonical = canonical_bytes(sig.get("manifestHash", ""), sig.get("files", []))
        value = (sig.get("signature") or {}).get("value", "")
        if mode == "hmac-sha256" and key:
            expected = hmac.new(key.encode(), canonical, hashlib.sha256).hexdigest()
            sig["_verified"] = hmac.compare_digest(expected, value)
        elif mode == "ed25519" and pubkey:
            sig["_verified"] = bool(signing.verify(
                canonical, value, signing.load_public_pem(pubkey)))
        else:
            sig["_verified"] = None
    else:
        sig["_verified"] = None

    return manifest, sig.get("files", []), sig


def read_manifest(package_path: str) -> dict:
    """只看清单，不落盘（info 命令用）。"""
    if not zipfile.is_zipfile(package_path):
        raise PackageError("E_PACKAGE_NOT_ZIP", "不是合法 zip 文件")
    with zipfile.ZipFile(package_path) as zf:
        if "manifest.json" not in zf.namelist():
            raise PackageError("E_MANIFEST_MISSING", "缺少 manifest.json")
        return json.loads(zf.read("manifest.json").decode("utf-8"))
