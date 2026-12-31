#!/usr/bin/env python3
"""Crawls the mcp-gateway UI (7117) as a logged-in demo user, the way a browser does: Keycloak login (authorization
code + PKCE), then every page.

A page passes when it answers 200 without an error text. Record ids (a tool call, a proposal) are looked up through the
REST API with the scm-test-mcp-acme-viewer client, so the API tests should have run once. Secrets come from
infrastructure/.env (SCM_DEMO_USER_PASSWORD and the client secrets): never pass them on the command line.

--forms CHANGES DATA in the gateway only (nothing in the domain services): the agent scm-agent-acme-buyer proposes a
purchase order over MCP; then by the UI forms acme.ai.governor changes the timeout of list_expected_receipts and puts
it back, switches list_backorders off and on, grants list_stock_balances to scm-agent-acme-ungranted and revokes it;
acme.ai.operator withdraws the proposal (and gets no governance forms); acme.viewer checks that the pages offer no
forms. Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the mcp-gateway UI")
ap.add_argument("--base", default="http://localhost:7117")
ap.add_argument("--user", default="acme.ai.governor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every page; /ui/tenants is for platform staff)")
ap.add_argument("--forms", action="store_true", help="also use the governance and withdraw forms (changes gateway data)")
ap.add_argument("--token-url", default="http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token")
args = ap.parse_args()


def env(key):
    with open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") as f:
        for line in f:
            if line.startswith(key + "="):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    sys.exit(f"{key} is missing in infrastructure/.env")


def client_token(client, secret_key):
    with urllib.request.urlopen(urllib.request.Request(args.token_url, data=urllib.parse.urlencode({
            "grant_type": "client_credentials", "client_id": client, "client_secret": env(secret_key)}).encode()), timeout=30) as r:
        return json.loads(r.read())["access_token"]


BASE = args.base.rstrip("/")
PASSWORD = env("SCM_DEMO_USER_PASSWORD")
API_TOKEN = client_token("scm-test-mcp-acme-viewer", "SCM_TEST_MCP_ACME_VIEWER_SECRET")   # only to find and check records


class LocalhostPolicy(http.cookiejar.DefaultCookiePolicy):
    """Browsers treat http://localhost as a secure context and send Secure cookies there; so do we."""
    def return_ok_secure(self, cookie, request):
        return True


class Session:
    def __init__(self, user):
        self.user = user
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy=LocalhostPolicy())))
        s, url, body = self.get(BASE + "/oauth2/authorization/keycloak")
        m = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body)
        if not m:
            print("NO KEYCLOAK LOGIN FORM at", url); sys.exit(1)
        s, url, body = self.get(html.unescape(m.group(1)), {"username": user, "password": PASSWORD, "credentialId": ""})
        if not url.startswith(BASE):
            text = re.sub(r"<[^>]+>", " ", re.sub(r"(?s)<(script|style).*?</\1>", "", body))
            print("KEYCLOAK PAGE:", re.sub(r"\s+", " ", text)[:700]); sys.exit(1)
        print("login ok as", user, "->", url.replace(BASE, ""))

    def get(self, url, data=None):
        req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data is not None else None)
        try:
            with self.opener.open(req, timeout=30) as r:
                return r.status, r.geturl(), r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            return e.code, url, e.read().decode("utf-8", "replace")

    def find(self, page, action_suffix):
        s, url, body = self.get(BASE + page)
        return re.search(r'<form[^>]*action="([^"]*' + re.escape(action_suffix) + r')"[^>]*>(.*?)</form>', body, re.S)

    def form(self, page, action_suffix, fields):
        m = self.find(page, action_suffix)
        if not m:
            return None, "form " + action_suffix + " not found on " + page
        data = {n: html.unescape(v) for n, v in re.findall(r'<input type="hidden" name="([^"]+)" value="([^"]*)"', m.group(2))}
        data.update(fields)
        s, url, body = self.get(BASE + html.unescape(m.group(1)), data)
        flash = re.search(r'class="alert alert-(?:success|danger)[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,300})', body)
        return url.replace(BASE, ""), (re.sub(r"\s+", " ", flash.group(1)).strip() if flash else None)

    def posts(self, page):
        s, url, body = self.get(BASE + page)
        acts = re.findall(r'<form[^>]*action="([^"]+)"[^>]*method="post"', body)
        return s, [a for a in acts if a not in ("/logout", "/ui/scope")]


def api(path, token=None):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + (token or API_TOKEN)})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


first = lambda p, k: (api(p)["content"] or [{}])[0].get(k)
bad = 0
if args.pages is None or args.pages:
    main = Session(args.user)
    if args.tenant:
        body = main.get(BASE + "/ui/dashboard")[2]
        tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
        if not tid:
            sys.exit("no 'Look at' choice for " + args.tenant + " (only platform staff can switch)")
        print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)}))
    ids = {"call": first("/api/v1/tool-calls?status=SUCCEEDED&size=1", "invocationId"),
           "denied": first("/api/v1/tool-calls?status=DENIED&size=1", "invocationId"),
           "proposed": first("/api/v1/tool-calls?status=PROPOSED&size=1", "invocationId"),
           "proposal": first("/api/v1/proposals?size=1", "proposalId"),
           "pending": first("/api/v1/proposals?status=PENDING_APPROVAL&size=1", "proposalId")}
    isolation = []
    if args.tenant and args.tenant != "ACME":
        # The ids above are ACME's (the API token is an ACME viewer): looking at another tenant they must not be found,
        # and the detail pages to crawl are the ones that tenant's own lists link to.
        isolation = [f"/ui/tool-calls/{ids['call']}", f"/ui/proposals/{ids['proposal']}"] if ids.get("call") and ids.get("proposal") else []

        def link(list_path, prefix):
            m = re.search(r'href="(' + re.escape(prefix) + r'[0-9a-f-]{36})"', main.get(BASE + list_path)[2])
            return m.group(1)[len(prefix):] if m else None
        ids = {"call": link("/ui/tool-calls", "/ui/tool-calls/"), "denied": link("/ui/tool-calls?status=DENIED", "/ui/tool-calls/"),
               "proposed": link("/ui/tool-calls?status=PROPOSED", "/ui/tool-calls/"), "proposal": link("/ui/proposals", "/ui/proposals/"),
               "pending": link("/ui/proposals?status=PENDING_APPROVAL", "/ui/proposals/")}
    pages = args.pages or [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me",
        "/ui/servers", "/ui/servers/inventory", "/ui/servers/orders", "/ui/servers/procurement", "/ui/servers/warehouse", "/ui/servers/warehouse/tools/propose_wave",
        "/ui/servers/inventory/tools/list_stock_balances", "/ui/servers/inventory/tools/propose_inventory_adjustment",
        "/ui/servers/orders/tools/propose_order_hold", "/ui/servers/procurement/tools/propose_purchase_order",
        "/ui/grants", "/ui/grants?status=ALL", "/ui/grants?status=REVOKED", "/ui/grants?agent=scm-agent-acme-buyer", "/ui/grants?server=orders",
        "/ui/agents",
        "/ui/tool-calls", "/ui/tool-calls?status=DENIED", "/ui/tool-calls?status=FAILED", "/ui/tool-calls?agent=scm-agent-acme-buyer",
        "/ui/tool-calls?server=inventory&tool=list_stock_balances", "/ui/tool-calls?page=1",
        "/ui/tool-calls/{call}", "/ui/tool-calls/{denied}", "/ui/tool-calls/{proposed}",
        "/ui/proposals", "/ui/proposals?status=PENDING_APPROVAL", "/ui/proposals?status=WITHDRAWN", "/ui/proposals/{proposal}",
        "/ui/proposals/{pending}"]
    for p in pages:
        missing = [k for k in re.findall(r"{(\w+)}", p) if ids.get(k) is None]
        if missing:
            print(f"skip      {p:60s} (no {', '.join(missing)} record yet)")
            continue
        path = p.format(**ids)
        s, url, body = main.get(BASE + path)
        title = re.search(r"<title>([^<]*)</title>", body)
        problem = None
        if s != 200:
            problem = f"HTTP {s}"
        elif "Traceback" in body or "jinja2.exceptions" in body or "Internal Server Error" in body:
            problem = "error text in page"
        elif url.split("?")[0] != (BASE + path).split("?")[0]:
            problem = "redirected to " + url
        print(f"{'FAIL' if problem else ' ok '} {s} {path:60s} title={title.group(1).strip() if title else '-'!r:44s} "
              f"forms={len(re.findall(r'<form', body))} rows={len(re.findall(r'<tr', body))}" + (f"  <-- {problem}" if problem else ""))
        bad += bool(problem)
    for p, code in (("/ui/servers/payroll", 404), ("/ui/tool-calls/not-a-uuid", 404), ("/ui/proposals/00000000-0000-0000-0000-000000000001", 404),
                    ("/nope", 404)) + tuple((p, 404) for p in isolation):
        s = main.get(BASE + p)[0]
        print(f"{' ok ' if s == code else 'FAIL'} {s} {p:60s} (expected {code})")
        bad += s != code

if not args.forms:
    print("\npages with problems:", bad)
    sys.exit(1 if bad else 0)


def check(label, cond, detail=""):
    global bad
    print(f"{' ok ' if cond else 'FAIL'} {label}" + (f"  ({detail})" if detail else ""))
    bad += not cond


print("\n--forms")
gov = Session("acme.ai.governor")
op = Session("acme.ai.operator")
viewer = Session("acme.viewer")
run = time.strftime("%H%M%S")

# an agent proposes something (over MCP, as an agent framework would)
buyer = client_token("scm-agent-acme-buyer", "SCM_AGENT_ACME_BUYER_SECRET")
rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "propose_purchase_order", "arguments": {
    "supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-02-01", "rationale": "UI crawl " + run + ": restock before the promotion",
    "lines": [{"item": "COLA-330-CAN", "quantity": 5, "uom": "CS24"}]}}}
req = urllib.request.Request(BASE + "/mcp/procurement", data=json.dumps(rpc).encode(), headers={
    "Authorization": "Bearer " + buyer, "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
with urllib.request.urlopen(req, timeout=30) as r:
    res = json.loads(r.read())["result"]
check("agent proposes a purchase order over MCP", res["isError"] is False, (res.get("content") or [{}])[0].get("text", "")[:120])
pid = res["structuredContent"]["proposalId"]

t = "/ui/servers/procurement/tools/list_expected_receipts"
before = api("/api/v1/servers/procurement/tools/list_expected_receipts")["policy"]
url, msg = gov.form(t, "/policy", {"timeoutSeconds": "12", "maxResultBytes": str(before["maxResultBytes"])})
after = api("/api/v1/servers/procurement/tools/list_expected_receipts")["policy"]
check("governor sets timeout 12 s", after["timeoutSeconds"] == 12, f"{url} {msg}")
url, msg = gov.form(t, "/policy", {"timeoutSeconds": "0", "maxResultBytes": "10"})
check("out-of-range policy refused with a message", api("/api/v1/servers/procurement/tools/list_expected_receipts")["policy"]["timeoutSeconds"] == 12
      and msg and "VALIDATION_FAILED" in msg, msg)
url, msg = gov.form(t, "/policy", {"timeoutSeconds": str(before["timeoutSeconds"]), "maxResultBytes": str(before["maxResultBytes"])})
check("governor puts the timeout back", api("/api/v1/servers/procurement/tools/list_expected_receipts")["policy"]["timeoutSeconds"] == before["timeoutSeconds"], msg)

t = "/ui/servers/orders/tools/list_backorders"
url, msg = gov.form(t, "/disable", {"reason": "UI crawl " + run})
check("governor switches list_backorders off", api("/api/v1/servers/orders/tools/list_backorders")["enabled"] is False, f"{url} {msg}")
url, msg = gov.form(t, "/enable", {})
check("governor switches it back on", api("/api/v1/servers/orders/tools/list_backorders")["enabled"] is True, f"{url} {msg}")

url, msg = gov.form("/ui/grants", "/ui/grants", {"agentClientId": "scm-agent-acme-ungranted", "tool": "inventory.list_stock_balances"})
g = api("/api/v1/grants?agent=scm-agent-acme-ungranted&tool=list_stock_balances")["content"]
check("governor grants list_stock_balances to scm-agent-acme-ungranted", len(g) == 1, f"{url} {msg}")
url, msg = gov.form("/ui/grants", "/ui/grants", {"agentClientId": "scm-agent-acme-ungranted", "tool": "inventory.list_stock_balances"})
check("the same grant twice is refused with a message", msg and "GRANT_EXISTS" in msg, msg)
if g:
    url, msg = gov.form("/ui/grants?agent=scm-agent-acme-ungranted", f"/ui/grants/{g[0]['id']}/revoke", {"reason": "UI crawl " + run})
    check("governor revokes it", api(f"/api/v1/grants/{g[0]['id']}")["status"] == "REVOKED", f"{url} {msg}")

s, posts = op.posts("/ui/servers/orders/tools/list_backorders")
check("operator gets no policy, switch or grant forms", s == 200 and not posts, str(posts))
url, msg = op.form(f"/ui/proposals/{pid}", "/withdraw", {"reason": "UI crawl " + run})
check("operator withdraws the proposal", api(f"/api/v1/proposals/{pid}")["status"] == "WITHDRAWN", f"{url} {msg}")
check("operator's withdraw is recorded by name", api(f"/api/v1/proposals/{pid}")["decidedBy"] == "acme.ai.operator")

for p in ("/ui/servers/orders/tools/list_backorders", "/ui/grants", f"/ui/proposals/{pid}", "/ui/dashboard"):
    s, posts = viewer.posts(p)
    check("acme.viewer gets no forms on " + p, s in (200, 403) and not posts, f"HTTP {s} {posts[:3]}")

print("\nproblems:", bad)
sys.exit(1 if bad else 0)
