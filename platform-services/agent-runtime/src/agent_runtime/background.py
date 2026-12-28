"""Work that runs beside the request path.

provision_all    at start-up: every ACTIVE tenant gets its AI employees (scm_ai_agent_registry_db) and the agent workflow
                 (scm_ai_orchestration_db), and each employee's identity is checked once (agent_health).
TenantSync       scm.platform.events.v1 -> tenant_registry of both databases (the Java services' TenantSyncListener, in
                 Python). A tenant that becomes ACTIVE is provisioned at once.
DecisionSync     scm.approval-inbox.events.v1: a person approved, rejected, or the action was carried out or failed ->
                 the run waiting for that proposal hears it (agent_runtime.runs.Runtime.on_decision).
ProposalSync     scm.mcp-gateway.events.v1: a proposal withdrawn or expired at the gateway -> the same.
Sweeper          every 15 s: runs of dead workers queued again, approval waits past their expiry, runs past their deadline.
Scheduler        every 15 s (agent_runtime.schedules): due schedules start their employee's set task.
"""
from __future__ import annotations

import json
import logging
import threading
import uuid
from typing import Callable

from .catalog import CATALOG, SEED_SCHEDULES, provision_registry, provision_workflow
from .config import PLATFORM_TENANT, Settings
from .db import Database
from .identity import AgentIdentity, TokenSource
from .outbox import now_utc
from .registry import Registry
from .schedules import seed as seed_schedules

log = logging.getLogger(__name__)
CONSUMER = "agent-runtime-tenant-sync"
DECISIONS = "agent-runtime-decision-sync"
PROPOSALS = "agent-runtime-proposal-sync"
TENANT_EVENTS = {"TenantCreated", "TenantUpdated", "TenantActivated", "TenantSuspended", "TenantResumed", "TenantDecommissioned",
                 "TenantLifecycleCompleted"}
STATUS = {"ACTIVE": "ACTIVE", "SUSPENDED": "SUSPENDED", "DECOMMISSIONED": "OFFBOARDED"}


def provision(settings: Settings, reg: Database, orch: Database, tenant_id: str, tenant_code: str) -> int:
    with orch.tx() as cur:
        cur.execute("INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES (%s,%s,'ACTIVE',0)", (tenant_id, tenant_code))
        n = provision_workflow(cur, tenant_id)
    with reg.tx() as cur:
        n += provision_registry(cur, tenant_id, tenant_code, settings.issuer)
    with reg.tx() as cur:    # the demo schedules, switched off (also for employees provisioned before schedules existed)
        n += seed_schedules(cur, tenant_id, tenant_code, SEED_SCHEDULES)
    return n


def provision_all(settings: Settings, reg: Database, orch: Database) -> None:
    for t in reg.all("SELECT tenant_id, tenant_code FROM tenant_registry WHERE status='ACTIVE' AND tenant_id<>%s ORDER BY tenant_code", (PLATFORM_TENANT,)):
        added = provision(settings, reg, orch, t["tenant_id"], t["tenant_code"])
        if added:
            log.info("AI employees and workflow for %s: %d added", t["tenant_code"], added)


def check_identities(registry: Registry, tokens: TokenSource, by: str = "agent-runtime") -> dict[str, str]:
    """Each employee's token, once: HEALTHY, MISSING_AUDIENCE, NO_SECRET, TOKEN_REFUSED, ... (agent_health)."""
    out = {}
    for t in registry.tenants():
        if t["platform"] or t["status"] != "ACTIVE" or t["tenantCode"] not in CATALOG:
            continue
        for p in registry.profiles(t["tenantId"]):
            result = tokens.check(AgentIdentity(p.tenant_id, p.client_id, p.secret_env))
            registry.record_health(p, result["status"], by)
            out[p.client_id] = result["status"]
            if result["status"] != "HEALTHY":
                log.warning("AI employee %s: %s - %s", p.client_id, result["status"], "; ".join(result["problems"]))
    return out


def _apply(db: Database, tenant_id: str, code: str, status: str | None, version: int, event_id: uuid.UUID) -> tuple[str, str | None, str | None]:
    with db.tx() as cur:
        cur.execute("SELECT tenant_code, status, source_version FROM tenant_registry WHERE tenant_id=%s FOR UPDATE", (tenant_id,))
        existing = cur.fetchone()
        if existing is None and status is None:
            return "ignored: tenant not live yet", None, None
        cur.execute("SELECT 1 FROM inbox_event WHERE tenant_id=%s AND consumer_name=%s AND event_id=%s", (tenant_id, CONSUMER, event_id.bytes))
        if cur.fetchone():
            return "duplicate", None, None
        if existing is not None and version < existing["source_version"]:
            cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
            return "stale", None, None
        after = status or existing["status"]
        if existing is None:
            cur.execute("SELECT tenant_id FROM tenant_registry WHERE tenant_code=%s AND tenant_id<>%s", (code, tenant_id))
            if cur.fetchone():
                raise RuntimeError(f"Tenant code {code} already belongs to another tenant")
            cur.execute("INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version, synchronized_at) VALUES (%s,%s,%s,%s,%s)",
                        (tenant_id, code, after, version, now_utc()))
        else:
            cur.execute("UPDATE tenant_registry SET tenant_code=%s, status=%s, source_version=%s, synchronized_at=%s WHERE tenant_id=%s",
                        (code, after, version, now_utc(), tenant_id))
        cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
        return "applied", existing["status"] if existing else None, after


def apply_platform_event(settings: Settings, reg: Database, orch: Database, raw: bytes | str) -> str:
    """One message of scm.platform.events.v1. Returns what happened (for logs and tests)."""
    try:
        e = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    try:
        event_id = uuid.UUID(str(e.get("eventId")))
    except ValueError:
        return "ignored: no event id"
    if e.get("eventType") not in TENANT_EVENTS or e.get("aggregateType") != "Tenant":
        return "ignored: not a tenant event"
    p = e.get("payload") or {}
    tenant_id, code, platform_status = p.get("tenantId"), p.get("tenantCode"), p.get("status")
    try:
        uuid.UUID(str(tenant_id))
    except ValueError:
        return "ignored: bad tenant id"
    if not code or not platform_status or tenant_id == PLATFORM_TENANT:
        return "ignored: incomplete"
    version = int(e.get("aggregateVersion") or 0)
    status = STATUS.get(platform_status)
    outcome, before, after = _apply(reg, tenant_id, code, status, version, event_id)
    _apply(orch, tenant_id, code, status, version, event_id)
    if outcome != "applied":
        return outcome
    if after == "ACTIVE":
        provision(settings, reg, orch, tenant_id, code)
    return f"{code}: {before} -> {after}"


# ------------------------------------------------------------------------------------------- decisions about proposals
INBOX = {  # event type -> (decision, final?, title)
    "ApprovalRequestApproved": ("APPROVED", False, "{by} approved the proposal; the inbox carries it out"),
    "ApprovalDecisionRecorded": ("APPROVAL_RECORDED", False, "{by} approved; more approvals are needed"),
    "ApprovalStageCompleted": ("STAGE_APPROVED", False, "{by} approved a stage; the next stage decides"),
    "ApprovalActionExecuted": ("EXECUTED", True, "Carried out: {result}"),
    "ApprovalActionFailed": ("EXECUTION_FAILED", False, "Approved, but carrying it out failed: {error}. The approver can try again in the inbox."),
    "ApprovalRequestRejected": ("REJECTED", True, "{by} rejected the proposal"),
    "ApprovalRequestCancelled": ("CANCELLED", True, "The approval request was cancelled"),
    "ApprovalRequestExpired": ("EXPIRED", True, "The approval request expired: nobody decided in time"),
}
GATEWAY = {
    "ProposalWithdrawn": ("WITHDRAWN", True, "The proposal was withdrawn at the MCP gateway"),
    "ProposalExpired": ("EXPIRED", True, "The proposal expired at the MCP gateway"),
}


def _seen(db: Database, tenant_id: str, consumer: str, event_id: uuid.UUID) -> bool:
    """Record the event once (inbox_event); True if it was processed before."""
    with db.tx() as cur:
        cur.execute("SELECT status FROM tenant_registry WHERE tenant_id=%s", (tenant_id,))
        if cur.fetchone() is None:
            return True
        cur.execute("SELECT 1 FROM inbox_event WHERE tenant_id=%s AND consumer_name=%s AND event_id=%s", (tenant_id, consumer, event_id.bytes))
        if cur.fetchone():
            return True
        cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, consumer, event_id.bytes))
        return False


def apply_decision_event(runtime, raw: bytes | str, table: dict, consumer: str) -> str:
    try:
        e = json.loads(raw)
        event_id = uuid.UUID(str(e.get("eventId")))
    except (ValueError, TypeError, AttributeError):
        return "ignored: not an event"
    spec = table.get(e.get("eventType"))
    if spec is None:
        return "ignored: not a decision"
    p = e.get("payload") or {}
    tenant_id = e.get("tenantId")
    try:
        proposal = uuid.UUID(str(p.get("proposalId") or p.get("key")))
    except ValueError:
        return "ignored: no proposal id"
    # cheap test first: is any run waiting for this proposal? (most events are about proposals of other clients)
    if runtime.orch.one("SELECT 1 AS x FROM approval_wait WHERE tenant_id=%s AND proposal_uuid=%s AND status='WAITING' LIMIT 1",
                        (tenant_id, proposal.bytes)) is None:
        return "ignored: no run waits for this proposal"
    if _seen(runtime.orch, tenant_id, consumer, event_id):
        return "duplicate"
    decision, final, title = spec
    by = p.get("decidedBy") or p.get("executedBy") or (e.get("metadata") or {}).get("actorSubject")
    title = title.format(by=by or "Someone", result=p.get("resultRef") or "done", error=p.get("error") or "unknown error")
    note = p.get("note") or p.get("error")
    return runtime.on_decision(tenant_id, proposal, decision, final, by, note, p.get("resultRef"), event_id, title)


class EventConsumer:
    """One Kafka topic, one consumer group, manual commits: a message is committed only after `handle` succeeded; on a
    failure the consumer rewinds to it and tries again in 5 s, so nothing is skipped."""

    def __init__(self, settings: Settings, name: str, topic: str, group: str, handle: Callable[[bytes], str]):
        self._s, self._name, self._topic, self._group, self._handle = settings, name, topic, group, handle
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_error: str | None = None
        self.applied = 0

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name=self._name, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)

    def _run(self) -> None:
        from confluent_kafka import Consumer, KafkaError, TopicPartition

        consumer = Consumer({"bootstrap.servers": self._s.kafka_bootstrap, "group.id": self._group, "auto.offset.reset": "earliest",
                             "enable.auto.commit": False, "client.id": self._group})
        consumer.subscribe([self._topic])
        try:
            while not self._stop.is_set():
                msg = consumer.poll(1.0)
                if msg is None:
                    continue
                if msg.error():
                    if msg.error().code() not in (KafkaError._PARTITION_EOF, KafkaError.UNKNOWN_TOPIC_OR_PART):
                        self.last_error = str(msg.error())
                    continue
                try:
                    outcome = self._handle(msg.value())
                    if not outcome.startswith("ignored"):
                        log.info("%s: %s", self._name, outcome)
                        self.applied += 1
                    consumer.commit(message=msg, asynchronous=False)
                    self.last_error = None
                except Exception as e:  # not committed: rewind to it and try again in 5 s
                    self.last_error = type(e).__name__
                    log.warning("%s: message %s[%d]@%d failed (%s: %s); retrying in 5 s", self._name, msg.topic(), msg.partition(),
                                msg.offset(), type(e).__name__, str(e)[:300])
                    consumer.seek(TopicPartition(msg.topic(), msg.partition(), msg.offset()))
                    self._stop.wait(5)
        finally:
            consumer.close()


class TenantSync(EventConsumer):
    def __init__(self, settings: Settings, reg: Database, orch: Database):
        super().__init__(settings, "tenant-sync", settings.platform_topic, CONSUMER, lambda raw: apply_platform_event(settings, reg, orch, raw))


class DecisionSync(EventConsumer):
    def __init__(self, settings: Settings, runtime):
        super().__init__(settings, "decision-sync", settings.approval_topic, DECISIONS,
                         lambda raw: apply_decision_event(runtime, raw, INBOX, DECISIONS))


class ProposalSync(EventConsumer):
    def __init__(self, settings: Settings, runtime):
        super().__init__(settings, "proposal-sync", settings.mcp_topic, PROPOSALS,
                         lambda raw: apply_decision_event(runtime, raw, GATEWAY, PROPOSALS))


class Sweeper:
    def __init__(self, runtime):
        self._rt = runtime
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.totals = {"requeued": 0, "timedOut": 0, "expiredWaits": 0}
        self.last_error: str | None = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="sweeper", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)

    def _run(self) -> None:
        while not self._stop.wait(15):
            try:
                for k, v in self._rt.sweep().items():
                    self.totals[k] += v
                self.last_error = None
            except Exception as e:
                self.last_error = type(e).__name__
                log.warning("Sweeper pass failed: %s: %s", type(e).__name__, str(e)[:200])
