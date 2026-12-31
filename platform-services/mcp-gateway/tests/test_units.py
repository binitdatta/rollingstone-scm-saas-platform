"""Pure unit tests: no database, no network."""
import anyio
import pytest

from mcp_gateway.catalog import PROPOSAL, SERVERS, TOOLS
from mcp_gateway.config import load_settings
from mcp_gateway.gateway import _clean_id, redact, sha
from mcp_gateway.migrations import split_statements
from mcp_gateway.security import Actor, JwtVerifier, McpTokenVerifier
from mcp_gateway.tools import build_servers, manifests


def test_redact_drops_secret_looking_keys_and_cuts_long_text():
    out = redact({"item": "A", "apiToken": "x", "nested": {"password": "p", "ok": 1}, "long": "y" * 3000, "lst": list(range(150))})
    assert out["apiToken"] == "[REDACTED]" and out["nested"]["password"] == "[REDACTED]" and out["nested"]["ok"] == 1
    assert out["long"].endswith("...[cut]") and len(out["long"]) < 2100
    assert len(out["lst"]) == 100


def test_argument_hash_is_order_independent():
    assert sha({"a": 1, "b": [1, 2]}) == sha({"b": [1, 2], "a": 1})
    assert sha({"a": 1}) != sha({"a": 2})


def test_correlation_ids_are_cleaned():
    assert _clean_id("abc-123:x") == "abc-123:x"
    assert _clean_id("a b;c<d>") == "abcd"
    assert _clean_id("") is None and _clean_id("   ") is None
    assert len(_clean_id("x" * 200)) == 64


def test_split_statements_ignores_semicolons_in_quotes_and_comments():
    sql = "-- a; comment\nCREATE TABLE t (c VARCHAR(5) DEFAULT 'a;b');\n/* x; y */ INSERT INTO t VALUES ('it''s; ok');\n"
    parts = split_statements(sql)
    assert len(parts) == 2
    assert "'a;b'" in parts[0] and "it''s; ok" in parts[1]


def test_actor_from_claims():
    a = Actor.from_claims({"sub": "s", "azp": "scm-agent-acme-buyer", "roles": ["ai-agent", "tenant-viewer"], "tenant_id": "T",
                           "preferred_username": "service-account-scm-agent-acme-buyer", "iss": "i"})
    assert a.is_agent and not a.is_staff and a.actor_type == "AI_AGENT" and a.display == "scm-agent-acme-buyer"
    staff = Actor.from_claims({"sub": "p", "roles": ["platform-support"], "preferred_username": "pat"})
    assert staff.is_staff and staff.actor_type == "USER" and staff.display == "pat"


def test_catalog_and_mcp_servers_agree():
    settings = load_settings()
    servers = build_servers(None, settings, McpTokenVerifier(JwtVerifier(settings)))
    m = anyio.run(manifests, servers)
    assert set(m) == set(SERVERS) == {"inventory", "orders", "procurement", "warehouse"}
    assert sum(len(v) for v in m.values()) == len(TOOLS) == 26
    by_name = {x.spec.name: x for v in m.values() for x in v}
    po = by_name["propose_purchase_order"].input_schema
    assert set(po["required"]) >= {"supplier", "facility", "need_by_date", "lines", "rationale"}
    assert "ctx" not in po["properties"]
    for t in TOOLS:
        assert (t.effect == PROPOSAL) == t.name.startswith("propose_")
        assert (t.command_type is not None) == (t.effect == PROPOSAL)


def test_tool_annotations_mark_proposals_as_not_read_only():
    settings = load_settings()
    servers = build_servers(None, settings, McpTokenVerifier(JwtVerifier(settings)))
    tools = {t.name: t for s in servers.values() for t in anyio.run(s.list_tools)}
    assert tools["propose_order_hold"].annotations.read_only_hint is False
    assert tools["list_backorders"].annotations.read_only_hint is True
    assert tools["list_backorders"].annotations.idempotent_hint is True
