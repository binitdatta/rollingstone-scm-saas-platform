#!/usr/bin/env python3
"""Sends the mistakes a caller makes to every API path of all services. Each must be answered as the caller's mistake (4xx) or,
for a filter a service does not know, normally. A 5xx answer says "our fault" and is a problem.

    python3 tools/api-testing/check-bad-requests.py [port ...]      (about a minute)

 reading   parameters left out, page and size that are not numbers, below zero and far too large, a filter value that does not exist,
           a search with odd characters, a date that is no date, a record name with odd characters, an answer format no service has
 writing   no body, half a JSON document, JSON of the wrong shape, plain text, a method the path does not have
It signs in as a viewer, who may only read, so nothing changes. Secrets come from infrastructure/.env. Standard library only.
Exit code 1 when a service answered with 5xx.
"""
import json, os, re, sys, urllib.error, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = dict(l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))
ENV = {k: v.strip("'\"") for k, v in ENV.items()}
# The API gateway (7100) has no API of its own: it passes calls on.
WHO = {7101: "acme-tenant-viewer", 7102: "audit-acme-viewer", 7103: "ref-acme-viewer", 7104: "ent-acme-viewer", 7105: "item-acme-viewer", 7106: "supplier-acme-viewer",
       7107: "warehouse-acme-viewer", 7108: "customer-acme-viewer", 7109: "carrier-acme-viewer", 7110: "store-acme-viewer", 7111: "inventory-acme-viewer", 7112: "po-acme-viewer",
       7113: "inb-acme-viewer", 7114: "om-acme-viewer", 7115: "wo-acme-viewer", 7116: "ship-acme-viewer", 7117: "mcp-acme-viewer", 7118: "hitl-acme-viewer", 7119: "llm-acme-viewer",
       7120: "agentrt-acme-viewer", 7121: "aiaudit-acme-auditor", 7122: "aiworkers-acme-auditor"}
PYTHON = {7117: "mcp-gateway", 7118: "approval-inbox", 7119: "llm-gateway", 7120: "agent-runtime", 7121: "ai-audit", 7122: "ai-workers"}
AUDITOR = {7121, 7122}                 # an auditor may do a few things there: only bodies that cannot be read are sent
PORTS = [int(p) for p in sys.argv[1:]] or sorted(WHO)
JSON = "application/json"
READING = {"nothing given": "", "page is a word": "page=abc&size=abc", "page below zero": "page=-1&size=-5", "size far too large": "size=999999999", "page far too large": "page=999999999&size=100",
           "a search with odd characters": "q=%F0%9F%98%80%27%25_%5C&search=%F0%9F%98%80&facility=%F0%9F%98%80&code=%F0%9F%98%80&item=%F0%9F%98%80&owner=%F0%9F%98%80&number=%F0%9F%98%80",
           "unknown values": "status=NOPE&type=NOPE&sort=NOPE,desc&level=NOPE&hours=x&days=x", "no date": "from=yesterday&to=32.13.2026&date=x&asOf=x&at=x&since=x"}
WRITING = {"no body": (None, JSON), "half a document": (b'{"a": ', JSON), "a list": (b'["a"]', JSON), "a word": (b'"a"', JSON),
           "values of the wrong shape": (b'{"lines": "x", "quantity": "many", "version": {}, "name": []}', JSON), "plain text": (b"hello", "text/plain")}
ODD = ("%27%22%3Cx%3E", "0", "x" * 300, "%F0%9F%98%80")
problems, tried = [], 0


def call(method, url, token, body=None, headers=None):
    h = {"Accept": JSON, "Authorization": "Bearer " + token, **(headers or {})}
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=body, headers=h, method=method), timeout=30) as r:
            return r.status, ""
    except urllib.error.HTTPError as e:
        return e.code, e.read()[:200].decode("utf-8", "replace")


def token(who):
    key = "SCM_TEST_" + who.upper().replace("-", "_") + "_SECRET"
    data = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": "scm-test-" + who, "client_secret": ENV[key]}).encode()
    with urllib.request.urlopen("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", data) as r:
        return json.load(r)["access_token"]


def paths(port):
    """Every API path with its methods; {x} stands where a record is named."""
    if port in PYTHON:
        name = PYTHON[port]
        src = open(os.path.join(ROOT, "platform-services", name, "src", name.replace("-", "_"), "api.py"), encoding="utf-8").read()
        return [(m.upper(), re.sub(r"<[^>]*>", "{x}", "/api/v1" + p)) for m, p in re.findall(r'@bp\.(get|post|put|delete|patch)\("([^"]*)"', src)]
    with urllib.request.urlopen(f"http://localhost:{port}/v3/api-docs", timeout=30) as r:
        doc = json.load(r)
    return [(m.upper(), p) for p, ms in doc["paths"].items() for m in ms if m in ("get", "post", "put", "delete", "patch") and p.startswith("/api/")]


def named(path, record):
    return re.sub(r"\{[^}]*\}", record, path)


def service(port):
    t, base, found = token(WHO[port]), f"http://localhost:{port}", paths(port)

    def send(what, method, path, record="no-such-record", query="", body=None, headers=None):
        global tried
        tried += 1
        status, text = call(method, base + named(path, record) + query, t, body, headers)
        if status >= 500:
            problems.append(f"{port} {what}: {method} {path} answered {status} {text[:160]}")

    for m, p in found:
        if m == "GET":
            if "stream" in p:
                continue
            for what, q in READING.items():
                send(what, m, p, query="?" + q if q else "")
            send("an answer format no service has", m, p, headers={"Accept": "application/xml"})
            for odd in ODD if "{" in p else ():
                send("an odd record name", m, p, odd)
        else:
            for what, (body, kind) in WRITING.items():
                if port not in AUDITOR or what not in ("no body", "plain text"):
                    send(what, m, p, body=body, headers={"Content-Type": kind, "Idempotency-Key": "check-bad-requests", "If-Match": '"0"'})
    for p in sorted({p for _, p in found}):
        m = next((x for x in ("PATCH", "DELETE") if (x, p) not in found), None)
        if m:
            send("a method the path does not have", m, p)
    return f"{port}: {len(found)} API paths"


with ThreadPoolExecutor(6) as pool:
    for line in pool.map(service, PORTS):
        print(" ", line)
for p in problems:
    print("PROBLEM", p)
print(f"{tried} mistakes sent, {len(problems)} answered as our fault")
sys.exit(1 if problems else 0)
