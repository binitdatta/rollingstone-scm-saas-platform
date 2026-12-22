"""Settings from the environment, with infrastructure/.env as the local source of secrets.

Like the other services, the gateway runs from its own module folder and reads ../../infrastructure/.env; a variable
already set in the environment wins over the file. Nothing here is ever logged.

Provider mode (SCM_LLM_PROVIDER_MODE):
  SIMULATED  (default) no call leaves the machine: a built-in simulated Claude answers, priced like the real models so
             budgets, metering and the UI behave as in production. Costs nothing.
  LIVE       calls go to the Claude API with the official Anthropic SDK. Credentials: the SDK's own resolution
             (ANTHROPIC_API_KEY, else the `ant auth login` profile on this machine). The gateway stores no key.
"""
from __future__ import annotations

import hashlib
import os
from dataclasses import dataclass, field
from decimal import Decimal
from pathlib import Path

MODULE_DIR = Path(__file__).resolve().parents[2]          # platform-services/llm-gateway
REPO_ROOT = MODULE_DIR.parents[1]
PLATFORM_TENANT = "00000000-0000-0000-0000-000000000000"
MODES = ("SIMULATED", "LIVE")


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
class Budgets:
    """Default budgets (USD) a tenant and each agent get when first seen; AI governance changes them in the UI."""
    agent_day: Decimal = Decimal("10")
    agent_month: Decimal = Decimal("100")
    tenant_day: Decimal = Decimal("25")
    tenant_month: Decimal = Decimal("250")
    alert_pct: Decimal = Decimal("80")


@dataclass(frozen=True)
class Settings:
    port: int
    bind_host: str
    public_url: str
    profile: str
    environment: str
    db_host: str
    db_port: int
    gateway_db: str
    cost_db: str
    gateway_db_user: str
    gateway_db_password: str = field(repr=False)
    cost_db_user: str = ""
    cost_db_password: str = field(default="", repr=False)
    issuer: str = ""
    audience: str = "scm-llm-gateway"
    web_client_id: str = "scm-llm-gateway-web"
    web_client_secret: str = field(default="", repr=False)
    kafka_bootstrap: str = "localhost:9094"
    platform_topic: str = "scm.platform.events.v1"
    domain_topic: str = "scm.llm-gateway.events.v1"
    audit_topic: str = "scm.audit.events.v1"
    tenant_sync_enabled: bool = True
    outbox_relay_enabled: bool = True
    dev_seed: bool = True
    provider_mode: str = "SIMULATED"
    anthropic_base_url: str | None = None      # tests only: point the SDK at a local stand-in of the Claude API
    provider_timeout_seconds: int = 600
    refusal_fallbacks: bool = True
    default_model: str = "claude-opus-5-5"
    reservation_ttl_minutes: int = 20
    max_body_bytes: int = 32 * 1024 * 1024
    budgets: Budgets = field(default_factory=Budgets)
    ui_links: dict[str, str] = field(default_factory=dict)

    @property
    def local(self) -> bool:
        return self.profile == "local"

    @property
    def live(self) -> bool:
        return self.provider_mode == "LIVE"

    @property
    def session_secret(self) -> bytes:
        """Signing key of the UI's session cookie, derived from the web client secret (stable across restarts)."""
        return hashlib.sha256(("llm-gateway-ui-session:" + self.web_client_secret).encode()).digest()


def load_settings() -> Settings:
    load_env_file(Path(_env("SCM_ENV_FILE", str(REPO_ROOT / "infrastructure" / ".env"))))
    port = int(_env("SCM_LLM_GATEWAY_PORT", "7119"))
    profile = _env("SCM_PROFILE", "local")
    local = profile == "local"
    user = _env("SCM_LOCAL_DB_USER") if local else None
    password = _env("SCM_LOCAL_DB_PASSWORD") if local else None
    mode = (_env("SCM_LLM_PROVIDER_MODE", "SIMULATED") or "SIMULATED").upper()
    if mode not in MODES:
        raise ValueError(f"SCM_LLM_PROVIDER_MODE must be one of {MODES}")
    d = Budgets()
    return Settings(
        port=port,
        bind_host=_env("SCM_LLM_GATEWAY_BIND", "127.0.0.1"),
        public_url=_env("SCM_LLM_GATEWAY_PUBLIC_URL", f"http://localhost:{port}"),
        profile=profile,
        environment=_env("SCM_ENVIRONMENT", "local"),
        db_host=_env("SCM_MYSQL_HOST", "localhost"),
        db_port=int(_env("SCM_MYSQL_PORT", "3306")),
        gateway_db=_env("SCM_LLM_GATEWAY_DB", "scm_llm_gateway_db"),
        cost_db=_env("SCM_AI_COST_DB", "scm_ai_cost_db"),
        gateway_db_user=user or "scm_llm_gateway_app",
        gateway_db_password=password or _env("SCM_LLM_GATEWAY_DB_APP_PASSWORD", ""),
        cost_db_user=user or "scm_ai_cost_app",
        cost_db_password=password or _env("SCM_AI_COST_DB_APP_PASSWORD", ""),
        issuer=_env("SCM_KEYCLOAK_ISSUER", "http://localhost:8080/realms/rollingstone-scm"),
        web_client_secret=_env("SCM_LLM_GATEWAY_WEB_CLIENT_SECRET", ""),
        kafka_bootstrap=_env("SCM_KAFKA_BOOTSTRAP", "localhost:9094"),
        tenant_sync_enabled=_flag("SCM_TENANT_SYNC_ENABLED", True),
        outbox_relay_enabled=_flag("SCM_OUTBOX_RELAY_ENABLED", True),
        dev_seed=_flag("SCM_DEV_SEED", local),
        provider_mode=mode,
        anthropic_base_url=_env("SCM_LLM_ANTHROPIC_BASE_URL"),
        provider_timeout_seconds=int(_env("SCM_LLM_PROVIDER_TIMEOUT_SECONDS", "600")),
        refusal_fallbacks=_flag("SCM_LLM_REFUSAL_FALLBACKS", True),
        default_model=_env("SCM_LLM_DEFAULT_MODEL", "claude-opus-5-5"),
        reservation_ttl_minutes=int(_env("SCM_LLM_RESERVATION_TTL_MINUTES", "20")),
        budgets=Budgets(agent_day=Decimal(_env("SCM_LLM_BUDGET_AGENT_DAY", str(d.agent_day))),
                        agent_month=Decimal(_env("SCM_LLM_BUDGET_AGENT_MONTH", str(d.agent_month))),
                        tenant_day=Decimal(_env("SCM_LLM_BUDGET_TENANT_DAY", str(d.tenant_day))),
                        tenant_month=Decimal(_env("SCM_LLM_BUDGET_TENANT_MONTH", str(d.tenant_month)))),
        ui_links={
            "platform": _env("SCM_PLATFORM_UI_URL", "http://localhost:7101"),
            "audit": _env("SCM_AUDIT_UI_URL", "http://localhost:7102"),
            "mcp-gateway": _env("SCM_MCP_GATEWAY_UI_URL", "http://localhost:7117"),
            "approval-inbox": _env("SCM_APPROVAL_INBOX_UI_URL", "http://localhost:7118"),
        },
    )
