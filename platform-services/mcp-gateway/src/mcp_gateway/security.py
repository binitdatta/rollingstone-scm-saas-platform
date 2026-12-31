"""Keycloak tokens: validation, the caller (Actor), and the MCP endpoints' token verifier.

Access tokens must be RS256-signed by the realm, unexpired, and name audience scm-mcp-gateway. Roles come from the flat
`roles` claim (client scope scm-claims), the tenant from `tenant_id`. Tokens are never logged or stored; the ledger keeps
only the client id and subject.
"""
from __future__ import annotations

import hashlib
import threading
from dataclasses import dataclass, field
from typing import Any

import jwt
from jwt import PyJWKClient

from mcp.server.auth.provider import AccessToken

from .config import Settings

PLATFORM_STAFF = {"platform-admin", "platform-support"}
AGENT_ROLE = "ai-agent"
# Who may use the REST API and UI, and what for.
READER_ROLES = {"platform-admin", "platform-support", "tenant-admin", "tenant-viewer", "ai-agent-operator",
                "ai-governance-admin", "auditor"}
GOVERNOR_ROLES = {"platform-admin", "tenant-admin", "ai-governance-admin"}           # grants, policies, tools on/off
OPERATOR_ROLES = {"platform-admin", "tenant-admin", "ai-governance-admin", "ai-agent-operator"}   # withdraw proposals
# The MCP SDK checks "scopes"; the agent role is offered to it as this pseudo-scope so a caller without the role is
# refused with 403 before any tool runs.
AGENT_SCOPE = "scm-role:ai-agent"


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
    def is_agent(self) -> bool:
        return AGENT_ROLE in self.roles

    @property
    def actor_type(self) -> str:
        if self.is_agent:
            return "AI_AGENT"
        return "SERVICE" if (self.username or "").startswith("service-account-") else "USER"

    @property
    def display(self) -> str:
        """Who did it, as stored in created_by/updated_by."""
        if self.username and not self.username.startswith("service-account-"):
            return self.username
        return self.client_id or self.subject

    def has_any(self, roles: set[str]) -> bool:
        return bool(self.roles & set(roles))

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


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class McpTokenVerifier:
    """TokenVerifier of the MCP SDK: a valid gateway token becomes an AccessToken (claims kept for the tools)."""

    def __init__(self, verifier: JwtVerifier):
        self._v = verifier

    async def verify_token(self, token: str) -> AccessToken | None:
        import anyio

        try:
            claims = await anyio.to_thread.run_sync(self._v.decode, token, self._v._s.audience)
        except AuthError:
            return None
        actor = Actor.from_claims(claims)
        scopes = str(claims.get("scope") or "").split()
        if actor.is_agent:
            scopes.append(AGENT_SCOPE)
        return AccessToken(token=token, client_id=actor.client_id or "", scopes=scopes, expires_at=claims.get("exp"),
                           subject=actor.subject, claims=claims)
