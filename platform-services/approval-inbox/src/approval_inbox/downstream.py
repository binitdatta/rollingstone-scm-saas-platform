"""Calls to the domain services as the approving person.

Keycloak standard token exchange (RFC 8693, Keycloak v2): the inbox (confidential client scm-approval-inbox) presents the
approver's own token - from their UI session, or the bearer token of their API call - as subject_token and asks for a
token whose audience is the one service that carries the action out. The new token keeps the person as subject with
their realm roles and tenant, so the domain service applies its own role checks to them and its audit names them.

No token is cached, logged or stored: an approval is a rare, deliberate act, and the person's token is used once.
"""
from __future__ import annotations

import json
from dataclasses import dataclass
from typing import Any

import httpx

from .config import Settings, Target

TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange"
ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
SOURCE_SYSTEM = "AI-APPROVAL-INBOX"


class ExchangeError(Exception):
    def __init__(self, status: int, error: str, description: str):
        super().__init__(f"{error}: {description}")
        self.status = status
        self.error = error
        self.description = description


@dataclass
class DomainResponse:
    status: int
    body: Any
    raw: bytes

    @property
    def ok(self) -> bool:
        return 200 <= self.status < 300

    def problem(self) -> str:
        """The service's own explanation (RFC 9457 errorCode + detail)."""
        if isinstance(self.body, dict):
            code = self.body.get("errorCode") or self.body.get("title") or ""
            detail = self.body.get("detail") or ""
            return f"{code}: {detail}".strip(": ")
        return self.raw[:300].decode("utf-8", "replace")


class TokenExchanger:
    def __init__(self, settings: Settings, http: httpx.Client):
        self._s = settings
        self._http = http

    def exchange(self, subject_token: str, audience: str) -> str:
        try:
            r = self._http.post(self._s.issuer + "/protocol/openid-connect/token", timeout=10,
                                auth=(self._s.client_id, self._s.client_secret),
                                data={"grant_type": TOKEN_EXCHANGE, "subject_token": subject_token, "subject_token_type": ACCESS_TOKEN_TYPE,
                                      "requested_token_type": ACCESS_TOKEN_TYPE, "audience": audience})
        except httpx.HTTPError as e:
            raise ExchangeError(503, "idp_unavailable", type(e).__name__) from e
        if r.status_code != 200:
            try:
                b = r.json()
            except ValueError:
                b = {}
            raise ExchangeError(r.status_code, str(b.get("error") or "exchange_failed"), str(b.get("error_description") or r.reason_phrase))
        return r.json()["access_token"]


class DomainClient:
    def __init__(self, http: httpx.Client, timeout: float):
        self._http = http
        self._timeout = timeout

    def call(self, target: Target, method: str, path: str, body: Any, token: str, idempotency_key: str,
             correlation_id: str) -> DomainResponse:
        r = self._http.request(method, target.base_url + path, json=body, timeout=self._timeout,
                               headers={"Authorization": "Bearer " + token, "Accept": "application/json", "Idempotency-Key": idempotency_key,
                                        "X-Source-System": SOURCE_SYSTEM, "X-Correlation-Id": correlation_id})
        raw = r.content
        try:
            parsed = json.loads(raw) if raw else None
        except ValueError:
            parsed = None
        return DomainResponse(r.status_code, parsed, raw)

    def health(self, target: Target) -> str:
        try:
            r = self._http.get(target.base_url + "/actuator/health", timeout=3)
            return "UP" if r.status_code == 200 and (r.json() or {}).get("status") == "UP" else "DOWN"
        except (httpx.HTTPError, ValueError):
            return "DOWN"
