"""Keycloak tokens: validation and the caller (Actor).

Access tokens must be RS256-signed by the realm, unexpired, and name audience scm-ai-audit. Roles come from the flat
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
# Who may read the AI evidence: the people who answer for AI and for audit.
READER_ROLES = {"platform-admin", "platform-support", "security-admin", "auditor", "tenant-admin", "ai-governance-admin",
                "ai-agent-operator"}
# Who may verify the chain and anchor it now (both only add evidence; nobody can change or delete any).
CHECKER_ROLES = {"platform-admin", "security-admin", "auditor", "tenant-admin", "ai-governance-admin"}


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
