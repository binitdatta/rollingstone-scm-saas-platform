"""Settings from the environment, with infrastructure/.env as the local source of secrets.

Like the Java services and mcp-gateway, the inbox runs from its own module folder and reads ../../infrastructure/.env; a
variable already set in the environment wins over the file. Nothing here is ever logged.
"""
from __future__ import annotations

import hashlib
import os
from dataclasses import dataclass, field
from pathlib import Path

MODULE_DIR = Path(__file__).resolve().parents[2]          # platform-services/approval-inbox
REPO_ROOT = MODULE_DIR.parents[1]
PLATFORM_TENANT = "00000000-0000-0000-0000-000000000000"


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
class Target:
    """A domain service that carries out approved actions."""
    service: str           # purchase-order-service | inventory-service | order-management-service | warehouse-outbound-service
    audience: str          # Keycloak client id its tokens must name
    base_url: str
    ui_url: str


@dataclass(frozen=True)
class Settings:
    port: int
    bind_host: str
    public_url: str
    profile: str
    environment: str
    db_host: str
    db_port: int
    db_name: str
    db_user: str
    db_password: str = field(repr=False)
    issuer: str = ""
    audience: str = "scm-approval-inbox"
    client_id: str = "scm-approval-inbox"
    client_secret: str = field(default="", repr=False)
    web_client_id: str = "scm-approval-inbox-web"
    web_client_secret: str = field(default="", repr=False)
    kafka_bootstrap: str = "localhost:9094"
    platform_topic: str = "scm.platform.events.v1"
    gateway_topic: str = "scm.mcp-gateway.events.v1"
    domain_topic: str = "scm.approval-inbox.events.v1"
    audit_topic: str = "scm.audit.events.v1"
    tenant_sync_enabled: bool = True
    proposal_intake_enabled: bool = True
    outbox_relay_enabled: bool = True
    monitors_enabled: bool = True
    dev_seed: bool = True
    execution_timeout_seconds: int = 20
    targets: dict[str, Target] = field(default_factory=dict)
    ui_links: dict[str, str] = field(default_factory=dict)

    @property
    def local(self) -> bool:
        return self.profile == "local"

    @property
    def session_secret(self) -> bytes:
        """Signing key of the UI's session cookie, derived from the web client secret (stable across restarts)."""
        return hashlib.sha256(("approval-inbox-ui-session:" + self.web_client_secret).encode()).digest()


def load_settings() -> Settings:
    load_env_file(Path(_env("SCM_ENV_FILE", str(REPO_ROOT / "infrastructure" / ".env"))))
    port = int(_env("SCM_APPROVAL_INBOX_PORT", "7118"))
    profile = _env("SCM_PROFILE", "local")
    local = profile == "local"
    user = _env("SCM_LOCAL_DB_USER") if local else None
    password = _env("SCM_LOCAL_DB_PASSWORD") if local else None
    targets = {
        "purchase-order-service": Target("purchase-order-service", "scm-purchase-order-service",
                                         _env("SCM_PURCHASE_ORDER_URL", "http://localhost:7112"),
                                         _env("SCM_PURCHASE_ORDER_UI_URL", "http://localhost:7112")),
        "inventory-service": Target("inventory-service", "scm-inventory-service", _env("SCM_INVENTORY_URL", "http://localhost:7111"),
                                    _env("SCM_INVENTORY_UI_URL", "http://localhost:7111")),
        "order-management-service": Target("order-management-service", "scm-order-management-service",
                                           _env("SCM_ORDER_MANAGEMENT_URL", "http://localhost:7114"),
                                           _env("SCM_ORDER_MANAGEMENT_UI_URL", "http://localhost:7114")),
        "warehouse-outbound-service": Target("warehouse-outbound-service", "scm-warehouse-outbound-service",
                                             _env("SCM_WAREHOUSE_OUTBOUND_URL", "http://localhost:7115"),
                                             _env("SCM_WAREHOUSE_OUTBOUND_UI_URL", "http://localhost:7115")),
    }
    return Settings(
        port=port,
        bind_host=_env("SCM_APPROVAL_INBOX_BIND", "127.0.0.1"),
        public_url=_env("SCM_APPROVAL_INBOX_PUBLIC_URL", f"http://localhost:{port}"),
        profile=profile,
        environment=_env("SCM_ENVIRONMENT", "local"),
        db_host=_env("SCM_MYSQL_HOST", "localhost"),
        db_port=int(_env("SCM_MYSQL_PORT", "3306")),
        db_name=_env("SCM_APPROVAL_INBOX_DB", "scm_ai_hitl_db"),
        db_user=user or "scm_ai_hitl_app",
        db_password=password or _env("SCM_APPROVAL_INBOX_DB_APP_PASSWORD", ""),
        issuer=_env("SCM_KEYCLOAK_ISSUER", "http://localhost:8080/realms/rollingstone-scm"),
        client_secret=_env("SCM_APPROVAL_INBOX_CLIENT_SECRET", ""),
        web_client_secret=_env("SCM_APPROVAL_INBOX_WEB_CLIENT_SECRET", ""),
        kafka_bootstrap=_env("SCM_KAFKA_BOOTSTRAP", "localhost:9094"),
        tenant_sync_enabled=_flag("SCM_TENANT_SYNC_ENABLED", True),
        proposal_intake_enabled=_flag("SCM_PROPOSAL_INTAKE_ENABLED", True),
        outbox_relay_enabled=_flag("SCM_OUTBOX_RELAY_ENABLED", True),
        monitors_enabled=_flag("SCM_MONITORS_ENABLED", True),
        dev_seed=_flag("SCM_DEV_SEED", local),
        execution_timeout_seconds=int(_env("SCM_APPROVAL_EXECUTION_TIMEOUT_SECONDS", "20")),
        targets=targets,
        ui_links={
            "platform": _env("SCM_PLATFORM_UI_URL", "http://localhost:7101"),
            "audit": _env("SCM_AUDIT_UI_URL", "http://localhost:7102"),
            "mcp-gateway": _env("SCM_MCP_GATEWAY_UI_URL", "http://localhost:7117"),
            "purchase-order-service": targets["purchase-order-service"].ui_url,
            "inventory-service": targets["inventory-service"].ui_url,
            "order-management-service": targets["order-management-service"].ui_url,
            "warehouse-outbound-service": targets["warehouse-outbound-service"].ui_url,
        },
    )
