"""SeltranBox v2.0 AI 工具调用层（MCP / OpenAI function calling / 零闸门）。"""
import os
import sys

_RUNTIME_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if _RUNTIME_DIR not in sys.path:
    sys.path.insert(0, _RUNTIME_DIR)

from .session import AgentSession, Session  # noqa: E402
from .dispatch import call, call_many  # noqa: E402
from .spec import (TOOLS, TOOL_NAMES, TOOL_COUNT,  # noqa: E402
                   SERVER_NAME, SERVER_VERSION,
                   to_mcp, to_openai, to_json, to_android_tools)

__all__ = [
    "AgentSession", "Session", "call", "call_many",
    "TOOLS", "TOOL_NAMES", "TOOL_COUNT", "SERVER_NAME", "SERVER_VERSION",
    "to_mcp", "to_openai", "to_json", "to_android_tools",
]
