"""Schedules: an AI employee starts a set task by itself, at set times (scm_ai_agent_registry_db.agent_schedule).

When a schedule runs is picked from four simple choices, in a time zone:

  EVERY_N_MINUTES   every 5 to 1440 minutes, counted from when it was switched on
  HOURLY            every hour at minute 0-59
  DAILY             every day at HH:MM
  WEEKDAYS          Monday to Friday at HH:MM

Only AI governance (the governor roles of agent_runtime.security) creates, changes, switches on or off, archives or runs a
schedule now: a schedule spends the employee's budget with no person present. Everyone who may read the employees
sees the schedules. Seeded schedules (catalog.SEED_SCHEDULES) start switched off.

The scheduler (Scheduler, every 15 s) takes each due schedule in turn:
  1. it locks the row (FOR UPDATE SKIP LOCKED, so two runtime instances never take the same one), moves next_run_at to
     the next time after now and commits. From here this due time can fire at most once: a crash loses it rather than
     running it twice.
  2. it decides what happens to this due time:
       MISSED                 due more than 10 minutes ago (the runtime was not running): not run late
       SKIPPED_PAUSED         the employee is paused by AI governance
       SKIPPED_STILL_RUNNING  the schedule's previous run is still going (queued, running or waiting for a person):
                              runs never pile up, and a proposal never gets a twin
       STARTED                a run, with trigger SCHEDULE, the task as written, and the scope SCHEDULE=<id>
       FAILED                 the run could not be started (the reason is kept)
  3. it records the outcome: agent_schedule_fire (append-only), the schedule's last outcome and counters, an outbox
     event and the AI audit trail.
A run started by a schedule is an ordinary run from then on: the live view, approvals, colleagues and cancel all work.
"""
from __future__ import annotations

import json
import logging
import re
import threading
import uuid
from datetime import date, datetime, time, timedelta, timezone
from functools import lru_cache
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError, available_timezones

from .db import Database
from .errors import ApiError, NotFound
from .outbox import add_event, iso, now_utc

log = logging.getLogger(__name__)
SYSTEM = "agent-runtime"
FREQUENCIES = ("EVERY_N_MINUTES", "HOURLY", "DAILY", "WEEKDAYS")
OUTCOMES = ("STARTED", "SKIPPED_PAUSED", "SKIPPED_STILL_RUNNING", "MISSED", "FAILED")
GRACE = timedelta(minutes=10)
TICK_SECONDS = 15
MAX_PER_EMPLOYEE = 20
FINAL = ("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT")
DEFAULT_ZONE = "America/Chicago"
COMMON_ZONES = ("America/Chicago", "America/New_York", "America/Denver", "America/Los_Angeles", "Europe/London", "Europe/Berlin",
                "Asia/Kolkata", "Asia/Singapore", "Australia/Sydney", "UTC")
OUTCOME_TEXT = {"STARTED": "Run started", "SKIPPED_PAUSED": "Skipped: the employee is paused",
                "SKIPPED_STILL_RUNNING": "Skipped: the previous run is still going", "MISSED": "Missed: the runtime was not running",
                "FAILED": "Could not start the run"}

SELECT = ("SELECT s.*, d.agent_code, d.display_name, d.lifecycle_status AS agent_status FROM agent_schedule s "
          "JOIN agent_definition d ON d.tenant_id=s.tenant_id AND d.id=s.agent_id WHERE s.tenant_id=%s")


# ------------------------------------------------------------------------------------------------- when
@lru_cache(maxsize=1)
def _zones() -> frozenset[str]:
    return frozenset(available_timezones()) | {"UTC"}


def zone(name: str) -> ZoneInfo:
    return timezone.utc if name == "UTC" else ZoneInfo(name)   # type: ignore[return-value]


def _utc(dt: datetime | None) -> datetime | None:
    if dt is None:
        return None
    return dt.replace(tzinfo=timezone.utc) if dt.tzinfo is None else dt.astimezone(timezone.utc)


def _at_time(v) -> time | None:
    """MySQL TIME comes back as a timedelta."""
    if v is None or isinstance(v, time):
        return v
    secs = int(v.total_seconds())
    return time(secs // 3600, (secs % 3600) // 60)


def next_after(s: dict, after: datetime, anchor: datetime | None = None) -> datetime:
    """The first time this schedule is due strictly after `after` (UTC). For EVERY_N_MINUTES, `anchor` is the previous due
    time; with none (just switched on) the count starts at the next whole minute."""
    after = _utc(after)
    f = s["frequency"]
    if f == "EVERY_N_MINUTES":
        step = timedelta(minutes=int(s["interval_minutes"]))
        if anchor is None:
            return after.replace(second=0, microsecond=0) + step
        anchor = _utc(anchor)
        if anchor > after:
            return anchor
        k = (after - anchor) // step + 1
        return anchor + step * k
    tz = zone(s["time_zone"])
    if f == "HOURLY":
        m = int(s["at_minute"])
        base = after.replace(minute=0, second=0, microsecond=0)
        best = None
        for h in range(-1, 3):     # local minute m of the UTC hours around now (zones with half-hour offsets included)
            local = (base + timedelta(hours=h)).astimezone(tz).replace(minute=m, second=0, microsecond=0)
            c = local.astimezone(timezone.utc)
            if c > after and (best is None or c < best):
                best = c
        return best
    t = _at_time(s["at_time"])
    day = after.astimezone(tz).date()
    for d in range(0, 9):
        dd: date = day + timedelta(days=d)
        if f == "WEEKDAYS" and dd.weekday() >= 5:
            continue
        c = datetime.combine(dd, t, tzinfo=tz).astimezone(timezone.utc)
        if c > after:
            return c
    raise ValueError("no next time")    # unreachable: a weekday comes within 9 days


def describe(s: dict) -> str:
    f = s["frequency"]
    if f == "EVERY_N_MINUTES":
        n = int(s["interval_minutes"])
        when = f"Every {n} minutes" if n % 60 else ("Every hour" if n == 60 else f"Every {n // 60} hours")
    elif f == "HOURLY":
        when = f"Every hour at :{int(s['at_minute']):02d}"
    else:
        t = _at_time(s["at_time"])
        when = ("Every day" if f == "DAILY" else "Weekdays (Mon-Fri)") + f" at {t.hour:02d}:{t.minute:02d}"
    return f"{when} ({s['time_zone']})"


def local_text(dt: datetime | None, tz_name: str) -> str | None:
    if dt is None:
        return None
    return _utc(dt).astimezone(zone(tz_name)).strftime("%a %d %b %Y %H:%M %Z")


# ------------------------------------------------------------------------------------------------- validation
def validate(body: dict, current: dict | None = None) -> tuple[dict, list[dict]]:
    """The schedule's fields from a request body (missing fields keep the current value when changing)."""
    cur = current or {}
    v: list[dict] = []

    def take(name: str, col: str):
        return body[name] if name in body else cur.get(col)

    name = str(take("name", "schedule_name") or "").strip()
    if not 3 <= len(name) <= 100:
        v.append({"field": "name", "message": "3 to 100 characters"})
    task = str(take("task", "task_text") or "").strip()
    if not 5 <= len(task) <= 4000:
        v.append({"field": "task", "message": "5 to 4000 characters"})
    freq = str(take("frequency", "frequency") or "").strip().upper()
    if freq not in FREQUENCIES:
        v.append({"field": "frequency", "message": "one of " + ", ".join(FREQUENCIES)})
    tz = str(take("timeZone", "time_zone") or DEFAULT_ZONE).strip()
    if tz not in _zones():
        v.append({"field": "timeZone", "message": "an IANA time zone such as America/Chicago"})
    out = {"schedule_name": name, "task_text": task, "frequency": freq, "time_zone": tz, "interval_minutes": None, "at_minute": None,
           "at_time": None}

    def number(field: str, col: str, lo: int, hi: int):
        raw = body.get(field, cur.get(col) if cur.get("frequency") == freq else None)
        try:
            n = int(str(raw).strip())
            if isinstance(raw, bool) or not lo <= n <= hi:
                raise ValueError
            return n
        except (TypeError, ValueError):
            v.append({"field": field, "message": f"a whole number from {lo} to {hi}"})
            return None

    if freq == "EVERY_N_MINUTES":
        out["interval_minutes"] = number("intervalMinutes", "interval_minutes", 5, 1440)
    elif freq == "HOURLY":
        out["at_minute"] = number("atMinute", "at_minute", 0, 59)
    elif freq in ("DAILY", "WEEKDAYS"):
        raw = body.get("atTime")
        if raw is None and cur.get("frequency") in ("DAILY", "WEEKDAYS"):
            t = _at_time(cur.get("at_time"))
            raw = f"{t.hour:02d}:{t.minute:02d}" if t else None
        m = re.fullmatch(r"([01]?\d|2[0-3]):([0-5]\d)", str(raw or "").strip())
        if not m:
            v.append({"field": "atTime", "message": "a time of day as HH:MM, 00:00 to 23:59"})
        else:
            out["at_time"] = time(int(m.group(1)), int(m.group(2)))
    return out, v


def _reason(body: dict) -> str:
    r = str(body.get("reason") or "").strip()
    if not 3 <= len(r) <= 500:
        raise ApiError(400, "VALIDATION_FAILED", "A reason of 3 to 500 characters is required", [{"field": "reason", "message": "3 to 500 characters"}])
    return r


def _check_version(row: dict, expected) -> None:
    if expected not in (None, "") and str(expected).strip() != str(row["row_version"]):
        raise ApiError(409, "STALE_VERSION", f"The schedule changed meanwhile (version {row['row_version']}, you sent {expected})")


def _u(b) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b else None


# ------------------------------------------------------------------------------------------------- the service
class Schedules:
    def __init__(self, db: Database, registry, runtime, orch: Database, issuer: str = ""):
        self.db = db
        self.registry = registry
        self.runtime = runtime
        self.orch = orch
        self.issuer = issuer

    # ------------------------------------------------------------------------- reads
    def view(self, r: dict) -> dict:
        t = _at_time(r["at_time"])
        return {"scheduleId": r["id"], "number": r["scheduler_job_ref"],
                "agent": {"code": r["agent_code"], "name": r["display_name"].split(" (")[0], "title": r["display_name"],
                          "active": r["agent_status"] == "ACTIVE"},
                "name": r["schedule_name"], "task": r["task_text"], "frequency": r["frequency"], "intervalMinutes": r["interval_minutes"],
                "atMinute": r["at_minute"], "atTime": f"{t.hour:02d}:{t.minute:02d}" if t else None, "timeZone": r["time_zone"],
                "when": describe(r), "enabled": bool(r["enabled"]), "status": r["lifecycle_status"],
                "nextRunAt": iso(_utc(r["next_run_at"])), "nextRunLocal": local_text(r["next_run_at"], r["time_zone"]),
                "lastDueAt": iso(_utc(r["last_due_at"])), "lastDueLocal": local_text(r["last_due_at"], r["time_zone"]),
                "lastOutcome": r["last_outcome"], "lastOutcomeText": OUTCOME_TEXT.get(r["last_outcome"]), "lastRunId": _u(r["last_run_uuid"]),
                "startedCount": r["started_count"], "skippedCount": r["skipped_count"], "rowVersion": r["row_version"],
                "createdBy": r["created_by"], "updatedBy": r["updated_by"], "updatedAt": iso(_utc(r["updated_at"]))}

    def list(self, tenant_id: str, agent: str | None = None, include_archived: bool = False) -> list[dict]:
        sql, args = SELECT, [tenant_id]
        if agent:
            sql += " AND d.agent_code=%s"
            args.append(agent)
        if not include_archived:
            sql += " AND s.lifecycle_status<>'ARCHIVED'"
        return [self.view(r) for r in self.db.all(sql + " ORDER BY d.id, s.scheduler_job_ref", args)]

    def _row(self, cur, tenant_id: str, schedule_id, lock: bool = False) -> dict:
        try:
            sid = int(schedule_id)
        except (TypeError, ValueError):
            raise NotFound("No such schedule", "SCHEDULE_NOT_FOUND")
        cur.execute(SELECT + " AND s.id=%s" + (" FOR UPDATE" if lock else ""), (tenant_id, sid))
        r = cur.fetchone()
        if r is None:
            raise NotFound("No such schedule", "SCHEDULE_NOT_FOUND")
        return r

    def get(self, tenant_id: str, schedule_id) -> dict:
        with self.db.tx() as cur:
            r = self._row(cur, tenant_id, schedule_id)
            cur.execute("SELECT * FROM agent_schedule_fire WHERE tenant_id=%s AND schedule_id=%s ORDER BY id DESC LIMIT 25", (tenant_id, r["id"]))
            fires = list(cur.fetchall())
        out = self.view(r)
        out["fires"] = [{"dueAt": iso(_utc(f["due_at"])), "dueLocal": local_text(f["due_at"], r["time_zone"]), "firedAt": iso(_utc(f["fired_at"])),
                         "kind": f["fire_kind"], "outcome": f["outcome"], "outcomeText": OUTCOME_TEXT.get(f["outcome"]), "runId": _u(f["run_uuid"]),
                         "detail": f["detail"], "by": f["created_by"]} for f in fires]
        return out

    # ------------------------------------------------------------------------- changes (AI governance)
    def _audit(self, cur, r: dict, event_type: str, action: str, actor: dict, corr: str, payload: dict, changed: dict, by: str) -> None:
        cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                    "VALUES (%s,'AgentSchedule',%s,%s,%s,%s,%s)", (r["tenant_id"], r["id"],
                                                                    {"create": "CREATE", "archive": "DEACTIVATE"}.get(action.split(".")[-1], "UPDATE"),
                                                                    by[:255], corr[:64], json.dumps(changed, default=str)))
        cur.execute("SELECT row_version FROM agent_schedule WHERE tenant_id=%s AND id=%s", (r["tenant_id"], r["id"]))
        rv = cur.fetchone()["row_version"]
        body = {"action": action, "key": str(r["id"]), "scheduleId": r["id"], "agentCode": r["agent_code"], "scheduleName": r["schedule_name"],
                **payload}
        add_event(cur, tenant_id=r["tenant_id"], aggregate_type="AgentSchedule", aggregate_id=r["id"], aggregate_version=rv, event_type=event_type,
                  actor=actor, correlation_id=corr, payload=body,
                  audit={"category": "CONFIGURATION", "action": action, "resourceType": "AgentSchedule", "outcome": "SUCCESS",
                         "metadata": {"agentCode": r["agent_code"], "scheduleName": r["schedule_name"][:100],
                                      **{k: v for k, v in payload.items() if k != "task"}}})

    def create(self, tenant_id: str, code: str, actor, corr: str, body: dict) -> dict:
        p = self.registry.require(tenant_id, code)
        fields, v = validate(body)
        enabled = body.get("enabled") in (True, "true", "on", "1", 1)
        try:
            reason = _reason(body)
        except ApiError as e:
            v += e.violations or []
            reason = ""
        if v:
            raise ApiError(400, "VALIDATION_FAILED", "The schedule is not valid", v)
        by = actor.display[:255]
        now = now_utc()
        with self.db.tx() as cur:
            cur.execute("SELECT id FROM agent_definition WHERE tenant_id=%s AND id=%s FOR UPDATE", (tenant_id, p.agent_id))
            cur.execute("SELECT COUNT(*) AS n, COALESCE(MAX(scheduler_job_ref),0) AS last, SUM(schedule_name=%s) AS same FROM agent_schedule "
                        "WHERE tenant_id=%s AND agent_id=%s", (fields["schedule_name"], tenant_id, p.agent_id))
            c = cur.fetchone()
            if c["same"]:
                raise ApiError(409, "SCHEDULE_NAME_TAKEN", f"{p.name} already has a schedule named '{fields['schedule_name']}' (archived ones count)")
            if c["n"] >= MAX_PER_EMPLOYEE:
                raise ApiError(409, "TOO_MANY_SCHEDULES", f"An employee has at most {MAX_PER_EMPLOYEE} schedules")
            nxt = next_after(fields, now) if enabled else None
            cur.execute("INSERT INTO agent_schedule (tenant_id, agent_id, deployment_id, scheduler_job_ref, schedule_name, task_text, frequency, "
                        "interval_minutes, at_minute, at_time, time_zone, enabled, next_run_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (tenant_id, p.agent_id, p.deployment_id, c["last"] + 1, fields["schedule_name"], fields["task_text"], fields["frequency"],
                         fields["interval_minutes"], fields["at_minute"], fields["at_time"], fields["time_zone"], enabled, nxt, by, by))
            r = self._row(cur, tenant_id, cur.lastrowid)
            self._audit(cur, r, "AgentScheduleCreated", "agent-schedule.create", actor.info(), corr,
                        {"when": describe(r), "enabled": enabled, "reason": reason, "task": fields["task_text"]},
                        {"schedule": "created", "when": describe(r), "enabled": enabled, "reason": reason}, by)
        return self.view(r)

    def change(self, tenant_id: str, schedule_id, actor, corr: str, body: dict) -> dict:
        by = actor.display[:255]
        with self.db.tx() as cur:
            r = self._row(cur, tenant_id, schedule_id, lock=True)
            if r["lifecycle_status"] == "ARCHIVED":
                raise ApiError(409, "SCHEDULE_ARCHIVED", "An archived schedule cannot be changed")
            fields, v = validate(body, r)
            try:
                reason = _reason(body)
            except ApiError as e:
                v += e.violations or []
                reason = ""
            if v:
                raise ApiError(400, "VALIDATION_FAILED", "The change is not valid", v)
            _check_version(r, body.get("rowVersion"))
            before = {k: r[k] for k in fields}
            before["at_time"] = _at_time(before["at_time"])
            changed = {k: [before[k], fields[k]] for k in fields if before[k] != fields[k]}
            if not changed:
                raise ApiError(409, "NO_CHANGE", "Nothing to change: the values are those of the schedule")
            if fields["schedule_name"] != r["schedule_name"]:
                cur.execute("SELECT 1 FROM agent_schedule WHERE tenant_id=%s AND agent_id=%s AND schedule_name=%s AND id<>%s",
                            (tenant_id, r["agent_id"], fields["schedule_name"], r["id"]))
                if cur.fetchone():
                    raise ApiError(409, "SCHEDULE_NAME_TAKEN", f"This employee already has a schedule named '{fields['schedule_name']}'")
            when_changed = any(k in changed for k in ("frequency", "interval_minutes", "at_minute", "at_time", "time_zone"))
            nxt = r["next_run_at"]
            if r["enabled"] and (when_changed or nxt is None):
                nxt = next_after(fields, now_utc())
            cur.execute("UPDATE agent_schedule SET schedule_name=%s, task_text=%s, frequency=%s, interval_minutes=%s, at_minute=%s, at_time=%s, "
                        "time_zone=%s, next_run_at=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (fields["schedule_name"], fields["task_text"], fields["frequency"], fields["interval_minutes"], fields["at_minute"],
                         fields["at_time"], fields["time_zone"], nxt, by, tenant_id, r["id"]))
            r2 = self._row(cur, tenant_id, r["id"])
            self._audit(cur, r2, "AgentScheduleChanged", "agent-schedule.change", actor.info(), corr,
                        {"when": describe(r2), "changed": sorted(changed), "reason": reason},
                        {**{k: ("changed" if k == "task_text" else val) for k, val in changed.items()}, "reason": reason}, by)
        return self.view(r2)

    def set_enabled(self, tenant_id: str, schedule_id, on: bool, actor, corr: str, body: dict) -> dict:
        reason = _reason(body)
        by = actor.display[:255]
        with self.db.tx() as cur:
            r = self._row(cur, tenant_id, schedule_id, lock=True)
            if r["lifecycle_status"] == "ARCHIVED":
                raise ApiError(409, "SCHEDULE_ARCHIVED", "An archived schedule cannot be switched on or off")
            _check_version(r, body.get("rowVersion"))
            if bool(r["enabled"]) == on:
                raise ApiError(409, "NO_CHANGE", f"The schedule is already {'on' if on else 'off'}")
            nxt = next_after(r, now_utc()) if on else None
            cur.execute("UPDATE agent_schedule SET enabled=%s, next_run_at=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (on, nxt, by, tenant_id, r["id"]))
            r2 = self._row(cur, tenant_id, r["id"])
            self._audit(cur, r2, "AgentScheduleEnabled" if on else "AgentScheduleDisabled", "agent-schedule." + ("enable" if on else "disable"),
                        actor.info(), corr, {"when": describe(r2), "nextRunAt": iso(_utc(nxt)), "reason": reason},
                        {"enabled": [bool(r["enabled"]), on], "reason": reason}, by)
        return self.view(r2)

    def archive(self, tenant_id: str, schedule_id, actor, corr: str, body: dict) -> dict:
        reason = _reason(body)
        by = actor.display[:255]
        with self.db.tx() as cur:
            r = self._row(cur, tenant_id, schedule_id, lock=True)
            if r["lifecycle_status"] == "ARCHIVED":
                raise ApiError(409, "NO_CHANGE", "The schedule is already archived")
            _check_version(r, body.get("rowVersion"))
            cur.execute("UPDATE agent_schedule SET enabled=FALSE, next_run_at=NULL, lifecycle_status='ARCHIVED', row_version=row_version+1, "
                        "updated_by=%s WHERE tenant_id=%s AND id=%s", (by, tenant_id, r["id"]))
            r2 = self._row(cur, tenant_id, r["id"])
            self._audit(cur, r2, "AgentScheduleArchived", "agent-schedule.archive", actor.info(), corr, {"reason": reason},
                        {"status": [r["lifecycle_status"], "ARCHIVED"], "reason": reason}, by)
        return self.view(r2)

    def run_now(self, tenant_id: str, schedule_id, actor, corr: str) -> dict:
        """Start the schedule's task at once, whether the schedule is on or off (to try it). The next due time stays."""
        with self.db.tx() as cur:
            r = self._row(cur, tenant_id, schedule_id)
        if r["lifecycle_status"] == "ARCHIVED":
            raise ApiError(409, "SCHEDULE_ARCHIVED", "An archived schedule cannot run")
        if r["agent_status"] != "ACTIVE":
            raise ApiError(409, "AGENT_PAUSED", f"{r['display_name']} is paused by AI governance: resume it first")
        if self._still_running(tenant_id, r["id"]):
            raise ApiError(409, "PREVIOUS_RUN_ACTIVE", "The schedule's previous run is still going: wait for it, or cancel it")
        out = self._start(r, corr, f"run now by {actor.display}")
        self._record(r, now_utc(), "RUN_NOW", "STARTED", out["runId"], f"Run now by {actor.display}", actor.display)
        return out

    # ------------------------------------------------------------------------- firing
    def _still_running(self, tenant_id: str, schedule_id: int) -> bool:
        r = self.orch.one("SELECT 1 AS x FROM run_scope s JOIN agent_run r ON r.tenant_id=s.tenant_id AND r.id=s.run_id WHERE s.tenant_id=%s "
                          "AND s.scope_type='SCHEDULE' AND s.scope_ref=%s AND r.status NOT IN ('COMPLETED','FAILED','CANCELLED','TIMED_OUT') LIMIT 1",
                          (tenant_id, str(schedule_id)))
        return r is not None

    def _start(self, r: dict, corr: str | None, why: str) -> dict:
        actor = {"type": "SYSTEM", "subject": f"{SYSTEM}/schedule/{r['id']}", "clientId": "scm-agent-runtime", "issuer": self.issuer}
        by = f"Schedule: {r['schedule_name']}"[:255]
        return self.runtime.start(r["tenant_id"], r["agent_code"], r["task_text"], actor, by, "SCHEDULE", corr=corr,
                                  scopes=[("SCHEDULE", str(r["id"]))], note=why)

    def _record(self, r: dict, due: datetime, kind: str, outcome: str, run_id: str | None, detail: str | None, by: str = SYSTEM) -> None:
        now = now_utc()
        with self.db.tx() as cur:
            cur.execute("INSERT IGNORE INTO agent_schedule_fire (tenant_id, schedule_id, due_at, fired_at, fire_kind, outcome, run_uuid, detail, "
                        "created_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (r["tenant_id"], r["id"], _utc(due), now, kind, outcome, uuid.UUID(run_id).bytes if run_id else None,
                         (detail or "")[:500] or None, by[:255]))
            if cur.rowcount == 0:
                return
            fire_id = cur.lastrowid
            started = outcome == "STARTED"
            cur.execute("UPDATE agent_schedule SET last_outcome=%s, last_run_uuid=COALESCE(%s, last_run_uuid), started_count=started_count+%s, "
                        "skipped_count=skipped_count+%s, updated_by=updated_by WHERE tenant_id=%s AND id=%s",
                        (outcome, uuid.UUID(run_id).bytes if run_id else None, 1 if started else 0, 0 if started else 1, r["tenant_id"], r["id"]))
            action = "agent-schedule." + ("run-now" if kind == "RUN_NOW" else "fire")
            # each fire is its own aggregate (agent_schedule_fire, written once): the schedule's version does not move when it fires
            add_event(cur, tenant_id=r["tenant_id"], aggregate_type="AgentScheduleFire", aggregate_id=fire_id, aggregate_version=1,
                      event_type="AgentScheduleFired" if started else "AgentScheduleSkipped",
                      actor={"type": "SYSTEM", "subject": f"{SYSTEM}/schedule/{r['id']}", "clientId": "scm-agent-runtime", "issuer": self.issuer},
                      correlation_id=str(uuid.uuid4()),
                      payload={"action": action, "key": str(r["id"]), "scheduleId": r["id"], "agentCode": r["agent_code"],
                               "scheduleName": r["schedule_name"], "dueAt": iso(_utc(due)), "kind": kind, "outcome": outcome, "runId": run_id,
                               "detail": detail},
                      audit={"category": "AI", "action": action, "resourceType": "AgentSchedule",
                             "outcome": {"STARTED": "SUCCESS", "FAILED": "ERROR"}.get(outcome, "FAILURE"),
                             "severity": "INFO" if started else "WARNING", "reasonCode": None if started else outcome,
                             "metadata": {"agentCode": r["agent_code"], "scheduleName": r["schedule_name"][:100], "outcome": outcome,
                                          "dueAt": iso(_utc(due)), "kind": kind},
                             "ai": {"agentId": r["agent_code"], "executionId": run_id} if run_id else None})

    def due(self, now: datetime | None = None, limit: int = 50) -> list[dict]:
        now = now or now_utc()
        return self.db.all("SELECT tenant_id, id FROM agent_schedule WHERE enabled=TRUE AND lifecycle_status='ACTIVE' AND next_run_at<=%s "
                           "ORDER BY next_run_at LIMIT %s", (now, limit))

    def tick(self, now: datetime | None = None) -> dict:
        """Fire every due schedule once. Returns the outcomes counted."""
        counts = {k: 0 for k in OUTCOMES}
        for d in self.due(now):
            o = self.fire(d["tenant_id"], d["id"], now)
            if o:
                counts[o] += 1
        return counts

    def fire(self, tenant_id: str, schedule_id: int, now: datetime | None = None) -> str | None:
        now = _utc(now or now_utc())
        with self.db.tx() as cur:    # step 1: take this due time and move the schedule on, committed before anything runs
            cur.execute(SELECT + " AND s.id=%s AND s.enabled=TRUE AND s.lifecycle_status='ACTIVE' AND s.next_run_at<=%s FOR UPDATE OF s SKIP LOCKED",
                        (tenant_id, schedule_id, now))
            r = cur.fetchone()
            if r is None:
                return None              # another instance took it, or it changed meanwhile
            due = _utc(r["next_run_at"])
            nxt = next_after(r, now, anchor=due if r["frequency"] == "EVERY_N_MINUTES" else None)
            cur.execute("UPDATE agent_schedule SET next_run_at=%s, last_due_at=%s, updated_by=updated_by WHERE tenant_id=%s AND id=%s",
                        (nxt, due, tenant_id, r["id"]))
        run_id, detail = None, None      # step 2: what happens to this due time
        late = now - due
        if late > GRACE:
            outcome, detail = "MISSED", f"Due {local_text(due, r['time_zone'])}; seen {int(late.total_seconds() // 60)} minutes late, so not run"
        elif r["agent_status"] != "ACTIVE":
            outcome, detail = "SKIPPED_PAUSED", f"{r['display_name']} is paused by AI governance"
        elif self._still_running(tenant_id, r["id"]):
            outcome, detail = "SKIPPED_STILL_RUNNING", "The previous run of this schedule is still going"
        else:
            try:
                run_id = self._start(r, None, "scheduled")["runId"]
                outcome = "STARTED"
            except ApiError as e:
                outcome, detail = "FAILED", f"{e.code}: {e}"
            except Exception as e:  # recorded, and the scheduler goes on with the next schedule
                log.exception("Schedule %s could not start its run", r["id"])
                outcome, detail = "FAILED", type(e).__name__
        self._record(r, due, "SCHEDULED", outcome, run_id, detail)       # step 3
        return outcome


class Scheduler:
    """The thread that fires due schedules every TICK_SECONDS."""

    def __init__(self, schedules: Schedules, every: int = TICK_SECONDS):
        self._s = schedules
        self._every = every
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.totals = {k: 0 for k in OUTCOMES}
        self.last_error: str | None = None
        self.last_tick: datetime | None = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="scheduler", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)

    def _run(self) -> None:
        while not self._stop.wait(self._every):
            try:
                for k, v in self._s.tick().items():
                    self.totals[k] += v
                self.last_tick = now_utc()
                self.last_error = None
            except Exception as e:
                self.last_error = type(e).__name__
                log.warning("Scheduler pass failed: %s: %s", type(e).__name__, str(e)[:200])


def seed(cur, tenant_id: str, tenant_code: str, plans: dict) -> int:
    """The demo schedules of a tenant, switched off. A schedule that exists by name (archived too) is left as it is."""
    added = 0
    for code, items in plans.get(tenant_code.upper(), {}).items():
        cur.execute("SELECT d.id AS agent_id, a.deployment_id FROM agent_definition d JOIN active_deployment a ON a.tenant_id=d.tenant_id "
                    "AND a.agent_id=d.id AND a.environment='PRODUCTION' WHERE d.tenant_id=%s AND d.agent_code=%s", (tenant_id, code))
        a = cur.fetchone()
        if a is None:
            continue
        for item in items:
            fields, v = validate(item)
            assert not v, (code, v)
            cur.execute("SELECT 1 FROM agent_schedule WHERE tenant_id=%s AND agent_id=%s AND schedule_name=%s", (tenant_id, a["agent_id"],
                                                                                                                fields["schedule_name"]))
            if cur.fetchone():
                continue
            cur.execute("SELECT COALESCE(MAX(scheduler_job_ref),0)+1 AS n FROM agent_schedule WHERE tenant_id=%s AND agent_id=%s",
                        (tenant_id, a["agent_id"]))
            n = cur.fetchone()["n"]
            cur.execute("INSERT INTO agent_schedule (tenant_id, agent_id, deployment_id, scheduler_job_ref, schedule_name, task_text, frequency, "
                        "interval_minutes, at_minute, at_time, time_zone, enabled, next_run_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,FALSE,NULL,%s,%s)",
                        (tenant_id, a["agent_id"], a["deployment_id"], n, fields["schedule_name"], fields["task_text"], fields["frequency"],
                         fields["interval_minutes"], fields["at_minute"], fields["at_time"], fields["time_zone"], SYSTEM, SYSTEM))
            added += 1
    return added
