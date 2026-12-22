"""Work that runs beside the request path.

provision_all   at start-up: every ACTIVE tenant gets its model catalog and routing default (scm_llm_gateway_db), then
                its price book and tenant budgets (scm_ai_cost_db).
TenantSync      scm.platform.events.v1 -> tenant_registry of both databases (the Java services' TenantSyncListener, in
                Python). A tenant that becomes ACTIVE is provisioned at once.
Sweeper         every 60 s: reservations of calls that never settled are given back after their expiry.
"""
from __future__ import annotations

import json
import logging
import threading
import uuid
from typing import Callable

import anyio

from . import budgets as B
from .catalog import provision_tenant as provision_catalog
from .config import PLATFORM_TENANT, Settings
from .db import Database
from .outbox import now_utc

log = logging.getLogger(__name__)
CONSUMER = "llm-gateway-tenant-sync"
TENANT_EVENTS = {"TenantCreated", "TenantUpdated", "TenantActivated", "TenantSuspended", "TenantResumed", "TenantDecommissioned",
                 "TenantLifecycleCompleted"}
STATUS = {"ACTIVE": "ACTIVE", "SUSPENDED": "SUSPENDED", "DECOMMISSIONED": "OFFBOARDED"}


def anthropic_versions(db: Database, tenant_id: str) -> dict[str, int]:
    """model code -> id of its model_version under ANTHROPIC (the reference the price book and usage events use)."""
    rows = db.all("SELECT v.id, v.version_code FROM model_version v JOIN model_definition d ON d.tenant_id=v.tenant_id AND d.id=v.model_id "
                  "JOIN model_provider p ON p.tenant_id=d.tenant_id AND p.id=d.provider_id WHERE v.tenant_id=%s AND p.provider_code='ANTHROPIC'",
                  (tenant_id,))
    return {r["version_code"]: r["id"] for r in rows}


def provision(settings: Settings, gw: Database, cost: Database, tenant_id: str, tenant_code: str) -> int:
    with gw.tx() as cur:
        n = provision_catalog(cur, tenant_id, settings.default_model)
    versions = anthropic_versions(gw, tenant_id)
    with cost.tx() as cur:
        cur.execute("INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES (%s,%s,'ACTIVE',0)",
                    (tenant_id, tenant_code))
        n += B.provision_tenant(cur, tenant_id, tenant_code, versions, settings.budgets)
    return n


def provision_all(settings: Settings, gw: Database, cost: Database) -> None:
    for t in gw.all("SELECT tenant_id, tenant_code FROM tenant_registry WHERE status='ACTIVE' AND tenant_id<>%s ORDER BY tenant_code",
                    (PLATFORM_TENANT,)):
        added = provision(settings, gw, cost, t["tenant_id"], t["tenant_code"])
        if added:
            log.info("Catalog, prices and budgets for %s: %d row(s) added", t["tenant_code"], added)


def _apply(db: Database, tenant_id: str, code: str, status: str | None, version: int, event_id: uuid.UUID) -> tuple[str, str | None, str | None]:
    """One database's tenant_registry. Returns (outcome, before, after)."""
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


def apply_platform_event(settings: Settings, gw: Database, cost: Database, raw: bytes | str) -> str:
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
    outcome, before, after = _apply(gw, tenant_id, code, status, version, event_id)
    _apply(cost, tenant_id, code, status, version, event_id)
    if outcome != "applied":
        return outcome
    if after == "ACTIVE":
        provision(settings, gw, cost, tenant_id, code)
    return f"{code}: {before} -> {after}"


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
                    if msg.error().code() != KafkaError._PARTITION_EOF:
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
    def __init__(self, settings: Settings, gw: Database, cost: Database):
        super().__init__(settings, "tenant-sync", settings.platform_topic, CONSUMER, lambda raw: apply_platform_event(settings, gw, cost, raw))


class Sweeper:
    def __init__(self, cost: Database):
        self._cost = cost
        self.expired = 0

    async def run(self, stop: anyio.Event) -> None:
        while not stop.is_set():
            try:
                n = await anyio.to_thread.run_sync(B.expire_reservations, self._cost)
                if n:
                    self.expired += n
                    log.info("Expired %d reservation(s) of calls that never settled", n)
            except Exception as e:
                log.warning("Sweeper pass failed: %s", type(e).__name__)
            with anyio.move_on_after(60):
                await stop.wait()
