"""Reorder levels: what a buyer enters per item and warehouse. Riley reads them and never changes one.

They live in Riley's database until a replenishment service exists. An item and a warehouse are accepted only when a supplier
has a lane for them: a mistyped code would look like a shortage for ever.
"""
from __future__ import annotations

import json
import re
import uuid
from decimal import Decimal, InvalidOperation

import pymysql

from .errors import ApiError, NotFound
from .outbox import add_event, iso, now_utc
from .peers import PeerDown, PeerRefused
from .riley import QUIET, SUP, plain

CODE = re.compile(r"[A-Z0-9][A-Z0-9._-]{0,63}")
FIELDS = {"facility", "item", "reorderPoint", "targetLevel", "active", "note", "version"}


class Levels:
    def __init__(self, engine):
        self.engine, self.db, self.worker = engine, engine.db, engine.worker

    # ------------------------------------------------------------------------------------------------ reading
    def list(self, tenant_id: str, q: str | None = None) -> list[dict]:
        rows = self.db.all(
            "SELECT l.*, (SELECT c.case_uuid FROM agent_case c WHERE c.tenant_id=l.tenant_id AND c.open_key=CONCAT('shortage|', l.facility_code, '|', l.item_code)) AS open_case, "
            "(SELECT MAX(x.resolved_at) FROM purchase_need n JOIN agent_case c ON c.tenant_id=n.tenant_id AND c.subject_type='SHORTAGE' AND c.subject_ref=n.id JOIN case_resolution x "
            "ON x.tenant_id=c.tenant_id AND x.case_id=c.id WHERE n.tenant_id=l.tenant_id AND n.open_key=l.id AND x.resolution_code IN ('ADVICE_REJECTED', 'HANDLED_BY_PERSON')) AS left_at "
            "FROM reorder_level l WHERE l.tenant_id=%s ORDER BY l.lifecycle_status, l.item_code, l.facility_code", (tenant_id,))
        out = [self._row(r) for r in rows]
        return [x for x in out if q.strip().upper() in x["item"] + " " + x["facility"]] if q else out

    def get(self, tenant_id: str, level_id: str) -> dict:
        found = [x for x in self.list(tenant_id) if x["levelId"] == level_id]
        if not found:
            raise NotFound("No such reorder level", "LEVEL_NOT_FOUND")
        return found[0]

    @staticmethod
    def _row(r: dict) -> dict:
        p = json.loads(r["position"]) if r["position"] else None
        active = r["lifecycle_status"] == "ACTIVE"
        quiet = r["left_at"] + QUIET if r["left_at"] and r["left_at"] > r["changed_at"] and now_utc() < r["left_at"] + QUIET else None
        state = "OFF" if not active else "NOT_CHECKED" if p is None else "SHORT" if p["position"] <= r["reorder_point"] else "COVERED"
        return {"levelId": str(uuid.UUID(bytes=bytes(r["level_uuid"]))), "facility": r["facility_code"], "item": r["item_code"], "reorderPoint": plain(r["reorder_point"]),
                "targetLevel": plain(r["target_level"]), "active": active, "note": r["note"], "state": state, "position": p, "checkedAt": iso(r["checked_at"]),
                "openCase": str(uuid.UUID(bytes=bytes(r["open_case"]))) if r["open_case"] else None, "quietUntil": iso(quiet), "version": r["row_version"],
                "changedBy": r["updated_by"], "changedAt": iso(r["changed_at"])}

    # ------------------------------------------------------------------------------------------------ writing
    def _numbers(self, body: dict, old: dict | None) -> tuple:
        bad = [{"field": k, "message": "unknown field"} for k in sorted(set(body) - FIELDS)]

        def number(name: str) -> Decimal:
            try:
                v = body.get(name, old and old[name])
                d = Decimal(str(v)) if not isinstance(v, bool) and v is not None else Decimal("NaN")
                if not d.is_finite() or not 0 <= d <= 100_000_000 or d != d.quantize(Decimal("0.001")):
                    raise InvalidOperation
                return d
            except InvalidOperation:
                bad.append({"field": name, "message": "a number from 0 to 100,000,000, at most 3 decimals"})
                return Decimal(0)
        point, target = number("reorderPoint"), number("targetLevel")
        if not bad and target <= point:
            bad.append({"field": "targetLevel", "message": "must be above the reorder point"})
        note = body.get("note", old and old["note"]) or None
        if note is not None and (not isinstance(note, str) or len(note) > 500):
            bad.append({"field": "note", "message": "at most 500 characters"})
        active = body.get("active", old["active"] if old else True)
        if not isinstance(active, bool):
            bad.append({"field": "active", "message": "true or false"})
        return point, target, note, active, bad

    def create(self, tenant_id: str, body: dict, actor, corr: str) -> dict:
        point, target, note, active, bad = self._numbers(body, None)
        codes = {}
        for k in ("facility", "item"):
            codes[k] = str(body.get(k) or "").strip().upper()
            if not CODE.fullmatch(codes[k]):
                bad.append({"field": k, "message": "a code of letters, digits, dot, dash or underscore"})
        if bad:
            raise ApiError(400, "VALIDATION_FAILED", "The reorder level is not valid", bad)
        self._deliverable(tenant_id, codes["facility"], codes["item"])
        u, now = uuid.uuid4(), now_utc()
        try:
            with self.db.tx() as cur:
                cur.execute("INSERT INTO reorder_level (tenant_id, level_uuid, facility_code, item_code, reorder_point, target_level, note, lifecycle_status, changed_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, u.bytes, codes["facility"], codes["item"], point, target, note, "ACTIVE" if active else "INACTIVE", now,
                                                                         actor.display[:255], actor.display[:255]))
                self._event(cur, tenant_id, cur.lastrowid, 0, "ReorderLevelCreated", "reorder-level.create", str(u), codes["facility"], codes["item"], point, target, active, None, actor, corr)
        except pymysql.err.IntegrityError:
            raise ApiError(409, "LEVEL_EXISTS", f"{codes['item']} in {codes['facility']} has a reorder level already. Change that one")
        return self.get(tenant_id, str(u))

    def change(self, tenant_id: str, level_id: str, body: dict, actor, corr: str) -> dict:
        old = self.get(tenant_id, level_id)
        point, target, note, active, bad = self._numbers(body, old)
        for k in ("facility", "item"):
            if k in body and body[k] != old[k]:
                bad.append({"field": k, "message": "cannot change: make a new level instead"})
        version = body.get("version")
        if isinstance(version, bool) or not isinstance(version, int):
            bad.append({"field": "version", "message": "the version you read"})
        if bad:
            raise ApiError(400, "VALIDATION_FAILED", "The reorder level is not valid", bad)
        with self.db.tx() as cur:
            cur.execute("UPDATE reorder_level SET reorder_point=%s, target_level=%s, note=%s, lifecycle_status=%s, changed_at=%s, row_version=row_version+1, updated_by=%s "
                        "WHERE tenant_id=%s AND level_uuid=%s AND row_version=%s", (point, target, note, "ACTIVE" if active else "INACTIVE", now_utc(), actor.display[:255], tenant_id,
                                                                                  uuid.UUID(level_id).bytes, version))
            if cur.rowcount != 1:
                raise ApiError(409, "VERSION_CONFLICT", "Someone else changed this level. Open the page again and repeat your change")
            cur.execute("SELECT id FROM reorder_level WHERE tenant_id=%s AND level_uuid=%s", (tenant_id, uuid.UUID(level_id).bytes))
            before = {k: old[k] for k in ("reorderPoint", "targetLevel", "active")}
            self._event(cur, tenant_id, cur.fetchone()["id"], version + 1, "ReorderLevelChanged", "reorder-level.change", level_id, old["facility"], old["item"], point, target, active, before, actor, corr)
        return self.get(tenant_id, level_id)

    def _deliverable(self, tenant_id: str, facility: str, item: str) -> None:
        """Both codes are right when at least one supplier has a lane for this item to this warehouse."""
        try:
            options = self.engine._client(tenant_id).get(SUP, f"/api/v1/items/{item}/sources", destination=facility)["options"]
        except PeerRefused as e:
            if e.status != 404:
                raise ApiError(503, "SOURCE_UNAVAILABLE", f"supplier-service refused the check ({e.code})")
            raise ApiError(400, "VALIDATION_FAILED", "The reorder level is not valid", [{"field": "item", "message": f"no supplier sells {item}: check the code"}])
        except PeerDown as e:
            raise ApiError(503, "SOURCE_UNAVAILABLE", f"The codes cannot be checked right now: {e}")
        if not any(o.get("site") for o in options):
            raise ApiError(400, "VALIDATION_FAILED", "The reorder level is not valid", [{"field": "facility", "message": f"no supplier delivers {item} to {facility}: check the code"}])

    @staticmethod
    def _event(cur, tenant_id, row_id, version, etype, action, key, facility, item, point, target, active, before, actor, corr) -> None:
        meta = {"facility": facility, "item": item, "reorderPoint": str(point), "targetLevel": str(target), "active": active, **({"before": before} if before else {})}
        add_event(cur, tenant_id=tenant_id, aggregate_type="ReorderLevel", aggregate_id=row_id, aggregate_version=version, event_type=etype, actor=actor.info(), correlation_id=corr,
                  payload={"key": key, **meta}, audit={"category": "CONFIGURATION", "action": action, "resourceType": "ReorderLevel", "metadata": meta})
