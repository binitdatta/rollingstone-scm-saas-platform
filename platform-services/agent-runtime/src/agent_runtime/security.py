"""Keycloak tokens: validation and the caller (Actor).

Access tokens must be RS256-signed by the realm, unexpired, and name audience scm-agent-runtime. Roles come from the flat
`roles` claim (client scope scm-claims), the tenant from `tenant_id`. Tokens are never logged or stored.

Who may do what (the REST API /api/v1 and the UI; AI agents themselves are refused: they work here, they do not call in):
  readers     see the AI employees, their runs and timelines (the roles below, of their own tenant; platform staff any).
  assigners   give an AI employee a task and cancel runs: AI operators, AI governance, tenant admins, and the business
              people an agent works for (a buyer may ask the AI buyer, an order manager the AI order desk, ...).
  governors   pause and resume an AI employee, change its instructions and limits (a new version), check its identity.
"""
from __future__ import annotations

import threading
from dataclasses import dataclass, field
from typing import Any

import jwt
from jwt import PyJWKClient

from .config import Settings

PLATFORM_STAFF = {"platform-admin", "platform-support"}
AGENT_ROLE = "ai-agent"
DISPATCHER_ROLE = "ai-work-dispatcher"      # ai-workers: gives an AI employee the cases it found, and follows them. Nothing else.
BUSINESS_ROLES = {"procurement-buyer", "procurement-manager", "order-manager", "customer-service-agent", "inventory-controller",
                  "warehouse-supervisor", "warehouse-manager", "finance-analyst"}
READER_ROLES = {"platform-admin", "platform-support", "tenant-admin", "tenant-viewer", "auditor", "ai-governance-admin",
                "ai-agent-operator", DISPATCHER_ROLE} | BUSINESS_ROLES
ASSIGNER_ROLES = {"ai-agent-operator", "ai-governance-admin", "tenant-admin", DISPATCHER_ROLE}     # any agent; business roles: their agents
GOVERNOR_ROLES = {"platform-admin", "tenant-admin", "ai-governance-admin"}


class AuthError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code


@dataclass(frozen=True)
class Actor:
    subject: str
    client_id: str | None
    username: str | None
    name: str | None
    tenant_id: str | None
    roles: frozenset[str]
    issuer: str
    claims: dict[str, Any] = field(default_factory=dict, compare=False, repr=False)

    @property
    def is_staff(self) -> bool:
        return self.tenant_id is None and bool(self.roles & PLATFORM_STAFF)

    @property
    def actor_type(self) -> str:
        if "ai-agent" in self.roles:
            return "AI_AGENT"
        return "SERVICE" if (self.username or "").startswith("service-account-") else "USER"

    @property
    def display(self) -> str:
        """Who did it, as stored in created_by/updated_by and shown on decisions."""
        if self.username and not self.username.startswith("service-account-"):
            return self.username
        return self.client_id or self.subject

    def has_any(self, roles: set[str] | frozenset[str]) -> bool:
        return bool(self.roles & set(roles))

    def info(self) -> dict[str, Any]:
        return {"type": self.actor_type, "subject": self.subject, "clientId": self.client_id, "issuer": self.issuer}

    @staticmethod
    def from_claims(claims: dict[str, Any]) -> "Actor":
        roles = claims.get("roles") or []
        if isinstance(roles, str):
            roles = [roles]
        tenant = claims.get("tenant_id")
        if isinstance(tenant, list):
            tenant = tenant[0] if tenant else None
        return Actor(subject=str(claims.get("sub") or ""), client_id=claims.get("azp") or claims.get("client_id"),
                     username=claims.get("preferred_username"), name=claims.get("name"), tenant_id=tenant or None,
                     roles=frozenset(str(r) for r in roles), issuer=str(claims.get("iss") or ""), claims=claims)


class JwtVerifier:
    def __init__(self, settings: Settings):
        self._s = settings
        self._jwks = PyJWKClient(settings.issuer + "/protocol/openid-connect/certs", cache_keys=True, lifespan=300, timeout=5)
        self._lock = threading.Lock()

    def decode(self, token: str, audience: str | None) -> dict[str, Any]:
        try:
            with self._lock:
                key = self._jwks.get_signing_key_from_jwt(token).key
            options = {"require": ["exp", "iat", "iss", "sub"], "verify_aud": audience is not None}
            return jwt.decode(token, key, algorithms=["RS256"], audience=audience, issuer=self._s.issuer, leeway=30,
                              options=options)
        except jwt.PyJWKClientConnectionError as e:
            raise AuthError(503, "IDP_UNAVAILABLE", "Signing keys of the identity provider are not available") from e
        except (jwt.InvalidTokenError, jwt.PyJWKClientError) as e:      # also a token signed with no key, or with one Keycloak does not have
            raise AuthError(401, "INVALID_TOKEN", "The bearer token is not valid: " + type(e).__name__) from e

    def actor(self, token: str) -> Actor:
        return Actor.from_claims(self.decode(token, self._s.audience))
