"""Calls to the other services, as the worker's own identity in the case's tenant (Kai: scm-ai-workers-<tenant>, Riley:
scm-ai-workers-procurement-<tenant>, Morgan: scm-ai-workers-fulfillment-<tenant>, Quinn: scm-ai-workers-wave-<tenant>).

It may read what the worker needs and give an AI employee a task; it can change nothing. PeerDown: try again later, nothing is lost.
PeerRefused: the other service understood and said no.
"""
from __future__ import annotations

import re
import threading
import time

import httpx

from .config import Settings
from .identity import AgentIdentity, IdentityError, TokenSource


class PeerDown(Exception):
    """No usable answer: not reachable, an error of its own, or no sign-in. `sent`: the request may have arrived."""

    def __init__(self, peer: str, message: str, sent: bool = False):
        super().__init__(message)
        self.peer = peer
        self.sent = sent


class PeerRefused(Exception):
    def __init__(self, peer: str, status: int, code: str, message: str):
        super().__init__(message)
        self.peer, self.status, self.code = peer, status, code


class Client:
    """The peers as seen by one tenant's service identity."""

    def __init__(self, peers: "Peers", tenant_id: str, tenant_code: str, worker: str = ""):
        self.peers, self.tenant_id, self.tenant_code = peers, tenant_id, tenant_code
        self.identity = AgentIdentity(tenant_id, "scm-ai-workers-" + worker + tenant_code.lower(),
                                      "SCM_AI_WORKERS_" + re.sub(r"[^A-Z0-9]", "_", (worker + tenant_code).upper()) + "_SECRET")

    def call(self, peer: str, method: str, path: str, params: dict | None = None, body: dict | None = None, headers: dict | None = None) -> dict:
        return self.peers.call(self.identity, peer, method, path, params, body, headers)

    def get(self, peer: str, path: str, **params) -> dict:
        return self.call(peer, "GET", path, {k: v for k, v in params.items() if v is not None})


class Peers:
    def __init__(self, settings: Settings, tokens: TokenSource | None = None, transport: httpx.BaseTransport | None = None):
        self.settings = settings
        self.tokens = tokens or TokenSource(settings)
        self.http = httpx.Client(timeout=httpx.Timeout(20, connect=3), transport=transport)
        self._mode: tuple[float, dict] | None = None
        self._lock = threading.Lock()

    def client(self, tenant_id: str, tenant_code: str, worker: str = "") -> Client:
        return Client(self, tenant_id, tenant_code, worker)

    def call(self, ident: AgentIdentity, peer: str, method: str, path: str, params, body, headers) -> dict:
        try:
            token = self.tokens.token(ident)
        except IdentityError as e:
            raise PeerDown(peer, f"This service cannot sign in for the tenant: {e}") from e
        try:
            r = self.http.request(method, self.settings.peer_urls[peer].rstrip("/") + path, params=params, json=body,
                                  headers={"Authorization": "Bearer " + token, **(headers or {})})
        except (httpx.ConnectError, httpx.ConnectTimeout) as e:
            raise PeerDown(peer, f"{peer} is not reachable") from e
        except httpx.HTTPError as e:
            raise PeerDown(peer, f"{peer} did not answer in time ({type(e).__name__})", sent=True) from e
        if r.status_code == 401:
            self.tokens.forget(ident.client_id)
            raise PeerDown(peer, f"{peer} did not accept this service's sign-in")
        if r.status_code >= 500:
            raise PeerDown(peer, f"{peer} answered with an error of its own ({r.status_code})", sent=True)
        try:
            data = r.json()
        except ValueError as e:
            raise PeerDown(peer, f"{peer} gave an answer that is not JSON", sent=True) from e
        if r.status_code >= 400:
            raise PeerRefused(peer, r.status_code, str(data.get("errorCode") or f"HTTP_{r.status_code}"), str(data.get("detail") or "refused"))
        return data

    def modes(self) -> dict:
        """Which services answer, and whether Claude is live or simulated (cached 20 s; public status pages, no sign-in)."""
        with self._lock:
            if self._mode and time.monotonic() - self._mode[0] < 20:
                return self._mode[1]
        out: dict = {"providerMode": None}
        for peer in self.settings.peer_urls:
            try:
                out[peer] = "UP" if self.http.get(self.settings.peer_urls[peer].rstrip("/") + "/actuator/health", timeout=2).status_code == 200 else "DOWN"
            except httpx.HTTPError:
                out[peer] = "DOWN"
        try:
            out["providerMode"] = self.http.get(self.settings.peer_urls["llm-gateway"].rstrip("/") + "/actuator/info", timeout=2).json().get("providerMode")
        except (httpx.HTTPError, ValueError):
            pass
        with self._lock:
            self._mode = (time.monotonic(), out)
        return out
