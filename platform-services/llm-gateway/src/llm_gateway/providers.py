"""Who answers a Messages request: the Claude API (official Anthropic SDK) or the built-in simulated Claude.

Both give the gateway the same thing: an HTTP status, headers, and either the JSON body or the server-sent-event bytes,
exactly as the Claude API would send them. The gateway passes them through unchanged and reads usage from them.

AnthropicProvider   anthropic.AsyncAnthropic with no retries of its own (the calling agent's SDK retries, and each retry
                    is a new, separately budgeted call). Credentials: the SDK's own resolution (ANTHROPIC_API_KEY, else the
                    `ant auth login` profile). Fields of the request the SDK method does not name go in extra_body, so new
                    API fields pass through.
SimulatedProvider   no network, no cost. It answers in the Claude API's shape and reports usage priced like the real
                    model. Directives in the last user message steer it (for tests and the agent-runtime's development):
                      simulate:text <reply>          reply with exactly this text
                      simulate:tool <name> <json>    call a tool (one line per call)
                      simulate:tokens <n>            report n output tokens
                      simulate:refusal               stop_reason "refusal" (as a safety classifier would)
                      simulate:fallback              usage.iterations of a declined attempt and its fallback model
                      simulate:error <status>        fail like the API (429 rate_limit_error, 500 api_error, 529 overloaded_error)
"""
from __future__ import annotations

import hashlib
import inspect
import json
import math
import re
import time
import uuid
from dataclasses import dataclass, field
from typing import Any, AsyncIterator

import anthropic                                # loaded at the start: the first call would hold up everybody for seconds
import anyio

from .config import Settings

PASS_HEADERS = ("request-id", "retry-after", "x-should-retry")


@dataclass
class Outcome:
    status: int
    headers: dict[str, str]
    body: bytes = b""                                  # non-streaming responses and errors
    stream: AsyncIterator[bytes] | None = None         # streaming responses
    close: Any = None                                  # async callable that ends the upstream stream
    provider_request_id: str | None = None
    connection_error: bool = False


def error_body(etype: str, message: str, request_id: str | None = None, code: str | None = None) -> bytes:
    err: dict[str, Any] = {"type": etype, "message": message}
    if code:
        err["errorCode"] = code
    return json.dumps({"type": "error", "error": err, "request_id": request_id}).encode()


# ------------------------------------------------------------------------------------------------------ Claude API
class AnthropicProvider:
    code = "ANTHROPIC"

    def __init__(self, settings: Settings):
        self._s = settings
        self._client = None
        self._known: set[str] | None = None

    def client(self):
        if self._client is None:
            kwargs: dict[str, Any] = {"max_retries": 0, "timeout": float(self._s.provider_timeout_seconds)}
            if self._s.anthropic_base_url:
                kwargs["base_url"] = self._s.anthropic_base_url
            self._client = anthropic.AsyncAnthropic(**kwargs)
            sig = inspect.signature(self._client.beta.messages.create).parameters
            self._known = set(sig) - {"betas", "extra_headers", "extra_query", "extra_body", "timeout", "stream"}
        return self._client

    def _kwargs(self, body: dict[str, Any], betas: list[str]) -> dict[str, Any]:
        client = self.client()
        kw = {k: v for k, v in body.items() if k in self._known}
        extra = {k: v for k, v in body.items() if k not in self._known and k != "stream"}
        if betas:
            kw["betas"] = betas
        if extra:
            kw["extra_body"] = extra
        kw["timeout"] = float(self._s.provider_timeout_seconds)    # explicit: also lifts the SDK's long-request guard
        return kw

    async def call(self, body: dict[str, Any], betas: list[str]) -> Outcome:
        kw = self._kwargs(body, betas)
        messages = self.client().beta.messages
        try:
            if body.get("stream"):
                cm = messages.with_streaming_response.create(**kw, stream=True)
                resp = await cm.__aenter__()

                async def close():
                    await cm.__aexit__(None, None, None)

                return Outcome(resp.status_code, _pick(resp.headers), stream=resp.iter_bytes(), close=close,
                               provider_request_id=resp.headers.get("request-id"))
            raw = await messages.with_raw_response.create(**kw)
            content = await raw.read()
            return Outcome(raw.status_code, _pick(raw.headers), body=content, provider_request_id=raw.headers.get("request-id"))
        except anthropic.APIStatusError as e:
            r = e.response
            try:
                content = r.content
            except Exception:               # an unread streaming error body
                content = await r.aread()
            return Outcome(r.status_code, _pick(r.headers), body=content, provider_request_id=r.headers.get("request-id"))
        except anthropic.APITimeoutError:
            return Outcome(504, {}, body=error_body("api_error", "The Claude API did not answer in time"), connection_error=True)
        except anthropic.APIConnectionError as e:
            return Outcome(502, {}, body=error_body("api_error", "Could not reach the Claude API: " + type(e.__cause__ or e).__name__),
                           connection_error=True)


def _pick(headers) -> dict[str, str]:
    return {k: headers[k] for k in PASS_HEADERS if k in headers}


# ------------------------------------------------------------------------------------------------------ simulated
def _last_user_text(body: dict[str, Any]) -> str:
    for m in reversed(body.get("messages") or []):
        if not isinstance(m, dict) or m.get("role") != "user":
            continue
        c = m.get("content")
        if isinstance(c, str):
            return c
        if isinstance(c, list):
            texts = [b.get("text", "") for b in c if isinstance(b, dict) and b.get("type") == "text"]
            if texts:
                return "\n".join(texts)
            results = [b for b in c if isinstance(b, dict) and b.get("type") == "tool_result"]
            if results:
                return "(tool results received: %d)" % len(results)
        return ""
    return ""


def _chars(v: Any) -> int:
    if isinstance(v, str):
        return len(v)
    if isinstance(v, dict):
        return sum(len(k) + _chars(x) for k, x in v.items())
    if isinstance(v, list):
        return sum(_chars(x) for x in v)
    return 0 if v is None else len(str(v))


class SimulatedProvider:
    code = "SIMULATED"

    def __init__(self):
        self._prefixes: dict[str, float] = {}         # prompt-cache stand-in: prefix hash -> written at

    def _usage(self, body: dict[str, Any], output_tokens: int) -> dict[str, int]:
        prompt = math.ceil(sum(_chars(body.get(k)) for k in ("system", "messages", "tools")) / 4) + 8
        usage = {"input_tokens": prompt, "output_tokens": output_tokens, "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0}
        if body.get("cache_control") or '"cache_control"' in json.dumps([body.get(k) for k in ("system", "tools", "messages")], default=str):
            key = hashlib.sha256(json.dumps([body.get("model"), body.get("system"), body.get("tools")], sort_keys=True, default=str).encode()).hexdigest()
            cached = int(prompt * 0.8)
            now = time.monotonic()
            hit = key in self._prefixes and now - self._prefixes[key] < 300
            self._prefixes[key] = now
            usage["cache_read_input_tokens" if hit else "cache_creation_input_tokens"] = cached
            usage["input_tokens"] = prompt - cached
        return usage

    def _message(self, body: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        model = body.get("model")
        text = _last_user_text(body)
        directives = re.findall(r"simulate:(\w+)[ \t]*(.*)", text)
        d = {k: v.strip() for k, v in directives}
        if "error" in d:
            status = int(d["error"] or 500) if (d["error"] or "500").isdigit() else 500
            etype = {429: "rate_limit_error", 529: "overloaded_error", 400: "invalid_request_error"}.get(status, "api_error")
            return status, {"type": "error", "error": {"type": etype, "message": f"Simulated {etype}"}}
        content: list[dict[str, Any]] = []
        stop = "end_turn"
        for name, args in directives:
            if name == "tool":
                tool, _, raw = args.partition(" ")
                try:
                    tool_input = json.loads(raw) if raw.strip() else {}
                except ValueError:
                    tool_input = {"raw": raw}
                content.append({"type": "tool_use", "id": "toolu_sim_" + uuid.uuid4().hex[:20], "name": tool, "input": tool_input})
                stop = "tool_use"
        if "refusal" in d:
            msg = {"content": [], "stop_reason": "refusal", "stop_details": {"type": "refusal", "category": "cyber", "explanation": "Simulated refusal"}}
            out = 0
        else:
            reply = d.get("text") or (f"Simulated reply from {model}. You said: {text[:200]}" if text else f"Simulated reply from {model}.")
            if stop != "tool_use" or d.get("text"):
                content.insert(0, {"type": "text", "text": reply})
            out = int(d["tokens"]) if d.get("tokens", "").isdigit() else max(1, math.ceil(_chars(content) / 4))
            msg = {"content": content, "stop_reason": stop, "stop_details": None}
        usage = self._usage(body, out)
        if "fallback" in d:
            declined = dict(usage, type="message", model=model, output_tokens=0)
            usage = dict(usage, iterations=[declined, dict(usage, type="fallback_message", model="claude-opus-4-8")])
            model_served = "claude-opus-4-8"
        else:
            model_served = model
        message = {"id": "msg_sim_" + uuid.uuid4().hex[:24], "type": "message", "role": "assistant", "model": model_served,
                   **msg, "stop_sequence": None, "usage": usage}
        return 200, message

    async def call(self, body: dict[str, Any], betas: list[str]) -> Outcome:
        rid = "req_sim_" + uuid.uuid4().hex[:24]
        status, message = self._message(body)
        headers = {"request-id": rid}
        if status != 200:
            if status in (429, 529):
                headers["retry-after"] = "1"
            message["request_id"] = rid
            return Outcome(status, headers, body=json.dumps(message).encode(), provider_request_id=rid)
        if not body.get("stream"):
            return Outcome(200, headers, body=json.dumps(message).encode(), provider_request_id=rid)
        return Outcome(200, headers, stream=self._events(message), provider_request_id=rid)

    async def _events(self, message: dict[str, Any]) -> AsyncIterator[bytes]:
        def sse(event: str, data: dict[str, Any]) -> bytes:
            return f"event: {event}\ndata: {json.dumps(data)}\n\n".encode()

        usage = message["usage"]
        start = dict(message, content=[], stop_reason=None, stop_details=None,
                     usage={k: v for k, v in usage.items() if k not in ("output_tokens", "iterations")} | {"output_tokens": 1})
        yield sse("message_start", {"type": "message_start", "message": start})
        yield sse("ping", {"type": "ping"})
        for i, block in enumerate(message["content"]):
            if block["type"] == "text":
                yield sse("content_block_start", {"type": "content_block_start", "index": i, "content_block": {"type": "text", "text": ""}})
                text = block["text"]
                for j in range(0, len(text), 24):
                    await anyio.sleep(0)
                    yield sse("content_block_delta", {"type": "content_block_delta", "index": i, "delta": {"type": "text_delta", "text": text[j:j + 24]}})
            else:
                yield sse("content_block_start", {"type": "content_block_start", "index": i,
                                                  "content_block": {"type": "tool_use", "id": block["id"], "name": block["name"], "input": {}}})
                raw = json.dumps(block["input"])
                for j in range(0, len(raw), 24):
                    yield sse("content_block_delta", {"type": "content_block_delta", "index": i,
                                                      "delta": {"type": "input_json_delta", "partial_json": raw[j:j + 24]}})
            yield sse("content_block_stop", {"type": "content_block_stop", "index": i})
        yield sse("message_delta", {"type": "message_delta", "delta": {"stop_reason": message["stop_reason"], "stop_sequence": None,
                                                                         "stop_details": message.get("stop_details")}, "usage": usage})
        yield sse("message_stop", {"type": "message_stop"})


# ------------------------------------------------------------------------------------------------------ metering
@dataclass
class StreamMeter:
    """Reads the server-sent events as they pass through: the served model, usage, stop reason, an error event."""
    model: str | None = None
    message_id: str | None = None
    usage: dict[str, Any] = field(default_factory=dict)
    stop_reason: str | None = None
    error: dict[str, Any] | None = None
    complete: bool = False
    _buf: bytes = b""
    _hash: Any = field(default_factory=hashlib.sha256)

    def feed(self, chunk: bytes) -> None:
        self._hash.update(chunk)
        self._buf += chunk
        while True:
            cut = re.search(rb"\r?\n\r?\n", self._buf)
            if not cut:
                return
            raw, self._buf = self._buf[:cut.start()], self._buf[cut.end():]
            data = b"\n".join(line[5:].lstrip() for line in raw.splitlines() if line.startswith(b"data:"))
            if not data:
                continue
            try:
                self._event(json.loads(data))
            except ValueError:
                continue

    def _event(self, e: dict[str, Any]) -> None:
        t = e.get("type")
        if t == "message_start":
            m = e.get("message") or {}
            self.model = m.get("model") or self.model
            self.message_id = m.get("id")
            self.usage.update({k: v for k, v in (m.get("usage") or {}).items() if v is not None})
        elif t == "message_delta":
            self.usage.update({k: v for k, v in (e.get("usage") or {}).items() if v is not None})
            self.stop_reason = (e.get("delta") or {}).get("stop_reason") or self.stop_reason
        elif t == "message_stop":
            self.complete = True
        elif t == "error":
            self.error = e.get("error") or {"type": "api_error"}

    @property
    def digest(self) -> bytes:
        return self._hash.digest()
