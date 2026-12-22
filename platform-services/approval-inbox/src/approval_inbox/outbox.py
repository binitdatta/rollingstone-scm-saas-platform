"""Transactional outbox (the same as mcp-gateway's): events are written with the change that caused them, then relayed.

Each outbox row holds one domain event. The relay publishes it to scm.approval-inbox.events.v1 (where mcp-gateway follows
the outcome of its proposals) and its audit envelope (audit-service contract v1) to scm.audit.events.v1. A row is marked
PUBLISHED only after Kafka acknowledged both; failures back off and stop after 10 attempts (FAILED, kept for support).
"""
from __future__ import annotations

import json
import logging
import socket
import threading
import time
import uuid
from datetime import datetime, timezone
from typing import Any

from .config import PLATFORM_TENANT, Settings
from .db import Database

log = logging.getLogger(__name__)
INSTANCE = socket.gethostname()


def now_utc() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None)


def iso(dt: datetime | None) -> str | None:
    if dt is None:
        return None
    return dt.replace(tzinfo=timezone.utc).isoformat().replace("+00:00", "Z")


def canonical(value: Any) -> str:
    """Stable JSON: the input of every hash, the same as mcp-gateway's (an action hash computed there is checked here)."""
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, default=str)


def audit_event_id(domain_event_id: str) -> str:
    """Deterministic, like the Java services: a re-sent row gives the same audit id, which audit-service deduplicates."""
    return str(uuid.uuid3(uuid.NAMESPACE_DNS, "audit:" + domain_event_id))


def add_event(cur, *, tenant_id: str, aggregate_type: str, aggregate_id: int, aggregate_version: int, event_type: str,
              actor: dict[str, Any], correlation_id: str, payload: dict[str, Any], audit: dict[str, Any]) -> str:
    """Write one domain event in the caller's transaction. `audit` carries the audit-only fields (category, outcome, ...)."""
    event_id = str(uuid.uuid4())
    occurred = now_utc()
    event = {"eventId": event_id, "eventType": event_type, "schemaVersion": 1, "tenantId": tenant_id,
             "aggregateType": aggregate_type, "aggregateId": aggregate_id, "aggregateVersion": aggregate_version,
             "occurredAt": iso(occurred), "source": "approval-inbox",
             "metadata": {"actorType": actor.get("type"), "actorSubject": actor.get("subject"), "actorClientId": actor.get("clientId"),
                          "actorIssuer": actor.get("issuer"), "correlationId": correlation_id},
             "payload": payload, "audit": audit}
    cur.execute("INSERT INTO outbox_event (event_id, tenant_id, aggregate_type, aggregate_id, aggregate_version, event_type, payload, "
                "correlation_id, occurred_at, available_at) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                (uuid.UUID(event_id).bytes, tenant_id, aggregate_type, aggregate_id, aggregate_version, event_type,
                 json.dumps(event, default=str), correlation_id[:64], occurred, occurred))
    return event_id


def audit_envelope(event: dict[str, Any], settings: Settings) -> dict[str, Any]:
    a = event.get("audit") or {}
    meta = event.get("metadata") or {}
    p = event.get("payload") or {}
    tenant = event.get("tenantId")
    env: dict[str, Any] = {
        "eventId": audit_event_id(event["eventId"]),
        "schemaVersion": 1,
        "tenantId": None if tenant == PLATFORM_TENANT else tenant,
        "category": a.get("category", "AI"),
        "eventType": event["eventType"],
        "source": {"service": "approval-inbox", "instance": INSTANCE[:128], "environment": settings.environment},
        "actor": {"type": meta.get("actorType") or "SYSTEM", "issuer": meta.get("actorIssuer"), "subject": meta.get("actorSubject"),
                  "clientId": meta.get("actorClientId")},
        "action": a.get("action") or p.get("action") or event["eventType"],
        "resource": {"type": a.get("resourceType") or event.get("aggregateType"), "id": str(p.get("key") or event.get("aggregateId"))},
        "outcome": a.get("outcome", "SUCCESS"),
        "severity": a.get("severity", "INFO"),
        "reasonCode": a.get("reasonCode"),
        "correlationId": _corr(meta.get("correlationId")),
        "occurredAt": event["occurredAt"],
        "classification": "INTERNAL",
        "metadata": a.get("metadata") or {},
    }
    if a.get("security"):
        env["security"] = a["security"]
    if a.get("ai"):
        env["ai"] = a["ai"]
    return {k: v for k, v in env.items() if v is not None}


def _corr(value: str | None) -> str | None:
    if not value:
        return None
    clean = "".join(c for c in value if c.isalnum() or c in "._:-")
    return clean[:128] or None


class OutboxRelay:
    def __init__(self, settings: Settings, db: Database):
        self._s = settings
        self._db = db
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._producer = None
        self.last_error: str | None = None

    def ensure_topic(self) -> None:
        """Create the inbox's own topic if missing (6 partitions, like the Java services' TopicBuilder beans).
        The broker does not auto-create topics; scm.audit.events.v1 belongs to audit-service."""
        from confluent_kafka import KafkaError, KafkaException
        from confluent_kafka.admin import AdminClient, NewTopic

        admin = AdminClient({"bootstrap.servers": self._s.kafka_bootstrap})
        futures = admin.create_topics([NewTopic(self._s.domain_topic, num_partitions=6, replication_factor=1)], request_timeout=15)
        try:
            futures[self._s.domain_topic].result(20)
            log.info("Created topic %s (6 partitions)", self._s.domain_topic)
        except KafkaException as e:
            if e.args and isinstance(e.args[0], KafkaError) and e.args[0].code() == KafkaError.TOPIC_ALREADY_EXISTS:
                return
            log.warning("Could not create topic %s: %s", self._s.domain_topic, e)

    def start(self) -> None:
        from confluent_kafka import Producer

        try:
            self.ensure_topic()
        except Exception as e:  # the relay keeps retrying; rows stay PENDING
            log.warning("Topic check failed: %s", e)

        self._producer = Producer({"bootstrap.servers": self._s.kafka_bootstrap, "enable.idempotence": True, "acks": "all",
                                   "client.id": "approval-inbox-outbox", "message.timeout.ms": 15000})
        self._thread = threading.Thread(target=self._run, name="outbox-relay", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)
        if self._producer:
            self._producer.flush(5)

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                n = self.relay_once()
                self.last_error = None
            except Exception as e:  # keep relaying; the row stays PENDING
                n = 0
                self.last_error = f"{type(e).__name__}: {e}"[:300]
                log.warning("Outbox relay pass failed: %s", self.last_error)
            self._stop.wait(0.2 if n else 1.0)

    def relay_once(self, limit: int = 50) -> int:
        with self._db.tx() as cur:
            cur.execute("SELECT event_id, tenant_id, aggregate_type, aggregate_id, payload, attempt_count FROM outbox_event "
                        "WHERE publish_status = 'PENDING' AND available_at <= UTC_TIMESTAMP(6) ORDER BY occurred_at LIMIT %s "
                        "FOR UPDATE SKIP LOCKED", (limit,))
            rows = list(cur.fetchall())
            for r in rows:
                event = json.loads(r["payload"])
                key = f"{r['tenant_id']}:{r['aggregate_type']}:{r['aggregate_id']}"
                errors: list[str] = []

                def done(err, _msg, errors=errors):
                    if err is not None:
                        errors.append(str(err))

                domain = dict(event)
                domain.pop("audit", None)
                left = 0
                try:   # produce() itself raises e.g. for an unknown topic: that row is retried, the others go on
                    self._producer.produce(self._s.domain_topic, key=key, value=json.dumps(domain, default=str), on_delivery=done)
                    self._producer.produce(self._s.audit_topic, key=r["tenant_id"],
                                           value=json.dumps(audit_envelope(event, self._s), default=str), on_delivery=done)
                    left = self._producer.flush(15)
                except Exception as e:
                    errors.append(f"{type(e).__name__}: {e}")
                if left or errors:
                    attempts = r["attempt_count"] + 1
                    status = "FAILED" if attempts >= 10 else "PENDING"
                    cur.execute("UPDATE outbox_event SET attempt_count = %s, publish_status = %s, last_error = %s, "
                                "available_at = UTC_TIMESTAMP(6) + INTERVAL %s SECOND WHERE event_id = %s",
                                (attempts, status, (errors[0] if errors else "delivery timed out")[:1000], min(2 ** attempts, 300),
                                 r["event_id"]))
                else:
                    cur.execute("UPDATE outbox_event SET publish_status = 'PUBLISHED', published_at = UTC_TIMESTAMP(6), "
                                "attempt_count = attempt_count + 1, last_error = NULL WHERE event_id = %s", (r["event_id"],))
            return len(rows)
