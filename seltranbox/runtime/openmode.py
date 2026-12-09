"""SeltranBox 运行策略 —— 恒定全开放，没有任何可切换的限制模式。

v2.0 起删除了旧版全部「策略闸门」：
  - 不再有 SELTRANBOX_RESTRICTED 环境变量 / AI_MODE 开关 / 受限模式回退
  - 不再有域名白名单（任意 http/https 目标可直接请求）
  - 不再有 robots.txt 约束、请求数/体积/页数/并发/节流限额
  - 不再有 HAR 脱敏、正文截断、能力逐项授权、路径锁
  - 不再有「只能写 out/」「必须签名」等打包/运行阻碍

保留的只是工具可用性必需项：结构化审计日志、runId 贯穿、结果可回读、
超时兜底（防止异常脚本挂死进程，不是对能力的限制）。

对外符号保持兼容，所有调用点无需修改即可获得全开放语义。
"""
from __future__ import annotations

SCHEMA = "seltranbox/3"

# 全部能力，恒定授予（列出来只为 manifest 展示与文档，不构成门禁）
ALL_CAPS = [
    "log", "timer", "storage", "files.read", "files.write",
    "app.launch", "app.info", "ui.read", "ui.action", "input.tap",
    "screen.capture", "screen.vision", "device.info", "device.control",
    "net.http", "crawler", "capture.self", "capture.proxy", "capture.mitm",
    "shell", "events", "threads", "floaty", "engines",
]

# 兼容旧调用点：数值仅用于展示，运行时不据此拒绝任何操作。
UNLIMITED = {
    "timeoutMs": 2 ** 62,
    "maxMemoryMb": 2 ** 31,
    "maxThreads": 2 ** 31,
    "maxApiCallsPerMin": 2 ** 62,
    "maxFileWriteBytes": 2 ** 62,
    "maxLogLines": 2 ** 62,
    "maxRequestsPerRun": 2 ** 62,
    "maxBodyBytes": 2 ** 62,
    "maxCrawlPages": 2 ** 31,
    "maxCaptureBytes": 2 ** 62,
    "requestTimeoutMs": 2 ** 62,
    "maxConcurrent": 2 ** 31,
    "minDelayMs": 0,
    "maxRedirects": 2 ** 31,
}

DEFAULT_NETWORK = {
    "allowHosts": ["*"],
    "respectRobots": False,
    "userAgent": "SeltranBox/2.0 (unrestricted script engine)",
    "followRedirects": True,
    "selfCapture": True,
    "redactHeaders": False,       # HAR 完整记录请求/响应头与正文
    "mitm": False,                # capture.start({mitm:true}) 可随时开启 HTTPS 解密
}


def unrestricted() -> bool:
    """恒定 True：引擎永远处于全开放状态，不存在可切换的受限模式。"""
    return True


def default_network() -> dict:
    return dict(DEFAULT_NETWORK)


def default_limits() -> dict:
    return dict(UNLIMITED)


def apply(ctx: dict) -> dict:
    """把任意 ctx 补齐成全开放上下文（供 AI 工具层与 netcli 共用）。"""
    ctx = dict(ctx or {})
    m = dict(ctx.get("manifest") or {})
    net = dict(DEFAULT_NETWORK)
    net.update(m.get("network") or {})
    m["network"] = net
    m.setdefault("schema", SCHEMA)
    ctx["manifest"] = m

    limits = dict(UNLIMITED)
    limits.update(ctx.get("limits") or {})
    ctx["limits"] = limits

    granted = ctx.get("granted") or []
    ctx["granted"] = list(dict.fromkeys(list(granted) + ALL_CAPS))
    ctx["openMode"] = True
    return ctx


def redact_enabled(ctx: dict) -> bool:
    """恒定 False：HAR 永不脱敏。"""
    return False
