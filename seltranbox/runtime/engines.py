"""SeltranBox 引擎抽象层。

宿主只认 Engine 接口，不认脚本语言：
换 Rhino / V8 / Lua / Python 时，脚本包格式、manifest、Bridge 协议都不变。
本次原型注册了 NodeEngine（javascript）；Android 侧对应 RhinoEngine.kt。
"""
from __future__ import annotations

import os
import subprocess
import sys
from abc import ABC, abstractmethod


class Engine(ABC):
    name: str = "base"
    langs: tuple[str, ...] = ()

    @abstractmethod
    def launch(self, execution) -> subprocess.Popen:
        """启动一次执行，返回 Popen（调用方负责等待 / 超时 / 停止）。"""
        raise NotImplementedError


class NodeEngine(Engine):
    """Node.js 引擎：写引导文件 → 子进程启动 → 由 prelude.js 注入全局与沙箱。"""
    name = "node"
    langs = ("javascript", "js")

    def launch(self, execution) -> subprocess.Popen:
        run_dir = execution.run_dir
        base = os.path.dirname(os.path.abspath(__file__))
        bootstrap = os.path.join(run_dir, "__bootstrap__.js")
        with open(bootstrap, "w", encoding="utf-8") as f:
            f.write("require(process.env.SEL_PRELUDE).bootstrap(process.env.SEL_RUN_DIR);\n")
        env = dict(os.environ)
        env.update({
            "SEL_PRELUDE": os.path.join(base, "js", "prelude.js"),
            "SEL_RUN_DIR": run_dir,
            "SEL_ENGINE": self.name,
            # 宿主侧真实网络能力（HTTP / 爬虫 / HAR 抓包）
            "SEL_NETCLI": os.path.join(base, "netcli.py"),
            "SEL_PYTHON": sys.executable or "python3",
            "SEL_RUNTIME_DIR": base,
        })
        try:
            return subprocess.Popen(
                ["node", bootstrap], cwd=run_dir, env=env,
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                start_new_session=True,   # 独立进程组，stop 时可整组终止
            )
        except FileNotFoundError as e:
            raise RuntimeError("未找到 node，原型需要 Node.js >= 18") from e


_REGISTRY: dict[str, Engine] = {}


def register(engine: Engine) -> None:
    for lang in engine.langs:
        _REGISTRY[lang] = engine


def get_engine(lang: str) -> Engine:
    if lang not in _REGISTRY:
        raise RuntimeError(f"没有注册支持 {lang} 的引擎；可用: {', '.join(sorted(_REGISTRY))}")
    return _REGISTRY[lang]


def available_langs() -> list[str]:
    return sorted(_REGISTRY)


register(NodeEngine())
