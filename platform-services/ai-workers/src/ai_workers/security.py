"""Keycloak tokens: validation and the caller (Actor).

Access tokens must be RS256-signed by the realm, unexpired, and name audience scm-ai-workers. Roles come from the flat
`roles` claim (client scope scm-claims), the tenant from `tenant_id`. Tokens are never logged or stored.
"""
from __future__ import annotations

import threading
from dataclasses import dataclass, field
from typing import Any

import jwt
from jwt import PyJWKClient

from .config import Settings

PLATFORM_STAFF = {"platform-admin", "platform-support"}
# Every worker works for people of one trade (Worker.people): they and the roles below work on its cases (ask again, close
# with a note, look now). A buyer does not see Kai's cases, and a warehouse supervisor not Riley's.
ACT_ROLES = {"ai-agent-operator", "ai-governance-admin", "tenant-admin"}
SETTINGS_ROLES = {"ai-governance-admin", "tenant-admin"}
# (not tenant-viewer: a case shows the system quantity of blind counts that are still on the floor).
ALL_WORKERS_ROLES = PLATFORM_STAFF | ACT_ROLES | {"security-admin", "auditor"}
READER_ROLES = ALL_WORKERS_ROLES | {"inventory-controller", "warehouse-supervisor", "warehouse-manager", "procurement-buyer", "procurement-manager",
                                    "order-manager", "customer-service-agent"}

# Who enters reorder points and target levels.
LEVEL_ROLES = {"procurement-buyer", "procurement-manager", "tenant-admin"}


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
        """Platform people without a tenant: they choose the tenant they look at (security-admin included)."""
        return self.tenant_id is None and bool(self.roles & (PLATFORM_STAFF | {"security-admin", "auditor"}))

    @property
    def actor_type(self) -> str:
        if "ai-agent" in self.roles:
            return "AI_AGENT"
        return "SERVICE" if (self.username or "").startswith("service-account-") else "USER"

    @property
    def display(self) -> str:
        if self.username and not self.username.startswith("service-account-"):
            return self.username
        return self.client_id or self.subject

    def has_any(self, roles: set[str] | frozenset[str]) -> bool:
        return bool(self.roles & set(roles))

    def may_read(self, worker) -> bool:
        return self.has_any(ALL_WORKERS_ROLES | worker.people)

    def may_act(self, worker) -> bool:
        return self.tenant_id is not None and self.has_any(ACT_ROLES | worker.people)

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
