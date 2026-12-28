"""Settings from the environment, with infrastructure/.env as the local source of secrets.

Like the other services, ai-audit runs from its own module folder and reads ../../infrastructure/.env; a variable already
set in the environment wins over the file. Nothing here is ever logged.
"""
from __future__ import annotations

import hashlib
import os
from dataclasses import dataclass, field
from pathlib import Path

MODULE_DIR = Path(__file__).resolve().parents[2]          # platform-services/ai-audit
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
    audience: str = "scm-ai-audit"
    web_client_id: str = "scm-ai-audit-web"
    web_client_secret: str = field(default="", repr=False)
    anchor_key: str = field(default="", repr=False)
    kafka_bootstrap: str = "localhost:9094"
    platform_topic: str = "scm.platform.events.v1"
    audit_topic: str = "scm.audit.events.v1"
    evidence_group: str = "ai-audit-evidence"
    tenant_sync_enabled: bool = True
    evidence_intake_enabled: bool = True
    outbox_relay_enabled: bool = True
    anchor_enabled: bool = True
    anchor_hour_utc: int = 6
    dev_seed: bool = True
    ui_links: dict[str, str] = field(default_factory=dict)

    @property
    def local(self) -> bool:
        return self.profile == "local"

    @property
    def session_secret(self) -> bytes:
        """Signing key of the UI's session cookie, derived from the web client secret (stable across restarts)."""
        return hashlib.sha256(("ai-audit-ui-session:" + self.web_client_secret).encode()).digest()

    @property
    def anchor_secret(self) -> bytes:
        """Key of the anchors' HMAC. Without SCM_AI_AUDIT_ANCHOR_KEY (local only) it is derived from the web client secret,
        which is stable but not separate: set the key for anything beyond a laptop."""
        return hashlib.sha256(("ai-audit-anchor:" + (self.anchor_key or self.web_client_secret)).encode()).digest()


def load_settings() -> Settings:
    load_env_file(Path(_env("SCM_ENV_FILE", str(REPO_ROOT / "infrastructure" / ".env"))))
    port = int(_env("SCM_AI_AUDIT_PORT", "7121"))
    profile = _env("SCM_PROFILE", "local")
    local = profile == "local"
    user = _env("SCM_LOCAL_DB_USER") if local else None
    password = _env("SCM_LOCAL_DB_PASSWORD") if local else None
    return Settings(
        port=port,
        bind_host=_env("SCM_AI_AUDIT_BIND", "127.0.0.1"),
        public_url=_env("SCM_AI_AUDIT_PUBLIC_URL", f"http://localhost:{port}"),
        profile=profile,
        environment=_env("SCM_ENVIRONMENT", "local"),
        db_host=_env("SCM_MYSQL_HOST", "localhost"),
        db_port=int(_env("SCM_MYSQL_PORT", "3306")),
        db_name=_env("SCM_AI_AUDIT_DB", "scm_ai_audit_db"),
        db_user=user or "scm_ai_audit_app",
        db_password=password or _env("SCM_AI_AUDIT_DB_APP_PASSWORD", ""),
        issuer=_env("SCM_KEYCLOAK_ISSUER", "http://localhost:8080/realms/rollingstone-scm"),
        web_client_secret=_env("SCM_AI_AUDIT_WEB_CLIENT_SECRET", ""),
        anchor_key=_env("SCM_AI_AUDIT_ANCHOR_KEY", ""),
        kafka_bootstrap=_env("SCM_KAFKA_BOOTSTRAP", "localhost:9094"),
        evidence_group=_env("SCM_AI_AUDIT_EVIDENCE_GROUP", "ai-audit-evidence"),
        tenant_sync_enabled=_flag("SCM_TENANT_SYNC_ENABLED", True),
        evidence_intake_enabled=_flag("SCM_AI_AUDIT_INTAKE_ENABLED", True),
        outbox_relay_enabled=_flag("SCM_OUTBOX_RELAY_ENABLED", True),
        anchor_enabled=_flag("SCM_AI_AUDIT_ANCHOR_ENABLED", True),
        anchor_hour_utc=int(_env("SCM_AI_AUDIT_ANCHOR_HOUR_UTC", "6")),
        dev_seed=_flag("SCM_DEV_SEED", local),
        ui_links={
            "agent-runtime": _env("SCM_AGENT_RUNTIME_UI_URL", "http://localhost:7120"),
            "llm-gateway": _env("SCM_LLM_GATEWAY_UI_URL", "http://localhost:7119"),
            "approval-inbox": _env("SCM_APPROVAL_INBOX_UI_URL", "http://localhost:7118"),
            "mcp-gateway": _env("SCM_MCP_GATEWAY_UI_URL", "http://localhost:7117"),
            "audit": _env("SCM_AUDIT_UI_URL", "http://localhost:7102"),
            "platform": _env("SCM_PLATFORM_UI_URL", "http://localhost:7101"),
        },
    )
