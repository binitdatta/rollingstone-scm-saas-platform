"""Settings from the environment, with infrastructure/.env as the local source of secrets.

Like the other services, the runtime runs from its own module folder and reads ../../infrastructure/.env; a variable
already set in the environment wins over the file. Nothing here is ever logged.

The runtime holds no Claude credentials: its agents call Claude through llm-gateway (7119) with their own Keycloak
tokens, and the gateway decides whether that is the real Claude API (LIVE) or its simulated Claude (SIMULATED).
Each agent's Keycloak client secret is read from the variable the catalog names (SCM_AGENT_ACME_BUYER_SECRET, ...).
"""
from __future__ import annotations

import hashlib
import os
from dataclasses import dataclass, field
from pathlib import Path

MODULE_DIR = Path(__file__).resolve().parents[2]          # platform-services/agent-runtime
REPO_ROOT = MODULE_DIR.parents[1]
PLATFORM_TENANT = "00000000-0000-0000-0000-000000000000"
EFFORTS = ("low", "medium", "high", "xhigh", "max")


def load_env_file(path: Path) -> None:
    """KEY=VALUE lines into os.environ, without overriding what is already set."""
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
            value = value[1:-1]
        os.environ.setdefault(key, value)


def _env(name: str, default: str | None = None) -> str | None:
    v = os.environ.get(name)
    return v if v not in (None, "") else default


def _flag(name: str, default: bool) -> bool:
    v = _env(name)
    return default if v is None else v.strip().lower() in ("1", "true", "yes", "on")


@dataclass(frozen=True)
class Settings:
    port: int
    bind_host: str
    public_url: str
    profile: str
    environment: str
    db_host: str
    db_port: int
    registry_db: str
    orchestration_db: str
    registry_db_user: str
    registry_db_password: str = field(repr=False)
    orchestration_db_user: str = ""
    orchestration_db_password: str = field(default="", repr=False)
    issuer: str = ""
    audience: str = "scm-agent-runtime"
    web_client_id: str = "scm-agent-runtime-web"
    web_client_secret: str = field(default="", repr=False)
    kafka_bootstrap: str = "localhost:9094"
    platform_topic: str = "scm.platform.events.v1"
    domain_topic: str = "scm.agent-runtime.events.v1"
    audit_topic: str = "scm.audit.events.v1"
    approval_topic: str = "scm.approval-inbox.events.v1"
    mcp_topic: str = "scm.mcp-gateway.events.v1"
    tenant_sync_enabled: bool = True
    outbox_relay_enabled: bool = True
    approval_sync_enabled: bool = True
    scheduler_enabled: bool = True
    dev_seed: bool = True
    llm_gateway_url: str = "http://localhost:7119"
    mcp_gateway_url: str = "http://localhost:7117"
    requested_model: str = "claude-opus-5-5"    # what the agents ask for; llm-gateway routes each agent to its own model
    effort: str = "medium"
    max_tokens: int = 8000
    workers: int = 4
    lease_seconds: int = 180
    llm_timeout_seconds: int = 600
    tool_timeout_seconds: int = 60
    ui_links: dict[str, str] = field(default_factory=dict)

    @property
    def local(self) -> bool:
        return self.profile == "local"

    @property
    def session_secret(self) -> bytes:
        """Signing key of the UI's session cookie, derived from the web client secret (stable across restarts)."""
        return hashlib.sha256(("agent-runtime-ui-session:" + self.web_client_secret).encode()).digest()

    @property
    def token_url(self) -> str:
        return self.issuer + "/protocol/openid-connect/token"


def load_settings() -> Settings:
    load_env_file(Path(_env("SCM_ENV_FILE", str(REPO_ROOT / "infrastructure" / ".env"))))
    port = int(_env("SCM_AGENT_RUNTIME_PORT", "7120"))
    profile = _env("SCM_PROFILE", "local")
    local = profile == "local"
    user = _env("SCM_LOCAL_DB_USER") if local else None
    password = _env("SCM_LOCAL_DB_PASSWORD") if local else None
    effort = (_env("SCM_AGENT_EFFORT", "medium") or "medium").lower()
    if effort not in EFFORTS:
        raise ValueError(f"SCM_AGENT_EFFORT must be one of {EFFORTS}")
    return Settings(
        port=port,
        bind_host=_env("SCM_AGENT_RUNTIME_BIND", "127.0.0.1"),
        public_url=_env("SCM_AGENT_RUNTIME_PUBLIC_URL", f"http://localhost:{port}"),
        profile=profile,
        environment=_env("SCM_ENVIRONMENT", "local"),
        db_host=_env("SCM_MYSQL_HOST", "localhost"),
        db_port=int(_env("SCM_MYSQL_PORT", "3306")),
        registry_db=_env("SCM_AI_AGENT_REGISTRY_DB", "scm_ai_agent_registry_db"),
        orchestration_db=_env("SCM_AI_ORCHESTRATION_DB", "scm_ai_orchestration_db"),
        registry_db_user=user or "scm_ai_agent_registry_app",
        registry_db_password=password or _env("SCM_AI_AGENT_REGISTRY_DB_APP_PASSWORD", ""),
        orchestration_db_user=user or "scm_ai_orchestration_app",
        orchestration_db_password=password or _env("SCM_AI_ORCHESTRATION_DB_APP_PASSWORD", ""),
        issuer=_env("SCM_KEYCLOAK_ISSUER", "http://localhost:8080/realms/rollingstone-scm"),
        web_client_secret=_env("SCM_AGENT_RUNTIME_WEB_CLIENT_SECRET", ""),
        kafka_bootstrap=_env("SCM_KAFKA_BOOTSTRAP", "localhost:9094"),
        tenant_sync_enabled=_flag("SCM_TENANT_SYNC_ENABLED", True),
        outbox_relay_enabled=_flag("SCM_OUTBOX_RELAY_ENABLED", True),
        approval_sync_enabled=_flag("SCM_APPROVAL_SYNC_ENABLED", True),
        scheduler_enabled=_flag("SCM_AGENT_SCHEDULER_ENABLED", True),
        dev_seed=_flag("SCM_DEV_SEED", local),
        llm_gateway_url=_env("SCM_LLM_GATEWAY_URL", "http://localhost:7119"),
        mcp_gateway_url=_env("SCM_MCP_GATEWAY_URL", "http://localhost:7117"),
        requested_model=_env("SCM_AGENT_MODEL", "claude-opus-5-5"),
        effort=effort,
        max_tokens=int(_env("SCM_AGENT_MAX_TOKENS", "8000")),
        workers=int(_env("SCM_AGENT_WORKERS", "4")),
        lease_seconds=int(_env("SCM_AGENT_LEASE_SECONDS", "180")),
        llm_timeout_seconds=int(_env("SCM_AGENT_LLM_TIMEOUT_SECONDS", "600")),
        tool_timeout_seconds=int(_env("SCM_AGENT_TOOL_TIMEOUT_SECONDS", "60")),
        ui_links={
            "platform": _env("SCM_PLATFORM_UI_URL", "http://localhost:7101"),
            "audit": _env("SCM_AUDIT_UI_URL", "http://localhost:7102"),
            "mcp-gateway": _env("SCM_MCP_GATEWAY_UI_URL", "http://localhost:7117"),
            "approval-inbox": _env("SCM_APPROVAL_INBOX_UI_URL", "http://localhost:7118"),
            "llm-gateway": _env("SCM_LLM_GATEWAY_UI_URL", "http://localhost:7119"),
            "purchase-order-service": _env("SCM_PURCHASE_ORDER_UI_URL", "http://localhost:7112"),
            "inventory-service": _env("SCM_INVENTORY_UI_URL", "http://localhost:7111"),
            "order-management-service": _env("SCM_ORDER_MANAGEMENT_UI_URL", "http://localhost:7114"),
        },
    )
