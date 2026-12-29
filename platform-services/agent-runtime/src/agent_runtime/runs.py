"""Runs: a task for an AI employee, from the person's request to the final answer.

Life of a run (agent_run.status):

  QUEUED  ->  RUNNING  ->  COMPLETED | FAILED | CANCELLED | TIMED_OUT
                 |  ^
                 v  |   (resumed when the decision / answer arrives)
     WAITING_APPROVAL | WAITING_COLLEAGUE

start()      writes the run, its scope, input, budget and the first timeline entry, and queues it (run_queue).
workers      threads that claim queued runs (FOR UPDATE SKIP LOCKED), take a lease with a new fence token, and execute the
             LangGraph graph (agent_runtime.graph) until it ends or interrupts. Each node renews the lease; a worker that
             lost its lease stops (another one has the run). A crashed worker's run is queued again by the sweeper and
             continues from its last checkpoint.
signals      what resumes a waiting run: the approval inbox's decision (agent_runtime.background), a colleague's run that
             ended, a cancel. They are stored (run_signal) and the run is queued; the worker resumes the graph with the
             signal that matches what the run waits for.
sweeper      re-queues runs whose worker died, times out runs past their deadline, expires approval waits.

Everything a run does is recorded as it happens: node executions, every Claude call (model_call, with llm-gateway's
request id) and tool call (tool_call), approval waits, the timeline the person watches (run_event), status history and
outbox events (scm.agent-runtime.events.v1 + the AI audit trail).
"""
from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import socket
import threading
import time
import uuid
from contextlib import contextmanager
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Any

import pymysql
from langgraph.errors import GraphRecursionError
from langgraph.types import Command

from .brain import Reply, Turn
from .catalog import PROPOSALS, TOOL_SERVER, WORKFLOW_CODE
from .checkpoint import MySqlSaver
from .config import Settings
from .db import Database
from .errors import ApiError, NotFound
from .graph import build_graph
from .identity import AgentIdentity, IdentityError, TokenSource
from .outbox import add_event, canonical, iso, now_utc
from .registry import Profile, Registry
from .tools import COLLEAGUE_TOOL, Caller, colleague_tool

log = logging.getLogger(__name__)
SYSTEM = "agent-runtime"
FINAL = ("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT")
WAITING = ("WAITING_APPROVAL", "WAITING_COLLEAGUE")
STATUSES = ("QUEUED", "RUNNING") + WAITING + FINAL
MAX_DEPTH = 2                     # a person's task -> colleague -> colleague's colleague, no deeper
TEXT_CAP = 20_000


class RunError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


class Cancelled(Exception):
    pass


class LeaseLost(Exception):
    pass


class TimedOut(Exception):
    pass


def _cap(v: Any, n: int = TEXT_CAP) -> Any:
    if isinstance(v, str) and len(v) > n:
        return v[:n] + f"... [{len(v) - n} more characters]"
    return v


def _hash(v: Any) -> bytes:
    return hashlib.sha256(canonical(v).encode()).digest()


def _u(b: Any) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b else None


def _parse_ts(v: Any) -> datetime | None:
    if not isinstance(v, str):
        return None
    try:
        dt = datetime.fromisoformat(v.replace("Z", "+00:00"))
    except ValueError:
        return None
    return dt.astimezone(timezone.utc).replace(tzinfo=None) if dt.tzinfo else dt


def add_run_event(cur, tenant_id: str, run_id: int, kind: str, title: str, detail: dict | None = None) -> int:
    """One timeline entry, in the caller's transaction. The run row is locked so sequence numbers never collide."""
    cur.execute("SELECT id FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (tenant_id, run_id))
    cur.execute("SELECT COALESCE(MAX(sequence_no),0)+1 AS n FROM run_event WHERE tenant_id=%s AND run_id=%s", (tenant_id, run_id))
    seq = cur.fetchone()["n"]
    d = {k: _cap(v) for k, v in (detail or {}).items()}
    cur.execute("INSERT INTO run_event (tenant_id, run_id, sequence_no, event_kind, title, detail, occurred_at) VALUES (%s,%s,%s,%s,%s,%s,%s)",
                (tenant_id, run_id, seq, kind, title[:300], json.dumps(d, default=str) if d else None, now_utc()))
    return seq


def result_link(ui_links: dict, target: str | None, ref: str | None) -> str | None:
    """Where a person sees what an approved proposal created (the inbox's resultRef names it)."""
    if not ref:
        return None
    if m := re.search(r"purchase order (\S+)", ref):
        return ui_links.get("purchase-order-service", "") + "/ui/orders/" + m.group(1)
    if m := re.search(r"adjustment request (\S+)", ref):
        return ui_links.get("inventory-service", "") + "/ui/adjustments/" + m.group(1)
    if m := re.search(r"\bcount ([A-Z0-9][A-Z0-9-]+)(?: \(|$)", ref):
        return ui_links.get("inventory-service", "") + "/ui/counts/" + m.group(1)
    if m := re.search(r"sales order (\S+)", ref):
        return ui_links.get("order-management-service", "") + "/ui/orders/" + m.group(1)
    return None


@dataclass
class Claim:
    run: dict
    fence: int
    attempt_no: int
    prior_status: str
    signals: list[dict] = field(default_factory=list)


# ====================================================================================================== the run's context
class RunContext:
    """What the graph's nodes use while one worker executes one run."""

    def __init__(self, rt: "Runtime", claim: Claim, profile: Profile, version: dict, worker: str):
        r = claim.run
        self.rt = rt
        self.s = rt.settings
        self.tenant_id: str = r["tenant_id"]
        self.run_id: int = r["id"]
        self.run_uuid = _u(r["run_uuid"])
        self.code: str = r["agent_code"]
        self.client_id: str = r["agent_client_id"]
        self.corr: str = r["correlation_id"]
        self.parent_run_id: int | None = r["parent_run_id"]
        self.started_at: datetime = r["started_at"]
        self.deadline: datetime = r["deadline_at"]
        self.fence = claim.fence
        self.worker = worker
        self.profile = profile
        self.version_no: int = version["version"]
        self.cfg: dict = version["configuration"]
        self.max_steps: int = version["max_steps"]
        self.tool_names = [t["name"] for t in self.cfg.get("tools") or []]
        self.tool_server = {t["name"]: t["server"] for t in self.cfg.get("tools") or []}
        self.colleagues = list(self.cfg.get("colleagues") or [])
        self.effort = self.cfg.get("effort") or rt.settings.effort
        self.max_tokens = int(self.cfg.get("maxTokens") or rt.settings.max_tokens)
        self.chain = rt.chain(self.tenant_id, self.run_id)          # agent codes from the person's task down to this run
        self._offer: list[dict] | None = None
        self._system: str | None = None
        self.consumed: list[int] = []

    # ------------------------------------------------------------------------------------------- plumbing
    def token(self) -> str:
        try:
            return self.rt.tokens.token(AgentIdentity(self.tenant_id, self.client_id, self.profile.secret_env))
        except IdentityError as e:
            raise RunError("AGENT_IDENTITY_" + e.code, str(e)) from e

    def caller(self) -> Caller:
        return Caller(self.token(), self.run_uuid, self.corr)

    def event(self, kind: str, title: str, detail: dict | None = None) -> None:
        with self.rt.orch.tx() as cur:
            add_run_event(cur, self.tenant_id, self.run_id, kind, title, detail)

    def check(self) -> None:
        """Before each node: still our lease (renewed), not cancelled, not past the deadline."""
        with self.rt.orch.tx() as cur:
            cur.execute("UPDATE run_lease SET expires_at=%s, updated_by=%s WHERE tenant_id=%s AND run_id=%s AND fence_token=%s",
                        (now_utc() + timedelta(seconds=self.s.lease_seconds), self.worker[:255], self.tenant_id, self.run_id, self.fence))
            if cur.rowcount == 0:
                cur.execute("SELECT 1 FROM run_lease WHERE tenant_id=%s AND run_id=%s AND fence_token=%s", (self.tenant_id, self.run_id, self.fence))
                if cur.fetchone() is None:
                    raise LeaseLost()
            cur.execute("SELECT 1 FROM run_signal WHERE tenant_id=%s AND run_id=%s AND signal_type='CANCEL' AND consumed_at IS NULL LIMIT 1",
                        (self.tenant_id, self.run_id))
            if cur.fetchone():
                raise Cancelled()
            cur.execute("SELECT deadline_at FROM agent_run WHERE tenant_id=%s AND id=%s", (self.tenant_id, self.run_id))
            self.deadline = cur.fetchone()["deadline_at"]
        if now_utc() > self.deadline:
            raise TimedOut()

    @contextmanager
    def node(self, code: str):
        """A node execution (and its attempt): the parent row of the model and tool calls made in it."""
        node_id = self.rt.node_ids(self.tenant_id)[code]
        now = now_utc()
        with self.rt.orch.tx() as cur:
            cur.execute("SELECT id FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (self.tenant_id, self.run_id))
            cur.execute("SELECT COALESCE(MAX(sequence_no),0)+1 AS n FROM node_execution WHERE tenant_id=%s AND run_id=%s", (self.tenant_id, self.run_id))
            seq = cur.fetchone()["n"]
            cur.execute("INSERT INTO node_execution (tenant_id, run_id, node_id, sequence_no, status, started_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,'RUNNING',%s,%s,%s)", (self.tenant_id, self.run_id, node_id, seq, now, SYSTEM, SYSTEM))
            ex = cur.lastrowid
            cur.execute("INSERT INTO node_attempt (tenant_id, execution_id, attempt_no, invocation_uuid, status, created_by, updated_by) "
                        "VALUES (%s,%s,1,%s,'RUNNING',%s,%s)", (self.tenant_id, ex, uuid.uuid4().bytes, SYSTEM, SYSTEM))
        status = "FAILED"
        try:
            yield ex
            status = "SUCCEEDED"
        finally:
            with self.rt.orch.tx() as cur:
                cur.execute("UPDATE node_execution SET status=%s, ended_at=%s, updated_by=%s WHERE tenant_id=%s AND id=%s",
                            (status, now_utc(), SYSTEM, self.tenant_id, ex))
                cur.execute("UPDATE node_attempt SET status=%s, updated_by=%s WHERE tenant_id=%s AND execution_id=%s",
                            (status, SYSTEM, self.tenant_id, ex))

    # ------------------------------------------------------------------------------------------- what Claude sees
    def system(self) -> str:
        if self._system is None:
            names = []
            for c in self.colleagues:
                p = self.rt.registry.profile(self.tenant_id, c)
                if p:
                    names.append(f"{p.code} ({p.name}, {p.title})")
            lines = [self.cfg.get("instructions", "").strip(), "", "Context:",
                     f"- Today is {self.started_at:%A %d %B %Y} (UTC). You work for the tenant {self.profile.tenant_code}.",
                     f"- You are {self.profile.name}, {self.profile.title}. Your identity is the Keycloak client {self.client_id}; every "
                     f"Claude call and tool call you make is recorded under run {self.run_uuid}."]
            if names:
                lines.append("- Colleagues you may ask with ask_colleague: " + ", ".join(names) + ".")
            if self.parent_run_id:
                lines.append("- This task is a question from a colleague (another AI employee), not from a person: answer it directly "
                             "and briefly with facts from your tools. Do not make proposals unless the question asks for one.")
            self._system = "\n".join(lines)
        return self._system

    def offer(self) -> list[dict]:
        """The tools offered to Claude: the version's tools as mcp-gateway lists them, plus ask_colleague."""
        if self._offer is None:
            servers = sorted({self.tool_server[n] for n in self.tool_names})
            try:
                defs = self.rt.tools.definitions(servers, self.caller(), cache_key=self.client_id) if servers else {}
            except RunError:
                raise
            except Exception as e:
                cause = e.exceptions[0] if isinstance(e, BaseExceptionGroup) and e.exceptions else e
                raise RunError("TOOLS_UNAVAILABLE", f"mcp-gateway did not list the tools: {type(cause).__name__}: {str(cause)[:300]}") from e
            offer = [{k: v for k, v in defs[n].items() if k != "server"} for n in self.tool_names if n in defs]
            missing = [n for n in self.tool_names if n not in defs]
            if missing:
                self.event("NOTE", "Some tools are not offered by mcp-gateway: " + ", ".join(missing), {"missing": missing})
            mates = self.askable()
            if mates:
                offer.append(colleague_tool(mates))
            self._offer = offer
        return self._offer

    def askable(self) -> list[dict]:
        if len(self.chain) > MAX_DEPTH:
            return []
        out = []
        for c in self.colleagues:
            if c in self.chain:
                continue
            p = self.rt.registry.profile(self.tenant_id, c)
            if p and p.active:
                out.append({"code": p.code, "name": p.name, "title": p.title, "purpose": p.purpose})
        return out

    # ------------------------------------------------------------------------------------------- nodes
    def think(self, state: dict) -> dict:
        self.check()
        steps = int(state.get("steps") or 0)
        if steps >= self.max_steps:
            return {"error": {"code": "STEP_LIMIT", "message": f"Stopped after {steps} steps: the limit of this AI employee's version."}}
        offer = self.offer()
        with self.node("think") as ex:
            started = now_utc()
            reply = self.rt.brain.think(Turn(self.token(), self.run_uuid, self.corr, self.version_no, self.system(), list(state.get("messages") or []),
                                             offer, self.effort, self.max_tokens))
            self._record_model_call(ex, reply, started, steps + 1)
        if not reply.ok:
            what = {"BUDGET_EXHAUSTED": "llm-gateway refused the call: the budget is used up",
                    "LLM_GATEWAY_UNREACHABLE": "llm-gateway is not reachable"}.get(reply.error_code or "", "The Claude call failed")
            self.event("ERROR", f"{what} ({reply.error_code})", {"code": reply.error_code, "message": reply.error_message,
                                                                 "httpStatus": reply.http_status, "llmRequestId": reply.llm_request_id})
            return {"error": {"code": reply.error_code or "LLM_ERROR", "message": f"{what}: {reply.error_message}"}, "steps": steps + 1}
        for b in reply.content:
            if b.get("type") == "thinking" and (b.get("thinking") or "").strip():
                self.event("THINKING", "Claude's reasoning (summary)", {"text": b["thinking"]})
        texts = [b.get("text", "") for b in reply.content if b.get("type") == "text" and (b.get("text") or "").strip()]
        uses = [b for b in reply.content if b.get("type") == "tool_use"]
        if texts and uses:
            self.event("MESSAGE", "Claude says", {"text": "\n\n".join(texts)})
        msg = {"role": "assistant", "content": reply.content}
        if reply.stop_reason == "tool_use" and uses:
            return {"messages": [msg], "pending": uses, "results": [], "steps": steps + 1}
        if reply.stop_reason == "refusal":
            self.event("ERROR", "Claude declined the task", {"code": "REFUSED", "details": reply.stop_details})
            return {"messages": [msg], "error": {"code": "REFUSED", "message": "Claude declined this task (a safety classifier stopped it)."},
                    "steps": steps + 1}
        text = "\n\n".join(texts).strip() or "(Claude gave no text answer.)"
        if reply.stop_reason == "max_tokens":
            text += "\n\n(The answer was cut off at the length limit of this AI employee.)"
        return {"messages": [msg], "final": text, "pending": [], "steps": steps + 1}

    def act(self, state: dict) -> dict:
        self.check()
        pending = list(state.get("pending") or [])
        results = list(state.get("results") or [])
        while pending:
            block = pending.pop(0)
            name, args, tid = block.get("name"), block.get("input") or {}, block.get("id")
            if name == COLLEAGUE_TOOL:
                kind, value = self._ask_colleague(block)
                if kind == "wait":
                    return {"pending": pending, "results": results, "waiting": value}
                results.append(value)
                continue
            if name not in self.tool_server:
                self.event("TOOL_RESULT", f"{name}: not one of this employee's tools", {"tool": name, "isError": True})
                results.append({"type": "tool_result", "tool_use_id": tid, "is_error": True,
                                "content": f"{name} is not one of your tools. Use only the tools you were given."})
                continue
            server = self.tool_server[name]
            with self.node("act") as ex:
                self.event("TOOL_CALL", f"{name} on /mcp/{server}", {"server": server, "tool": name, "input": args, "toolUseId": tid})
                started = now_utc()
                out = self.rt.tools.call(server, name, args, self.caller())
                proposal = None
                if name in PROPOSALS and not out.is_error and isinstance(out.structured, dict) and out.structured.get("proposalId") \
                        and out.structured.get("status") == "PENDING_APPROVAL":
                    proposal = out.structured
                tool_call_id = self._record_tool_call(ex, block, server, out, started, proposal)
                self.event("TOOL_RESULT", f"{name}: " + (f"refused or failed ({out.error_code})" if out.is_error else "answered"),
                           {"server": server, "tool": name, "isError": out.is_error, "errorCode": out.error_code,
                            "text": _cap(out.text, 6000), "latencyMs": out.latency_ms})
                if proposal:
                    return {"pending": pending, "results": results, "waiting": self._open_wait(ex, tool_call_id, block, proposal)}
            results.append({"type": "tool_result", "tool_use_id": tid, "content": out.text or "(empty result)", "is_error": out.is_error})
        return {"pending": [], "results": [], "waiting": None, "messages": [{"role": "user", "content": results}]}

    def resolved(self, state: dict, waiting: dict, outcome: Any) -> dict:
        """The wait is over: what happened becomes the tool's result."""
        o = outcome if isinstance(outcome, dict) else {"decision": str(outcome)}
        if waiting.get("kind") == "approval":
            content = json.dumps({"proposalId": waiting.get("proposalId"), "summary": waiting.get("summary"),
                                  "targetService": waiting.get("targetService"), "decision": o.get("decision"),
                                  "decidedBy": o.get("by"), "note": o.get("note"), "result": o.get("resultRef"),
                                  "explanation": {"EXECUTED": "A person approved it and it was carried out in the target service.",
                                                  "REJECTED": "A person rejected it. Nothing changed.",
                                                  "EXPIRED": "Nobody decided in time. Nothing changed.",
                                                  "CANCELLED": "It was cancelled or withdrawn. Nothing changed.",
                                                  "WITHDRAWN": "It was withdrawn. Nothing changed."}.get(o.get("decision"), "")})
            is_error = False
        else:
            if o.get("status") == "COMPLETED":
                content = f"{waiting.get('colleagueName') or waiting.get('colleague')} answered:\n{o.get('answer') or ''}"
                is_error = False
            else:
                content = (f"{waiting.get('colleagueName') or waiting.get('colleague')} could not answer "
                           f"({o.get('status')}): {o.get('answer') or o.get('error') or ''}")
                is_error = True
        results = list(state.get("results") or []) + [{"type": "tool_result", "tool_use_id": waiting.get("toolUseId"),
                                                       "content": content, "is_error": is_error}]
        return {"results": results, "waiting": None}

    # ------------------------------------------------------------------------------------------- the pieces
    def _record_model_call(self, ex: int, reply: Reply, started: datetime, steps: int) -> None:
        with self.rt.orch.tx() as cur:
            cur.execute("INSERT INTO model_call (tenant_id, execution_id, request_uuid, status, llm_request_id, model, stop_reason, input_tokens, "
                        "output_tokens, http_status, error_code, started_at, ended_at, latency_ms, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (self.tenant_id, ex, uuid.uuid4().bytes, "SUCCEEDED" if reply.ok else "FAILED", reply.llm_request_id,
                         reply.model or reply.routed_model, reply.stop_reason, reply.input_tokens, reply.output_tokens, reply.http_status,
                         reply.error_code, started, now_utc(), reply.latency_ms, SYSTEM, SYSTEM))
            cur.execute("UPDATE agent_run SET input_tokens=input_tokens+%s, output_tokens=output_tokens+%s, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (reply.input_tokens, reply.output_tokens, SYSTEM, self.tenant_id, self.run_id))
            cur.execute("UPDATE run_budget SET steps_used=LEAST(max_steps, %s), updated_by=%s WHERE tenant_id=%s AND run_id=%s",
                        (steps, SYSTEM, self.tenant_id, self.run_id))
            if reply.ok:
                add_run_event(cur, self.tenant_id, self.run_id, "MODEL_CALL",
                              f"Claude ({reply.model}) via llm-gateway: {reply.input_tokens:,} tokens in, {reply.output_tokens:,} out",
                              {"model": reply.model, "routedModel": reply.routed_model, "stopReason": reply.stop_reason,
                               "inputTokens": reply.input_tokens, "outputTokens": reply.output_tokens, "latencyMs": reply.latency_ms,
                               "llmRequestId": reply.llm_request_id, "step": steps})

    def _record_tool_call(self, ex: int, block: dict, server: str, out, started: datetime, proposal: dict | None) -> int:
        with self.rt.orch.tx() as cur:
            cur.execute("INSERT INTO tool_call (tenant_id, execution_id, invocation_uuid, action_hash, status, mcp_server, tool_name, tool_use_id, "
                        "is_error, proposal_uuid, started_at, ended_at, latency_ms, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (self.tenant_id, ex, uuid.uuid4().bytes, _hash({"tool": block.get("name"), "input": block.get("input")}),
                         "PROPOSED" if proposal else ("FAILED" if out.is_error else "SUCCEEDED"), server, block.get("name"),
                         str(block.get("id"))[:64], out.is_error, uuid.UUID(proposal["proposalId"]).bytes if proposal else None,
                         started, now_utc(), out.latency_ms, SYSTEM, SYSTEM))
            return cur.lastrowid

    def _open_wait(self, ex: int, tool_call_id: int, block: dict, receipt: dict) -> dict:
        expires = _parse_ts(receipt.get("expiresAt")) or now_utc() + timedelta(hours=24)
        approval = receipt.get("approvalId")
        inbox = self.s.ui_links.get("approval-inbox", "") + (f"/ui/requests/{approval}" if approval else "/ui/inbox")
        with self.rt.orch.tx() as cur:
            cur.execute("INSERT INTO approval_wait (tenant_id, execution_id, approval_uuid, action_hash, expires_at, status, proposal_uuid, "
                        "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,'WAITING',%s,%s,%s)",
                        (self.tenant_id, ex, uuid.UUID(approval).bytes if approval else uuid.uuid4().bytes,
                         bytes.fromhex(receipt["actionHash"]) if receipt.get("actionHash") else _hash(block.get("input")),
                         expires, uuid.UUID(receipt["proposalId"]).bytes, SYSTEM, SYSTEM))
            add_run_event(cur, self.tenant_id, self.run_id, "PROPOSAL", "Proposal recorded: " + str(receipt.get("summary") or "")[:200],
                          {"proposalId": receipt.get("proposalId"), "approvalId": approval, "summary": receipt.get("summary"),
                           "targetService": receipt.get("targetService"), "commandType": receipt.get("commandType"),
                           "expiresAt": receipt.get("expiresAt"), "inboxUrl": inbox, "note": receipt.get("note")})
        return {"kind": "approval", "toolUseId": block.get("id"), "tool": block.get("name"), "proposalId": receipt.get("proposalId"),
                "approvalId": approval, "summary": receipt.get("summary"), "targetService": receipt.get("targetService"),
                "expiresAt": iso(expires), "inboxUrl": inbox, "toolCallId": tool_call_id}

    def _ask_colleague(self, block: dict) -> tuple[str, Any]:
        args = block.get("input") or {}
        tid = block.get("id")
        code, question = str(args.get("colleague") or ""), str(args.get("question") or "").strip()

        def refuse(why: str):
            self.event("TOOL_RESULT", f"ask_colleague refused: {why}", {"tool": COLLEAGUE_TOOL, "isError": True, "text": why})
            return "result", {"type": "tool_result", "tool_use_id": tid, "is_error": True, "content": why}

        if code not in {m["code"] for m in self.askable()}:
            return refuse(f"'{code}' is not a colleague you can ask now (unknown, paused, already in this chain of questions, or too deep).")
        if not 5 <= len(question) <= 2000:
            return refuse("The question must be 5 to 2000 characters.")
        child = self.rt.start(self.tenant_id, code, question, {"type": "AI_AGENT", "subject": self.client_id, "clientId": self.client_id,
                                                               "issuer": self.s.issuer}, by=self.client_id, trigger="COLLEAGUE", parent=self)
        name = f"{child['agent']['name']} ({child['agent']['title']})"
        self.event("COLLEAGUE_ASK", f"Asked {name}", {"colleague": code, "colleagueName": name, "question": question, "childRunId": child["runId"]})
        return "wait", {"kind": "colleague", "toolUseId": tid, "colleague": code, "colleagueName": name, "childRunId": child["runId"],
                        "question": question}


# ====================================================================================================== the runtime
class Runtime:
    def __init__(self, settings: Settings, orch: Database, registry: Registry, tokens: TokenSource, tools, brain):
        self.settings = settings
        self.orch = orch
        self.registry = registry
        self.tokens = tokens
        self.tools = tools
        self.brain = brain
        self.saver = MySqlSaver(orch, on_put=self._index_checkpoint)
        self.graph = build_graph(self).compile(checkpointer=self.saver)
        self._contexts: dict[str, RunContext] = {}
        self._nodes: dict[str, dict[str, int]] = {}
        self._workflows: dict[str, int] = {}
        self._lock = threading.Lock()
        self._wake = threading.Event()
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []
        self.worker_prefix = f"{socket.gethostname()}:{os.getpid()}"
        self.processed = 0
        self.last_error: str | None = None

    def context(self, config) -> RunContext:
        return self._contexts[config["configurable"]["thread_id"]]

    # ------------------------------------------------------------------------------------------- lookups
    def workflow_version(self, tenant_id: str) -> int:
        with self._lock:
            if tenant_id in self._workflows:
                return self._workflows[tenant_id]
        r = self.orch.one("SELECT v.id FROM workflow_version v JOIN workflow_definition d ON d.tenant_id=v.tenant_id AND d.id=v.workflow_id "
                          "WHERE v.tenant_id=%s AND d.workflow_code=%s ORDER BY v.version DESC LIMIT 1", (tenant_id, WORKFLOW_CODE))
        if r is None:
            raise ApiError(409, "TENANT_NOT_PROVISIONED", "The agent workflow of this tenant is not provisioned yet")
        with self._lock:
            self._workflows[tenant_id] = r["id"]
        return r["id"]

    def node_ids(self, tenant_id: str) -> dict[str, int]:
        with self._lock:
            if tenant_id in self._nodes:
                return self._nodes[tenant_id]
        rows = self.orch.all("SELECT node_code, id FROM workflow_node WHERE tenant_id=%s AND version_id=%s",
                             (tenant_id, self.workflow_version(tenant_id)))
        ids = {r["node_code"]: r["id"] for r in rows}
        with self._lock:
            self._nodes[tenant_id] = ids
        return ids

    def chain(self, tenant_id: str, run_id: int) -> list[str]:
        """Agent codes from this run up to the person's task (this run first)."""
        out, rid = [], run_id
        while rid and len(out) < 10:
            r = self.orch.one("SELECT agent_code, parent_run_id FROM agent_run WHERE tenant_id=%s AND id=%s", (tenant_id, rid))
            if r is None:
                break
            out.append(r["agent_code"])
            rid = r["parent_run_id"]
        return out

    def _index_checkpoint(self, cur, config, checkpoint_id: str, content_hash: bytes) -> None:
        ctx = self._contexts.get(str(config["configurable"]["thread_id"]))
        if ctx is None:
            return
        cur.execute("SELECT COALESCE(MAX(sequence_no),0)+1 AS n FROM run_checkpoint WHERE tenant_id=%s AND run_id=%s", (ctx.tenant_id, ctx.run_id))
        seq = cur.fetchone()["n"]
        cur.execute("INSERT INTO run_checkpoint (tenant_id, run_id, sequence_no, state_ref, content_hash, fence_token, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (ctx.tenant_id, ctx.run_id, seq, f"graph_checkpoint:{checkpoint_id}", content_hash,
                                                         ctx.fence, SYSTEM, SYSTEM))

    # ------------------------------------------------------------------------------------------- events of a run
    def _run_event(self, cur, run: dict, event_type: str, actor: dict, payload: dict, outcome: str = "SUCCESS", severity: str = "INFO",
                   ai_extra: dict | None = None, reason: str | None = None) -> None:
        cur.execute("UPDATE agent_run SET row_version=row_version+1 WHERE tenant_id=%s AND id=%s", (run["tenant_id"], run["id"]))
        cur.execute("SELECT row_version, status, input_tokens, output_tokens FROM agent_run WHERE tenant_id=%s AND id=%s", (run["tenant_id"], run["id"]))
        r = cur.fetchone()
        run_uuid = _u(run["run_uuid"])
        body = {"action": "agent-run." + event_type.removeprefix("AgentRun").lower(), "key": run_uuid, "runId": run_uuid,
                "agentCode": run["agent_code"], "agentClientId": run["agent_client_id"], "status": r["status"], "taskTitle": run["task_title"],
                "parentRunId": payload.pop("parentRunId", None), **payload}
        ai = {"agentId": run["agent_client_id"][:128], "executionId": run_uuid, "approvalRequired": r["status"] == "WAITING_APPROVAL",
              "inputTokens": r["input_tokens"], "outputTokens": r["output_tokens"], **(ai_extra or {})}
        add_event(cur, tenant_id=run["tenant_id"], aggregate_type="AgentRun", aggregate_id=run["id"], aggregate_version=r["row_version"],
                  event_type=event_type, actor=actor, correlation_id=run["correlation_id"], payload=body,
                  audit={"category": "AI", "action": body["action"], "resourceType": "AgentRun", "outcome": outcome, "severity": severity,
                         "reasonCode": reason, "metadata": {"agentCode": run["agent_code"], "taskTitle": run["task_title"][:200],
                                                            "status": r["status"]}, "ai": ai})

    def _set_status(self, cur, run: dict, status: str, by: str = SYSTEM) -> None:
        cur.execute("UPDATE agent_run SET status=%s, updated_by=%s WHERE tenant_id=%s AND id=%s", (status, by[:255], run["tenant_id"], run["id"]))
        cur.execute("INSERT INTO run_history (tenant_id, run_id, status, occurred_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                    (run["tenant_id"], run["id"], status, now_utc(), by[:255], by[:255]))
        run["status"] = status

    # ------------------------------------------------------------------------------------------- start
    def start(self, tenant_id: str, code: str, task: str, actor: dict, by: str, trigger: str = "PERSON",
              parent: RunContext | None = None, corr: str | None = None, scopes: list[tuple[str, str]] | None = None,
              note: str | None = None, key: str | None = None) -> dict:
        """`key` (Idempotency-Key): the same key of the same caller returns the run it started before, so a caller that lost the
        answer can ask again without a second run (and a second bill)."""
        p = self.registry.require(tenant_id, code)
        if key and (before := self._started_before(tenant_id, by, code, key, task)):
            return before
        if not p.active:
            raise ApiError(409, "AGENT_PAUSED", f"{p.name} ({p.title}) is paused by AI governance and takes no new tasks")
        task = (task or "").strip()
        if not 5 <= len(task) <= 4000:
            raise ApiError(400, "VALIDATION_FAILED", "The task must be 5 to 4000 characters", [{"field": "task", "message": "5 to 4000 characters"}])
        wf = self.workflow_version(tenant_id)
        self.node_ids(tenant_id)
        run_uuid = uuid.uuid4()
        now = now_utc()
        corr = (parent.corr if parent else corr) or str(run_uuid)
        title = task.splitlines()[0][:200]
        with self.orch.tx() as cur:
            cur.execute("INSERT INTO agent_run (tenant_id, version_id, run_uuid, agent_version_ref, initiator_subject, identity_ref, agent_code, "
                        "agent_client_id, task_title, parent_run_id, trigger_type, status, started_at, deadline_at, correlation_id, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'QUEUED',%s,%s,%s,%s,%s)",
                        (tenant_id, wf, run_uuid.bytes, p.version_id, by[:255], p.identity_id, p.code, p.client_id, title,
                         parent.run_id if parent else None, trigger, now, now + timedelta(seconds=p.max_runtime_seconds), corr[:64], by[:255], by[:255]))
            run_id = cur.lastrowid
            if key:       # in the run's own transaction: two requests with one key cannot both get here
                try:
                    cur.execute("INSERT INTO idempotency_request (tenant_id, client_subject_hash, operation_code, request_key, request_hash, state, "
                                "response_status, response_resource_id, expires_at) VALUES (%s,%s,'start-run',%s,%s,'COMPLETED',202,%s,%s)",
                                (tenant_id, _hash(by), key, _hash({"agent": code, "task": task}), run_id, now + timedelta(days=30)))
                except pymysql.err.IntegrityError as e:
                    raise ApiError(409, "REQUEST_IN_PROGRESS", "Another request with this Idempotency-Key is being handled; ask again") from e
            for st, sr in (("TENANT", p.tenant_code), ("AGENT", p.code), ("INITIATOR", by[:100]), *(scopes or ())):
                cur.execute("INSERT INTO run_scope (tenant_id, run_id, scope_type, scope_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                            (tenant_id, run_id, st, sr, by[:255], by[:255]))
            cur.execute("INSERT INTO run_budget (tenant_id, run_id, budget_reservation_uuid, max_steps, steps_used, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,0,%s,%s)", (tenant_id, run_id, run_uuid.bytes, p.max_steps, SYSTEM, SYSTEM))
            cur.execute("INSERT INTO run_queue (tenant_id, run_id, available_at, priority, status, created_by, updated_by) VALUES (%s,%s,%s,%s,'QUEUED',%s,%s)",
                        (tenant_id, run_id, now, 7 if parent else 5, SYSTEM, SYSTEM))
            cur.execute("INSERT INTO run_history (tenant_id, run_id, status, occurred_at, created_by, updated_by) VALUES (%s,%s,'QUEUED',%s,%s,%s)",
                        (tenant_id, run_id, now, by[:255], by[:255]))
            who = parent.profile.display_name if parent else by
            seq = add_run_event(cur, tenant_id, run_id, "TASK", ("Question from " if parent else "Task from ") + who,
                                {"text": task, "by": by, "trigger": trigger, "parentRunId": parent.run_uuid if parent else None,
                                 **({"note": note} if note else {})})
            cur.execute("INSERT INTO run_input (tenant_id, run_id, input_hash, input_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                        (tenant_id, run_id, _hash(task), f"run_event:{seq}", SYSTEM, SYSTEM))
            cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s", (tenant_id, run_id))
            run = cur.fetchone()
            self._run_event(cur, run, "AgentRunQueued", actor, {"trigger": trigger, "parentRunId": parent.run_uuid if parent else None,
                                                                "agentVersion": p.version})
        self._wake.set()
        return {"runId": str(run_uuid), "status": "QUEUED", "agent": {"code": p.code, "name": p.name, "title": p.title}, "taskTitle": title}

    def _started_before(self, tenant_id: str, by: str, code: str, key: str, task) -> dict | None:
        r = self.orch.one("SELECT i.request_hash, r.run_uuid, r.status, r.task_title FROM idempotency_request i JOIN agent_run r ON r.tenant_id=i.tenant_id "
                          "AND r.id=i.response_resource_id WHERE i.tenant_id=%s AND i.client_subject_hash=%s AND i.operation_code='start-run' "
                          "AND i.request_key=%s", (tenant_id, _hash(by), key))
        if r is None:
            return None
        if bytes(r["request_hash"]) != _hash({"agent": code, "task": (task or "").strip()}):
            raise ApiError(409, "IDEMPOTENCY_KEY_REUSED", "This Idempotency-Key was used for another task")
        p = self.registry.require(tenant_id, code)
        return {"runId": _u(r["run_uuid"]), "status": r["status"], "agent": {"code": p.code, "name": p.name, "title": p.title},
                "taskTitle": r["task_title"], "replayed": True}

    # ------------------------------------------------------------------------------------------- signals and cancel
    def signal(self, cur, tenant_id: str, run_id: int, signal_type: str, payload: dict, ref: str | None = None) -> None:
        """Store a signal and queue the run (in the caller's transaction)."""
        now = now_utc()
        cur.execute("INSERT INTO run_signal (tenant_id, run_id, signal_uuid, signal_type, payload_ref, received_at, payload, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, run_id, uuid.uuid4().bytes, signal_type, ref, now,
                                                            json.dumps(payload, default=str), SYSTEM, SYSTEM))
        cur.execute("UPDATE run_queue SET status='QUEUED', available_at=%s, updated_by=%s WHERE tenant_id=%s AND run_id=%s AND status<>'CLAIMED'",
                    (now, SYSTEM, tenant_id, run_id))
        self._wake.set()

    def cancel(self, tenant_id: str, run_uuid: str, actor, reason: str, corr: str) -> dict:
        reason = (reason or "").strip() or "cancelled by " + actor.display
        try:
            ru = uuid.UUID(run_uuid)
        except ValueError:
            raise NotFound("No such run", "RUN_NOT_FOUND")
        with self.orch.tx() as cur:
            cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND run_uuid=%s FOR UPDATE", (tenant_id, ru.bytes))
            run = cur.fetchone()
            if run is None:
                raise NotFound("No such run", "RUN_NOT_FOUND")
            if run["status"] in FINAL:
                raise ApiError(409, "RUN_FINISHED", f"The run already ended ({run['status']})")
            cur.execute("INSERT INTO run_cancel (tenant_id, run_id, request_uuid, requested_by, reason, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s)",
                        (tenant_id, run["id"], uuid.uuid4().bytes, actor.display[:255], reason[:1000], actor.display[:255], actor.display[:255]))
            add_run_event(cur, tenant_id, run["id"], "STATUS", f"Cancel requested by {actor.display}", {"reason": reason})
            self.signal(cur, tenant_id, run["id"], "CANCEL", {"by": actor.display, "reason": reason})
            running = run["status"] == "RUNNING"
        if not running:
            self._finish(run, "CANCELLED", None, {"code": "CANCELLED", "message": reason}, actor.info(), actor.display)
        return self.summary(tenant_id, run_uuid)

    def summary(self, tenant_id: str, run_uuid: str) -> dict:
        r = self.orch.one("SELECT run_uuid, status, agent_code, task_title, summary, error_code FROM agent_run WHERE tenant_id=%s AND run_uuid=%s",
                          (tenant_id, uuid.UUID(run_uuid).bytes))
        if r is None:
            raise NotFound("No such run", "RUN_NOT_FOUND")
        return {"runId": _u(r["run_uuid"]), "status": r["status"], "agentCode": r["agent_code"], "taskTitle": r["task_title"],
                "summary": r["summary"], "errorCode": r["error_code"]}

    # ------------------------------------------------------------------------------------------- workers
    def start_workers(self) -> None:
        for i in range(max(1, self.settings.workers)):
            t = threading.Thread(target=self._work, args=(f"{self.worker_prefix}:w{i + 1}",), name=f"agent-worker-{i + 1}", daemon=True)
            t.start()
            self._threads.append(t)

    def stop_workers(self) -> None:
        self._stop.set()
        self._wake.set()
        for t in self._threads:
            t.join(timeout=15)

    def _work(self, worker: str) -> None:
        while not self._stop.is_set():
            try:
                busy = self.work_once(worker)
                self.last_error = None
            except Exception as e:  # a worker never dies; the run it held is re-queued by the sweeper
                busy = False
                self.last_error = f"{type(e).__name__}: {e}"[:300]
                log.exception("Worker %s failed", worker)
            if not busy:
                self._wake.wait(1.0)
                self._wake.clear()

    def work_once(self, worker: str) -> bool:
        claim = self._claim(worker)
        if claim is None:
            return False
        self._execute(claim, worker)
        self.processed += 1
        return True

    def _claim(self, worker: str) -> Claim | None:
        now = now_utc()
        with self.orch.tx() as cur:
            cur.execute("SELECT id, tenant_id, run_id FROM run_queue WHERE status='QUEUED' AND available_at<=%s ORDER BY priority DESC, available_at, id "
                        "LIMIT 5 FOR UPDATE SKIP LOCKED", (now,))
            for q in list(cur.fetchall()):
                cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (q["tenant_id"], q["run_id"]))
                run = cur.fetchone()
                if run is None or run["status"] in FINAL:
                    cur.execute("UPDATE run_queue SET status='DONE', updated_by=%s WHERE id=%s", (SYSTEM, q["id"]))
                    continue
                p = self.registry.profile(run["tenant_id"], run["agent_code"])
                if p is None:
                    cur.execute("UPDATE run_queue SET available_at=%s WHERE id=%s", (now + timedelta(seconds=30), q["id"]))
                    continue
                if not p.active and run["status"] == "QUEUED":
                    cur.execute("UPDATE run_queue SET available_at=%s WHERE id=%s", (now + timedelta(seconds=10), q["id"]))
                    continue
                cur.execute("SELECT COUNT(*) AS n FROM agent_run WHERE tenant_id=%s AND agent_code=%s AND status='RUNNING' AND id<>%s",
                            (run["tenant_id"], run["agent_code"], run["id"]))
                if cur.fetchone()["n"] >= p.max_parallel_runs:
                    cur.execute("UPDATE run_queue SET available_at=%s WHERE id=%s", (now + timedelta(seconds=3), q["id"]))
                    continue
                cur.execute("INSERT INTO run_lease (tenant_id, run_id, worker_code, fence_token, expires_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,1,%s,%s,%s) ON DUPLICATE KEY UPDATE fence_token=fence_token+1, worker_code=VALUES(worker_code), "
                            "expires_at=VALUES(expires_at), updated_by=VALUES(updated_by)",
                            (run["tenant_id"], run["id"], worker[:100], now + timedelta(seconds=self.settings.lease_seconds), SYSTEM, SYSTEM))
                cur.execute("SELECT fence_token FROM run_lease WHERE tenant_id=%s AND run_id=%s", (run["tenant_id"], run["id"]))
                fence = cur.fetchone()["fence_token"]
                cur.execute("SELECT COALESCE(MAX(attempt_no),0)+1 AS n FROM run_attempt WHERE tenant_id=%s AND run_id=%s", (run["tenant_id"], run["id"]))
                attempt = cur.fetchone()["n"]
                cur.execute("UPDATE run_attempt SET status='ABANDONED', ended_at=%s WHERE tenant_id=%s AND run_id=%s AND ended_at IS NULL",
                            (now, run["tenant_id"], run["id"]))
                cur.execute("INSERT INTO run_attempt (tenant_id, run_id, attempt_no, fence_token, started_at, status, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,'RUNNING',%s,%s)", (run["tenant_id"], run["id"], attempt, fence, now, SYSTEM, SYSTEM))
                cur.execute("UPDATE run_queue SET status='CLAIMED', updated_by=%s WHERE id=%s", (worker[:255], q["id"]))
                cur.execute("SELECT * FROM run_signal WHERE tenant_id=%s AND run_id=%s AND consumed_at IS NULL ORDER BY id", (run["tenant_id"], run["id"]))
                signals = list(cur.fetchall())
                for s in signals:
                    s["payload"] = json.loads(s["payload"]) if isinstance(s["payload"], (str, bytes)) else (s["payload"] or {})
                return Claim(dict(run), fence, attempt, run["status"], signals)
        return None

    def _execute(self, claim: Claim, worker: str) -> None:
        run = claim.run
        tenant_id = run["tenant_id"]
        run_uuid = _u(run["run_uuid"])
        if any(s["signal_type"] == "CANCEL" for s in claim.signals):
            c = next(s for s in claim.signals if s["signal_type"] == "CANCEL")
            self._consume(tenant_id, [s["id"] for s in claim.signals if s["signal_type"] == "CANCEL"])
            self._finish(run, "CANCELLED", None, {"code": "CANCELLED", "message": c["payload"].get("reason")}, {"type": "SYSTEM", "subject": SYSTEM},
                         c["payload"].get("by") or SYSTEM)
            return
        profile = self.registry.profile(tenant_id, run["agent_code"])
        version = self.registry.profile_by_version(tenant_id, run["agent_version_ref"])
        ctx = RunContext(self, claim, profile, version, worker)
        config = {"configurable": {"thread_id": run_uuid, "tenant_id": tenant_id}, "recursion_limit": 200}
        self._contexts[run_uuid] = ctx
        try:
            snap = self.graph.get_state(config)
            if not snap.values:                                       # first time: the task as the first message
                inp: Any = {"messages": [{"role": "user", "content": self._first_message(run)}], "steps": 0, "pending": [], "results": [],
                            "waiting": None, "final": None, "error": None}
                self._started(run, claim)
            elif snap.interrupts:                                     # waiting: resume with the matching signal, if any
                w = snap.interrupts[0].value or {}
                sig = self._match(claim.signals, w)
                if sig is None:
                    self._park(run, w, claim, resumed=False)
                    return
                ctx.consumed.append(sig["id"])
                inp = Command(resume=sig["payload"])
                self._started(run, claim, resumed=True, why=w)
            else:                                                     # a worker died mid-run: carry on from the checkpoint
                inp = None
                ctx.event("STATUS", "Continuing after an interrupted worker", {"attempt": claim.attempt_no})
            self.graph.invoke(inp, config)
            snap = self.graph.get_state(config)
            self._consume(tenant_id, ctx.consumed)
            if snap.interrupts:
                self._park(run, snap.interrupts[0].value or {}, claim, resumed=True)
                return
            v = snap.values
            if v.get("error"):
                e = v["error"]
                self._finish(run, "FAILED", None, e, {"type": "SYSTEM", "subject": SYSTEM}, SYSTEM)
            else:
                self._finish(run, "COMPLETED", v.get("final") or "", None, {"type": "SYSTEM", "subject": SYSTEM}, SYSTEM)
        except Cancelled:
            cancel = self.orch.one("SELECT payload FROM run_signal WHERE tenant_id=%s AND run_id=%s AND signal_type='CANCEL' AND consumed_at IS NULL "
                                   "ORDER BY id LIMIT 1", (tenant_id, run["id"])) or {}
            p = json.loads(cancel["payload"]) if cancel.get("payload") else {}
            with self.orch.tx() as cur:
                cur.execute("UPDATE run_signal SET consumed_at=%s WHERE tenant_id=%s AND run_id=%s AND signal_type='CANCEL' AND consumed_at IS NULL",
                            (now_utc(), tenant_id, run["id"]))
            self._finish(run, "CANCELLED", None, {"code": "CANCELLED", "message": p.get("reason")}, {"type": "SYSTEM", "subject": SYSTEM},
                         p.get("by") or SYSTEM)
        except TimedOut:
            self._finish(run, "TIMED_OUT", None, {"code": "TIMED_OUT", "message": "The run passed its deadline"}, {"type": "SYSTEM", "subject": SYSTEM},
                         SYSTEM)
        except LeaseLost:
            log.warning("Run %s: lease lost (fence %s); another worker has it", run_uuid, claim.fence)
        except RunError as e:
            ctx.event("ERROR", f"{e.code}: {str(e)[:250]}", {"code": e.code, "message": str(e)})
            self._finish(run, "FAILED", None, {"code": e.code, "message": str(e)}, {"type": "SYSTEM", "subject": SYSTEM}, SYSTEM)
        except GraphRecursionError:
            self._finish(run, "FAILED", None, {"code": "STEP_LIMIT", "message": "The graph ran too many steps"}, {"type": "SYSTEM", "subject": SYSTEM},
                         SYSTEM)
        except Exception as e:
            log.exception("Run %s failed", run_uuid)
            try:
                ctx.event("ERROR", f"Internal error: {type(e).__name__}", {"code": "INTERNAL_ERROR", "message": str(e)[:500]})
            except Exception:
                pass
            self._finish(run, "FAILED", None, {"code": "INTERNAL_ERROR", "message": f"{type(e).__name__}: {str(e)[:500]}"},
                         {"type": "SYSTEM", "subject": SYSTEM}, SYSTEM)
        finally:
            self._contexts.pop(run_uuid, None)

    def _first_message(self, run: dict) -> str:
        r = self.orch.one("SELECT detail FROM run_event WHERE tenant_id=%s AND run_id=%s AND sequence_no=1", (run["tenant_id"], run["id"]))
        d = json.loads(r["detail"]) if r and r.get("detail") else {}
        task = d.get("text") or run["task_title"]
        if run["parent_run_id"]:
            parent = self.orch.one("SELECT agent_code, initiator_subject FROM agent_run WHERE tenant_id=%s AND id=%s", (run["tenant_id"], run["parent_run_id"]))
            pp = self.registry.profile(run["tenant_id"], parent["agent_code"]) if parent else None
            who = f"{pp.name} ({pp.title})" if pp else "a colleague"
            return f"Your colleague {who} asks you:\n\n{task}"
        if run["trigger_type"] == "WORKER":
            return f"A case for you, opened by the AI worker service in {self.registry.tenant(run['tenant_id'])['tenantCode']}:\n\n{task}"
        return f"Task from {run['initiator_subject']} (a person in {self.registry.tenant(run['tenant_id'])['tenantCode']}):\n\n{task}"

    @staticmethod
    def _match(signals: list[dict], w: dict) -> dict | None:
        for s in signals:
            p = s["payload"] or {}
            if w.get("kind") == "approval" and s["signal_type"] == "APPROVAL" and p.get("proposalId") == w.get("proposalId"):
                return s
            if w.get("kind") == "colleague" and s["signal_type"] == "COLLEAGUE" and p.get("childRunId") == w.get("childRunId"):
                return s
        return None

    def _consume(self, tenant_id: str, ids: list[int]) -> None:
        if not ids:
            return
        with self.orch.tx() as cur:
            cur.execute("UPDATE run_signal SET consumed_at=%s, updated_by=%s WHERE tenant_id=%s AND id IN (" + ",".join(["%s"] * len(ids)) + ")",
                        (now_utc(), SYSTEM, tenant_id, *ids))

    def _started(self, run: dict, claim: Claim, resumed: bool = False, why: dict | None = None) -> None:
        with self.orch.tx() as cur:
            cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (run["tenant_id"], run["id"]))
            fresh = cur.fetchone()
            self._set_status(cur, fresh, "RUNNING")
            if resumed:
                add_run_event(cur, run["tenant_id"], run["id"], "STATUS", "Resumed: " + ("the decision arrived" if (why or {}).get("kind") == "approval"
                                                                                       else "the colleague answered"), {"attempt": claim.attempt_no})
                self._run_event(cur, fresh, "AgentRunResumed", {"type": "SYSTEM", "subject": SYSTEM}, {"waitedFor": (why or {}).get("kind")})
            else:
                add_run_event(cur, run["tenant_id"], run["id"], "STATUS", "Started", {"attempt": claim.attempt_no})
                self._run_event(cur, fresh, "AgentRunStarted", {"type": "SYSTEM", "subject": SYSTEM}, {})

    def _park(self, run: dict, w: dict, claim: Claim, resumed: bool) -> None:
        """The graph waits: status WAITING_*, deadline moved past the wait, lease and queue entry released."""
        status = "WAITING_APPROVAL" if w.get("kind") == "approval" else "WAITING_COLLEAGUE"
        now = now_utc()
        with self.orch.tx() as cur:
            cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (run["tenant_id"], run["id"]))
            fresh = cur.fetchone()
            p = self.registry.profile_by_version(run["tenant_id"], run["agent_version_ref"])
            if w.get("kind") == "approval":
                until = (_parse_ts(w.get("expiresAt")) or now + timedelta(hours=24)) + timedelta(seconds=p["max_runtime_seconds"])
            else:
                cur.execute("SELECT deadline_at FROM agent_run WHERE tenant_id=%s AND run_uuid=%s", (run["tenant_id"], uuid.UUID(w["childRunId"]).bytes))
                c = cur.fetchone()
                until = (c["deadline_at"] if c else now + timedelta(hours=1)) + timedelta(seconds=p["max_runtime_seconds"])
            cur.execute("UPDATE agent_run SET deadline_at=GREATEST(deadline_at, %s) WHERE tenant_id=%s AND id=%s", (until, run["tenant_id"], run["id"]))
            cur.execute("UPDATE run_queue SET status='DONE', updated_by=%s WHERE tenant_id=%s AND run_id=%s", (SYSTEM, run["tenant_id"], run["id"]))
            cur.execute("UPDATE run_lease SET expires_at=%s WHERE tenant_id=%s AND run_id=%s AND fence_token=%s", (now, run["tenant_id"], run["id"], claim.fence))
            cur.execute("UPDATE run_attempt SET status='WAITING', ended_at=%s WHERE tenant_id=%s AND run_id=%s AND attempt_no=%s",
                        (now, run["tenant_id"], run["id"], claim.attempt_no))
            if fresh["status"] != status:
                self._set_status(cur, fresh, status)
                if w.get("kind") == "approval":
                    add_run_event(cur, run["tenant_id"], run["id"], "WAITING", "Waiting for a person's decision in the approval inbox",
                                  {"kind": "approval", "proposalId": w.get("proposalId"), "summary": w.get("summary"), "inboxUrl": w.get("inboxUrl"),
                                   "expiresAt": w.get("expiresAt")})
                    extra = {"approvalId": w.get("approvalId"), "approvalStatus": "PENDING"}
                else:
                    add_run_event(cur, run["tenant_id"], run["id"], "WAITING", f"Waiting for {w.get('colleagueName')} to answer",
                                  {"kind": "colleague", "childRunId": w.get("childRunId"), "colleague": w.get("colleague")})
                    extra = {}
                self._run_event(cur, fresh, "AgentRunWaiting", {"type": "SYSTEM", "subject": SYSTEM},
                                {"waitingFor": w.get("kind"), "proposalId": w.get("proposalId"), "childRunId": w.get("childRunId")},
                                outcome="PENDING", ai_extra=extra)
            # a decision that arrived while the run was still working: resume at once
            cur.execute("SELECT id, signal_type, payload FROM run_signal WHERE tenant_id=%s AND run_id=%s AND consumed_at IS NULL", (run["tenant_id"], run["id"]))
            pending = [dict(s, payload=json.loads(s["payload"]) if isinstance(s["payload"], (str, bytes)) else (s["payload"] or {}))
                       for s in cur.fetchall()]
            if self._match(pending, w) or any(s["signal_type"] == "CANCEL" for s in pending):
                cur.execute("UPDATE run_queue SET status='QUEUED', available_at=%s WHERE tenant_id=%s AND run_id=%s", (now, run["tenant_id"], run["id"]))
                self._wake.set()

    def _finish(self, run: dict, status: str, final: str | None, error: dict | None, actor: dict, by: str) -> None:
        now = now_utc()
        tenant_id = run["tenant_id"]
        with self.orch.tx() as cur:
            cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (tenant_id, run["id"]))
            fresh = cur.fetchone()
            if fresh is None or fresh["status"] in FINAL:
                return
            summary = (final or (error or {}).get("message") or "")[:2000] or None
            cur.execute("UPDATE agent_run SET ended_at=%s, summary=%s, error_code=%s, error_message=%s, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (now, summary, (error or {}).get("code"), ((error or {}).get("message") or "")[:1000] or None, by[:255], tenant_id, run["id"]))
            self._set_status(cur, fresh, status, by)
            if final is not None:
                seq = add_run_event(cur, tenant_id, run["id"], "FINAL", "Final answer", {"text": final})
                cur.execute("INSERT INTO run_output (tenant_id, run_id, output_hash, output_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                            (tenant_id, run["id"], _hash(final), f"run_event:{seq}", SYSTEM, SYSTEM))
            else:
                add_run_event(cur, tenant_id, run["id"], "END", {"FAILED": "The run failed", "CANCELLED": "The run was cancelled",
                                                                 "TIMED_OUT": "The run timed out"}.get(status, status),
                              {"status": status, **(error or {})})
            cur.execute("UPDATE run_queue SET status='DONE', updated_by=%s WHERE tenant_id=%s AND run_id=%s", (SYSTEM, tenant_id, run["id"]))
            cur.execute("UPDATE run_lease SET expires_at=%s WHERE tenant_id=%s AND run_id=%s", (now, tenant_id, run["id"]))
            cur.execute("UPDATE run_attempt SET status=%s, ended_at=%s WHERE tenant_id=%s AND run_id=%s AND ended_at IS NULL",
                        (status, now, tenant_id, run["id"]))
            cur.execute("UPDATE approval_wait w JOIN node_execution n ON n.tenant_id=w.tenant_id AND n.id=w.execution_id SET w.status='CANCELLED', "
                        "w.note='the run ended before a decision', w.updated_by=%s WHERE w.tenant_id=%s AND n.run_id=%s AND w.status='WAITING'",
                        (SYSTEM, tenant_id, run["id"]))
            hour = now.replace(minute=0, second=0, microsecond=0)
            cur.execute("INSERT INTO run_metric (tenant_id, version_id, bucket_start, run_count, success_count, created_by, updated_by) "
                        "VALUES (%s,%s,%s,1,%s,%s,%s) ON DUPLICATE KEY UPDATE run_count=run_count+1, success_count=success_count+VALUES(success_count)",
                        (tenant_id, fresh["version_id"], hour, 1 if status == "COMPLETED" else 0, SYSTEM, SYSTEM))
            if status in ("FAILED", "TIMED_OUT"):
                cur.execute("INSERT INTO run_incident (tenant_id, run_id, severity, reason, status, created_by, updated_by) VALUES (%s,%s,%s,%s,'OPEN',%s,%s)",
                            (tenant_id, run["id"], "WARNING", ((error or {}).get("code") or status)[:64], SYSTEM, SYSTEM))
            etype = {"COMPLETED": "AgentRunCompleted", "FAILED": "AgentRunFailed", "CANCELLED": "AgentRunCancelled", "TIMED_OUT": "AgentRunTimedOut"}[status]
            self._run_event(cur, fresh, etype, actor, {"errorCode": (error or {}).get("code")},
                            outcome="SUCCESS" if status in ("COMPLETED", "CANCELLED") else "FAILURE",
                            severity="INFO" if status in ("COMPLETED", "CANCELLED") else "WARNING", reason=(error or {}).get("code"))
            if fresh["parent_run_id"]:
                cur.execute("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s FOR UPDATE", (tenant_id, fresh["parent_run_id"]))
                parent = cur.fetchone()
                if parent and parent["status"] not in FINAL:
                    p = self.registry.profile(tenant_id, fresh["agent_code"])
                    name = f"{p.name} ({p.title})" if p else fresh["agent_code"]
                    answer = final if final is not None else (error or {}).get("message")
                    add_run_event(cur, tenant_id, parent["id"], "COLLEAGUE_ANSWER", f"{name} answered" if status == "COMPLETED" else f"{name} could not answer",
                                  {"colleague": fresh["agent_code"], "colleagueName": name, "status": status, "answer": answer,
                                   "childRunId": _u(fresh["run_uuid"])})
                    self.signal(cur, tenant_id, parent["id"], "COLLEAGUE", {"childRunId": _u(fresh["run_uuid"]), "status": status, "answer": answer,
                                                                             "error": (error or {}).get("code")}, ref=f"agent_run:{fresh['id']}")
            cur.execute("SELECT id FROM agent_run WHERE tenant_id=%s AND parent_run_id=%s AND status NOT IN ('COMPLETED','FAILED','CANCELLED','TIMED_OUT')",
                        (tenant_id, run["id"]))
            children = [c["id"] for c in cur.fetchall()]
            for cid in children:
                self.signal(cur, tenant_id, cid, "CANCEL", {"by": by, "reason": "the run that asked for it ended"})
        p = self.registry.profile(tenant_id, run["agent_code"])
        if p:
            try:
                self.registry.count_run(tenant_id, p.deployment_id, status != "COMPLETED")
            except Exception as e:
                log.warning("Agent metric not counted: %s", type(e).__name__)
        for cid in children:
            child = self.orch.one("SELECT * FROM agent_run WHERE tenant_id=%s AND id=%s", (tenant_id, cid))
            if child and child["status"] in ("QUEUED",) + WAITING:
                self._finish(child, "CANCELLED", None, {"code": "CANCELLED", "message": "the run that asked for it ended"},
                             {"type": "SYSTEM", "subject": SYSTEM}, SYSTEM)

    # ------------------------------------------------------------------------------------------- the inbox's decisions
    def on_decision(self, tenant_id: str, proposal: uuid.UUID, decision: str, final: bool, by: str | None, note: str | None,
                    result_ref: str | None, event_id: uuid.UUID, title: str) -> str:
        """An approval decision for a proposal a run waits for (called in the consumer's own transaction scope)."""
        now = now_utc()
        with self.orch.tx() as cur:
            cur.execute("SELECT w.id, w.status, w.execution_id, n.run_id FROM approval_wait w JOIN node_execution n ON n.tenant_id=w.tenant_id "
                        "AND n.id=w.execution_id WHERE w.tenant_id=%s AND w.proposal_uuid=%s AND w.status='WAITING' FOR UPDATE",
                        (tenant_id, proposal.bytes))
            w = cur.fetchone()
            if w is None:
                return "ignored: no run waits for this proposal"
            link = result_link(self.settings.ui_links, None, result_ref)
            cur.execute("UPDATE approval_wait SET decision=%s, decided_at=%s, decided_by=%s, result_ref=%s, note=%s, status=%s, updated_by=%s "
                        "WHERE tenant_id=%s AND id=%s", (decision, now, (by or "")[:255] or None, (result_ref or "")[:512] or None, (note or "")[:1000] or None,
                                                          "DONE" if final else "WAITING", SYSTEM, tenant_id, w["id"]))
            add_run_event(cur, tenant_id, w["run_id"], "DECISION", title, {"decision": decision, "by": by, "note": note, "resultRef": result_ref,
                                                                           "resultUrl": link, "proposalId": str(proposal), "final": final})
            if final:
                cur.execute("SELECT id FROM tool_call WHERE tenant_id=%s AND proposal_uuid=%s ORDER BY id DESC LIMIT 1", (tenant_id, proposal.bytes))
                tc = cur.fetchone()
                if tc:
                    cur.execute("INSERT IGNORE INTO business_outcome (tenant_id, tool_call_id, command_uuid, event_uuid, result, created_by, updated_by) "
                                "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, tc["id"], proposal.bytes, event_id.bytes, decision, SYSTEM, SYSTEM))
                self.signal(cur, tenant_id, w["run_id"], "APPROVAL", {"proposalId": str(proposal), "decision": decision, "by": by, "note": note,
                                                                      "resultRef": result_ref, "resultUrl": link}, ref=f"event:{event_id}")
        return f"proposal {proposal}: {decision}" + (" (run resumes)" if final else "")

    # ------------------------------------------------------------------------------------------- sweeper
    def sweep(self) -> dict:
        now = now_utc()
        out = {"requeued": 0, "timedOut": 0, "expiredWaits": 0}
        with self.orch.tx() as cur:   # a worker died: its lease ran out while the run was claimed
            cur.execute("SELECT q.id, q.tenant_id, q.run_id FROM run_queue q JOIN run_lease l ON l.tenant_id=q.tenant_id AND l.run_id=q.run_id "
                        "WHERE q.status='CLAIMED' AND l.expires_at<%s FOR UPDATE SKIP LOCKED", (now,))
            for q in cur.fetchall():
                cur.execute("UPDATE run_queue SET status='QUEUED', available_at=%s, updated_by=%s WHERE id=%s", (now, SYSTEM, q["id"]))
                out["requeued"] += 1
        for w in self.orch.all("SELECT w.tenant_id, w.proposal_uuid FROM approval_wait w WHERE w.status='WAITING' AND w.expires_at<%s", (now,)):
            self.on_decision(w["tenant_id"], uuid.UUID(bytes=bytes(w["proposal_uuid"])), "EXPIRED", True, None, "nobody decided before it expired",
                             None, uuid.uuid4(), "The proposal expired: nobody decided in time")
            out["expiredWaits"] += 1
        for r in self.orch.all("SELECT * FROM agent_run WHERE status IN ('QUEUED','WAITING_APPROVAL','WAITING_COLLEAGUE') AND deadline_at<%s", (now,)):
            self._finish(r, "TIMED_OUT", None, {"code": "TIMED_OUT", "message": "The run passed its deadline"}, {"type": "SYSTEM", "subject": SYSTEM},
                         SYSTEM)
            out["timedOut"] += 1
        if out["requeued"]:
            self._wake.set()
        return out
