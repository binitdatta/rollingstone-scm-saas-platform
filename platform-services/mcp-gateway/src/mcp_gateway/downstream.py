"""Calls to the Java services on an agent's behalf.

Keycloak standard token exchange (RFC 8693, Keycloak v2): the gateway (confidential client scm-mcp-gateway) presents the
agent's own token as subject_token and asks for a token whose audience is the one service it is about to call. The new
token keeps the agent as subject, its realm roles (ai-agent, tenant-viewer) and its tenant_id, so the service applies
its own tenant scope and role checks, and its audit names the agent - never the gateway.

Exchanged tokens are cached per (agent token, audience) until shortly before they expire. Neither token is logged.
"""
from __future__ import annotations

import hashlib
import json
import time
from dataclasses import dataclass
from typing import Any

import anyio
import httpx

from .config import Downstream, Settings

TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange"
ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"


class ExchangeError(Exception):
    def __init__(self, status: int, error: str, description: str):
        super().__init__(f"{error}: {description}")
        self.status = status
        self.error = error
        self.description = description


@dataclass
class DownstreamResponse:
    status: int
    body: Any
    raw: bytes

    @property
    def ok(self) -> bool:
        return 200 <= self.status < 300

    def problem(self) -> str:
        """The service's own explanation (RFC 9457 errorCode + detail), for the model to read."""
        if isinstance(self.body, dict):
            code = self.body.get("errorCode") or self.body.get("title") or ""
            detail = self.body.get("detail") or ""
            return f"{code}: {detail}".strip(": ")
        return self.raw[:300].decode("utf-8", "replace")


class TokenExchanger:
    def __init__(self, settings: Settings, http: httpx.AsyncClient):
        self._s = settings
        self._http = http
        self._cache: dict[tuple[str, str], tuple[str, float]] = {}
        self._lock = anyio.Lock()

    async def exchange(self, subject_token: str, audience: str) -> str:
        key = (hashlib.sha256(subject_token.encode()).hexdigest(), audience)
        now = time.time()
        hit = self._cache.get(key)
        if hit and hit[1] - 30 > now:
            return hit[0]
        try:
            r = await self._http.post(self._s.issuer + "/protocol/openid-connect/token", timeout=10,
                                      auth=(self._s.client_id, self._s.client_secret),
                                      data={"grant_type": TOKEN_EXCHANGE, "subject_token": subject_token,
                                            "subject_token_type": ACCESS_TOKEN_TYPE, "requested_token_type": ACCESS_TOKEN_TYPE,
                                            "audience": audience})
        except httpx.HTTPError as e:
            raise ExchangeError(503, "idp_unavailable", type(e).__name__) from e
        if r.status_code != 200:
            try:
                b = r.json()
            except ValueError:
                b = {}
            raise ExchangeError(r.status_code, str(b.get("error") or "exchange_failed"),
                                str(b.get("error_description") or r.reason_phrase))
        b = r.json()
        token = b["access_token"]
        expires = now + int(b.get("expires_in") or 60)
        async with self._lock:
            if len(self._cache) > 5000:
                self._cache = {k: v for k, v in self._cache.items() if v[1] > now}
            self._cache[key] = (token, expires)
        return token


class DownstreamClient:
    def __init__(self, http: httpx.AsyncClient):
        self._http = http

    async def get(self, d: Downstream, path: str, params: dict[str, Any] | None, token: str, timeout: float,
                  correlation_id: str) -> DownstreamResponse:
        clean = {k: v for k, v in (params or {}).items() if v is not None and v != ""}
        r = await self._http.get(d.base_url + path, params=clean, timeout=timeout,
                                 headers={"Authorization": "Bearer " + token, "Accept": "application/json",
                                          "X-Correlation-Id": correlation_id})
        raw = r.content
        try:
            body = json.loads(raw) if raw else None
        except ValueError:
            body = None
        return DownstreamResponse(r.status_code, body, raw)

    async def health(self, d: Downstream) -> str:
        try:
            r = await self._http.get(d.base_url + "/actuator/health", timeout=3)
            return "UP" if r.status_code == 200 and (r.json() or {}).get("status") == "UP" else "DOWN"
        except (httpx.HTTPError, ValueError):
            return "DOWN"
