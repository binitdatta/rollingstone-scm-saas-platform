"""The loop every AI employee runs, as a LangGraph graph.

    START -> think -> (tool_use?) -> act -> (all results?) -> think -> ... -> finish -> END
                                      \\-> (a proposal or a colleague question) -> wait -> act

think   asks Claude (llm-gateway) for the next step with the conversation so far and the agent's tools.
act     runs the requested tools one by one (mcp-gateway). A proposal (propose_*) or a question to a colleague
        (ask_colleague) needs someone else: act stops there and the graph goes to wait.
wait    LangGraph's interrupt(): the run is checkpointed (MySQL) and the worker lets go of it. When the approval inbox
        decides, or the colleague's run ends, the runtime resumes the graph with Command(resume=<what happened>); the
        answer becomes the tool's result and act carries on with the tools that are left.
finish  nothing to do: the runtime records the final answer when the graph ends.

The state is the Claude conversation (messages, appended), the tools still to run, the results gathered for the
current turn, what the run waits for, the steps used and the final answer. Nodes do their work through the run's
context (agent_runtime.runs.RunContext), found by the run's thread id.
"""
from __future__ import annotations

import operator
from typing import Annotated, Any, TypedDict

from langgraph.graph import END, START, StateGraph
from langgraph.types import interrupt


class AgentState(TypedDict, total=False):
    messages: Annotated[list[dict], operator.add]
    pending: list[dict]
    results: list[dict]
    waiting: dict | None
    steps: int
    final: str | None
    error: dict | None


def build_graph(runtime) -> StateGraph:
    """runtime.context(config) -> the RunContext of the run being executed."""

    def think(state: AgentState, config) -> dict[str, Any]:
        return runtime.context(config).think(state)

    def act(state: AgentState, config) -> dict[str, Any]:
        return runtime.context(config).act(state)

    def wait(state: AgentState, config) -> dict[str, Any]:
        w = state.get("waiting") or {}
        outcome = interrupt(w)                     # the run stops here until resumed with what happened
        return runtime.context(config).resolved(state, w, outcome)

    def finish(state: AgentState, config) -> dict[str, Any]:
        return {}

    def after_think(state: AgentState) -> str:
        return "act" if state.get("pending") and not state.get("final") and not state.get("error") else "finish"

    def after_act(state: AgentState) -> str:
        if state.get("error"):
            return "finish"
        if state.get("waiting"):
            return "wait"
        return "act" if state.get("pending") else "think"

    g = StateGraph(AgentState)
    g.add_node("think", think)
    g.add_node("act", act)
    g.add_node("wait", wait)
    g.add_node("finish", finish)
    g.add_edge(START, "think")
    g.add_conditional_edges("think", after_think, ["act", "finish"])
    g.add_conditional_edges("act", after_act, ["wait", "think", "act", "finish"])
    g.add_edge("wait", "act")
    g.add_edge("finish", END)
    return g
