"""Work that runs beside the request path.

EvidenceIntake  scm.audit.events.v1 -> AI evidence (evidence.ingest), consumer group ai-audit-evidence (its own: audit-
                service keeps reading the same topic with its group). The first start reads the topic from the beginning,
                so the AI history the topic still holds becomes evidence too.
TenantSync      scm.platform.events.v1 -> tenant_registry (the Java services' TenantSyncListener, in Python).
Anchorer        (integrity.py) once a day per tenant: anchor, then verify.
"""
from __future__ import annotations

import hashlib
import json
import logging
import threading
import time
import uuid
from collections import Counter
from typing import Callable

from .config import PLATFORM_TENANT, Settings
from .db import Database
from .evidence import Rejected, ingest
from .outbox import now_utc

log = logging.getLogger(__name__)
CONSUMER = "ai-audit-tenant-sync"
TENANT_EVENTS = {"TenantCreated", "TenantUpdated", "TenantActivated", "TenantSuspended", "TenantResumed", "TenantDecommissioned",
                 "TenantLifecycleCompleted"}
STATUS = {"ACTIVE": "ACTIVE", "SUSPENDED": "SUSPENDED", "DECOMMISSIONED": "OFFBOARDED"}


def apply_platform_event(db: Database, raw: bytes | str) -> str:
    """One message of scm.platform.events.v1. Returns what happened (for logs and tests)."""
    try:
        e = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    etype, agg = e.get("eventType"), e.get("aggregateType")
    try:
        event_id = uuid.UUID(str(e.get("eventId")))
    except ValueError:
        return "ignored: no event id"
    if etype not in TENANT_EVENTS or agg != "Tenant":
        return "ignored: not a tenant event"
    p = e.get("payload") or {}
    tenant_id, code, platform_status = p.get("tenantId"), p.get("tenantCode"), p.get("status")
    version = int(e.get("aggregateVersion") or 0)
    try:
        uuid.UUID(str(tenant_id))
    except ValueError:
        return "ignored: bad tenant id"
    if not code or not platform_status or tenant_id == PLATFORM_TENANT:
        return "ignored: incomplete"
    status = STATUS.get(platform_status)
    with db.tx() as cur:
        cur.execute("SELECT tenant_id, tenant_code, status, source_version FROM tenant_registry WHERE tenant_id = %s FOR UPDATE", (tenant_id,))
        existing = cur.fetchone()
        if existing is None and status is None:
            return "ignored: tenant not live yet"
        cur.execute("SELECT 1 FROM inbox_event WHERE tenant_id = %s AND consumer_name = %s AND event_id = %s",
                    (tenant_id, CONSUMER, event_id.bytes))
        if cur.fetchone():
            return "duplicate"
        if existing is not None and version < existing["source_version"]:
            cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
            return "stale"
        after = status or existing["status"]
        if existing is None:
            cur.execute("SELECT tenant_id FROM tenant_registry WHERE tenant_code = %s AND tenant_id <> %s", (code, tenant_id))
            if cur.fetchone():
                raise RuntimeError(f"Tenant code {code} already belongs to another tenant")
            cur.execute("INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version, synchronized_at) VALUES (%s,%s,%s,%s,%s)",
                        (tenant_id, code, after, version, now_utc()))
        else:
            cur.execute("UPDATE tenant_registry SET tenant_code = %s, status = %s, source_version = %s, synchronized_at = %s WHERE tenant_id = %s",
                        (code, after, version, now_utc(), tenant_id))
        cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
        before = existing["status"] if existing else None
    return f"{code}: {before} -> {after}"


class EventConsumer:
    """One Kafka topic, one consumer group, manual commits: a message is committed only after `handle` succeeded; on a
    failure the consumer rewinds to it and tries again in 5 s, so nothing is skipped."""

    def __init__(self, settings: Settings, name: str, topic: str, group: str, handle: Callable[[bytes], str], quiet: bool = False):
        self._s, self._name, self._topic, self._group, self._handle, self._quiet = settings, name, topic, group, handle, quiet
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_error: str | None = None
        self.applied = 0
        self.outcomes: Counter = Counter()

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
                    if msg.error().code() != KafkaError._PARTITION_EOF:
                        self.last_error = str(msg.error())
                    continue
                try:
                    outcome = self._handle(msg.value())
                    self.outcomes[outcome.split(":")[0] if outcome.startswith(("ignored", "rejected")) else
                                  ("duplicate" if outcome == "duplicate" else "kept")] += 1
                    if not outcome.startswith("ignored"):
                        if not self._quiet or outcome.startswith("rejected"):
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
    def __init__(self, settings: Settings, db: Database):
        super().__init__(settings, "tenant-sync", settings.platform_topic, CONSUMER, lambda raw: apply_platform_event(db, raw))


TENANT_WAIT = 600  # seconds an event of a tenant not registered yet is tried again before it is passed over


def keep_evidence(db: Database, raw: bytes | str, waiting: dict | None = None, now: float | None = None) -> str:
    """evidence.ingest. Evidence of a tenant that is not registered yet is tried again (raises): on a first start the tenant
    sync may simply not have read that tenant yet. Only after TENANT_WAIT seconds of trying is it passed over as rejected,
    so one event of a tenant that never comes cannot hold up the topic for ever."""
    try:
        return ingest(db, raw)
    except Rejected as e:
        if waiting is None:
            return "rejected: " + str(e)
        key = hashlib.sha256(raw if isinstance(raw, bytes) else raw.encode()).hexdigest()
        t = time.monotonic() if now is None else now
        first = waiting.setdefault(key, t)
        if t - first < TENANT_WAIT:
            raise TenantNotYet(str(e)) from None
        waiting.pop(key, None)
        log.warning("evidence-intake: passed over after %d s of waiting: %s", TENANT_WAIT, e)
        return "rejected: " + str(e)


class TenantNotYet(Exception):
    """Evidence of a tenant the tenant sync has not registered yet: tried again in 5 s."""


class EvidenceIntake(EventConsumer):
    def __init__(self, settings: Settings, db: Database):
        self.waiting: dict[str, float] = {}
        super().__init__(settings, "evidence-intake", settings.audit_topic, settings.evidence_group,
                         lambda raw: keep_evidence(db, raw, self.waiting), quiet=True)
