"""The AI employees' own Keycloak identities: client-credentials tokens, cached until shortly before they expire.

An agent's token is what both gateways see: mcp-gateway exchanges it for each SCM service (the service's audit names the
agent), llm-gateway meters and budgets the agent by it. So it must carry both audiences (scm-mcp-gateway and
scm-llm-gateway), the realm role ai-agent and the agent's tenant. check() says which of these is missing, for the
AI employees page. The secret comes from infrastructure/.env (the variable the catalog names); it is never logged, and
neither is a token.
"""
from __future__ import annotations

import base64
import json
import os
import threading
import time
from dataclasses import dataclass

import httpx

from .config import Settings

NEEDED_AUDIENCES = ("scm-mcp-gateway", "scm-llm-gateway")


class IdentityError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


@dataclass(frozen=True)
class AgentIdentity:
    tenant_id: str
    client_id: str
    secret_env: str


def claims_of(token: str) -> dict:
    """The token's claims, unverified: only to show and check what Keycloak put in it (the gateways verify it)."""
    part = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))


class TokenSource:
    def __init__(self, settings: Settings):
        self._s = settings
        self._cache: dict[str, tuple[float, str]] = {}
        self._lock = threading.Lock()

    def token(self, ident: AgentIdentity) -> str:
        with self._lock:
            hit = self._cache.get(ident.client_id)
            if hit and hit[0] - 30 > time.time():
                return hit[1]
        secret = os.environ.get(ident.secret_env, "")
        if not secret:
            raise IdentityError("NO_SECRET", f"{ident.secret_env} is not set in infrastructure/.env")
        try:
            r = httpx.post(self._s.token_url, data={"grant_type": "client_credentials", "client_id": ident.client_id,
                                                    "client_secret": secret}, timeout=10)
        except httpx.HTTPError as e:
            raise IdentityError("IDP_UNAVAILABLE", f"Keycloak is not reachable ({type(e).__name__})") from e
        if r.status_code != 200:
            try:
                err = r.json()
                why = f"{err.get('error')}: {err.get('error_description')}"
            except ValueError:
                why = f"HTTP {r.status_code}"
            raise IdentityError("TOKEN_REFUSED", f"Keycloak refused a token for {ident.client_id} ({why})")
        body = r.json()
        token = body["access_token"]
        exp = float(claims_of(token).get("exp", time.time() + int(body.get("expires_in", 60))))
        with self._lock:
            self._cache[ident.client_id] = (exp, token)
        return token

    def forget(self, client_id: str) -> None:
        with self._lock:
            self._cache.pop(client_id, None)

    def check(self, ident: AgentIdentity) -> dict:
        """What the agent's token holds and what is wrong with it: {status, problems[], claims{...}}."""
        self.forget(ident.client_id)
        try:
            c = claims_of(self.token(ident))
        except IdentityError as e:
            return {"status": e.code, "problems": [str(e)], "claims": {}}
        aud = c.get("aud") or []
        aud = [aud] if isinstance(aud, str) else list(aud)
        roles = c.get("roles") or []
        tenant = c.get("tenant_id")
        problems = [f"audience {a} is missing: the agent's Keycloak client needs an audience mapper for it" for a in NEEDED_AUDIENCES
                    if a not in aud]
        if "ai-agent" not in roles:
            problems.append("realm role ai-agent is missing: the gateways refuse the agent")
        if tenant != ident.tenant_id:
            problems.append(f"tenant_id is {tenant!r}, not the agent's tenant")
        status = "HEALTHY" if not problems else ("MISSING_AUDIENCE" if any("audience" in p for p in problems) else "MISCONFIGURED")
        return {"status": status, "problems": problems,
                "claims": {"sub": c.get("sub"), "azp": c.get("azp"), "aud": aud, "roles": roles, "tenant_id": tenant,
                           "lifetimeSeconds": int(c.get("exp", 0)) - int(c.get("iat", 0))}}
