"""Budgets, reservations, usage and rating (scm_ai_cost_db). The user's rule: a HARD STOP.

Scopes (billing_scope): TENANT:<code> and AGENT:<client id>. Each has a DAY and a MONTH budget (budget_policy, versioned;
thresholds 80 % ALERT and 100 % BLOCK). The current day and month are budget_period rows (UTC), which carry the limit,
the amount reserved by calls in flight and the amount committed by finished calls. A period follows its scope's newest
policy version, so a changed limit applies to the running day or month at once.

Before a call:  reserve() puts the call's worst-case cost on four periods (agent day, agent month, tenant day, tenant
                month) in one transaction. If any of them would go over its limit (plus any active override), nothing is
                reserved and the call is refused with BUDGET_EXHAUSTED.
After a call:   settle() replaces each reservation by the real cost: usage_event + usage_component per attempt, rated
                with the tenant's price book (rating_run of the day, rated_charge, charge_commitment), allocated to the
                agent (cost_allocation) and charged to the four periods (budget_charge). Crossing 80 % or 100 % of a period
                raises one budget_alert per period and threshold (event BudgetThresholdReached).
Failed call:    release() gives the reservation back; the sweeper expires reservations a crashed call left behind.
"""
from __future__ import annotations

import calendar
import json
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from decimal import Decimal

from .config import Budgets
from .models import CATEGORIES, MILLION, MODELS, Prices, UsageItem, money, prices_for
from .outbox import add_event, now_utc

SYSTEM = "system:llm-gateway"
BOOK = "CLAUDE-API-LIST-USD"
PERIODS = ("DAY", "MONTH")


class BudgetError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code


def period_bounds(kind: str, at: datetime) -> tuple[datetime, datetime]:
    if kind == "DAY":
        start = at.replace(hour=0, minute=0, second=0, microsecond=0)
        return start, start + timedelta(days=1)
    start = at.replace(day=1, hour=0, minute=0, second=0, microsecond=0)
    days = calendar.monthrange(start.year, start.month)[1]
    return start, start + timedelta(days=days)


def scope_code(kind: str, ref: str) -> str:
    return f"{kind}:{ref}"[:100]


# --------------------------------------------------------------------------------------------------- provisioning
def provision_tenant(cur, tenant_id: str, tenant_code: str, version_ids: dict[str, int], budgets: Budgets) -> int:
    """Price book (version 1 = the list prices of models.py) and the tenant's own budgets. Idempotent."""
    added = 0
    cur.execute("SELECT id FROM price_book WHERE tenant_id=%s AND provider_code='ANTHROPIC' AND book_code=%s", (tenant_id, BOOK))
    r = cur.fetchone()
    if r is None:
        cur.execute("INSERT INTO price_book (tenant_id, provider_code, book_code, currency_code, created_by, updated_by) "
                    "VALUES (%s,'ANTHROPIC',%s,'USD',%s,%s)", (tenant_id, BOOK, SYSTEM, SYSTEM))
        book_id = cur.lastrowid
        cur.execute("INSERT INTO price_version (tenant_id, book_id, version, starts_at, created_by, updated_by) VALUES (%s,%s,1,%s,%s,%s)",
                    (tenant_id, book_id, datetime(2026, 1, 1), SYSTEM, SYSTEM))
        version_id = cur.lastrowid
        added += 2
    else:
        cur.execute("SELECT id FROM price_version WHERE tenant_id=%s AND book_id=%s ORDER BY version DESC LIMIT 1", (tenant_id, r["id"]))
        version_id = cur.fetchone()["id"]
    for code, spec in MODELS.items():
        ref = version_ids.get(code)
        if ref is None:
            continue
        sets = [("", spec.prices)] + ([("#LONG", spec.long_prices)] if spec.long_prices else [])
        for suffix, prices in sets:
            for cat, price in prices.by_category().items():
                cur.execute("INSERT IGNORE INTO price_component (tenant_id, version_id, model_version_ref, usage_category, unit_size, unit_price, "
                            "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s)",
                            (tenant_id, version_id, ref, cat + suffix, MILLION, price, SYSTEM, SYSTEM))
                added += cur.rowcount
    added += _ensure_scope(cur, tenant_id, "TENANT", tenant_code, tenant_id, {"DAY": budgets.tenant_day, "MONTH": budgets.tenant_month},
                           budgets.alert_pct)[1]
    return added


def _ensure_scope(cur, tenant_id: str, kind: str, ref: str, scope_ref: str, limits: dict[str, Decimal], alert_pct: Decimal) -> tuple[int, int]:
    code = scope_code(kind, ref)
    cur.execute("SELECT id FROM billing_scope WHERE tenant_id=%s AND scope_code=%s", (tenant_id, code))
    r = cur.fetchone()
    if r:
        return r["id"], 0
    cur.execute("INSERT INTO billing_scope (tenant_id, scope_code, scope_type, scope_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                (tenant_id, code, kind, scope_ref[:100], SYSTEM, SYSTEM))
    sid = cur.lastrowid
    for p in PERIODS:
        cur.execute("INSERT INTO budget_policy (tenant_id, scope_id, period_type, version, currency_code, limit_amount, hard_limit, change_reason, "
                    "created_by, updated_by) VALUES (%s,%s,%s,1,'USD',%s,TRUE,'Default budget',%s,%s)", (tenant_id, sid, p, limits[p], SYSTEM, SYSTEM))
        pol = cur.lastrowid
        _thresholds(cur, tenant_id, pol, alert_pct)
    return sid, 1 + 2 * 3


def _thresholds(cur, tenant_id: str, policy_id: int, alert_pct: Decimal) -> None:
    for pct, action in ((alert_pct, "ALERT"), (Decimal(100), "BLOCK")):
        cur.execute("INSERT INTO budget_threshold (tenant_id, policy_id, threshold_pct, action_code, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                    (tenant_id, policy_id, pct, action, SYSTEM, SYSTEM))


def ensure_agent(cur, tenant_id: str, agent: str, budgets: Budgets) -> int:
    return _ensure_scope(cur, tenant_id, "AGENT", agent, agent, {"DAY": budgets.agent_day, "MONTH": budgets.agent_month}, budgets.alert_pct)[0]


def price_book(cur, tenant_id: str, gateway_versions: dict[int, str]) -> dict[str, Prices]:
    """The tenant's current price version as {model code (+ '#LONG'): Prices}; gateway_versions maps model_version id -> code."""
    cur.execute("SELECT pc.model_version_ref, pc.usage_category, pc.unit_size, pc.unit_price FROM price_component pc "
                "JOIN price_version pv ON pv.tenant_id=pc.tenant_id AND pv.id=pc.version_id "
                "JOIN price_book b ON b.tenant_id=pv.tenant_id AND b.id=pv.book_id "
                "WHERE pc.tenant_id=%s AND b.book_code=%s AND pv.starts_at<=UTC_TIMESTAMP(6) AND (pv.ends_at IS NULL OR pv.ends_at>UTC_TIMESTAMP(6)) "
                "AND pc.lifecycle_status='ACTIVE' ORDER BY pv.version DESC", (tenant_id, BOOK))
    raw: dict[str, dict[str, Decimal]] = {}
    for r in cur.fetchall():
        code = gateway_versions.get(r["model_version_ref"])
        if not code:
            continue
        cat = r["usage_category"]
        key, cat = (code + "#LONG", cat[:-5]) if cat.endswith("#LONG") else (code, cat)
        raw.setdefault(key, {}).setdefault(cat, Decimal(r["unit_price"]) * MILLION / Decimal(r["unit_size"]))
    book = {}
    for key, cats in raw.items():
        if all(c in cats for c in CATEGORIES):
            book[key] = Prices(cats["INPUT"], cats["OUTPUT"], cats["CACHE_READ"], cats["CACHE_WRITE_5M"], cats["CACHE_WRITE_1H"])
    return book


# --------------------------------------------------------------------------------------------------- periods
def _policy(cur, tenant_id: str, scope_id: int, kind: str) -> dict:
    cur.execute("SELECT id, version, limit_amount, hard_limit FROM budget_policy WHERE tenant_id=%s AND scope_id=%s AND period_type=%s "
                "AND lifecycle_status='ACTIVE' ORDER BY version DESC LIMIT 1", (tenant_id, scope_id, kind))
    return cur.fetchone()


def open_period(cur, tenant_id: str, scope_id: int, kind: str, at: datetime, lock: bool = True) -> dict:
    """The scope's current DAY or MONTH period (created on first use), locked FOR UPDATE, following the newest policy."""
    pol = _policy(cur, tenant_id, scope_id, kind)
    start, end = period_bounds(kind, at)
    cur.execute("SELECT bp.id, bp.policy_id, bp.reserved_amount, bp.committed_amount, bp.limit_amount, bp.starts_at, bp.ends_at FROM budget_period bp "
                "JOIN budget_policy p ON p.tenant_id=bp.tenant_id AND p.id=bp.policy_id "
                "WHERE bp.tenant_id=%s AND p.scope_id=%s AND p.period_type=%s AND bp.starts_at=%s" + (" FOR UPDATE" if lock else ""),
                (tenant_id, scope_id, kind, start))
    per = cur.fetchone()
    if per is None:
        cur.execute("INSERT INTO budget_period (tenant_id, policy_id, starts_at, ends_at, reserved_amount, committed_amount, limit_amount, "
                    "created_by, updated_by) VALUES (%s,%s,%s,%s,0,0,%s,%s,%s)", (tenant_id, pol["id"], start, end, pol["limit_amount"], SYSTEM, SYSTEM))
        per = {"id": cur.lastrowid, "policy_id": pol["id"], "reserved_amount": Decimal(0), "committed_amount": Decimal(0),
               "limit_amount": Decimal(pol["limit_amount"]), "starts_at": start, "ends_at": end}
    elif per["policy_id"] != pol["id"]:
        cur.execute("UPDATE budget_period SET policy_id=%s, limit_amount=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                    (pol["id"], pol["limit_amount"], SYSTEM, tenant_id, per["id"]))
        per["policy_id"], per["limit_amount"] = pol["id"], Decimal(pol["limit_amount"])
    cur.execute("SELECT COALESCE(SUM(extra_amount),0) AS extra FROM budget_override WHERE tenant_id=%s AND period_id=%s AND expires_at>%s "
                "AND lifecycle_status='ACTIVE'", (tenant_id, per["id"], now_utc()))
    per["extra"] = Decimal(cur.fetchone()["extra"])
    per["hard"] = bool(pol["hard_limit"])
    per["kind"] = kind
    per["effective_limit"] = Decimal(per["limit_amount"]) + per["extra"]
    return per


@dataclass
class Reservation:
    request_uuid: uuid.UUID
    amount: Decimal
    ids: list[int] = field(default_factory=list)


@dataclass
class Refusal:
    scope: str
    period: str
    limit: Decimal
    used: Decimal
    needed: Decimal

    def message(self) -> str:
        return (f"BUDGET_EXHAUSTED: the {self.period.lower()} budget of {self.scope} is {self.limit} USD; {self.used} USD is spent or "
                f"reserved and this call may cost up to {self.needed} USD")


def _scopes(cur, tenant_id: str, tenant_code: str, agent: str, budgets: Budgets) -> list[tuple[str, int]]:
    cur.execute("SELECT id FROM billing_scope WHERE tenant_id=%s AND scope_code=%s", (tenant_id, scope_code("TENANT", tenant_code)))
    t = cur.fetchone()
    if t is None:
        raise BudgetError(503, "NO_TENANT_BUDGET", "The tenant has no budget yet (the gateway provisions it at start-up)")
    return [(scope_code("TENANT", tenant_code), t["id"]), (scope_code("AGENT", agent), ensure_agent(cur, tenant_id, agent, budgets))]


def reserve(db, tenant_id: str, tenant_code: str, agent: str, request_uuid: uuid.UUID, run_uuid: uuid.UUID, amount: Decimal,
            budgets: Budgets, ttl_minutes: int, actor: dict, corr: str) -> Reservation | Refusal:
    at = now_utc()
    with db.tx() as cur:
        periods = []
        for code, sid in _scopes(cur, tenant_id, tenant_code, agent, budgets):      # tenant first, DAY before MONTH: one lock order
            for kind in PERIODS:
                per = open_period(cur, tenant_id, sid, kind, at)
                periods.append((code, per))
        for code, per in periods:
            used = Decimal(per["reserved_amount"]) + Decimal(per["committed_amount"])
            if per["hard"] and used + amount > per["effective_limit"]:
                refusal = Refusal(code, per["kind"], per["effective_limit"], money(used), amount)
                _alert(cur, tenant_id, per, Decimal(100), used, code, actor, corr, refused=refusal)
                return refusal
        res = Reservation(request_uuid, amount)
        for code, per in periods:
            cur.execute("INSERT INTO budget_reservation (tenant_id, period_id, reservation_uuid, agent_run_uuid, request_uuid, estimated_amount, "
                        "remaining_amount, expires_at, status, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,'RESERVED',%s,%s)",
                        (tenant_id, per["id"], uuid.uuid4().bytes, run_uuid.bytes, request_uuid.bytes, amount, amount,
                         at + timedelta(minutes=ttl_minutes), SYSTEM, SYSTEM))
            rid = cur.lastrowid
            res.ids.append(rid)
            cur.execute("INSERT INTO reservation_event (tenant_id, reservation_id, event_uuid, event_type, delta_amount, occurred_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,'RESERVE',%s,%s,%s,%s)", (tenant_id, rid, uuid.uuid4().bytes, amount, at, SYSTEM, SYSTEM))
            cur.execute("UPDATE budget_period SET reserved_amount=reserved_amount+%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (amount, SYSTEM, tenant_id, per["id"]))
        return res


def _give_back(cur, tenant_id: str, request_uuid: uuid.UUID, status: str, event: str) -> list[dict]:
    cur.execute("SELECT id, period_id, remaining_amount FROM budget_reservation WHERE tenant_id=%s AND request_uuid=%s AND status='RESERVED' "
                "ORDER BY period_id FOR UPDATE", (tenant_id, request_uuid.bytes))
    rows = list(cur.fetchall())
    for r in rows:
        rem = Decimal(r["remaining_amount"])
        cur.execute("UPDATE budget_period SET reserved_amount=GREATEST(reserved_amount-%s,0), row_version=row_version+1, updated_by=%s "
                    "WHERE tenant_id=%s AND id=%s", (rem, SYSTEM, tenant_id, r["period_id"]))
        cur.execute("UPDATE budget_reservation SET remaining_amount=0, status=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                    (status, SYSTEM, tenant_id, r["id"]))
        cur.execute("INSERT INTO reservation_event (tenant_id, reservation_id, event_uuid, event_type, delta_amount, occurred_at, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, r["id"], uuid.uuid4().bytes, event, -rem, now_utc(), SYSTEM, SYSTEM))
    return rows


def release(db, tenant_id: str, request_uuid: uuid.UUID) -> int:
    with db.tx() as cur:
        return len(_give_back(cur, tenant_id, request_uuid, "RELEASED", "RELEASE"))


def expire_reservations(db) -> int:
    """Reservations of calls that never settled (a gateway that stopped mid-call) go back after their expiry."""
    n = 0
    for r in db.all("SELECT DISTINCT tenant_id, request_uuid FROM budget_reservation WHERE status='RESERVED' AND expires_at<UTC_TIMESTAMP(6) LIMIT 200"):
        with db.tx() as cur:
            n += len(_give_back(cur, r["tenant_id"], uuid.UUID(bytes=r["request_uuid"]), "EXPIRED", "EXPIRE"))
    return n


def settle(db, tenant_id: str, tenant_code: str, agent: str, request_uuid: uuid.UUID, run_uuid: uuid.UUID, items: list[UsageItem],
           version_ids: dict[str, int], provider_code: str, provider_request_id: str | None, book: dict[str, Prices],
           budgets: Budgets, actor: dict, corr: str) -> Decimal:
    """Real usage replaces the reservation on all four periods. Returns the call's cost."""
    at = now_utc()
    with db.tx() as cur:
        held = _give_back(cur, tenant_id, request_uuid, "SETTLED", "SETTLE")
        scopes = _scopes(cur, tenant_id, tenant_code, agent, budgets)
        periods = [(code, open_period(cur, tenant_id, sid, kind, at)) for code, sid in scopes for kind in PERIODS]
        agent_scope = scopes[1][1]
        by_period = {r["period_id"]: r["id"] for r in held}
        run_id, pv_id = _rating_run(cur, tenant_id, at)
        total = Decimal(0)
        tokens_in = tokens_out = cache_read = 0
        for item in items:
            ref = version_ids.get(item.model) or version_ids.get("claude-opus-5-5")
            cur.execute("INSERT INTO usage_event (tenant_id, usage_uuid, provider_code, provider_request_id, model_version_ref, agent_run_uuid, request_uuid, "
                        "agent_client_id, model_code, iteration_type, occurred_at, source_revision, estimated, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,1,%s,%s,%s)",
                        (tenant_id, uuid.uuid4().bytes, provider_code, (provider_request_id or None) and provider_request_id[:100], ref, run_uuid.bytes,
                         request_uuid.bytes, agent[:255], item.model[:100], item.iteration_type[:32], at, item.estimated, SYSTEM, SYSTEM))
            event_id = cur.lastrowid
            rates = prices_for(item.model, item.prompt_tokens, book)
            long = MODELS.get(item.model) and MODELS[item.model].long_threshold and item.prompt_tokens > MODELS[item.model].long_threshold
            for cat, units in item.units().items():
                if units <= 0:
                    continue
                cur.execute("INSERT INTO usage_component (tenant_id, event_id, category, units, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                            (tenant_id, event_id, cat, units, SYSTEM, SYSTEM))
                comp = cur.lastrowid
                amount = money(Decimal(units) * rates.by_category()[cat] / MILLION)
                total += amount
                pc = _price_component(cur, tenant_id, pv_id, ref, cat + ("#LONG" if long else ""))
                if pc is None:
                    continue           # a model the price book does not know: costed at the dearest list price, not rated
                cur.execute("INSERT INTO rated_charge (tenant_id, run_id, component_id, price_component_id, amount, currency_code, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,'USD',%s,%s)", (tenant_id, run_id, comp, pc, amount, SYSTEM, SYSTEM))
                charge = cur.lastrowid
                cur.execute("INSERT INTO charge_commitment (tenant_id, component_id, charge_id, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                            (tenant_id, comp, charge, SYSTEM, SYSTEM))
                cur.execute("INSERT INTO cost_allocation (tenant_id, charge_id, scope_id, amount, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                            (tenant_id, charge, agent_scope, amount, SYSTEM, SYSTEM))
                for _code, per in periods:
                    cur.execute("INSERT INTO budget_charge (tenant_id, period_id, charge_id, reservation_id, amount, created_by, updated_by) "
                                "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, per["id"], charge, by_period.get(per["id"]), amount, SYSTEM, SYSTEM))
            tokens_in += item.prompt_tokens
            tokens_out += item.output_tokens
            cache_read += item.cache_read
        total = money(total)
        cur.execute("UPDATE budget_reservation SET settled_amount=%s, row_version=row_version+1 WHERE tenant_id=%s AND request_uuid=%s AND status='SETTLED'",
                    (total, tenant_id, request_uuid.bytes))
        for code, per in periods:
            cur.execute("UPDATE budget_period SET committed_amount=committed_amount+%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (total, SYSTEM, tenant_id, per["id"]))
            used = Decimal(per["committed_amount"]) + total
            cur.execute("SELECT threshold_pct FROM budget_threshold WHERE tenant_id=%s AND policy_id=%s AND lifecycle_status='ACTIVE' ORDER BY threshold_pct",
                        (tenant_id, per["policy_id"]))
            for th in cur.fetchall():
                if per["effective_limit"] > 0 and used * 100 >= Decimal(th["threshold_pct"]) * per["effective_limit"]:
                    _alert(cur, tenant_id, per, Decimal(th["threshold_pct"]), used, code, actor, corr)
        bucket = at.replace(minute=0, second=0, microsecond=0)
        for _code, sid in scopes:
            cur.execute("INSERT INTO cost_metric (tenant_id, scope_id, bucket_start, currency_code, amount, input_tokens, output_tokens, cache_read_tokens, "
                        "request_count, created_by, updated_by) VALUES (%s,%s,%s,'USD',%s,%s,%s,%s,1,%s,%s) ON DUPLICATE KEY UPDATE "
                        "amount=amount+VALUES(amount), input_tokens=input_tokens+VALUES(input_tokens), output_tokens=output_tokens+VALUES(output_tokens), "
                        "cache_read_tokens=cache_read_tokens+VALUES(cache_read_tokens), request_count=request_count+1, row_version=row_version+1",
                        (tenant_id, sid, bucket, total, tokens_in, tokens_out, cache_read, SYSTEM, SYSTEM))
        return total


def _rating_run(cur, tenant_id: str, at: datetime) -> tuple[int, int]:
    """One online rating run per tenant, day and price version (its uuid is derived, so concurrent calls share it)."""
    cur.execute("SELECT pv.id FROM price_version pv JOIN price_book b ON b.tenant_id=pv.tenant_id AND b.id=pv.book_id "
                "WHERE pv.tenant_id=%s AND b.book_code=%s AND pv.starts_at<=%s AND (pv.ends_at IS NULL OR pv.ends_at>%s) ORDER BY pv.version DESC LIMIT 1",
                (tenant_id, BOOK, at, at))
    pv = cur.fetchone()["id"]
    run = uuid.uuid5(uuid.NAMESPACE_URL, f"llm-gateway:rating:{tenant_id}:{at.date().isoformat()}:{pv}")
    cur.execute("INSERT IGNORE INTO rating_run (tenant_id, run_uuid, price_version_id, status, created_by, updated_by) VALUES (%s,%s,%s,'ONLINE',%s,%s)",
                (tenant_id, run.bytes, pv, SYSTEM, SYSTEM))
    cur.execute("SELECT id FROM rating_run WHERE tenant_id=%s AND run_uuid=%s", (tenant_id, run.bytes))
    return cur.fetchone()["id"], pv


def _price_component(cur, tenant_id: str, pv_id: int, ref: int, cat: str) -> int | None:
    cur.execute("SELECT id FROM price_component WHERE tenant_id=%s AND version_id=%s AND model_version_ref=%s AND usage_category=%s",
                (tenant_id, pv_id, ref, cat))
    r = cur.fetchone()
    return r["id"] if r else None


def _alert(cur, tenant_id: str, per: dict, pct: Decimal, observed: Decimal, scope: str, actor: dict, corr: str, refused: Refusal | None = None) -> None:
    """One alert per period and threshold (uq_period_threshold): the first crossing raises it, later ones are quiet."""
    cur.execute("SELECT id, threshold_pct, action_code FROM budget_threshold WHERE tenant_id=%s AND policy_id=%s AND threshold_pct=%s",
                (tenant_id, per["policy_id"], pct))
    th = cur.fetchone()
    if th is None:
        return
    cur.execute("SELECT 1 FROM budget_alert WHERE tenant_id=%s AND period_id=%s AND threshold_id=%s", (tenant_id, per["id"], th["id"]))
    if cur.fetchone():
        return
    ev = uuid.uuid4()
    cur.execute("INSERT INTO budget_alert (tenant_id, period_id, threshold_id, event_uuid, observed_amount, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, per["id"], th["id"], ev.bytes, money(observed), SYSTEM, SYSTEM))
    aid = cur.lastrowid
    block = th["action_code"] == "BLOCK"
    payload = {"key": scope, "scope": scope, "period": per["kind"], "periodStart": per["starts_at"].isoformat(), "thresholdPct": str(pct),
               "action": th["action_code"], "limit": str(per["effective_limit"]), "observed": str(money(observed)),
               "refusedCall": refused.message() if refused else None}
    add_event(cur, tenant_id=tenant_id, aggregate_type="BudgetPeriod", aggregate_id=per["id"], aggregate_version=aid,
              event_type="BudgetExhausted" if block else "BudgetThresholdReached", actor=actor, correlation_id=corr, payload=payload,
              audit={"category": "AI", "action": "BUDGET_EXHAUSTED" if block else "BUDGET_THRESHOLD_REACHED", "resourceType": "BudgetPeriod",
                     "outcome": "DENIED" if refused else "SUCCESS", "severity": "WARNING" if block else "INFO",
                     "reasonCode": "BUDGET_EXHAUSTED" if block else None, "metadata": {k: v for k, v in payload.items() if v is not None}})


# --------------------------------------------------------------------------------------------------- governance
def set_limits(db, tenant_id: str, kind: str, ref: str, limits: dict[str, Decimal], reason: str, budgets: Budgets, actor: dict, corr: str,
               tenant_code: str) -> dict:
    """New policy versions for the DAY and/or MONTH budget of a scope; the running periods follow at once."""
    by = actor.get("display") or actor.get("subject")
    out = {}
    with db.tx() as cur:
        if kind == "AGENT":
            sid = ensure_agent(cur, tenant_id, ref, budgets)
        else:
            cur.execute("SELECT id FROM billing_scope WHERE tenant_id=%s AND scope_code=%s", (tenant_id, scope_code("TENANT", tenant_code)))
            sid = cur.fetchone()["id"]
        for p, amount in limits.items():
            cur.execute("SELECT id, version, limit_amount FROM budget_policy WHERE tenant_id=%s AND scope_id=%s AND period_type=%s AND lifecycle_status='ACTIVE' "
                        "ORDER BY version DESC LIMIT 1 FOR UPDATE", (tenant_id, sid, p))
            old = cur.fetchone()
            if old and Decimal(old["limit_amount"]) == amount:
                continue
            cur.execute("SELECT MAX(version) AS v FROM budget_policy WHERE tenant_id=%s AND scope_id=%s AND period_type=%s", (tenant_id, sid, p))
            version = (cur.fetchone()["v"] or 0) + 1
            cur.execute("UPDATE budget_policy SET lifecycle_status='ARCHIVED', row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND scope_id=%s "
                        "AND period_type=%s AND lifecycle_status='ACTIVE'", (by, tenant_id, sid, p))
            cur.execute("INSERT INTO budget_policy (tenant_id, scope_id, period_type, version, currency_code, limit_amount, hard_limit, change_reason, "
                        "created_by, updated_by) VALUES (%s,%s,%s,%s,'USD',%s,TRUE,%s,%s,%s)", (tenant_id, sid, p, version, amount, reason[:500], by, by))
            pol = cur.lastrowid
            _thresholds(cur, tenant_id, pol, budgets.alert_pct)
            open_period(cur, tenant_id, sid, p, now_utc())
            out[p] = {"version": version, "limit": str(amount), "previous": str(old["limit_amount"]) if old else None}
            cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                        "VALUES (%s,'BudgetPolicy',%s,'UPDATE',%s,%s,%s)",
                        (tenant_id, pol, by[:255], corr[:64], json.dumps({"scope": scope_code(kind, ref), "period": p, **out[p], "reason": reason})))
            add_event(cur, tenant_id=tenant_id, aggregate_type="BudgetPolicy", aggregate_id=pol, aggregate_version=version, event_type="BudgetChanged",
                      actor=actor, correlation_id=corr,
                      payload={"key": scope_code(kind, ref), "scope": scope_code(kind, ref), "period": p, **out[p], "reason": reason},
                      audit={"category": "AI", "action": "BUDGET_CHANGED", "resourceType": "BudgetPolicy",
                             "metadata": {"scope": scope_code(kind, ref), "period": p, **out[p]}})
    if not out:
        raise BudgetError(409, "NO_CHANGE", "The budget already has these limits")
    return out


def add_override(db, tenant_id: str, kind: str, ref: str, period: str, extra: Decimal, hours: int, reason: str, budgets: Budgets,
                 actor: dict, corr: str, tenant_code: str) -> dict:
    """Extra money for the running period only, until it expires (or the period ends)."""
    by = actor.get("display") or actor.get("subject")
    with db.tx() as cur:
        if kind == "AGENT":
            sid = ensure_agent(cur, tenant_id, ref, budgets)
        else:
            cur.execute("SELECT id FROM billing_scope WHERE tenant_id=%s AND scope_code=%s", (tenant_id, scope_code("TENANT", tenant_code)))
            sid = cur.fetchone()["id"]
        per = open_period(cur, tenant_id, sid, period, now_utc())
        expires = min(now_utc() + timedelta(hours=hours), per["ends_at"])
        cur.execute("INSERT INTO budget_override (tenant_id, period_id, approver, extra_amount, expires_at, reason, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, per["id"], by[:255], extra, expires, reason[:500], by, by))
        oid = cur.lastrowid
        payload = {"key": scope_code(kind, ref), "scope": scope_code(kind, ref), "period": period, "extra": str(extra),
                   "expiresAt": expires.isoformat(), "reason": reason}
        add_event(cur, tenant_id=tenant_id, aggregate_type="BudgetOverride", aggregate_id=oid, aggregate_version=1, event_type="BudgetOverrideGranted",
                  actor=actor, correlation_id=corr, payload=payload,
                  audit={"category": "AI", "action": "BUDGET_OVERRIDE_GRANTED", "resourceType": "BudgetOverride", "metadata": payload})
        return {"overrideId": oid, **payload, "effectiveLimit": str(per["effective_limit"] + extra)}
