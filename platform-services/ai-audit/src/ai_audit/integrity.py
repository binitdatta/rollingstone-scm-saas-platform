"""Is the evidence still as it was received? Verify and anchor a tenant's hash chain.

Verify walks the chain from the first entry to the head and recomputes everything:
  CONTENT_CHANGED     the event's evidence no longer hashes to its content_hash
  ENTRY_CHANGED       an entry's hash is not SHA-256(previous | content | sequence | event id)
  BROKEN_LINK         an entry does not point at the hash of the entry before it
  GAP                 sequence numbers are missing (entries were deleted)
  EVENT_MISSING       an entry's event is gone
  UNCHAINED_EVENT     an event that no entry covers (added behind the chain's back)
  HEAD_MISMATCH       the chain's recorded head is not its last entry
  ANCHOR_MISMATCH     an anchored entry's hash differs from the anchor (the chain was rebuilt after the anchor)
  ANCHOR_SIGNATURE    an anchor's HMAC does not match (the anchor itself was forged)
Each check is kept (integrity_check, integrity_issue: append-only) and published to the audit trail (CRITICAL when it fails).

An anchor fixes the head (sequence and hash) with an HMAC of the service's anchor key, and publishes it to audit-service:
a second, independent copy. Someone able to rewrite scm_ai_audit_db completely (events, chain and anchors) still cannot
change what audit-service received. The anchorer does it once a day per tenant (after SCM_AI_AUDIT_ANCHOR_HOUR_UTC) and
verifies the chain right after; governors can do both at any time.
"""
from __future__ import annotations

import hashlib
import hmac
import logging
import threading
import time
import uuid
from datetime import datetime

from .config import PLATFORM_TENANT, Settings
from .db import Database
from .evidence import CHAIN_CODE, GENESIS, content_hash, entry_hash
from .outbox import add_event, iso, now_utc

log = logging.getLogger(__name__)
SYSTEM_ACTOR = {"type": "SYSTEM", "subject": "ai-audit", "clientId": None, "issuer": None}
BATCH = 2000
MAX_ISSUES = 200


class IntegrityError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code


def signature(settings: Settings, tenant: str, sequence: int, head: bytes) -> str:
    msg = f"{tenant}|{CHAIN_CODE}|{sequence}|{head.hex()}".encode()
    return "hmac-sha256:" + hmac.new(settings.anchor_secret, msg, hashlib.sha256).hexdigest()


def verify(db: Database, settings: Settings, tenant: str, by: str, actor: dict, corr: str, kind: str = "MANUAL") -> dict:
    """Walk the whole chain; record the check and its issues; publish the result. Returns the check."""
    started = time.monotonic()
    issues: list[tuple[int, str, str]] = []

    def issue(seq: int, code: str, detail: str) -> None:
        if len(issues) < MAX_ISSUES:
            issues.append((seq, code, detail[:500]))

    # Events keep arriving during a check. All reads see one frozen moment, or a new event would look like tampering.
    with db.tx() as snap:
        def read(sql: str, args: tuple) -> list[dict]:
            snap.execute(sql, args)
            return list(snap.fetchall())

        snap.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        snap.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
        chain = next(iter(read("SELECT id, head_sequence, head_hash FROM audit_chain WHERE tenant_id = %s AND chain_code = %s", (tenant, CHAIN_CODE))), None)
        if chain is None:
            raise IntegrityError(409, "NO_EVIDENCE_YET", "No AI evidence has been received for this tenant yet: there is no chain to verify")
        prev_hash, prev_seq, checked, last_seq, last_hash = GENESIS, 0, 0, 0, GENESIS
        entries: dict[int, bytes] = {}
        after = 0
        while True:
            rows = read("SELECT c.sequence_no, c.previous_hash, c.entry_hash, c.event_id, e.id AS eid, e.event_uuid, e.content_hash, e.evidence "
                          "FROM chain_entry c LEFT JOIN audit_event e ON e.tenant_id = c.tenant_id AND e.id = c.event_id "
                          "WHERE c.tenant_id = %s AND c.chain_id = %s AND c.sequence_no > %s ORDER BY c.sequence_no LIMIT %s",
                          (tenant, chain["id"], after, BATCH))
            if not rows:
                break
            for r in rows:
                seq = r["sequence_no"]
                checked += 1
                if seq != prev_seq + 1:
                    issue(seq, "GAP", f"entries {prev_seq + 1} to {seq - 1} are missing")
                if bytes(r["previous_hash"]) != prev_hash:
                    issue(seq, "BROKEN_LINK", "the entry does not point at the hash of the entry before it")
                if r["eid"] is None:
                    issue(seq, "EVENT_MISSING", f"the event (id {r['event_id']}) of this entry is gone")
                else:
                    recomputed = content_hash(r["evidence"])
                    if recomputed != bytes(r["content_hash"]):
                        issue(seq, "CONTENT_CHANGED", f"event {uuid.UUID(bytes=bytes(r['event_uuid']))}: its evidence no longer matches its hash")
                    if entry_hash(bytes(r["previous_hash"]), bytes(r["content_hash"]), seq, bytes(r["event_uuid"])) != bytes(r["entry_hash"]):
                        issue(seq, "ENTRY_CHANGED", "the entry's hash does not match what it covers")
                prev_hash, prev_seq = bytes(r["entry_hash"]), seq
                entries[seq] = prev_hash
                last_seq, last_hash = seq, prev_hash
            after = rows[-1]["sequence_no"]
        if chain["head_sequence"] != last_seq or bytes(chain["head_hash"]) != last_hash:
            issue(last_seq, "HEAD_MISMATCH", f"the chain says its head is entry {chain['head_sequence']}, the last entry is {last_seq}")
        unchained = read("SELECT e.event_uuid FROM audit_event e LEFT JOIN chain_entry c ON c.tenant_id = e.tenant_id AND c.event_id = e.id "
                           "WHERE e.tenant_id = %s AND c.id IS NULL LIMIT 20", (tenant,))
        for u in unchained:
            issue(0, "UNCHAINED_EVENT", f"event {uuid.UUID(bytes=bytes(u['event_uuid']))} is in no chain entry")
        for a in read("SELECT sequence_no, anchor_hash, signature_ref FROM chain_anchor WHERE tenant_id = %s AND chain_id = %s ORDER BY sequence_no",
                        (tenant, chain["id"])):
            seq = a["sequence_no"]
            if entries.get(seq) != bytes(a["anchor_hash"]):
                issue(seq, "ANCHOR_MISMATCH", f"the anchor of entry {seq} does not match the chain")
            if not hmac.compare_digest(signature(settings, tenant, seq, bytes(a["anchor_hash"])), a["signature_ref"]):
                issue(seq, "ANCHOR_SIGNATURE", f"the signature of the anchor of entry {seq} is not valid")
    ms = int((time.monotonic() - started) * 1000)
    result = "PASSED" if not issues else "FAILED"
    check_uuid = uuid.uuid4()
    with db.tx() as cur:
        cur.execute("INSERT INTO integrity_check (tenant_id, chain_id, run_uuid, checked_at, result, kind, entries_checked, head_sequence, "
                    "issue_count, duration_ms, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, chain["id"], check_uuid.bytes, now_utc(), result, kind, checked, last_seq, len(issues), ms, by[:255], by[:255]))
        cid = cur.lastrowid
        for seq, code, detail in issues:
            cur.execute("INSERT INTO integrity_issue (tenant_id, check_id, sequence_no, issue_code, detail, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant, cid, seq, code, detail, by[:255], by[:255]))
        codes = sorted({c for _, c, _ in issues})
        add_event(cur, tenant_id=tenant, aggregate_type="AiEvidenceChain", aggregate_id=chain["id"], aggregate_version=cid,
                  event_type="AiEvidenceChainVerified", actor=actor, correlation_id=corr,
                  payload={"key": str(check_uuid)},
                  audit={"category": "SYSTEM", "action": "ai-evidence.verify", "resourceType": "AiEvidenceChain",
                         "outcome": "SUCCESS" if result == "PASSED" else "FAILURE", "severity": "INFO" if result == "PASSED" else "CRITICAL",
                         "reasonCode": None if result == "PASSED" else "INTEGRITY_ISSUES",
                         "metadata": {"chain": CHAIN_CODE, "checkId": str(check_uuid), "kind": kind, "result": result, "entriesChecked": checked,
                                      "headSequence": last_seq, "headHash": last_hash.hex(), "issues": len(issues), "issueCodes": codes}})
    if issues:
        log.error("Integrity check of %s FAILED: %d issue(s) %s", tenant, len(issues), sorted({c for _, c, _ in issues}))
    return {"checkId": str(check_uuid), "result": result, "entriesChecked": checked, "headSequence": last_seq, "issues": len(issues),
            "durationMs": ms}


def anchor(db: Database, settings: Settings, tenant: str, by: str, actor: dict, corr: str, kind: str = "MANUAL") -> dict:
    """Fix the chain's head now (signed) and send it to the audit trail. 409 when nothing is new since the last anchor."""
    with db.tx() as cur:
        cur.execute("SELECT id, head_sequence, head_hash FROM audit_chain WHERE tenant_id = %s AND chain_code = %s FOR UPDATE", (tenant, CHAIN_CODE))
        chain = cur.fetchone()
        if chain is None or chain["head_sequence"] == 0:
            raise IntegrityError(409, "NO_EVIDENCE_YET", "No AI evidence has been received for this tenant yet: there is nothing to anchor")
        cur.execute("SELECT MAX(sequence_no) AS s FROM chain_anchor WHERE tenant_id = %s AND chain_id = %s", (tenant, chain["id"]))
        last = cur.fetchone()["s"] or 0
        seq, head = chain["head_sequence"], bytes(chain["head_hash"])
        if last >= seq:
            raise IntegrityError(409, "NOTHING_NEW", f"Entry {seq} is already anchored: nothing new since the last anchor")
        sig = signature(settings, tenant, seq, head)
        at = now_utc()
        cur.execute("INSERT INTO chain_anchor (tenant_id, chain_id, sequence_no, anchor_hash, signature_ref, anchored_at, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant, chain["id"], seq, head, sig, at, by[:255], by[:255]))
        aid = cur.lastrowid
        add_event(cur, tenant_id=tenant, aggregate_type="AiEvidenceAnchor", aggregate_id=aid, aggregate_version=1,
                  event_type="AiEvidenceChainAnchored", actor=actor, correlation_id=corr, payload={"key": f"{CHAIN_CODE}#{seq}"},
                  audit={"category": "SYSTEM", "action": "ai-evidence.anchor", "resourceType": "AiEvidenceChain", "outcome": "SUCCESS",
                         "metadata": {"chain": CHAIN_CODE, "kind": kind, "sequence": seq, "anchorHash": head.hex(), "signature": sig,
                                      "previousAnchorSequence": last}})
    log.info("Anchored the AI evidence chain of %s at entry %d (%s)", tenant, seq, kind)
    return {"sequence": seq, "anchorHash": head.hex(), "signature": sig, "anchoredAt": iso(at), "entriesSinceLastAnchor": seq - last}


class Anchorer:
    """Once a day per tenant, after the anchor hour (UTC): anchor the head if it moved, then verify the chain."""

    def __init__(self, settings: Settings, db: Database):
        self._s, self._db = settings, db
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_error: str | None = None
        self.last_run: datetime | None = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="anchorer", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)

    def _run(self) -> None:
        while not self._stop.wait(60):
            try:
                self.run_once(now_utc())
                self.last_error = None
            except Exception as e:  # try again in a minute
                self.last_error = f"{type(e).__name__}: {e}"[:300]
                log.warning("Anchorer pass failed: %s", self.last_error)

    def run_once(self, now: datetime) -> int:
        if now.hour < self._s.anchor_hour_utc:
            return 0
        day = now.replace(hour=0, minute=0, second=0, microsecond=0)
        due = self._db.all("SELECT c.tenant_id FROM audit_chain c JOIN tenant_registry t ON t.tenant_id = c.tenant_id "
                           "WHERE t.status = 'ACTIVE' AND c.tenant_id <> %s AND c.head_sequence > 0 AND c.head_sequence > "
                           "COALESCE((SELECT MAX(a.sequence_no) FROM chain_anchor a WHERE a.tenant_id = c.tenant_id AND a.chain_id = c.id), 0) "
                           "AND NOT EXISTS (SELECT 1 FROM chain_anchor a WHERE a.tenant_id = c.tenant_id AND a.chain_id = c.id "
                           "AND a.anchored_at >= %s AND a.created_by = 'ai-audit/anchorer')", (PLATFORM_TENANT, day))
        for r in due:
            corr = "ai-audit-daily-" + day.strftime("%Y%m%d")
            try:
                anchor(self._db, self._s, r["tenant_id"], "ai-audit/anchorer", SYSTEM_ACTOR, corr, "SCHEDULED")
            except IntegrityError:
                continue
            verify(self._db, self._s, r["tenant_id"], "ai-audit/anchorer", SYSTEM_ACTOR, corr, "SCHEDULED")
        self.last_run = now
        return len(due)
