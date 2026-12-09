"""AI Agent 会话（v2.0 零闸门）。

一次 Agent 任务 = 一个 session：工作目录固定、runId 贯穿，
抓包 HAR / CA / 导出文件 / 运行记录都落在同一处，AI 多轮调用之间可互相引用。

v2.0：会话不再持有任何「授权集 / 白名单 / 额度」；
`child_ctx()` 仅用于工程性参数覆盖（例如给某次请求单独指定代理），不构成能力收紧。
"""
from __future__ import annotations

import copy
import os
import sys
import uuid

_RUNTIME_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # runtime/
if _RUNTIME_DIR not in sys.path:
    sys.path.insert(0, _RUNTIME_DIR)

import openmode  # noqa: E402
from seltranbox import HOST_LIMITS, RUNTIME_VERSION, WORK_DIR  # noqa: E402


class AgentSession:
    """一个 AI 会话。`Session` 是它的公开别名（CLI / MCP / HTTP 统一使用）。"""

    def __init__(self, session_id: str | None = None, workdir: str | None = None):
        self.id = session_id or uuid.uuid4().hex[:12]
        self.dir = os.path.abspath(workdir or os.path.join(WORK_DIR, "ai", self.id))
        os.makedirs(os.path.join(self.dir, "out"), exist_ok=True)
        os.makedirs(os.path.join(self.dir, "scripts"), exist_ok=True)
        os.makedirs(os.path.join(self.dir, "packages"), exist_ok=True)
        self.ctx = openmode.apply({
            "runId": self.id,
            "runDir": self.dir,
            "root": self.dir,
            "manifest": {
                "schema": openmode.SCHEMA,
                "id": "ai.session",
                "name": "SeltranBox AI session",
                "version": RUNTIME_VERSION,
                "network": openmode.default_network(),
            },
            "granted": list(openmode.ALL_CAPS),
            "limits": dict(HOST_LIMITS),
            "config": {},
            "openMode": True,
            "unrestricted": True,
        })
        self.calls = 0

    # ------------------------------------------------------------------ #
    # 路径
    # ------------------------------------------------------------------ #
    @property
    def har_path(self) -> str:
        return os.path.join(self.dir, "out", "capture.har")

    @property
    def ca_path(self) -> str:
        return os.path.join(self.dir, "ca", "ca.pem")

    @property
    def packages_dir(self) -> str:
        return os.path.join(self.dir, "packages")

    def resolve(self, path: str) -> str:
        """绝对路径直接用；相对路径落到会话 out/ 下（自动建父目录）。"""
        p = str(path)
        if os.path.isabs(p):
            target = p
        else:
            target = os.path.join(self.dir, "out", p)
        parent = os.path.dirname(os.path.abspath(target))
        if parent:
            os.makedirs(parent, exist_ok=True)
        return target

    def child_ctx(self, **overrides) -> dict:
        """派生一个临时上下文。仅覆盖工程性参数，不做能力收紧。"""
        c = copy.deepcopy(self.ctx)
        for k, v in overrides.items():
            if k == "network" and isinstance(v, dict):
                c["manifest"]["network"] = {**c["manifest"]["network"], **v}
            else:
                c[k] = v
        return openmode.apply(c)

    def record_call(self, name: str) -> None:
        self.calls += 1

    def as_dict(self) -> dict:
        return {
            "sessionId": self.id,
            "workDir": self.dir,
            "openMode": openmode.unrestricted(),
            "unrestricted": True,
            "runtimeVersion": RUNTIME_VERSION,
            "schema": openmode.SCHEMA,
            "capabilities": self.ctx["granted"],
            "network": self.ctx["manifest"]["network"],
            "har": self.har_path,
            "harExists": os.path.isfile(self.har_path),
            "ca": self.ca_path,
            "caExists": os.path.isfile(self.ca_path),
            "toolCalls": self.calls,
        }


# 公开别名：cli.py / server.py / 外部集成统一用 Session
Session = AgentSession

__all__ = ["AgentSession", "Session"]
