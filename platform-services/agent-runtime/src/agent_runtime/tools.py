"""The agents' hands: MCP tools through mcp-gateway, with the official MCP Python SDK client, as the agent itself.

Each call opens a Streamable HTTP session to /mcp/<server> with the agent's own bearer token and the run's id
(X-Agent-Run-Id), so mcp-gateway checks the agent's grants, exchanges its token for the SCM service and records the call
under this run. Tools are listed from the gateway (their descriptions and input schemas are the gateway's) and offered
to Claude only if the agent's version grants them; the gateway checks its own grants again on every call.

ask_colleague is the one tool the runtime answers itself: it starts a linked run of another AI employee.
"""
from __future__ import annotations

import asyncio
import json
import threading
import time
from dataclasses import dataclass, field
from typing import Any

from .config import Settings

COLLEAGUE_TOOL = "ask_colleague"
MAX_RESULT_CHARS = 30_000


@dataclass
class ToolOutcome:
    is_error: bool
    text: str                                   # what Claude gets back (JSON text when the tool returned structured content)
    structured: dict[str, Any] | None = None
    latency_ms: int = 0
    error_code: str | None = None


@dataclass
class Caller:
    """Who calls: the agent's token and the run the call belongs to."""
    token: str
    run_uuid: str
    correlation_id: str
    extra_headers: dict[str, str] = field(default_factory=dict)

    def headers(self) -> dict[str, str]:
        return {"Authorization": "Bearer " + self.token, "X-Agent-Run-Id": self.run_uuid, "X-Correlation-Id": self.correlation_id,
                **self.extra_headers}


def colleague_tool(colleagues: list[dict]) -> dict:
    """Claude's definition of ask_colleague, listing who may be asked."""
    who = "; ".join(f"{c['code']}: {c['name']}, {c['title']} - {c['purpose']}" for c in colleagues)
    return {"name": COLLEAGUE_TOOL,
            "description": "Ask another AI employee of your company one question and wait for their answer (they use their own "
                           "tools). Use it for facts outside your own tools. Colleagues: " + who,
            "input_schema": {"type": "object", "additionalProperties": False, "required": ["colleague", "question"],
                             "properties": {"colleague": {"type": "string", "enum": [c["code"] for c in colleagues],
                                                          "description": "Which colleague to ask"},
                                            "question": {"type": "string", "minLength": 5, "maxLength": 2000,
                                                         "description": "One clear question, with the item, facility or order it is about"}}}}


def _text(result) -> str:
    if result.structured_content is not None:
        return json.dumps(result.structured_content, default=str)
    return "\n".join(getattr(b, "text", "") for b in result.content if getattr(b, "type", "") == "text")


class McpTools:
    """Real tools: mcp-gateway over MCP Streamable HTTP. Blocking methods (the runtime's workers are threads)."""

    def __init__(self, settings: Settings):
        self._s = settings
        self._listing: dict[tuple[str, str], tuple[float, list[dict]]] = {}
        self._lock = threading.Lock()

    def _url(self, server: str) -> str:
        return f"{self._s.mcp_gateway_url.rstrip('/')}/mcp/{server}"

    async def _list(self, server: str, caller: Caller) -> list[dict]:
        import httpx2
        from mcp import Client
        from mcp.client.streamable_http import streamable_http_client

        async with httpx2.AsyncClient(headers=caller.headers(), timeout=self._s.tool_timeout_seconds) as http:
            async with Client(streamable_http_client(self._url(server), http_client=http)) as client:
                tools = await client.list_tools()
        return [{"name": t.name, "description": t.description or t.title or t.name, "input_schema": t.input_schema} for t in tools.tools]

    def definitions(self, servers: list[str], caller: Caller, cache_key: str) -> dict[str, dict]:
        """name -> Claude tool definition, for every tool the given servers list (cached 5 minutes per agent)."""
        out: dict[str, dict] = {}
        for server in servers:
            key = (cache_key, server)
            with self._lock:
                hit = self._listing.get(key)
            if hit and time.monotonic() - hit[0] < 300:
                tools = hit[1]
            else:
                tools = asyncio.run(self._list(server, caller))
                with self._lock:
                    self._listing[key] = (time.monotonic(), tools)
            for t in tools:
                out[t["name"]] = dict(t, server=server)
        return out

    async def _call(self, server: str, name: str, args: dict, caller: Caller):
        import httpx2
        from mcp import Client
        from mcp.client.streamable_http import streamable_http_client

        async with httpx2.AsyncClient(headers=caller.headers(), timeout=self._s.tool_timeout_seconds) as http:
            async with Client(streamable_http_client(self._url(server), http_client=http)) as client:
                return await client.call_tool(name, args)

    def call(self, server: str, name: str, args: dict, caller: Caller) -> ToolOutcome:
        started = time.monotonic()
        try:
            res = asyncio.run(self._call(server, name, args, caller))
        except Exception as e:          # the gateway down, a refused session, a timeout: Claude is told, the run goes on
            ms = int((time.monotonic() - started) * 1000)
            cause = e.exceptions[0] if isinstance(e, BaseExceptionGroup) and e.exceptions else e
            return ToolOutcome(True, f"The tool could not be reached through mcp-gateway: {type(cause).__name__}: {str(cause)[:300]}",
                               latency_ms=ms, error_code="TOOL_UNREACHABLE")
        ms = int((time.monotonic() - started) * 1000)
        text = _text(res)
        if len(text) > MAX_RESULT_CHARS:
            text = text[:MAX_RESULT_CHARS] + f"... [cut: the result was {len(text)} characters]"
        code = None
        if res.is_error:
            code = text.split("[", 1)[1].split("]", 1)[0] if "[" in text and "]" in text else "TOOL_ERROR"
        return ToolOutcome(bool(res.is_error), text, res.structured_content if isinstance(res.structured_content, dict) else None,
                           ms, code)
