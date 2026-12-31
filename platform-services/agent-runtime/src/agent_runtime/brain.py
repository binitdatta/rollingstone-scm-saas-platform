"""The agents' thinking: Claude, called with the official Anthropic SDK through llm-gateway, as the agent itself.

base_url is llm-gateway and the API key is the agent's own Keycloak token, so the gateway routes the call to the
agent's model (Opus 5.5 unless AI governance chose another), reserves its budget, meters it and adds refusal
fallbacks. X-Agent-Run-Id ties every call to the run (the gateway's model-call page links back here).

Requests use adaptive thinking with summarized display (the live view shows Claude's reasoning summary), the agent's
effort, and automatic prompt caching (the instructions and tools repeat on every turn of a run).
"""
from __future__ import annotations

import time
from dataclasses import dataclass, field
from typing import Any

import anthropic                                # loaded at the start, not by the first run: that takes seconds

from .config import Settings


@dataclass
class Reply:
    ok: bool
    content: list[dict] = field(default_factory=list)       # the assistant turn, as it must be sent back (thinking blocks included)
    stop_reason: str | None = None
    model: str | None = None
    input_tokens: int = 0
    output_tokens: int = 0
    llm_request_id: str | None = None
    http_status: int | None = None
    error_code: str | None = None
    error_message: str | None = None
    latency_ms: int = 0
    routed_model: str | None = None
    stop_details: dict | None = None


def block_dict(b: Any) -> dict:
    """A response content block as a request block: only the fields the API takes back."""
    d = b if isinstance(b, dict) else b.model_dump(mode="json", exclude_none=True)
    t = d.get("type")
    keep = {"text": ("type", "text"), "thinking": ("type", "thinking", "signature"), "redacted_thinking": ("type", "data"),
            "tool_use": ("type", "id", "name", "input")}.get(t)
    return {k: d[k] for k in keep if k in d} if keep else d


@dataclass
class Turn:
    """One request: who asks, under which run, with what."""
    token: str
    run_uuid: str
    correlation_id: str
    agent_version: int
    system: str
    messages: list[dict]
    tools: list[dict]
    effort: str
    max_tokens: int


class ClaudeBrain:
    def __init__(self, settings: Settings):
        self._s = settings

    def think(self, turn: Turn) -> Reply:
        client = anthropic.Anthropic(base_url=self._s.llm_gateway_url, api_key=turn.token, max_retries=2,
                                     timeout=float(self._s.llm_timeout_seconds),
                                     default_headers={"X-Agent-Run-Id": turn.run_uuid, "X-Correlation-Id": turn.correlation_id,
                                                      "X-Agent-Version": str(turn.agent_version)})
        kwargs: dict[str, Any] = dict(model=self._s.requested_model, max_tokens=turn.max_tokens, system=turn.system,
                                      messages=turn.messages, thinking={"type": "adaptive", "display": "summarized"},
                                      output_config={"effort": turn.effort}, cache_control={"type": "ephemeral"})
        if turn.tools:
            kwargs["tools"] = turn.tools
        started = time.monotonic()
        try:
            raw = client.messages.with_raw_response.create(**kwargs)
            msg = raw.parse()
        except anthropic.APIStatusError as e:
            body = e.body if isinstance(e.body, dict) else {}
            err = body.get("error") if isinstance(body.get("error"), dict) else {}
            return Reply(False, http_status=e.status_code, llm_request_id=e.response.headers.get("x-scm-request-id"),
                         error_code=e.response.headers.get("x-scm-error-code") or err.get("type") or f"HTTP_{e.status_code}",
                         error_message=(err.get("message") or str(e))[:1000], latency_ms=int((time.monotonic() - started) * 1000))
        except anthropic.APIConnectionError as e:
            return Reply(False, error_code="LLM_GATEWAY_UNREACHABLE",
                         error_message=f"llm-gateway did not answer: {type(e.__cause__ or e).__name__}",
                         latency_ms=int((time.monotonic() - started) * 1000))
        usage = msg.usage
        details = getattr(msg, "stop_details", None)
        return Reply(True, [block_dict(b) for b in msg.content], msg.stop_reason, msg.model,
                     (usage.input_tokens or 0) + (getattr(usage, "cache_read_input_tokens", 0) or 0)
                     + (getattr(usage, "cache_creation_input_tokens", 0) or 0),
                     usage.output_tokens or 0, raw.headers.get("x-scm-request-id"), raw.http_response.status_code,
                     latency_ms=int((time.monotonic() - started) * 1000), routed_model=raw.headers.get("x-scm-routed-model"),
                     stop_details=details.model_dump(mode="json") if hasattr(details, "model_dump") else details)
