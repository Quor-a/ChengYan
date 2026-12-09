"""SeltranBox 运行实例注册表。

每次执行在 .seltranbox/runs/<runId>/process.json 留一份进程记录，
于是 `ps / stop / logs / clean` 可以跨进程管理，调试桥与调度器也复用它。

停止语义：SIGTERM → 引擎侧 onStop 钩子 + 日志刷盘（限时 grace 秒）→ SIGKILL 兜底。
不依赖 run 命令所在终端，另开一个 CLI 进程即可 stop。
"""
from __future__ import annotations

import json
import os
import signal
import shutil
import time
from datetime import datetime

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.path.dirname(BASE_DIR)
WORK_DIR = os.path.join(PROJECT_DIR, ".seltranbox")
RUNS_DIR = os.path.join(WORK_DIR, "runs")


def _now():
    return datetime.now().astimezone().isoformat(timespec="milliseconds")


def _path(run_id: str, name: str = "process.json") -> str:
    return os.path.join(RUNS_DIR, run_id, name)


def write_record(run_id: str, **fields) -> None:
    p = _path(run_id)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    rec = {}
    if os.path.isfile(p):
        try:
            with open(p, encoding="utf-8") as f:
                rec = json.loads(f.read())
        except Exception:
            rec = {}
    rec.update(fields)
    rec["runId"] = run_id
    with open(p, "w", encoding="utf-8") as f:
        json.dump(rec, f, ensure_ascii=False, indent=2)


def get_record(run_id: str) -> dict | None:
    p = _path(run_id)
    if not os.path.isfile(p):
        return None
    try:
        with open(p, encoding="utf-8") as f:
            return json.loads(f.read())
    except Exception:
        return None


def is_alive(pid: int) -> bool:
    if not pid:
        return False
    try:
        os.kill(pid, 0)
        return True
    except (OSError, ProcessLookupError, ValueError, AttributeError):
        # Windows 没有 POSIX 的 signal-0 探测，用 OpenProcess 兜底
        if os.name == "nt":
            try:
                import ctypes
                k = ctypes.windll.kernel32
                h = k.OpenProcess(0x1000, False, int(pid))  # QUERY_LIMITED_INFORMATION
                if h:
                    k.CloseHandle(h)
                    return True
            except Exception:
                pass
        return False


def list_runs(limit: int = 30, alive_only: bool = False) -> list[dict]:
    if not os.path.isdir(RUNS_DIR):
        return []
    out = []
    for run_id in sorted(os.listdir(RUNS_DIR), reverse=True)[: max(limit * 3, limit)]:
        rec = get_record(run_id)
        if not rec:
            continue
        rec["_alive"] = is_alive(int(rec.get("pid", 0))) and rec.get("state") == "RUNNING"
        if alive_only and not rec["_alive"]:
            continue
        out.append(rec)
        if len(out) >= limit:
            break
    return out


def append_lifecycle(run_id: str, level: str, state: str, **kw) -> None:
    rec = {"ts": _now(), "runId": run_id, "level": level, "event": "lifecycle", "state": state}
    rec.update(kw)
    p = _path(run_id, "logs/run.log")
    if not os.path.isdir(os.path.dirname(p)):
        return
    with open(p, "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")


def stop(run_id: str, grace: float = 3.0) -> dict:
    """优雅停止一次执行。返回 {ok, state, forced}。"""
    rec = get_record(run_id)
    if not rec:
        return {"ok": False, "error": "E_NOT_FOUND", "message": f"没有运行记录: {run_id}"}
    pid = int(rec.get("pid", 0) or 0)
    pgid = int(rec.get("pgid", 0) or 0)
    if rec.get("state") != "RUNNING" or not is_alive(pid):
        write_record(run_id, state=rec.get("state", "EXITED"), stoppedAt=_now())
        return {"ok": True, "state": rec.get("state", "EXITED"), "forced": False, "alreadyDone": True}

    sigterm = signal.SIGTERM
    sigkill = getattr(signal, "SIGKILL", signal.SIGTERM)
    try:
        if hasattr(os, "killpg"):
            os.killpg(pgid or pid, sigterm)
        else:
            os.kill(pid, sigterm)
    except (ProcessLookupError, PermissionError, OSError, AttributeError):
        try:
            os.kill(pid, sigterm)
        except Exception:
            pass

    deadline = time.time() + grace
    while time.time() < deadline and is_alive(pid):
        time.sleep(0.1)
    forced = is_alive(pid)
    if forced:
        try:
            if hasattr(os, "killpg"):
                os.killpg(pgid or pid, sigkill)
            else:
                os.kill(pid, sigkill)
        except (ProcessLookupError, PermissionError, OSError, AttributeError):
            try:
                os.kill(pid, sigkill)
            except Exception:
                pass

    final = "STOPPED"
    write_record(run_id, state=final, stoppedAt=_now(), forcedKill=forced)
    append_lifecycle(run_id, "INFO", final, forcedKill=forced, graceMs=int(grace * 1000),
                     source="registry.stop")
    return {"ok": True, "state": final, "forced": forced}


def read_log(run_id: str, since: int = 0, level: str | None = None,
             limit: int = 2000) -> list[dict]:
    p = _path(run_id, "logs/run.log")
    if not os.path.isfile(p):
        return []
    out = []
    for i, line in enumerate(open(p, encoding="utf-8")):
        if i < since:
            continue
        try:
            d = json.loads(line)
        except Exception:
            continue
        if level and d.get("level") != level.upper():
            continue
        d["_line"] = i
        out.append(d)
        if len(out) >= limit:
            break
    return out


def clean(keep: int = 0) -> dict:
    """清理历史运行目录，保留最近 keep 条（正在运行的不删）。"""
    if not os.path.isdir(RUNS_DIR):
        return {"removed": 0}
    entries = sorted(os.listdir(RUNS_DIR), reverse=True)
    removed = 0
    for i, run_id in enumerate(entries):
        if i < keep:
            continue
        rec = get_record(run_id)
        if rec and rec.get("state") == "RUNNING" and is_alive(int(rec.get("pid", 0) or 0)):
            continue
        shutil.rmtree(os.path.join(RUNS_DIR, run_id), ignore_errors=True)
        removed += 1
    return {"removed": removed, "kept": min(keep, len(entries))}
