"""SeltranBox 非对称签名（Ed25519）。

用于对外分发 `.sbox`：发布机持私钥签名，宿主内置公钥验签。
信任锚在宿主侧，脚本包内**不携带**可作为信任来源的公钥。

依赖 cryptography（沙盒已预装；若缺失，packer 仍可用 hmac / digest-only 模式）。
"""
from __future__ import annotations

import base64
import os

try:
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import (
        Ed25519PrivateKey, Ed25519PublicKey,
    )
    AVAILABLE = True
except ImportError:  # pragma: no cover
    AVAILABLE = False
    Ed25519PrivateKey = Ed25519PublicKey = None
    serialization = None


class SigningError(Exception):
    pass


def _require():
    if not AVAILABLE:
        raise SigningError("未安装 cryptography，无法使用 ed25519；请 pip install cryptography 或改用 --key")


def generate_keypair(outdir: str) -> tuple[str, str]:
    """生成 PKCS8 私钥 + SubjectPublicKeyInfo 公钥，返回 (私钥路径, 公钥路径)。"""
    _require()
    os.makedirs(outdir, exist_ok=True)
    priv = Ed25519PrivateKey.generate()
    priv_pem = priv.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    pub_pem = priv.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    priv_path = os.path.join(outdir, "private.pem")
    pub_path = os.path.join(outdir, "public.pem")
    with open(priv_path, "wb") as f:
        f.write(priv_pem)
    with open(pub_path, "wb") as f:
        f.write(pub_pem)
    return priv_path, pub_path


def load_private_pem(path: str) -> bytes:
    _require()
    if not os.path.isfile(path):
        raise SigningError(f"私钥不存在: {path}")
    return open(path, "rb").read()


def load_public_pem(path: str) -> bytes:
    _require()
    if not os.path.isfile(path):
        raise SigningError(f"公钥不存在: {path}")
    return open(path, "rb").read()


def sign(data: bytes, priv_pem: bytes) -> str:
    """对 canonical 字节串签名，返回 base64。"""
    _require()
    key = serialization.load_pem_private_key(priv_pem, password=None)
    return base64.b64encode(key.sign(data)).decode("ascii")


def verify(data: bytes, sig_b64: str, pub_pem: bytes) -> bool:
    """验签。任何异常都视为失败，不向上泄漏细节。"""
    _require()
    try:
        key = serialization.load_pem_public_key(pub_pem)
        key.verify(base64.b64decode(sig_b64.encode("ascii")), data)
        return True
    except Exception:
        return False
