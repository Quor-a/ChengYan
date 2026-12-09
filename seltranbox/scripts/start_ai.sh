#!/usr/bin/env bash
# SeltranBox v1.3 AI 工具层一键启动
#   ./scripts/start_ai.sh             等同于 stdio
#   ./scripts/start_ai.sh stdio       MCP over stdio（挂 Claude / Cursor）
#   ./scripts/start_ai.sh http        HTTP 工具服务器 127.0.0.1:8765
#   ./scripts/start_ai.sh http 9000   自定义端口
#   ./scripts/start_ai.sh tools       打印 36 个工具的 MCP 清单
#   ./scripts/start_ai.sh test        跑全部 48 项验收
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PYTHONPATH="$ROOT/runtime${PYTHONPATH:+:$PYTHONPATH}"
CLI="$ROOT/runtime/cli.py"
MODE="${1:-stdio}"

case "$MODE" in
  stdio)
    exec python3 "$ROOT/runtime/aitools/server.py" --stdio
    ;;
  http)
    PORT="${2:-8765}"
    exec python3 "$CLI" ai serve-http --bind "127.0.0.1:$PORT"
    ;;
  tools)
    exec python3 "$CLI" ai tools
    ;;
  schemas)
    exec python3 "$CLI" ai schemas
    ;;
  test)
    exec python3 -m unittest discover -s runtime/tests -v
    ;;
  *)
    echo "用法: $0 [stdio|http [port]|tools|schemas|test]" >&2
    exit 2
    ;;
esac
