"""The case engine, the same for every AI worker: look, open a case, ask the AI employee, follow the case to its result.

    OPEN ─► AI_WORKING ─► WAITING_DECISION ─► CARRYING_OUT ─► CLOSED
      ▲         └──────────────┴──► NEEDS_ATTENTION ──(ask again)──► OPEN

What keeps a case from being lost or doubled:
  - One case per subject, ever (unique key in the database), however often or in how many instances the look runs.
  - A task is written down with its key before it is sent. If the answer is lost, the same key is sent again, and
    agent-runtime returns the run it started the first time.
  - Everything is asked for, never only waited for: after a stop of any service the next check finds where things stand.
  - Each step writes only if the case is still as it was read (row_version). Otherwise the step is dropped and done again.
This service decides nothing and changes no stock. A person decides in the approval inbox.
"""
from __future__ import annotations

import hashlib
import json
import logging
import threading
import uuid
from datetime import datetime, timedelta
from decimal import Decimal, InvalidOperation

import pymysql

from .db import Database
from .errors import ApiError, NotFound
from .outbox import add_event, canonical, now_utc
from .peers import Client, PeerDown, PeerRefused, Peers

log = logging.getLogger(__name__)
SYSTEM = "ai-workers"
SYSTEM_ACTOR = {"type": "SYSTEM", "subject": SYSTEM}
STATUSES = ("OPEN", "AI_WORKING", "WAITING_DECISION", "CARRYING_OUT", "NEEDS_ATTENTION", "CLOSED")
RUN_FINAL = ("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT")
AUTO_RETRIES = 2                             # automatic tries after a failed run; then a person is asked
CLAIM = timedelta(minutes=3)                 # a claimed case is left alone this long (longer than one step can take)
GRACE = timedelta(minutes=5)                 # how long inventory may be ahead of the decision event


def _hash(v) -> bytes:
    return hashlib.sha256(canonical(v).encode()).digest()


def _j(v):
    return json.loads(v) if isinstance(v, (str, bytes)) else v


class Stale(Exception):
    """Someone else changed the case since it was read."""


class Engine:
    def __init__(self, worker, db: Database, peers: Peers):
        self.worker, self.db, self.peers = worker, db, peers
        worker.db = db
        self._looking = threading.Lock()
        self._stop = threading.Event()
        self._wake = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_error: str | None = None
        self.last_pass: datetime | None = None

    # ------------------------------------------------------------------------------------------------ background
    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="cases-" + self.worker.key, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()
        if self._thread:
            self._thread.join(timeout=25)

    def wake(self) -> None:
        self._wake.set()

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                self.run_once()
                self.last_error = None
            except Exception as e:
                self.last_error = f"{type(e).__name__}: {e}"[:300]
                log.exception("%s: pass failed", self.worker.key)
            self._wake.wait(3)
            self._wake.clear()

    def run_once(self) -> int:
        """One pass: the looks that are due, then the cases that are due. Returns the number of cases worked on."""
        for t in self._tenants():
            o = self.objective(t["tenant_id"])
            if o["automatic"] and (o["next_look_at"] is None or o["next_look_at"] <= now_utc()):
                try:
                    self.look(t["tenant_id"], SYSTEM_ACTOR, SYSTEM)
                except ApiError as e:
                    log.warning("%s %s: look failed: %s", self.worker.key, t["tenant_code"], e)
        n = 0
        for t in self._tenants():
            for r in self.db.all("SELECT id FROM agent_case WHERE tenant_id=%s AND case_status<>'CLOSED' AND next_check_at<=%s ORDER BY units DESC, id LIMIT 50",
                                 (t["tenant_id"], now_utc())):
                if self._stop.is_set():
                    return n
                n += 1 if self.step(t, r["id"]) else 0
        self.last_pass = now_utc()
        return n

    def _tenants(self) -> list[dict]:
        return self.db.all("SELECT tenant_id, tenant_code FROM tenant_registry WHERE status='ACTIVE' AND tenant_code<>'PLATFORM' ORDER BY tenant_code")

    def _client(self, tenant_id: str) -> Client:
        t = self.db.one("SELECT tenant_code FROM tenant_registry WHERE tenant_id=%s", (tenant_id,))
        return self.peers.client(tenant_id, t["tenant_code"], self.worker.identity)

    # ------------------------------------------------------------------------------------------------ what it watches
    def objective(self, tenant_id: str) -> dict:
        """The tenant's settings; made with safe defaults the first time (automatic checks off, watching from now on)."""
        sql = "SELECT * FROM agent_objective WHERE tenant_id=%s AND objective_code=%s"
        o = self.db.one(sql, (tenant_id, self.worker.objective))
        if o is None:
            now = now_utc()
            with self.db.tx() as cur:
                cur.execute("INSERT IGNORE INTO agent_objective (tenant_id, objective_code, agent_code, watch_from, effective_from, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, self.worker.objective, self.worker.code, now, now, SYSTEM, SYSTEM))
            o = self.db.one(sql, (tenant_id, self.worker.objective))
        return o

    def change_settings(self, tenant_id: str, body: dict, actor, corr: str) -> None:
        o = self.objective(tenant_id)
        bad: list[dict] = []

        def whole(name: str, low: int, high: int, old: int) -> int:
            v = body.get(name, old)
            if isinstance(v, bool) or not isinstance(v, int) or not low <= v <= high:
                bad.append({"field": name, "message": f"a whole number from {low} to {high}"})
                return old
            return v

        automatic = body.get("automatic", bool(o["automatic"]))
        if not isinstance(automatic, bool):
            bad.append({"field": "automatic", "message": "true or false"})
        interval = whole("intervalMinutes", 5, 1440, o["interval_minutes"])
        limit = whole("dailyTaskLimit", 1, 100, o["daily_task_limit"])
        units, since = o["min_units"], o["watch_from"]
        try:
            units = Decimal(str(body.get("minUnits", units)))
            if not units.is_finite() or not 0 <= units <= 1_000_000:
                raise InvalidOperation
        except InvalidOperation:
            bad.append({"field": "minUnits", "message": "a number from 0 to 1,000,000"})
        if body.get("watchFrom") is not None:
            try:
                since = datetime.fromisoformat(str(body["watchFrom"]).replace("Z", "+00:00"))
                since = (since - since.utcoffset()).replace(tzinfo=None) if since.tzinfo else since
                if since > now_utc() + timedelta(minutes=1):
                    raise ValueError
            except ValueError:
                bad.append({"field": "watchFrom", "message": "a date, not in the future"})
        unknown = set(body) - {"automatic", "intervalMinutes", "dailyTaskLimit", "minUnits", "watchFrom", "version"}
        bad += [{"field": k, "message": "unknown field"} for k in sorted(unknown)]
        if bad:
            raise ApiError(400, "VALIDATION_FAILED", "The settings are not valid", bad)
        nxt = now_utc() if automatic and not o["automatic"] else (min(o["next_look_at"] or now_utc(), now_utc() + timedelta(minutes=interval)) if automatic else None)
        with self.db.tx() as cur:
            cur.execute("UPDATE agent_objective SET automatic=%s, interval_minutes=%s, daily_task_limit=%s, min_units=%s, watch_from=%s, next_look_at=%s, "
                        "row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s AND row_version=%s",
                        (automatic, interval, limit, units, since, nxt, actor.display, tenant_id, o["id"], body.get("version", o["row_version"])))
            if cur.rowcount != 1:
                raise ApiError(409, "VERSION_CONFLICT", "Someone else changed the settings. Open the page again and repeat your change")
            meta = {"automatic": automatic, "intervalMinutes": interval, "dailyTaskLimit": limit, "minUnits": str(units), "watchFrom": str(since)}
            add_event(cur, tenant_id=tenant_id, aggregate_type="AiWorker", aggregate_id=o["id"], aggregate_version=o["row_version"] + 1,
                      event_type="AiWorkerSettingsChanged", actor=actor.info(), correlation_id=corr, payload={"key": self.worker.code, **meta},
                      audit={"category": "CONFIGURATION", "action": "ai-worker.settings.change", "resourceType": "AiWorker", "metadata": meta})
        self.wake()

    # ------------------------------------------------------------------------------------------------ looking
    def look(self, tenant_id: str, actor: dict, by: str) -> dict:
        """Look for differences now and open a case for each new one. Costs nothing: no AI is asked here."""
        if not self._looking.acquire(timeout=30):
            raise ApiError(409, "LOOK_IN_PROGRESS", "Another look is still running. Try again in a moment")
        try:
            o = self.objective(tenant_id)
            opened, ok = [], True
            try:
                f = self.worker.find(self._client(tenant_id), o["watch_from"], o["min_units"])
                for x in f.findings:
                    if cid := self._open(tenant_id, o["id"], x, by, actor):
                        opened.append(cid)
                note = f"{f.checked} checked, {len(opened)} new case{'' if len(opened) == 1 else 's'}" + \
                       (". There are more differences than one look can read: raise the smallest difference" if f.incomplete else "")
            except (PeerDown, PeerRefused) as e:
                ok, note = False, str(e)
            now = now_utc()
            with self.db.tx() as cur:
                cur.execute("UPDATE agent_objective SET last_look_at=%s, last_look_ok=%s, last_look_note=%s, next_look_at=IF(automatic, %s, NULL) "
                            "WHERE tenant_id=%s AND id=%s", (now, ok, note[:1000], now + (timedelta(minutes=o["interval_minutes"]) if ok else timedelta(minutes=1)),
                                                             tenant_id, o["id"]))
                if by != SYSTEM:                       # a person looks: cases that wait are looked at again now
                    cur.execute("UPDATE agent_case SET next_check_at=%s WHERE tenant_id=%s AND case_status IN ('OPEN', 'WAITING_DECISION', 'CARRYING_OUT')", (now, tenant_id))
            if not ok:
                raise ApiError(503, "SOURCE_UNAVAILABLE", note)
            return {"opened": opened, "note": note}
        finally:
            self._looking.release()
            self.wake()

    def _open(self, tenant_id: str, objective_id: int, x, by: str, actor: dict) -> str | None:
        """One new case, or None: the subject has its case already, or an open case covers the same stock."""
        seen = "SELECT 1 FROM agent_case WHERE tenant_id=%s AND subject_type=%s AND subject_ref=%s"
        if self.db.one(seen, (tenant_id, x.subject_type, x.subject_ref)) or \
                self.db.one("SELECT 1 FROM case_observation WHERE tenant_id=%s AND source_entity_type=%s AND source_entity_ref=%s LIMIT 1",
                            (tenant_id, x.subject_type, x.subject_ref)):
            return None
        now, cu = now_utc(), uuid.uuid4()
        try:
            with self.db.tx() as cur:
                if x.open_key:
                    cur.execute("SELECT id, units FROM agent_case WHERE tenant_id=%s AND open_key=%s FOR UPDATE", (tenant_id, x.open_key))
                    if other := cur.fetchone():
                        self._observe(cur, tenant_id, other["id"], x, now)
                        self._note(cur, tenant_id, other["id"], None, None, by, f"Seen again: {x.title} ({x.source_number}). It stays this case.")
                        return None
                cur.execute("INSERT INTO agent_case (tenant_id, objective_id, case_uuid, subject_type, subject_ref, open_key, title, units, uom, facility_code, "
                            "item_code, location_code, source_number, facts, case_status, severity, opened_at, next_check_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'OPEN',%s,%s,%s,%s,%s)",
                            (tenant_id, objective_id, cu.bytes, x.subject_type, x.subject_ref, x.open_key, x.title[:300], x.units, x.uom, x.facility, x.item,
                             x.location, x.source_number, json.dumps(x.facts, default=str), "HIGH" if x.units >= 500 else "NORMAL", now, now, by[:255], SYSTEM))
                cid = cur.lastrowid
                self._observe(cur, tenant_id, cid, x, now)
                self._note(cur, tenant_id, cid, "", "OPEN", by, "Found: " + x.title)
                self._event(cur, {"tenant_id": tenant_id, "id": cid, "case_uuid": cu.bytes, "row_version": 0, "title": x.title, "subject_type": x.subject_type},
                            "AiCaseOpened", "ai-case.open", actor, {"units": str(x.units), "source": x.source_number})
        except pymysql.err.IntegrityError:            # another instance opened it in this moment
            if self.db.one(seen, (tenant_id, x.subject_type, x.subject_ref)):
                return None
            raise
        return str(cu)

    def _observe(self, cur, tenant_id: str, case_id: int, x, now: datetime) -> None:
        cur.execute("INSERT INTO case_observation (tenant_id, case_id, source_event, source_service, source_entity_type, source_entity_ref, source_version, "
                    "observed_at, evidence_ref, evidence_hash, content, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,0,%s,%s,%s,%s,%s,%s)",
                    (tenant_id, case_id, uuid.uuid5(uuid.NAMESPACE_URL, f"{x.subject_type}:{x.subject_ref}").bytes, self.worker.source, x.subject_type,
                     x.subject_ref, now, f"{x.source_number}", _hash(x.facts), json.dumps(x.facts, default=str), SYSTEM, SYSTEM))

    # ------------------------------------------------------------------------------------------------ writing
    @staticmethod
    def _note(cur, tenant_id: str, case_id: int, before: str | None, after: str | None, by: str, note: str) -> None:
        cur.execute("INSERT INTO case_history (tenant_id, case_id, previous_state, new_state, changed_at, actor_subject, note, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, case_id, before or "", after or "", now_utc(), by[:512], note[:1000], SYSTEM, SYSTEM))

    @staticmethod
    def _event(cur, c: dict, etype: str, action: str, actor: dict, meta: dict, outcome: str = "SUCCESS", severity: str = "INFO") -> None:
        key = str(uuid.UUID(bytes=bytes(c["case_uuid"])))
        add_event(cur, tenant_id=c["tenant_id"], aggregate_type="AiCase", aggregate_id=c["id"], aggregate_version=c["row_version"], event_type=etype,
                  actor=actor, correlation_id=key, payload={"key": key, "title": c["title"], "type": c["subject_type"], **meta},
                  audit={"category": "BUSINESS", "action": action, "resourceType": "AiCase", "outcome": outcome, "severity": severity,
                         "metadata": {"title": c["title"], **{k: v for k, v in meta.items() if v is not None}}})

    @staticmethod
    def _save(cur, c: dict, **cols) -> None:
        cols["updated_by"] = SYSTEM
        cur.execute(f"UPDATE agent_case SET {', '.join(k + '=%s' for k in cols)}, row_version=row_version+1 WHERE tenant_id=%s AND id=%s AND row_version=%s",
                    (*[json.dumps(v, default=str) if k == "facts" else v for k, v in cols.items()], c["tenant_id"], c["id"], c["row_version"]))
        if cur.rowcount != 1:
            raise Stale()
        c.update(cols)
        c["row_version"] += 1

    def _move(self, c: dict, status: str, note: str, by: str = SYSTEM, waiting: str | None = None, check: timedelta | None = timedelta(0), event=None, **cols) -> None:
        """A step of the case: the new status, why, and when to look again (None: never)."""
        with self.db.tx() as cur:
            before = c["case_status"]
            self._save(cur, c, case_status=status, waiting_for=waiting, next_check_at=None if check is None else now_utc() + check, **cols)
            self._note(cur, c["tenant_id"], c["id"], before, status, by, note)
            if event:
                event(cur)

    def _wait(self, c: dict, waiting: str | None, seconds: int, **cols) -> None:
        with self.db.tx() as cur:
            self._save(cur, c, waiting_for=waiting[:500] if waiting else None, next_check_at=now_utc() + timedelta(seconds=seconds), **cols)

    def _attention(self, c: dict, code: str, why: str) -> None:
        def more(cur):
            cur.execute("INSERT INTO case_exception (tenant_id, case_id, exception_code, details_ref, detected_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s)",
                        (c["tenant_id"], c["id"], code, why[:1000], now_utc(), SYSTEM, SYSTEM))
            self._event(cur, c, "AiCaseNeedsAttention", "ai-case.attention", SYSTEM_ACTOR, {"reason": code}, "FAILURE", "WARNING")
        self._move(c, "NEEDS_ATTENTION", why, waiting=why[:500], check=timedelta(minutes=10), event=more)

    def _close(self, c: dict, code: str, text: str, ref: str | None, by: str = SYSTEM, actor: dict | None = None, confirmed: bool = True, facts: dict | None = None) -> None:
        def more(cur):
            now = now_utc()
            cur.execute("INSERT INTO case_resolution (tenant_id, case_id, resolution_code, resolved_at, resolution_ref, note, resolved_by, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)", (c["tenant_id"], c["id"], code, now, ref or "", text[:1000], by[:255], SYSTEM, SYSTEM))
            if confirmed:
                cur.execute("INSERT INTO business_outcome (tenant_id, case_id, outcome_event, outcome_code, details, source_ref, confirmed_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)", (c["tenant_id"], c["id"], uuid.uuid4().bytes, code, text[:1000], ref, now, SYSTEM, SYSTEM))
            cur.execute("UPDATE case_exception SET resolved_at=%s WHERE tenant_id=%s AND case_id=%s AND resolved_at IS NULL", (now, c["tenant_id"], c["id"]))
            self._event(cur, c, "AiCaseClosed", "ai-case.close", actor or SYSTEM_ACTOR, {"resolution": code, "reference": ref})
        self._move(c, "CLOSED", text, by=by, check=None, event=more, closed_at=now_utc(), open_key=None, **({"facts": facts} if facts is not None else {}))

    # ------------------------------------------------------------------------------------------------ one step
    def _case(self, tenant_id: str, case_id: int) -> dict | None:
        c = self.db.one("SELECT * FROM agent_case WHERE tenant_id=%s AND id=%s", (tenant_id, case_id))
        if c:
            c["facts"] = _j(c["facts"])
        return c

    def step(self, tenant: dict, case_id: int) -> bool:
        c = self._case(tenant["tenant_id"], case_id)
        if c is None or c["case_status"] == "CLOSED" or c["next_check_at"] is None or c["next_check_at"] > now_utc():
            return False
        try:
            with self.db.tx() as cur:
                self._save(cur, c, next_check_at=now_utc() + CLAIM)
        except Stale:
            return False
        client = self.peers.client(tenant["tenant_id"], tenant["tenant_code"], self.worker.identity)
        try:
            if c["case_status"] == "OPEN":
                self._ask(client, c)
            else:
                self._follow(client, c)
        except Stale:
            log.info("case %s changed meanwhile; next pass", c["id"])
        except PeerDown as e:
            self._later(c, f"Tried again in a minute: {e}")
        except PeerRefused as e:
            self._later(c, f"Tried again in a minute: {e.peer} refused ({e.code}: {e})")
        except Exception as e:
            log.exception("case %s: step failed", c["id"])
            self._later(c, f"This service had a fault ({type(e).__name__}); tried again in a minute")
        return True

    def _later(self, c: dict, why: str) -> None:
        try:
            self._wait(c, why, 60)
        except Stale:
            pass

    def _last(self, c: dict) -> dict | None:
        return self.db.one("SELECT * FROM analysis_run WHERE tenant_id=%s AND case_id=%s ORDER BY attempt DESC LIMIT 1", (c["tenant_id"], c["id"]))

    # ---- OPEN: give the case to the AI employee
    def _ask(self, client: Client, c: dict) -> None:
        a = self._last(c)
        if a is None or a["run_status"] != "STARTING":
            facts = self.worker.facts(client, c)
            if self.worker.handled(c, facts):
                self._elsewhere(client, c, facts)
                return
            limit = self.objective(c["tenant_id"])["daily_task_limit"]
            used = self.db.one("SELECT COUNT(*) AS n FROM analysis_run WHERE tenant_id=%s AND started_at>%s AND run_ref IS NOT NULL",
                               (c["tenant_id"], now_utc() - timedelta(hours=24)))["n"]
            if used >= limit:
                self._wait(c, f"{self.worker.name} got {used} tasks in the last 24 hours, the most you allow. This case is next as soon as there is room.", 300,
                           facts=facts)
                return
            simulated = self.peers.modes()["providerMode"] == "SIMULATED"
            a = {"attempt": c["attempts"] + 1, "task": self.worker.task(client, c, facts, simulated)}
            a["request_key"] = f"{uuid.UUID(bytes=bytes(c['case_uuid']))}:{a['attempt']}"
            with self.db.tx() as cur:
                cur.execute("INSERT INTO analysis_run (tenant_id, case_id, attempt, request_key, task, input_hash, run_status, asked_by, started_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s,'STARTING',%s,%s,%s,%s)", (c["tenant_id"], c["id"], a["attempt"], a["request_key"], a["task"], _hash(a["task"]),
                                                                                 c.get("asked_by") or SYSTEM, now_utc(), SYSTEM, SYSTEM))
                a["id"] = cur.lastrowid
                self._save(cur, c, attempts=a["attempt"], facts=facts, asked_by=None)
        try:
            run = client.call("agent-runtime", "POST", f"/api/v1/agents/{self.worker.code}/runs", body={"task": a["task"]},
                              headers={"Idempotency-Key": a["request_key"], "X-Correlation-Id": str(uuid.UUID(bytes=bytes(c["case_uuid"])))})
        except PeerRefused as e:
            if e.code == "AGENT_PAUSED":
                self._wait(c, f"{self.worker.name} is paused. The case waits until {self.worker.name} works again.", 60)
            elif e.status == 404:
                self._wait(c, f"{self.worker.name} is not employed in this tenant yet. The case waits.", 900)
            elif e.code == "REQUEST_IN_PROGRESS" or e.status == 403:
                self._wait(c, f"agent-runtime did not take the task yet ({e.code}: {e})", 60)
            else:
                with self.db.tx() as cur:
                    cur.execute("UPDATE analysis_run SET run_status='REFUSED', completed_at=%s, error_code=%s, error_message=%s WHERE tenant_id=%s AND id=%s",
                                (now_utc(), e.code[:100], str(e)[:1000], c["tenant_id"], a["id"]))
                self._attention(c, "TASK_REFUSED", f"agent-runtime refused the task ({e.code}): {e}")
            return

        def more(cur):
            cur.execute("UPDATE analysis_run SET run_ref=%s, run_status=%s WHERE tenant_id=%s AND id=%s",
                        (uuid.UUID(run["runId"]).bytes, run["status"], c["tenant_id"], a["id"]))
            self._event(cur, c, "AiCaseGivenToEmployee", "ai-case.ask", SYSTEM_ACTOR, {"agent": self.worker.code, "runId": run["runId"], "attempt": a["attempt"]})
        self._move(c, "AI_WORKING", f"Given to {self.worker.name}" + (f" (attempt {a['attempt']})" if a["attempt"] > 1 else ""),
                   waiting=f"{self.worker.name} is working on it", check=timedelta(seconds=4), event=more)

    # ---- after that: follow the run, the decision and the result
    def _follow(self, client: Client, c: dict) -> None:
        a = self._last(c)
        if a and a["run_ref"] and a["run_status"] not in RUN_FINAL:
            a = self._read_run(client, c, a)
        p = self._proposal(c)
        status = a["run_status"] if a else None
        final = a is None or status in RUN_FINAL or status == "REFUSED"
        if p and p["decision"] == "EXECUTED":
            facts = self.worker.facts(client, c)
            out = self.worker.outcome(client, c, facts, p["result_ref"])
            if out.attention:
                self._to(c, "NEEDS_ATTENTION", out.attention, out.attention, 600, facts) if c["case_status"] == "NEEDS_ATTENTION" else self._attention(c, "RESULT_UNDONE", out.attention)
            elif out.code and final:
                self._close(c, out.code, out.text, out.ref, facts=facts)
            else:
                wait = out.waiting_for or f"Done; {self.worker.name} writes the report"
                self._to(c, "CARRYING_OUT", f"{p['decided_by'] or 'A person'} approved: {p['result_ref'] or 'carried out'}", wait, 15 if out.waiting_for else 4, facts)
            return
        if c["case_status"] == "CARRYING_OUT" and not p:              # a person acted without the advice
            self._elsewhere(client, c, self.worker.facts(client, c))
            return
        if final or status == "WAITING_APPROVAL":
            facts = self.worker.facts(client, c)
            if self.worker.handled(c, facts):
                if status == "WAITING_APPROVAL" and p and not p["decision"] and not self.worker.closes_undecided:
                    self._to(c, "WAITING_DECISION", "No longer needed, but the request is still open", "No longer needed: reject the request in the approval inbox. "
                             "The case closes after that.", 15, facts)
                    return
                since = facts["_handledSeenAt"] = c["facts"].get("_handledSeenAt") or now_utc().isoformat()
                if final or now_utc() - datetime.fromisoformat(since) > GRACE:
                    self._elsewhere(client, c, facts, bool(p and not p["decision"]))
                else:
                    self._wait(c, f"{self.worker.elsewhere} The approval inbox's answer is still to come.", 30, facts=facts)
                return
        if status == "WAITING_APPROVAL":
            what = "carry it out again: the approved action failed" if p and p["decision"] == "EXECUTION_FAILED" else "decide"
            self._to(c, "WAITING_DECISION", f"{self.worker.name} advises: {p['summary'] if p else 'see the run'}", f"A person must {what} in the approval inbox", 10)
        elif not final:
            self._to(c, "AI_WORKING", f"{self.worker.name} is working on it", f"{self.worker.name} is working on it", 4)
        elif c["case_status"] == "NEEDS_ATTENTION":
            self._wait(c, c["waiting_for"], 600)
        elif p and p["decision"] == "REJECTED":
            by = p["decided_by"] or "A person"
            self._close(c, "ADVICE_REJECTED", f"{by} rejected the advice" + (f": {p['decision_note']}" if p["decision_note"] else "."), None, by=by, confirmed=False, facts=facts)
        elif p:
            why = {"EXPIRED": "Nobody decided in time, so the proposal expired.", "CANCELLED": "The approval request was cancelled.",
                   "WITHDRAWN": "The proposal was withdrawn."}.get(p["decision"] or "", f"{self.worker.name}'s run ended before a decision was made.")
            self._attention(c, "NO_DECISION", why + f" Ask {self.worker.name} again, or close the case.")
        elif status == "COMPLETED":
            self._attention(c, "NO_PROPOSAL", f"{self.worker.name} made no proposal. Read the answer and decide what to do.")
        elif status == "CANCELLED":
            self._attention(c, "RUN_CANCELLED", f"Someone cancelled {self.worker.name}'s run.")
        elif a["error_code"] == "BUDGET_EXHAUSTED":
            self._again(c, "The AI budget is used up. The case is tried again every hour, and whenever someone presses Look now.", timedelta(hours=1))
        elif self._failures(c) <= AUTO_RETRIES:
            self._again(c, f"The run failed ({a['error_code'] or status}). It is tried again by itself.", timedelta(minutes=2 * self._failures(c)))
        else:
            self._attention(c, "RUN_FAILED", f"The run failed {self._failures(c)} times, last with {a['error_code'] or status}: {a['error_message'] or 'no details'}")

    def _to(self, c: dict, status: str, note: str, waiting: str, seconds: int, facts: dict | None = None) -> None:
        cols = {"facts": facts} if facts is not None else {}
        if c["case_status"] == status:
            self._wait(c, waiting, seconds, **cols)
        else:
            self._move(c, status, note, waiting=waiting[:500], check=timedelta(seconds=seconds), **cols)

    def _again(self, c: dict, why: str, after: timedelta) -> None:
        self._move(c, "OPEN", why, waiting=why, check=after)

    def _failures(self, c: dict) -> int:
        """Failed runs since a person last asked (a used-up budget is no fault of the case and does not count)."""
        n = 0
        for a in self.db.all("SELECT run_status, error_code, asked_by FROM analysis_run WHERE tenant_id=%s AND case_id=%s ORDER BY attempt DESC", (c["tenant_id"], c["id"])):
            n += 1 if a["run_status"] in ("FAILED", "TIMED_OUT") and a["error_code"] != "BUDGET_EXHAUSTED" else 0
            if a["asked_by"] != SYSTEM:
                break
        return n

    def _elsewhere(self, client: Client, c: dict, facts: dict, inbox_open: bool = False) -> None:
        """It was settled without a decision in the approval inbox: follow that to its result."""
        out = self.worker.outcome(client, c, facts, None)
        how = self.worker.elsewhere if self._proposal(c) else self.worker.elsewhere.rstrip(".") + " without the AI's advice."
        late = " The request in the approval inbox no longer applies: reject it there." if inbox_open else ""
        if out.code:
            self._close(c, out.code, how + " " + out.text + late, out.ref, facts=facts)
        else:
            self._to(c, "CARRYING_OUT", how + late, out.waiting_for or "", 30, facts)

    def _proposal(self, c: dict) -> dict | None:
        """The proposal of the latest attempt (earlier attempts' proposals are history)."""
        return self.db.one("SELECT p.*, r.summary FROM action_proposal p JOIN recommendation r ON r.tenant_id=p.tenant_id AND r.id=p.recommendation_id "
                           "JOIN analysis_run a ON a.tenant_id=r.tenant_id AND a.id=r.analysis_id WHERE r.tenant_id=%s AND r.case_id=%s AND a.attempt=%s "
                           "ORDER BY (p.decision='EXECUTED') DESC, p.id DESC LIMIT 1", (c["tenant_id"], c["id"], c["attempts"]))

    def _read_run(self, client: Client, c: dict, a: dict) -> dict:
        """Copy what is new in the run: what the employee looked at, what it proposes, the decision, the answer."""
        run = client.get("agent-runtime", "/api/v1/runs/" + str(uuid.UUID(bytes=bytes(a["run_ref"]))))
        t, last, call = c["tenant_id"], a["last_event_seq"], {}
        with self.db.tx() as cur:
            cur.execute("SELECT last_event_seq FROM analysis_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (t, a["id"]))
            last = cur.fetchone()["last_event_seq"]
            top = last
            for e in run["events"]:
                d, new = e["detail"], e["seq"] > last
                top = max(top, e["seq"])
                if e["kind"] == "TOOL_CALL":
                    call = d
                elif e["kind"] == "TOOL_RESULT" and new:
                    text = d.get("text") or ""
                    question = call.get("input") if call.get("tool") == d.get("tool") else None
                    cur.execute("INSERT INTO case_evidence (tenant_id, case_id, analysis_id, sequence_no, evidence_type, object_ref, content_hash, question, answer, is_error, "
                                "seen_at, created_by, updated_by) VALUES (%s,%s,%s,%s,'TOOL_ANSWER',%s,%s,%s,%s,%s,%s,%s,%s)",
                                (t, c["id"], a["id"], e["seq"], str(d.get("tool"))[:512], _hash(text), json.dumps(question) if question is not None else None, text,
                                 bool(d.get("isError")), datetime.fromisoformat(e["at"].replace("Z", "+00:00")).replace(tzinfo=None), SYSTEM, SYSTEM))
                elif e["kind"] == "PROPOSAL" and new:
                    self._advice(cur, c, a, d, call)
            for w in run["approvalWaits"]:
                self._decision(cur, c, w)
            answer = next((e["detail"].get("text") for e in reversed(run["events"]) if e["kind"] == "FINAL"), None)
            done = datetime.fromisoformat(run["endedAt"].replace("Z", "+00:00")).replace(tzinfo=None) if run["final"] and run["endedAt"] else None
            new = {"run_status": run["status"], "answer": answer, "error_code": (run["errorCode"] or "")[:100] or None, "error_message": (run["errorMessage"] or "")[:1000] or None,
                   "input_tokens": run["inputTokens"] or 0, "output_tokens": run["outputTokens"] or 0, "last_event_seq": top,
                   "completed_at": max(done, a["started_at"]) if done else None}
            cur.execute(f"UPDATE analysis_run SET {', '.join(k + '=%s' for k in new)} WHERE tenant_id=%s AND id=%s", (*new.values(), t, a["id"]))
        return {**a, **new}

    def _advice(self, cur, c: dict, a: dict, d: dict, call: dict) -> None:
        args = call.get("input") or {}
        cur.execute("INSERT INTO recommendation (tenant_id, case_id, analysis_id, recommendation_uuid, recommendation_type, summary, rationale, recommendation_status, "
                    "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,'PENDING',%s,%s)",
                    (c["tenant_id"], c["id"], a["id"], uuid.uuid4().bytes, self.worker.advice(call.get("tool") or "", args), str(d.get("summary") or "")[:1000],
                     args.get("rationale"), SYSTEM, SYSTEM))
        rid = cur.lastrowid
        params = {k: v for k, v in args.items() if k not in ("rationale", "request_key")}
        cur.execute("INSERT INTO action_proposal (tenant_id, recommendation_id, action_uuid, target_service, command_type, tool_name, action_hash, parameters_ref, "
                    "parameters, approval_uuid, inbox_url, expires_at, action_status, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'PENDING',%s,%s)",
                    (c["tenant_id"], rid, uuid.UUID(d["proposalId"]).bytes, d.get("targetService") or "", d.get("commandType") or "", call.get("tool") or "", _hash(params),
                     "inline", json.dumps(params), uuid.UUID(d["approvalId"]).bytes if d.get("approvalId") else None, d.get("inboxUrl"),
                     datetime.fromisoformat(d["expiresAt"].replace("Z", "+00:00")).replace(tzinfo=None) if d.get("expiresAt") else None, SYSTEM, SYSTEM))

    def _decision(self, cur, c: dict, w: dict) -> None:
        if not w["decision"]:
            return
        cur.execute("SELECT id, recommendation_id, decision, result_ref FROM action_proposal WHERE tenant_id=%s AND action_uuid=%s", (c["tenant_id"], uuid.UUID(w["proposalId"]).bytes))
        p = cur.fetchone()
        if p is None or p["decision"] == w["decision"]:
            return
        state = {"EXECUTED": "SUCCEEDED", "REJECTED": "REJECTED", "EXPIRED": "EXPIRED", "CANCELLED": "CANCELLED", "WITHDRAWN": "CANCELLED",
                 "EXECUTION_FAILED": "FAILED"}.get(w["decision"], "RUNNING")
        cur.execute("UPDATE action_proposal SET decision=%s, decided_by=COALESCE(%s, decided_by), decided_at=%s, decision_note=%s, result_ref=%s, action_status=%s "
                    "WHERE tenant_id=%s AND id=%s", (w["decision"], w["decidedBy"], datetime.fromisoformat(w["decidedAt"].replace("Z", "+00:00")).replace(tzinfo=None)
                                                     if w["decidedAt"] else now_utc(), w["note"], w["resultRef"], state, c["tenant_id"], p["id"]))
        cur.execute("UPDATE recommendation SET recommendation_status=%s WHERE tenant_id=%s AND id=%s", (state, c["tenant_id"], p["recommendation_id"]))

    # ------------------------------------------------------------------------------------------------ what people do
    def _for_person(self, tenant_id: str, case_id: str, allowed: tuple[str, ...], what: str) -> dict:
        try:
            u = uuid.UUID(case_id)
        except ValueError:
            raise NotFound("No such case", "CASE_NOT_FOUND")
        r = self.db.one("SELECT id FROM agent_case WHERE tenant_id=%s AND case_uuid=%s", (tenant_id, u.bytes))
        if r is None:
            raise NotFound("No such case", "CASE_NOT_FOUND")
        c = self._case(tenant_id, r["id"])
        if c["case_status"] not in allowed:
            raise ApiError(409, "CASE_STATE", f"The case is {c['case_status']}: {what}")
        return c

    def ask_again(self, tenant_id: str, case_id: str, actor) -> None:
        c = self._for_person(tenant_id, case_id, ("NEEDS_ATTENTION",), "you can ask again only when it needs attention")
        p = self._proposal(c)
        if p and p["decision"] in (None, "APPROVED", "APPROVAL_RECORDED", "STAGE_APPROVED", "EXECUTION_FAILED") and (p["expires_at"] or now_utc()) > now_utc():
            raise ApiError(409, "DECISION_PENDING", "The earlier proposal still waits in the approval inbox. Decide it there first, so that nothing is done twice")
        try:
            def more(cur):
                cur.execute("UPDATE case_exception SET resolved_at=%s WHERE tenant_id=%s AND case_id=%s AND resolved_at IS NULL", (now_utc(), tenant_id, c["id"]))
                self._event(cur, c, "AiCaseAskedAgain", "ai-case.ask-again", actor.info(), {"agent": self.worker.code})
            self._move(c, "OPEN", f"{actor.display} asked {self.worker.name} again", by=actor.display, waiting=None, event=more, asked_by=actor.display[:255])
        except Stale:
            raise ApiError(409, "CASE_CHANGED", "The case changed in this moment. Open it again")
        self.wake()

    def close(self, tenant_id: str, case_id: str, note, actor) -> None:
        note = note.strip() if isinstance(note, str) else ""
        if not 5 <= len(note) <= 500:
            raise ApiError(400, "VALIDATION_FAILED", "Say in 5 to 500 characters how it was handled", [{"field": "note", "message": "5 to 500 characters"}])
        c = self._for_person(tenant_id, case_id, ("NEEDS_ATTENTION", "OPEN"), "it can be closed by hand only while no run or decision is under way")
        a = self._last(c)
        if c["case_status"] == "OPEN" and a and a["run_status"] == "STARTING":
            raise ApiError(409, "CASE_STATE", f"{self.worker.name} is being asked right now. Wait for the answer")
        try:
            self._close(c, "HANDLED_BY_PERSON", note, None, by=actor.display, actor=actor.info(), confirmed=False)
        except Stale:
            raise ApiError(409, "CASE_CHANGED", "The case changed in this moment. Open it again")
