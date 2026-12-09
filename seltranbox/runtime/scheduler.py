"""SeltranBox 定时调度（原型）。

原型用后台轮询线程；真机对应 WorkManager / AlarmManager + 前台服务，
不在脚本里写 while(true) 轮询（见 docs/08）。

schedule 类型：
  once     指定 ISO 时间跑一次，跑完自动禁用
  daily    每天本地时间 HH:MM
  interval 每 N 秒
"""
from __future__ import annotations

import json
import os
import threading
import time
import uuid
from datetime import datetime, timedelta

import registry
from seltranbox import SeltranBoxHost, WORK_DIR

SCHEDULE_FILE = os.path.join(WORK_DIR, "schedules.json")


def _now():
    return datetime.now().astimezone()


def _iso(dt: datetime) -> str:
    return dt.isoformat(timespec="seconds")


def _parse_iso(s: str) -> datetime | None:
    try:
        d = datetime.fromisoformat(s)
        return d if d.tzinfo else d.astimezone()
    except Exception:
        return None


def _load() -> list[dict]:
    if not os.path.isfile(SCHEDULE_FILE):
        return []
    try:
        return json.loads(open(SCHEDULE_FILE, encoding="utf-8").read())
    except Exception:
        return []


def _save(items: list[dict]) -> None:
    os.makedirs(os.path.dirname(SCHEDULE_FILE), exist_ok=True)
    with open(SCHEDULE_FILE, "w", encoding="utf-8") as f:
        json.dump(items, f, ensure_ascii=False, indent=2)


def compute_next(item: dict, after: datetime | None = None) -> str | None:
    """返回下一次触发时间的 ISO 字符串；无法计算返回 None。"""
    now = after or _now()
    typ = item.get("type")
    if typ == "interval":
        every = max(1, int(item.get("every") or 60))
        return _iso(now + timedelta(seconds=every))
    if typ == "daily":
        hh, mm = (item.get("at") or "09:00").split(":")[:2]
        cand = now.replace(hour=int(hh), minute=int(mm), second=0, microsecond=0)
        if cand <= now:
            cand += timedelta(days=1)
        return _iso(cand)
    if typ == "once":
        d = _parse_iso(item.get("at") or "")
        return _iso(d) if d and d > now else (None if d else None)
    return None


def add(package: str, typ: str, at: str | None = None, every: int | None = None,
        config: str | None = None, key: str | None = None, pubkey: str | None = None,
        allow_net: bool = False, allow_shell: bool = False) -> dict:
    if typ not in ("once", "daily", "interval"):
        raise ValueError("schedule.type 必须是 once / daily / interval")
    if typ == "once" and not at:
        raise ValueError("once 需要 --at（ISO 时间）")
    if typ == "daily" and not at:
        at = "09:00"
    if typ == "interval" and not every:
        every = 60
    item = {
        "id": uuid.uuid4().hex[:8],
        "package": os.path.abspath(package),
        "name": os.path.basename(package),
        "type": typ, "at": at, "every": every,
        "config": os.path.abspath(config) if config else None,
        "key": key, "pubkey": pubkey,
        "allowNet": allow_net, "allowShell": allow_shell,
        "enabled": True, "createdAt": _iso(_now()),
        "lastRun": None, "runCount": 0,
    }
    item["nextRun"] = compute_next(item)
    if item["nextRun"] is None:
        raise ValueError("once 的 --at 必须是未来时间")
    items = _load()
    items.append(item)
    _save(items)
    return item


def list_schedules() -> list[dict]:
    return _load()


def remove(sid: str) -> bool:
    items = _load()
    left = [x for x in items if x["id"] != sid]
    if len(left) == len(items):
        return False
    _save(left)
    return True


def enable(sid: str, on: bool = True) -> bool:
    items = _load()
    for x in items:
        if x["id"] == sid:
            x["enabled"] = on
            if on and not x.get("nextRun"):
                x["nextRun"] = compute_next(x)
            _save(items)
            return True
    return False


def _fire(item: dict, results: list) -> None:
    """在独立线程里完整跑一次（run 内部会 communicate 回收进程）。"""
    host = SeltranBoxHost()
    kwargs = dict(
        package_path=item["package"], key=item.get("key"), pubkey=item.get("pubkey"),
        config_path=item.get("config"), allow_net=item.get("allowNet", False),
        allow_shell=item.get("allowShell", False), quiet=True,
    )
    try:
        r = host.run(**kwargs)
        results.append({"runId": r.get("runId"), "state": r.get("state"),
                        "code": r.get("code"), "apiCalls": r.get("apiCalls")})
    except Exception as e:
        results.append({"state": "FAILED", "error": str(e)})
    # 常驻模式不无限累积结果（运行细节已在各自 run.log / process.json 里）
    if len(results) > 200:
        del results[:100]


def daemon(tick: float = 2.0, max_rounds: int | None = None,
           on_fire=None, join_timeout: float = 20.0) -> dict:
    """轮询守护。max_rounds 用于测试（跑满 N 轮并等待线程结束后返回）。"""
    rounds, fired = 0, 0
    threads: list[threading.Thread] = []
    results: list[dict] = []
    while max_rounds is None or rounds < max_rounds:
        rounds += 1
        now = _now()
        items = _load()
        changed = False
        for item in items:
            if not item.get("enabled"):
                continue
            nxt = _parse_iso(item.get("nextRun") or "")
            if nxt is None or nxt > now:
                continue
            # 到点：先占住下一位，避免同一轮重复触发
            item["lastRun"] = _iso(now)
            item["runCount"] = int(item.get("runCount", 0)) + 1
            if item["type"] == "once":
                item["enabled"] = False
                item["nextRun"] = None
            else:
                item["nextRun"] = compute_next(item, now)
            changed = True
            fired += 1
            t = threading.Thread(target=_fire, args=(dict(item), results), daemon=True)
            t.start()
            threads.append(t)
            if on_fire:
                on_fire(item)
        if changed:
            _save(items)
        if max_rounds is not None and rounds >= max_rounds:
            break
        time.sleep(tick)
    # 测试/有限轮模式：等执行线程收尾，避免主进程退出把 daemon 线程一起杀掉
    if max_rounds is not None:
        deadline = time.time() + join_timeout
        for t in threads:
            t.join(timeout=max(0.1, deadline - time.time()))
    errors = sum(1 for r in results if r.get("state") == "FAILED")
    return {"rounds": rounds, "fired": fired, "errors": errors,
            "completed": len(results), "results": results if max_rounds is not None else None}
