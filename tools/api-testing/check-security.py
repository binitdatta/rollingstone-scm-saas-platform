#!/usr/bin/env python3
"""Tries to get past the doors of all 23 services. Every attempt must be refused, and none may break a service.

    python3 tools/api-testing/check-security.py [port ...]      (about a minute)

 1. every API path and method without a token, with a changed token, with an unsigned token, and with a real token of another service
 2. every write as ACME's viewer, who may only read
 3. ACME's records asked for by GLOBEX, also when GLOBEX claims to be ACME in the X-Tenant-Id header
 4. pages: without a sign-in, a form without its security code, the security headers, the session cookie
It uses record names that do not exist and empty bodies, so nothing changes even if a door were open. Secrets come from infrastructure/.env.
Standard library only. Exit code 1 when an attempt gets through.
"""
import base64, http.cookiejar, json, os, re, sys, urllib.error, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = dict(l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))
ENV = {k: v.strip("'\"") for k, v in ENV.items()}
# port: (viewer of ACME, somebody of GLOBEX)
WHO = {7101: ("acme-tenant-viewer", "globex-tenant-admin"), 7102: ("audit-acme-viewer", None), 7100: (None, None),
       7103: ("ref-acme-viewer", "ref-globex-steward"), 7104: ("ent-acme-viewer", "ent-globex-steward"), 7105: ("item-acme-viewer", "item-globex-steward"),
       7106: ("supplier-acme-viewer", "supplier-globex-steward"), 7107: ("warehouse-acme-viewer", "warehouse-globex-steward"),
       7108: ("customer-acme-viewer", "customer-globex-steward"), 7109: ("carrier-acme-viewer", "carrier-globex-steward"),
       7110: ("store-acme-viewer", "store-globex-steward"), 7111: ("inventory-acme-viewer", "inventory-globex-associate"),
       7112: ("po-acme-viewer", "po-globex-buyer"), 7113: ("inb-acme-viewer", "inb-globex-associate"), 7114: ("om-acme-viewer", "om-globex-orders"),
       7115: ("wo-acme-viewer", "wo-globex-manager"), 7116: ("ship-acme-viewer", "ship-globex-manager"), 7117: ("mcp-acme-viewer", "mcp-globex-governor"),
       7118: ("hitl-acme-viewer", "hitl-globex-buyer"), 7119: ("llm-acme-viewer", "llm-globex-governor"), 7120: ("agentrt-acme-viewer", "agentrt-globex-operator"),
       7121: ("aiaudit-acme-auditor", "aiaudit-globex-auditor"), 7122: ("aiworkers-acme-auditor", "aiworkers-globex-admin")}
PYTHON = {7117: "mcp-gateway", 7118: "approval-inbox", 7119: "llm-gateway", 7120: "agent-runtime", 7121: "ai-audit", 7122: "ai-workers"}
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
OPEN = re.compile(r"^/(v3/api-docs|swagger)|^/actuator/(health|info)")
PORTS = [int(p) for p in sys.argv[1:]] or sorted(WHO)
problems, tried = [], 0


def call(method, url, token=None, body=None, headers=None):
    h = {"Accept": "application/json", **(headers or {})}
    if token:
        h["Authorization"] = "Bearer " + token
    if body is not None:
        h["Content-Type"] = "application/json"
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=body, headers=h, method=method), timeout=30) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


def token(who):
    if not who:
        return None
    key = "SCM_TEST_" + who.upper().replace("-", "_") + "_SECRET"
    data = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": "scm-test-" + who, "client_secret": ENV[key]}).encode()
    try:
        with urllib.request.urlopen("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", data) as r:
            return json.load(r)["access_token"]
    except urllib.error.HTTPError as e:
        sys.exit(f"no token for scm-test-{who}: HTTP {e.code}")


def changed(t):
    """The same token, saying it is a platform admin of another company, with the old signature."""
    head, claims, sig = t.split(".")
    c = json.loads(base64.urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))
    c["roles"] = ["platform-admin", "tenant-admin"]
    return ".".join([head, base64.urlsafe_b64encode(json.dumps(c).encode()).rstrip(b"=").decode(), sig])


def unsigned(t):
    head = base64.urlsafe_b64encode(b'{"alg":"none","typ":"JWT"}').rstrip(b"=").decode()
    return head + "." + changed(t).split(".")[1] + "."


def paths(port):
    """Every API path with its methods; names in it are replaced by a record that does not exist."""
    if port in PYTHON:
        name = PYTHON[port]
        src = open(os.path.join(ROOT, "platform-services", name, "src", name.replace("-", "_"), "api.py"), encoding="utf-8").read()
        found = [(m.upper(), "/api/v1" + p) for m, p in re.findall(r'@bp\.(get|post|put|delete|patch)\("([^"]*)"', src)]
        return [(m, re.sub(r"<[^>]*>", "no-such-record", re.sub(r"<int:[^>]*>", "999999999", p))) for m, p in found]
    doc = json.loads(call("GET", f"http://localhost:{port}/v3/api-docs")[1])
    return [(m.upper(), re.sub(r"\{[^}]*\}", "no-such-record", p)) for p, ms in doc["paths"].items() for m in ms if m in ("get", "post", "put", "delete", "patch") and not OPEN.search(p)]


def expect(port, what, method, path, answer, allowed):
    global tried
    tried += 1
    if answer[0] not in allowed:
        problems.append(f"{port} {what}: {method} {path} answered {answer[0]} {answer[1][:140]}")


def doors(port, viewer, other):
    base, all_paths = f"http://localhost:{port}", paths(port)
    for m, p in all_paths:
        body = b"{}" if m != "GET" else None
        expect(port, "no token", m, p, call(m, base + p, None, body), (401,))
        expect(port, "token of another service", m, p, call(m, base + p, other, body), (401, 403))
        if viewer and m != "GET" and "auditor" not in WHO[port][0]:      # an auditor may check and sign the evidence chain
            s, t = call(m, base + p, viewer, body, {"Idempotency-Key": "check-security", "If-Match": '"0"'})
            expect(port, "a viewer writes", m, p, (s, t), (400, 401, 403, 404, 405, 409, 412, 415, 422, 428))
    if viewer:
        m, p = next(x for x in all_paths if x[0] == "GET")
        for what, t in (("changed token", changed(viewer)), ("unsigned token", unsigned(viewer)), ("nonsense token", "abc.def.ghi")):
            expect(port, what, m, p, call(m, base + p, t), (401,))
    return len(all_paths)


def names(value, out):
    """Codes and numbers that name a record, as lists show them."""
    if isinstance(value, dict):
        for k, v in value.items():
            if isinstance(v, str) and re.search(r"(Number|Code|Id|^code|^number)$", k) and 3 < len(v) < 64 and k != "tenantId":
                out.add(v)
            names(v, out)
    elif isinstance(value, list):
        for v in value[:5]:
            names(v, out)
    return out


def tenants(port, viewer, globex):
    """What GLOBEX gets from every list must not be ACME's, whoever GLOBEX says it is."""
    base, n = f"http://localhost:{port}", 0
    for m, p in paths(port):
        if m != "GET" or "no-such-record" in p or "999999999" in p:
            continue
        s, mine = call("GET", base + p, viewer)
        if s != 200 or ACME not in mine and len(mine) < 40:
            continue
        s, spoof = call("GET", base + p, globex, headers={"X-Tenant-Id": ACME})
        n += 1
        if s == 200 and f'"tenantId":"{ACME}"' in spoof.replace(" ", ""):
            problems.append(f"{port} GLOBEX as ACME: GET {p} returned ACME's data")
        elif s >= 500:
            problems.append(f"{port} GLOBEX as ACME: GET {p} answered {s}")
        s, plain = call("GET", base + p, globex)
        if s == 200 and f'"tenantId":"{ACME}"' in plain.replace(" ", ""):
            problems.append(f"{port} GLOBEX: GET {p} returned ACME's data")
    return n


RECORDS = {7112: ("/api/v1/purchase-orders", "poNumber"), 7114: ("/api/v1/orders", "orderNumber"), 7116: ("/api/v1/shipments", "shipmentNumber"),
           7113: ("/api/v1/receipts", "receiptNumber"), 7111: ("/api/v1/adjustments", "adjustmentNumber"), 7120: ("/api/v1/runs", "runId"),
           7118: ("/api/v1/requests", "approvalId"), 7121: ("/api/v1/traces", "runId")}


def one_record(port, viewer, globex):
    """A record of ACME, asked for by its exact number."""
    path, key = RECORDS[port]
    s, t = call("GET", f"http://localhost:{port}{path}?size=3", viewer)
    rows = json.loads(t).get("content", []) if s == 200 else []
    if not rows or key not in rows[0]:
        problems.append(f"{port} no ACME record to try with ({s}, {list(rows[0])[:6] if rows else 'empty'})")
        return
    for r in rows:
        for h in ({}, {"X-Tenant-Id": ACME}):
            expect(port, "GLOBEX opens ACME's record", "GET", f"{path}/{r[key]}", call("GET", f"http://localhost:{port}{path}/{r[key]}", globex, headers=h), (403, 404))


class Localhost(http.cookiejar.DefaultCookiePolicy):
    def return_ok_secure(self, cookie, request):
        return True


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a):
        return None


def pages(port):
    base = f"http://localhost:{port}"
    op = urllib.request.build_opener(NoRedirect)

    def get(url, data=None):
        try:
            with op.open(urllib.request.Request(url, data=data, headers={"Accept": "text/html"}), timeout=30) as r:
                return r.status, r.headers
        except urllib.error.HTTPError as e:
            return e.code, e.headers
    s, h = get(base + "/ui/dashboard")
    if s not in (302, 303) or "/oauth2/authorization/keycloak" not in (h.get("Location") or "") and ":8080" not in (h.get("Location") or ""):
        problems.append(f"{port} a page without a sign-in answered {s} {h.get('Location')}")
    s, _ = get(base + "/ui/no-such-form", b"x=1")
    if s not in (302, 303, 401, 403, 405):
        problems.append(f"{port} a form without sign-in and security code answered {s}")
    s, h = get(base + "/")
    csp = h.get("Content-Security-Policy") or ""
    for name, good in (("script-src or default-src", "default-src 'self'" in csp and "unsafe-inline" not in csp.split("style-src")[0]), ("frame-ancestors", "frame-ancestors 'none'" in csp),
                       ("nosniff", (h.get("X-Content-Type-Options") or "").lower() == "nosniff")):
        if not good:
            problems.append(f"{port} security header missing: {name} ({csp[:80]})")
    _, h = get(base + "/oauth2/authorization/keycloak")
    for c in h.get_all("Set-Cookie") or []:
        if "SESSION" in c.upper() and not ("httponly" in c.lower() and "samesite" in c.lower()):
            problems.append(f"{port} session cookie without HttpOnly or SameSite: {c.split('=')[0]}")


tokens = {w: token(w) for p in PORTS for w in WHO[p] if w}
stranger = {p: tokens.get(WHO[7114][0] if p != 7114 else WHO[7112][0]) or token(WHO[7114][0] if p != 7114 else WHO[7112][0]) for p in PORTS}


def service(p):
    v, g = (tokens.get(w) for w in WHO[p])
    n = doors(p, v, stranger[p])
    lists = tenants(p, v, g) if v and g else 0
    if p in RECORDS and v and g:
        one_record(p, v, g)
    pages(p)
    return f"{p}: {n} API doors, {lists} lists compared between tenants"


with ThreadPoolExecutor(4) as pool:
    for line in pool.map(service, PORTS):
        print(line, flush=True)
print(f"\n{tried} attempts, {len(problems)} got through or broke something")
for x in problems:
    print("  " + x)
sys.exit(1 if problems else 0)
