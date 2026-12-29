"""This service's own Keycloak identities, one per tenant (scm-ai-workers-<tenant>): client-credentials tokens, cached until
shortly before they expire. Role ai-work-dispatcher: read inventory, give an AI employee a task, follow the task. The secret
comes from infrastructure/.env; neither a secret nor a token is ever logged.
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
