"""The real AnthropicProvider (the official SDK) against a local stand-in of the Claude API: what the gateway sends,
and how it passes answers, streams and errors back. No network beyond 127.0.0.1, no real key, no cost."""
from __future__ import annotations

import asyncio
import dataclasses
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from llm_gateway.config import load_settings
from llm_gateway.models import FALLBACK_BETA
from llm_gateway.providers import AnthropicProvider, StreamMeter

MESSAGE = {"id": "msg_test", "type": "message", "role": "assistant", "model": "claude-opus-5-5", "content": [{"type": "text", "text": "hi"}],
           "stop_reason": "end_turn", "stop_sequence": None, "stop_details": None,
           "usage": {"input_tokens": 12, "output_tokens": 3, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0}}


def sse_events() -> bytes:
    events = [("message_start", {"type": "message_start", "message": dict(MESSAGE, content=[], stop_reason=None,
                                                                         usage=dict(MESSAGE["usage"], output_tokens=1))}),
              ("content_block_start", {"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}}),
              ("content_block_delta", {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "hi"}}),
              ("content_block_stop", {"type": "content_block_stop", "index": 0}),
              ("message_delta", {"type": "message_delta", "delta": {"stop_reason": "end_turn", "stop_sequence": None},
                                 "usage": {"output_tokens": 3}}),
              ("message_stop", {"type": "message_stop"})]
    return b"".join(f"event: {e}\ndata: {json.dumps(d)}\n\n".encode() for e, d in events)


class StandIn(BaseHTTPRequestHandler):
    seen: list[dict] = []
    answer: tuple[int, bytes, str] | None = None

    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        StandIn.seen.append({"path": self.path, "headers": {k.lower(): v for k, v in self.headers.items()}, "body": body})
        if StandIn.answer:
            status, payload, ctype = StandIn.answer
        elif body.get("stream"):
            status, payload, ctype = 200, sse_events(), "text/event-stream"
        else:
            status, payload, ctype = 200, json.dumps(MESSAGE).encode(), "application/json"
        self.send_response(status)
        self.send_header("content-type", ctype)
        self.send_header("request-id", "req_standin")
        if status == 529:
            self.send_header("retry-after", "7")
            self.send_header("x-should-retry", "true")
        self.send_header("content-length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


@pytest.fixture(scope="module")
def server():
    srv = ThreadingHTTPServer(("127.0.0.1", 0), StandIn)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


@pytest.fixture()
def provider(server, monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "test-key-for-the-local-stand-in")
    monkeypatch.delenv("ANTHROPIC_AUTH_TOKEN", raising=False)
    StandIn.seen.clear()
    StandIn.answer = None
    return AnthropicProvider(dataclasses.replace(load_settings(), provider_mode="LIVE", anthropic_base_url=server, provider_timeout_seconds=10))


BODY = {"model": "claude-opus-5-5", "max_tokens": 256, "messages": [{"role": "user", "content": "hello"}], "fallbacks": "default",
        "output_config": {"effort": "medium"}, "metadata": {"user_id": "agent-1"}}


def test_a_plain_call_sends_the_body_and_the_beta_and_returns_the_bytes(provider):
    out = asyncio.run(provider.call(dict(BODY), [FALLBACK_BETA]))
    assert out.status == 200 and json.loads(out.body)["id"] == "msg_test" and out.provider_request_id == "req_standin"
    [seen] = StandIn.seen
    assert seen["path"].split("?")[0] == "/v1/messages"
    assert seen["headers"]["anthropic-beta"] == FALLBACK_BETA
    key = "test-key-for-the-local-stand-in"                               # SDK 2.x sends an API key as a bearer token
    assert seen["headers"].get("authorization") == "Bearer " + key or seen["headers"].get("x-api-key") == key
    assert seen["body"]["fallbacks"] == "default" and seen["body"]["output_config"] == {"effort": "medium"}
    assert seen["body"]["model"] == "claude-opus-5-5" and "stream" not in seen["body"]
    assert seen["headers"].get("x-stainless-retry-count", "0") == "0"


def test_a_stream_is_passed_through_and_metered(provider):
    async def run():
        out = await provider.call(dict(BODY, stream=True), [])
        meter, chunks = StreamMeter(), []
        async for chunk in out.stream:
            meter.feed(chunk)
            chunks.append(chunk)
        await out.close()
        return out, meter, b"".join(chunks)
    out, meter, raw = asyncio.run(run())
    assert out.status == 200 and raw == sse_events()
    assert meter.complete and meter.stop_reason == "end_turn" and meter.model == "claude-opus-5-5"
    assert meter.usage["input_tokens"] == 12 and meter.usage["output_tokens"] == 3
    assert StandIn.seen[0]["body"]["stream"] is True


def test_an_api_error_is_passed_through_with_its_retry_headers(provider):
    err = {"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}, "request_id": "req_standin"}
    StandIn.answer = (529, json.dumps(err).encode(), "application/json")
    out = asyncio.run(provider.call(dict(BODY), []))
    assert out.status == 529 and json.loads(out.body)["error"]["type"] == "overloaded_error"
    assert out.headers.get("retry-after") == "7" and out.headers.get("x-should-retry") == "true"
    assert len(StandIn.seen) == 1                                         # the gateway itself never retries


def test_an_unreachable_api_is_a_502(monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "test-key-for-the-local-stand-in")
    p = AnthropicProvider(dataclasses.replace(load_settings(), provider_mode="LIVE", anthropic_base_url="http://127.0.0.1:9", provider_timeout_seconds=5))
    out = asyncio.run(p.call(dict(BODY), []))
    assert out.status == 502 and out.connection_error and json.loads(out.body)["error"]["type"] == "api_error"
