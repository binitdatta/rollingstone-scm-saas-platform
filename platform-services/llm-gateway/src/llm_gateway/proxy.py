"""POST /v1/messages: the Claude Messages API, in front of Claude, for SCM AI agents.

An agent uses the official Anthropic SDK with base_url = this gateway and its Keycloak access token as the credential
(Authorization: Bearer, or X-Api-Key). Requests and responses keep the Claude API's shape; streaming, tool use, prompt
caching and thinking pass through untouched. What the gateway adds, in order:

  1. identity      the token must be valid, name audience scm-llm-gateway, carry realm role ai-agent and a tenant;
                   the agent is the token's client (azp)
  2. routing       the agent's model comes from its routing policy (AI governance sets it per agent; claude-opus-5-5 by
                   default), whatever model the request names; recorded as a routing_decision
  3. parameters    Opus 5.5 and Sonnet 5.5 requests get server-side refusal fallbacks (fallbacks: "default") unless the
                   request sets its own
  4. budget        the call's worst-case cost is reserved on the agent's and the tenant's daily and monthly budgets;
                   over any limit -> 402 billing_error BUDGET_EXHAUSTED (x-should-retry: false), nothing is sent to Claude
  5. the call      to the Claude API (LIVE) or the simulated Claude (SIMULATED)
  6. metering      usage per attempt (usage.iterations) is rated with the tenant's price book; the reservation becomes
                   the real cost; request, attempt, usage, response hash, metrics and an audit event are recorded

Errors follow the Claude API's error shape ({"type":"error","error":{"type","message"}}), so the agent's SDK raises its
usual typed exceptions. Prompts and replies are never stored: only their SHA-256.
"""
from __future__ import annotations

import hashlib
import json
import logging
import time
import uuid
from dataclasses import dataclass, field
from decimal import Decimal
from typing import Any

import anyio
from starlette.requests import Request
from starlette.responses import Response, StreamingResponse

from . import budgets as B
from .catalog import RoutingError, record_outcome, resolve
from .models import FALLBACK_BETA, UsageItem, total_cost, usage_items, worst_case_cost
from .outbox import add_event, canonical, now_utc
from .providers import Outcome, StreamMeter, error_body
from .security import AGENT_ROLE, AuthError

log = logging.getLogger(__name__)
SYSTEM = "system:llm-gateway"
TYPES = {400: "invalid_request_error", 401: "authentication_error", 402: "billing_error", 403: "permission_error", 404: "not_found_error",
         413: "request_too_large", 429: "rate_limit_error", 503: "api_error"}


def anth_error(status: int, message: str, code: str | None = None, request_id: str | None = None, retry: bool | None = None) -> Response:
    headers = {"x-scm-error-code": code} if code else {}
    if retry is False:
        headers["x-should-retry"] = "false"
    if request_id:
        headers["x-scm-request-id"] = request_id
    if status == 401:
        headers["WWW-Authenticate"] = 'Bearer realm="scm-llm-gateway"'
    return Response(error_body(TYPES.get(status, "api_error"), message, request_id, code), status_code=status,
                    media_type="application/json", headers=headers)


@dataclass
class Call:
    """One /v1/messages request on its way through."""
    tenant_id: str
    tenant_code: str
    agent: str
    actor: dict[str, Any]
    corr: str
    body: dict[str, Any]
    betas: list[str]
    request_uuid: uuid.UUID = field(default_factory=uuid.uuid4)
    run_uuid: uuid.UUID = field(default_factory=uuid.uuid4)
    request_id: int = 0
    decision_id: int = 0
    attempt_id: int = 0
    route: Any = None
    estimate: Decimal = Decimal(0)
    started: float = field(default_factory=time.monotonic)
    first_byte_ms: int | None = None
    prompt_hash: str | None = None         # SHA-256 hex of the request body: audit carries it, never the prompt


class Proxy:
    def __init__(self, ctx):
        self.ctx = ctx
        self.s = ctx.settings
        self.gw = ctx.gateway_db
        self.cost = ctx.cost_db

    # ----------------------------------------------------------------------------------------------------- entry
    async def messages(self, request: Request) -> Response:
        corr = "".join(c for c in request.headers.get("x-correlation-id", "") if c.isalnum() or c in "._:-")[:64] or str(uuid.uuid4())
        token = _token(request)
        if not token:
            return anth_error(401, "A bearer token is required (the agent's Keycloak access token as the API credential)", "UNAUTHENTICATED")
        try:
            actor = await anyio.to_thread.run_sync(self.ctx.verifier.actor, token)
        except AuthError as e:
            return anth_error(e.status, str(e), e.code)
        if AGENT_ROLE not in actor.roles:
            return anth_error(403, "Only AI agents (realm role ai-agent) may call models through the gateway", "NOT_AN_AGENT")
        if not actor.tenant_id:
            return anth_error(403, "The agent's token names no tenant", "NO_TENANT")
        if request.headers.get("content-type", "").split(";")[0].strip() != "application/json":
            return anth_error(400, "Content-Type must be application/json")
        raw = await request.body()
        if len(raw) > self.s.max_body_bytes:
            return anth_error(413, f"The request is larger than {self.s.max_body_bytes} bytes")
        try:
            body = json.loads(raw)
        except ValueError:
            return anth_error(400, "The body is not valid JSON")
        problem = _validate(body)
        if problem:
            return anth_error(400, problem)
        betas = [b.strip() for b in request.headers.get("anthropic-beta", "").split(",") if b.strip()]
        call = Call(actor.tenant_id, "", actor.client_id or actor.subject, {**actor.info(), "display": actor.display}, corr, body, betas)
        run = request.headers.get("x-agent-run-id")
        if run:
            try:
                call.run_uuid = uuid.UUID(run)
            except ValueError:
                return anth_error(400, "X-Agent-Run-Id must be a UUID")
        version = request.headers.get("x-agent-version")
        try:
            refused = await anyio.to_thread.run_sync(self._open, call, raw, int(version) if version and version.isdigit() else None)
        except RoutingError as e:
            return anth_error(e.status, str(e), e.code, str(call.request_uuid))
        except B.BudgetError as e:
            return anth_error(e.status, str(e), e.code, str(call.request_uuid))
        if refused is not None:
            return refused
        provider = self.ctx.providers[call.route.provider]
        outcome = await provider.call(call.body, call.betas)
        call.first_byte_ms = int((time.monotonic() - call.started) * 1000)
        headers = dict(outcome.headers) | self._headers(call)
        if outcome.stream is None or outcome.status != 200:
            await anyio.to_thread.run_sync(self._finish_plain, call, outcome)
            return Response(outcome.body, status_code=outcome.status, media_type="application/json", headers=headers)
        return StreamingResponse(self._relay(call, outcome), status_code=200, media_type="text/event-stream",
                                 headers=headers | {"cache-control": "no-cache", "x-accel-buffering": "no"})

    def _headers(self, call: Call) -> dict[str, str]:
        return {"x-scm-request-id": str(call.request_uuid), "x-scm-routed-model": call.route.model, "x-scm-provider": call.route.provider,
                "x-scm-reserved-usd": str(call.estimate), "x-correlation-id": call.corr}

    # ----------------------------------------------------------------------------------------------------- before the call
    def _open(self, call: Call, raw: bytes, agent_version: int | None) -> Response | None:
        """Record the request, route it, add the gateway's parameters, reserve the budget. A Response = refused."""
        requested = str(call.body.get("model"))
        with self.gw.tx() as cur:
            cur.execute("SELECT tenant_code, status FROM tenant_registry WHERE tenant_id=%s", (call.tenant_id,))
            t = cur.fetchone()
            if t is None or t["status"] != "ACTIVE":
                raise RoutingError(403, "TENANT_NOT_ACTIVE", "The agent's tenant is not active in the gateway")
            call.tenant_code = t["tenant_code"]
            route = resolve(cur, call.tenant_id, call.agent, "ANTHROPIC" if self.s.live else "SIMULATED")
            call.route = route
            call.body["model"] = route.model
            if route.fallbacks and self.s.refusal_fallbacks and "fallbacks" not in call.body:
                call.body["fallbacks"] = route.fallbacks
                for b in route.betas or (FALLBACK_BETA,):
                    if b not in call.betas:
                        call.betas.append(b)
            cur.execute("INSERT INTO model_request (tenant_id, request_uuid, agent_run_uuid, agent_version_ref, agent_client_id, policy_id, input_hash, "
                        "status, requested_at, requested_model, routed_model, provider_code, stream_mode, max_tokens, correlation_id, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,'RECEIVED',%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (call.tenant_id, call.request_uuid.bytes, call.run_uuid.bytes, agent_version, call.agent[:255], route.policy_id,
                         _digest(call, raw), now_utc(), requested[:100], route.model, route.provider, bool(call.body.get("stream")),
                         int(call.body["max_tokens"]), call.corr, call.agent[:255], call.agent[:255]))
            call.request_id = cur.lastrowid
            why = route.reason + ("" if requested == route.model else f" (the request named {requested})")
            cur.execute("INSERT INTO routing_decision (tenant_id, request_id, deployment_id, decision_no, selected_model, policy_version, reason, "
                        "created_by, updated_by) VALUES (%s,%s,%s,1,%s,%s,%s,%s,%s)",
                        (call.tenant_id, call.request_id, route.deployment_id, route.model, route.policy_version, why[:500], SYSTEM, SYSTEM))
            call.decision_id = cur.lastrowid
        book = self.ctx.prices(call.tenant_id)
        call.estimate, _ = worst_case_cost(call.body, route.model, "fallbacks" in call.body, book)
        outcome = B.reserve(self.cost, call.tenant_id, call.tenant_code, call.agent, call.request_uuid, call.run_uuid, call.estimate,
                            self.s.budgets, self.s.reservation_ttl_minutes, call.actor, call.corr)
        if isinstance(outcome, B.Refusal):
            with self.gw.tx() as cur:
                cur.execute("UPDATE model_request SET status='REFUSED_BUDGET', error_code='BUDGET_EXHAUSTED', http_status=402, estimated_cost=%s, "
                            "completed_at=%s, latency_ms=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                            (call.estimate, now_utc(), self._ms(call), SYSTEM, call.tenant_id, call.request_id))
                self._metric(cur, call, refused=True)
                self._event(cur, call, "ModelCallRefused", "REFUSED_BUDGET", None, outcome="DENIED", reason="BUDGET_EXHAUSTED",
                            extra={"refusal": outcome.message()})
            return anth_error(402, outcome.message(), "BUDGET_EXHAUSTED", str(call.request_uuid), retry=False)
        with self.gw.tx() as cur:
            cur.execute("INSERT INTO model_attempt (tenant_id, request_id, decision_id, attempt_no, status, started_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,1,'IN_PROGRESS',%s,%s,%s)", (call.tenant_id, call.request_id, call.decision_id, now_utc(), SYSTEM, SYSTEM))
            call.attempt_id = cur.lastrowid
            cur.execute("UPDATE model_request SET status='IN_PROGRESS', estimated_cost=%s, row_version=row_version+1, updated_by=%s "
                        "WHERE tenant_id=%s AND id=%s", (call.estimate, SYSTEM, call.tenant_id, call.request_id))
        return None

    # ----------------------------------------------------------------------------------------------------- after the call
    async def _relay(self, call: Call, outcome: Outcome):
        meter = StreamMeter()
        cancelled = False
        try:
            async for chunk in outcome.stream:
                meter.feed(chunk)
                yield chunk
        except BaseException:          # the agent went away (or the upstream broke): settle what was used
            cancelled = True
            raise
        finally:
            with anyio.CancelScope(shield=True):
                if outcome.close:
                    try:
                        await outcome.close()
                    except Exception:
                        pass
                await anyio.to_thread.run_sync(self._finish_stream, call, outcome, meter, cancelled)

    def _finish_plain(self, call: Call, outcome: Outcome) -> None:
        msg = None
        if outcome.status == 200:
            try:
                msg = json.loads(outcome.body)
            except ValueError:
                msg = None
        if msg is not None:
            items = usage_items(msg.get("usage"), msg.get("model") or call.route.model)
            self._settle(call, outcome, items, msg.get("model"), msg.get("stop_reason"), hashlib.sha256(outcome.body).digest(), None)
        else:
            self._fail(call, outcome, _error_of(outcome.body))

    def _finish_stream(self, call: Call, outcome: Outcome, meter: StreamMeter, cancelled: bool) -> None:
        try:
            if meter.usage:
                partial = cancelled or not meter.complete
                items = usage_items(meter.usage, meter.model or call.route.model, estimated=partial)
                status = None
                if meter.error:
                    status = "PROVIDER_ERROR"
                elif partial:
                    status = "CLIENT_CANCELLED"
                self._settle(call, outcome, items, meter.model, meter.stop_reason, meter.digest, status, meter.error)
            else:
                self._fail(call, outcome, meter.error or {"type": "api_error", "message": "The stream ended before it started"},
                           status="CLIENT_CANCELLED" if cancelled else None)
        except Exception:
            log.exception("Could not record the end of model request %s", call.request_uuid)

    def _settle(self, call: Call, outcome: Outcome, items: list[UsageItem], served: str | None, stop: str | None, digest: bytes,
                status: str | None, error: dict | None = None) -> None:
        book = self.ctx.prices(call.tenant_id)
        versions = self.ctx.version_ids(call.tenant_id)
        cost = total_cost(items, book)
        try:
            cost = B.settle(self.cost, call.tenant_id, call.tenant_code, call.agent, call.request_uuid, call.run_uuid, items, versions,
                            call.route.provider, outcome.provider_request_id, book, self.s.budgets, call.actor, call.corr)
        except Exception:
            log.exception("Settling the budget of %s failed; its reservation expires on its own", call.request_uuid)
        status = status or ("REFUSAL" if stop == "refusal" else "COMPLETED")
        ms = self._ms(call)
        with self.gw.tx() as cur:
            cur.execute("UPDATE model_attempt SET status=%s, provider_request_id=%s, ended_at=%s, latency_ms=%s, first_byte_ms=%s, "
                        "row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        ("FAILED" if status == "PROVIDER_ERROR" else "SUCCEEDED", (outcome.provider_request_id or "")[:100] or None, now_utc(), ms,
                         call.first_byte_ms, SYSTEM, call.tenant_id, call.attempt_id))
            cur.execute("INSERT INTO model_response (tenant_id, attempt_id, response_hash, finish_reason, received_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (call.tenant_id, call.attempt_id, digest, (stop or status.lower())[:64], now_utc(), SYSTEM, SYSTEM))
            for n, item in enumerate(items, 1):
                cur.execute("INSERT INTO model_usage (tenant_id, attempt_id, usage_uuid, input_tokens, output_tokens, cached_input_tokens, "
                            "cache_creation_tokens, cache_creation_1h_tokens, reasoning_tokens, estimated, iteration_no, iteration_type, model_code, "
                            "cost_amount, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,0,%s,%s,%s,%s,%s,%s,%s)",
                            (call.tenant_id, call.attempt_id, uuid.uuid4().bytes, item.prompt_tokens, item.output_tokens, item.cache_read,
                             item.cache_write_5m + item.cache_write_1h, item.cache_write_1h, item.estimated, n, item.iteration_type[:32],
                             item.model[:100], item.cost(book), SYSTEM, SYSTEM))
            if error:
                self._error_row(cur, call, outcome.status, error)
            cur.execute("UPDATE model_request SET status=%s, served_model=%s, stop_reason=%s, actual_cost=%s, http_status=%s, completed_at=%s, "
                        "latency_ms=%s, error_code=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (status, (served or call.route.model)[:100], stop, cost, outcome.status, now_utc(), ms,
                         (error or {}).get("type"), SYSTEM, call.tenant_id, call.request_id))
            record_outcome(cur, call.tenant_id, call.route.deployment_id, status != "PROVIDER_ERROR", ms)
            self._metric(cur, call, items=items, cost=cost, error=status == "PROVIDER_ERROR")
            self._event(cur, call, "ModelCallCompleted", status, cost, served=served, stop=stop, items=items,
                        outcome="FAILURE" if status == "PROVIDER_ERROR" else "SUCCESS", digest=digest)

    def _fail(self, call: Call, outcome: Outcome, error: dict, status: str | None = None) -> None:
        """The provider answered with an error (or never answered): nothing was used, the reservation goes back."""
        try:
            B.release(self.cost, call.tenant_id, call.request_uuid)
        except Exception:
            log.exception("Releasing the reservation of %s failed; it expires on its own", call.request_uuid)
        status = status or "PROVIDER_ERROR"
        ms = self._ms(call)
        provider_fault = outcome.connection_error or outcome.status >= 500 or outcome.status == 429
        with self.gw.tx() as cur:
            cur.execute("UPDATE model_attempt SET status='FAILED', provider_request_id=%s, ended_at=%s, latency_ms=%s, row_version=row_version+1, "
                        "updated_by=%s WHERE tenant_id=%s AND id=%s",
                        ((outcome.provider_request_id or "")[:100] or None, now_utc(), ms, SYSTEM, call.tenant_id, call.attempt_id))
            self._error_row(cur, call, outcome.status, error)
            cur.execute("UPDATE model_request SET status=%s, error_code=%s, http_status=%s, actual_cost=0, completed_at=%s, latency_ms=%s, "
                        "row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (status, str(error.get("type") or "api_error")[:100], outcome.status, now_utc(), ms, SYSTEM, call.tenant_id, call.request_id))
            if outcome.status != 400:
                record_outcome(cur, call.tenant_id, call.route.deployment_id, not provider_fault, ms)
            self._metric(cur, call, error=True)
            self._event(cur, call, "ModelCallFailed", status, Decimal(0), outcome="FAILURE", reason=str(error.get("type") or "api_error"),
                        extra={"httpStatus": outcome.status})

    def _error_row(self, cur, call: Call, status: int, error: dict) -> None:
        etype = str(error.get("type") or "api_error")
        cur.execute("INSERT INTO model_error (tenant_id, attempt_id, error_code, retryable, http_status, error_type, message, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (call.tenant_id, call.attempt_id, etype[:100], status in (408, 429, 500, 502, 503, 504, 529), status or None, etype[:64],
                     str(error.get("message") or "")[:1000], SYSTEM, SYSTEM))

    def _metric(self, cur, call: Call, items: list[UsageItem] | None = None, cost: Decimal = Decimal(0), error: bool = False,
                refused: bool = False) -> None:
        items = items or []
        bucket = now_utc().replace(minute=0, second=0, microsecond=0)
        cur.execute("INSERT INTO gateway_metric (tenant_id, deployment_id, bucket_start, request_count, error_count, input_tokens, output_tokens, "
                    "cache_read_tokens, refused_count, cost_amount, created_by, updated_by) VALUES (%s,%s,%s,1,%s,%s,%s,%s,%s,%s,%s,%s) "
                    "ON DUPLICATE KEY UPDATE request_count=request_count+1, error_count=error_count+VALUES(error_count), "
                    "input_tokens=input_tokens+VALUES(input_tokens), output_tokens=output_tokens+VALUES(output_tokens), "
                    "cache_read_tokens=cache_read_tokens+VALUES(cache_read_tokens), refused_count=refused_count+VALUES(refused_count), "
                    "cost_amount=cost_amount+VALUES(cost_amount), row_version=row_version+1",
                    (call.tenant_id, call.route.deployment_id, bucket, int(error), sum(i.prompt_tokens for i in items), sum(i.output_tokens for i in items),
                     sum(i.cache_read for i in items), int(refused), cost, SYSTEM, SYSTEM))

    def _event(self, cur, call: Call, etype: str, status: str, cost: Decimal | None, served: str | None = None, stop: str | None = None,
               items: list[UsageItem] | None = None, outcome: str = "SUCCESS", reason: str | None = None, extra: dict | None = None,
               digest: bytes | None = None) -> None:
        items = items or []
        payload = {"key": str(call.request_uuid), "requestId": str(call.request_uuid), "agentRunId": str(call.run_uuid), "agentClientId": call.agent,
                   "status": status, "model": call.route.model, "servedModel": served, "provider": call.route.provider, "stopReason": stop,
                   "inputTokens": sum(i.prompt_tokens for i in items), "outputTokens": sum(i.output_tokens for i in items),
                   "cacheReadTokens": sum(i.cache_read for i in items), "estimatedCostUsd": str(call.estimate),
                   "costUsd": None if cost is None else str(cost), "fallback": any(i.iteration_type == "fallback_message" for i in items),
                   **(extra or {})}
        add_event(cur, tenant_id=call.tenant_id, aggregate_type="ModelRequest", aggregate_id=call.request_id, aggregate_version=1, event_type=etype,
                  actor=call.actor, correlation_id=call.corr, payload=payload,
                  audit={"category": "AI", "action": {"ModelCallCompleted": "MODEL_CALL", "ModelCallFailed": "MODEL_CALL",
                                                      "ModelCallRefused": "MODEL_CALL_REFUSED"}[etype],
                         "resourceType": "ModelRequest", "outcome": outcome, "reasonCode": reason,
                         "severity": "WARNING" if outcome != "SUCCESS" else "INFO",
                         "ai": _audit_ai(call, served, payload, cost, digest),
                         "metadata": {k: v for k, v in payload.items() if v is not None and k != "key"}})

    @staticmethod
    def _ms(call: Call) -> int:
        return int((time.monotonic() - call.started) * 1000)


def _digest(call: Call, raw: bytes) -> bytes:
    d = hashlib.sha256(raw).digest()
    call.prompt_hash = d.hex()
    return d


def _audit_ai(call: Call, served: str | None, payload: dict, cost: Decimal | None, digest: bytes | None) -> dict:
    """The audit contract's AI context (audit-service AuditEnvelope.Ai): agent, run, model, hashes, tokens, cost."""
    ai = {"agentId": call.agent[:128], "executionId": str(call.run_uuid), "modelProvider": call.route.provider.lower(),
          "modelName": (served or call.route.model)[:128], "modelVersion": (served or call.route.model)[:128],
          "inputTokens": payload["inputTokens"], "outputTokens": payload["outputTokens"], "currency": "USD", "approvalRequired": False}
    if cost is not None:
        ai["estimatedCost"] = str(cost)
    if call.prompt_hash:
        ai["promptHash"] = call.prompt_hash
    if digest and len(digest) == 32:
        ai["responseHash"] = digest.hex()
    return ai


def _token(request: Request) -> str | None:
    h = request.headers.get("authorization", "")
    if h.lower().startswith("bearer ") and h[7:].strip():
        return h[7:].strip()
    return request.headers.get("x-api-key") or None


def _validate(body: Any) -> str | None:
    if not isinstance(body, dict):
        return "The body must be a JSON object"
    if not isinstance(body.get("model"), str) or not body["model"]:
        return "model: a model name is required (the gateway routes the call to the agent's model either way)"
    mt = body.get("max_tokens")
    if not isinstance(mt, int) or isinstance(mt, bool) or mt < 1:
        return "max_tokens: a positive integer is required"
    if not isinstance(body.get("messages"), list) or not body["messages"]:
        return "messages: a non-empty list is required"
    if "stream" in body and not isinstance(body["stream"], bool):
        return "stream: must be true or false"
    return None


def _error_of(raw: bytes) -> dict:
    try:
        e = json.loads(raw).get("error")
        if isinstance(e, dict):
            return e
    except (ValueError, AttributeError):
        pass
    return {"type": "api_error", "message": raw[:300].decode("utf-8", "replace")}


def canonical_hash(value: Any) -> bytes:
    return hashlib.sha256(canonical(value).encode()).digest()
