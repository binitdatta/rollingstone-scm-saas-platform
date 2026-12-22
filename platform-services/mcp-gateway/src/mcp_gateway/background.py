"""Work that runs beside the request path.

TenantSync      scm.platform.events.v1 -> tenant_registry (the Java services' TenantSyncListener, in Python). A tenant that
                becomes ACTIVE gets its MCP servers and tools at once (and, locally, the demo agents' grants).
Monitors        every 30 s: each domain service's /actuator/health; a change of state is written to server_health for
                every tenant's endpoint of that server. Every 60 s: PENDING_APPROVAL proposals past their approval
                window become EXPIRED.
"""
from __future__ import annotations

import json
import logging
import threading
import uuid
from typing import Callable

import anyio

from .catalog import SERVERS, ToolManifest
from .config import PLATFORM_TENANT, Settings
from .db import Database
from .downstream import DownstreamClient
from .gateway import expire_proposals
from .outbox import now_utc
from .registry import ensure_dev_grants, sync_tenant

log = logging.getLogger(__name__)
CONSUMER = "mcp-gateway-tenant-sync"
TENANT_EVENTS = {"TenantCreated", "TenantUpdated", "TenantActivated", "TenantSuspended", "TenantResumed", "TenantDecommissioned",
                 "TenantLifecycleCompleted"}
STATUS = {"ACTIVE": "ACTIVE", "SUSPENDED": "SUSPENDED", "DECOMMISSIONED": "OFFBOARDED"}


def provision(db: Database, settings: Settings, manifests: dict[str, list[ToolManifest]], tenant_id: str, tenant_code: str) -> dict:
    with db.tx() as cur:
        counts = sync_tenant(cur, settings, tenant_id, manifests)
        if settings.dev_seed and tenant_id != PLATFORM_TENANT:
            counts["devGrants"] = ensure_dev_grants(cur, tenant_id, tenant_code)
    return counts


def provision_all(db: Database, settings: Settings, manifests: dict[str, list[ToolManifest]]) -> None:
    for t in db.all("SELECT tenant_id, tenant_code FROM tenant_registry WHERE status = 'ACTIVE' AND tenant_id <> %s ORDER BY tenant_code",
                    (PLATFORM_TENANT,)):
        counts = provision(db, settings, manifests, t["tenant_id"], t["tenant_code"])
        log.info("Catalog sync %s: %s", t["tenant_code"], counts)


def apply_platform_event(db: Database, settings: Settings, manifests: dict[str, list[ToolManifest]], raw: bytes | str) -> str:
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
    became_active = False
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
        became_active = after == "ACTIVE" and (existing is None or existing["status"] != "ACTIVE")
        before = existing["status"] if existing else None
    if became_active:
        provision(db, settings, manifests, tenant_id, code)
    return f"{code}: {before} -> {after}"


class TenantSync:
    def __init__(self, settings: Settings, db: Database, manifests: dict[str, list[ToolManifest]]):
        self._s, self._db, self._m = settings, db, manifests
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_error: str | None = None
        self.applied = 0

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="tenant-sync", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)

    def _run(self) -> None:
        from confluent_kafka import Consumer, KafkaError

        consumer = Consumer({"bootstrap.servers": self._s.kafka_bootstrap, "group.id": CONSUMER, "auto.offset.reset": "earliest",
                             "enable.auto.commit": False, "client.id": "mcp-gateway-tenant-sync"})
        consumer.subscribe([self._s.platform_topic])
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
                    outcome = apply_platform_event(self._db, self._s, self._m, msg.value())
                    if not outcome.startswith("ignored"):
                        log.info("Tenant event: %s", outcome)
                        self.applied += 1
                    consumer.commit(message=msg, asynchronous=False)
                    self.last_error = None
                except Exception as e:  # not committed: rewind to it and try again in 5 s
                    self.last_error = type(e).__name__
                    log.warning("Tenant event at %s[%d]@%d failed (%s); retrying in 5 s", msg.topic(), msg.partition(), msg.offset(),
                                type(e).__name__)
                    from confluent_kafka import TopicPartition
                    consumer.seek(TopicPartition(msg.topic(), msg.partition(), msg.offset()))
                    self._stop.wait(5)
        finally:
            consumer.close()


class Monitors:
    def __init__(self, settings: Settings, db: Database, downstream: DownstreamClient):
        self._s, self._db, self._d = settings, db, downstream
        self.status: dict[str, str] = {}
        self._expired_at = 0.0

    async def run(self, stop: anyio.Event) -> None:
        tick = 0
        while not stop.is_set():
            try:
                await self.check_health()
                if tick % 2 == 0:
                    n = await anyio.to_thread.run_sync(expire_proposals, self._db)
                    if n:
                        log.info("Expired %d proposal(s)", n)
            except Exception as e:
                log.warning("Monitor pass failed: %s", type(e).__name__)
            tick += 1
            with anyio.move_on_after(30):
                await stop.wait()

    async def check_health(self) -> None:
        for code, spec in SERVERS.items():
            state = await self._d.health(self._s.downstreams[spec.downstream])
            if self.status.get(code) != state:
                self.status[code] = state
                await anyio.to_thread.run_sync(self._record, code, state)

    def _record(self, code: str, state: str) -> None:
        with self._db.tx() as cur:
            cur.execute("SELECT e.tenant_id, e.id FROM server_endpoint e JOIN server_version v ON v.tenant_id = e.tenant_id AND v.id = e.version_id "
                        "JOIN mcp_server s ON s.tenant_id = v.tenant_id AND s.id = v.server_id "
                        "WHERE s.server_code = %s AND e.lifecycle_status = 'ACTIVE'", (code,))
            for e in list(cur.fetchall()):
                cur.execute("INSERT INTO server_health (tenant_id, endpoint_id, status, observed_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,'mcp-gateway','mcp-gateway')", (e["tenant_id"], e["id"], state, now_utc()))
