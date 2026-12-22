#!/usr/bin/env python3
"""Crawls the approval-inbox UI (7118) as a logged-in demo user, the way a browser does: Keycloak login (authorization
code + PKCE), then every page.

A page passes when it answers 200 without an error text. Record ids are looked up through the REST API with the
scm-test-hitl-acme-viewer client, so the API tests should have run once. Secrets come from infrastructure/.env
(SCM_DEMO_USER_PASSWORD and the client secrets): never pass them on the command line.

--forms CHANGES DATA, end to end: the agent scm-agent-acme-buyer proposes a purchase order and scm-agent-acme-order-desk
an order hold through mcp-gateway (MCP). In the inbox UI acme.buyer approves the purchase order: it is created in
purchase-order-service as acme.buyer (the crawl checks that, then cancels the DRAFT with scm-test-po-acme-manager).
acme.orders rejects the hold. acme.ai.governor changes the timeout of HOLD-STANDARD through the form and puts it back.
acme.viewer checks that the pages offer no decision or policy forms. Python standard library only. Exit code 1 when a
page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the approval-inbox UI")
ap.add_argument("--base", default="http://localhost:7118")
ap.add_argument("--gateway", default="http://localhost:7117", help="mcp-gateway, where --forms lets agents propose")
ap.add_argument("--po", default="http://localhost:7112", help="purchase-order-service, to check and cancel the PO --forms creates")
ap.add_argument("--user", default="acme.buyer", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every page; /ui/tenants is for platform staff)")
ap.add_argument("--forms", action="store_true", help="also approve, reject and edit a policy through the forms (changes data)")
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
API_TOKEN = client_token("scm-test-hitl-acme-viewer", "SCM_TEST_HITL_ACME_VIEWER_SECRET")   # only to find and check records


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
            with self.opener.open(req, timeout=60) as r:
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
        data = {}
        for tag in re.findall(r"<input\b[^>]*>", m.group(2)):          # every input, as a browser submits the form
            name, value = re.search(r'name="([^"]+)"', tag), re.search(r'value="([^"]*)"', tag)
            if name:
                data[name.group(1)] = html.unescape(value.group(1)) if value else ""
        for name, inner in re.findall(r'<select[^>]*name="([^"]+)"[^>]*>(.*?)</select>', m.group(2), re.S):
            chosen = re.search(r"<option[^>]*selected[^>]*>([^<]*)</option>", inner) or re.search(r"<option[^>]*>([^<]*)</option>", inner)
            data[name] = html.unescape(chosen.group(1)) if chosen else ""
        data.update(fields)
        s, url, body = self.get(BASE + html.unescape(m.group(1)), data)
        flash = re.search(r'class="alert alert-(?:success|danger|info)[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,400})', body)
        return url.replace(BASE, ""), (re.sub(r"\s+", " ", flash.group(1)).strip() if flash else None)

    def posts(self, page):
        s, url, body = self.get(BASE + page)
        acts = re.findall(r'<form[^>]*method="post"[^>]*action="([^"]+)"|<form[^>]*action="([^"]+)"[^>]*method="post"', body)
        acts = [a or b for a, b in acts]
        return s, [a for a in acts if a not in ("/logout", "/ui/scope") and not a.endswith("/comment")]


def api(path, token=None, base=None):
    req = urllib.request.Request((base or BASE) + path, headers={"Authorization": "Bearer " + (token or API_TOKEN)})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


def first(path, key):
    return (api(path)["content"] or [{}])[0].get(key)


bad = 0
if args.pages is None or args.pages:
    main = Session(args.user)
    if args.tenant:
        body = main.get(BASE + "/ui/dashboard")[2]
        tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
        if not tid:
            sys.exit("no 'Look at' choice for " + args.tenant + " (only platform staff can switch)")
        print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)}))
    ids = {"request": first("/api/v1/requests?size=1", "approvalId"), "pending": first("/api/v1/requests?status=PENDING&size=1", "approvalId"),
           "executed": first("/api/v1/requests?status=EXECUTED&size=1", "approvalId"),
           "failed": first("/api/v1/requests?status=EXECUTION_FAILED&size=1", "approvalId"),
           "invalid": first("/api/v1/requests?status=INVALID&size=1", "approvalId")}
    ids["proposal"] = api(f"/api/v1/requests/{ids['request']}")["proposalId"] if ids["request"] else None
    isolation = []
    if args.tenant and args.tenant != "ACME":
        # The ids above are ACME's (the API token is an ACME viewer): looking at another tenant they must not be found.
        isolation = [f"/ui/requests/{ids['request']}"] if ids.get("request") else []

        def link(list_path):
            m = re.search(r'href="/ui/requests/([0-9a-f-]{36})"', main.get(BASE + list_path)[2])
            return m.group(1) if m else None
        ids = {"request": link("/ui/requests"), "pending": link("/ui/requests?status=PENDING"), "executed": link("/ui/requests?status=EXECUTED"),
               "failed": link("/ui/requests?status=EXECUTION_FAILED"), "invalid": link("/ui/requests?status=INVALID"), "proposal": None}
    staff = args.user.startswith("platform.")
    pages = args.pages or ([] if staff else ["/ui/inbox"]) + [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me",
        "/ui/requests", "/ui/requests?status=PENDING", "/ui/requests?status=EXECUTED", "/ui/requests?status=REJECTED",
        "/ui/requests?commandType=purchase-order.create", "/ui/requests?agent=scm-agent-acme-order-desk", "/ui/requests?page=1",
        "/ui/requests/{request}", "/ui/requests/{pending}", "/ui/requests/{executed}", "/ui/requests/{failed}", "/ui/requests/{invalid}",
        "/ui/policies", "/ui/policies/PO-STANDARD", "/ui/policies/PO-LARGE", "/ui/policies/ADJ-STANDARD", "/ui/policies/ADJ-LARGE",
        "/ui/policies/HOLD-STANDARD"] + (["/ui/tenants"] if staff else [])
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
    if ids.get("proposal"):
        s, url, _ = main.get(BASE + f"/ui/proposals/{ids['proposal']}")
        cond = s == 200 and url.endswith(f"/ui/requests/{ids['request']}")
        print(f"{' ok ' if cond else 'FAIL'} {s} /ui/proposals/<proposal> leads to its request")
        bad += not cond
    for p, code in (("/ui/requests/not-a-uuid", 404), ("/ui/requests/00000000-0000-0000-0000-000000000001", 404), ("/ui/policies/NOPE", 404),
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


def propose(agent, secret, server, tool, arguments):
    rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}
    req = urllib.request.Request(args.gateway.rstrip("/") + "/mcp/" + server, data=json.dumps(rpc).encode(), headers={
        "Authorization": "Bearer " + client_token(agent, secret), "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream"})
    with urllib.request.urlopen(req, timeout=30) as r:
        res = json.loads(r.read())["result"]
    check(f"{agent} proposes {tool} over MCP", res["isError"] is False, (res.get("content") or [{}])[0].get("text", "")[:160])
    return res["structuredContent"]["proposalId"]


def arrived(proposal):
    for _ in range(40):
        try:
            return api(f"/api/v1/proposals/{proposal}")["approvalId"]
        except urllib.error.HTTPError:
            time.sleep(1)
    check("the proposal reached the inbox", False, proposal)
    return None


print("\n--forms")
run = time.strftime("%H%M%S")
buyer = Session("acme.buyer")
orders = Session("acme.orders")
gov = Session("acme.ai.governor")
viewer = Session("acme.viewer")

po_p = propose("scm-agent-acme-buyer", "SCM_AGENT_ACME_BUYER_SECRET", "procurement", "propose_purchase_order", {
    "supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-03-01", "rationale": "UI crawl " + run + ": restock before the promotion",
    "lines": [{"item": "COLA-330-CAN", "quantity": 120, "uom": "CS24"}]})
desk_token = client_token("scm-agent-acme-order-desk", "SCM_AGENT_ACME_ORDER_DESK_SECRET")
rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "list_sales_orders", "arguments": {"status": "RELEASED", "size": 1}}}
with urllib.request.urlopen(urllib.request.Request(args.gateway.rstrip("/") + "/mcp/orders", data=json.dumps(rpc).encode(), headers={
        "Authorization": "Bearer " + desk_token, "Content-Type": "application/json", "Accept": "application/json, text/event-stream"}), timeout=30) as r:
    order = json.loads(r.read())["result"]["structuredContent"]["content"][0]["orderNumber"]
hold_p = propose("scm-agent-acme-order-desk", "SCM_AGENT_ACME_ORDER_DESK_SECRET", "orders", "propose_order_hold", {
    "order_number": order, "hold_type": "CUSTOMER", "reason": "UI crawl " + run, "rationale": "The customer asked to pause the order"})
po_a, hold_a = arrived(po_p), arrived(hold_p)

if po_a:
    page = f"/ui/requests/{po_a}"
    s, posts = viewer.posts(page)
    check("acme.viewer gets no decision forms", s == 200 and not posts, str(posts))
    s, posts = orders.posts(page)
    check("acme.orders gets no decision forms on a purchase order", s == 200 and not posts, str(posts))
    url, msg = buyer.form(page, "/approve", {"justification": "UI crawl " + run})
    r = api(f"/api/v1/requests/{po_a}")
    check("acme.buyer approves in the UI: EXECUTED", r["status"] == "EXECUTED", f"{url} {msg}")
    check("carried out as acme.buyer", r["executedBy"] == "acme.buyer" and r["stages"][0]["decisions"][0]["by"] == "acme.buyer")
    po = (r.get("result") or {}).get("poNumber")
    if po:
        po_token = client_token("scm-test-po-acme-manager", "SCM_TEST_PO_ACME_MANAGER_SECRET")
        d = api(f"/api/v1/purchase-orders/{po}", po_token, args.po.rstrip("/"))
        sub = r["stages"][0]["decisions"][0]["subject"]   # the services show the person's name and Keycloak subject
        check(f"purchase-order-service: {po} is a DRAFT whose buyer is acme.buyer ({d.get('buyer')})",
              d["status"] == "DRAFT" and sub in str(d.get("buyer")) and not str(d.get("buyer")).startswith("scm-approval-inbox"))
        req = urllib.request.Request(args.po.rstrip("/") + f"/api/v1/purchase-orders/{po}/cancel", method="POST",
                                     data=json.dumps({"comment": "UI crawl cleanup " + run}).encode(),
                                     headers={"Authorization": "Bearer " + po_token, "Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=30) as resp:
            check("cleanup: the DRAFT is cancelled", json.loads(resp.read())["status"] == "CANCELLED")

if hold_a:
    page = f"/ui/requests/{hold_a}"
    url, msg = orders.form(page, "/reject", {"justification": "short"})
    check("a too short rejection is refused with a message", api(f"/api/v1/requests/{hold_a}")["status"] == "PENDING" and msg
          and "VALIDATION_FAILED" in msg, msg)
    url, msg = orders.form(page, "/reject", {"justification": "UI crawl " + run + ": the customer confirmed by phone"})
    check("acme.orders rejects the hold in the UI", api(f"/api/v1/requests/{hold_a}")["status"] == "REJECTED", f"{url} {msg}")
    url, msg = viewer.form(page, "/comment", {"comment": "UI crawl " + run + " comment"})
    check("acme.viewer comments", any("UI crawl " + run in c["comment"] for c in api(f"/api/v1/requests/{hold_a}")["comments"]), msg)

before = api("/api/v1/policies/HOLD-STANDARD")
url, msg = gov.form("/ui/policies/HOLD-STANDARD", "/ui/policies/HOLD-STANDARD", {"timeoutHours": "24"})
after = api("/api/v1/policies/HOLD-STANDARD")
check("governor saves HOLD-STANDARD with a 24 h timeout as a new version", after["timeoutSeconds"] == 86400 and after["version"] == before["version"] + 1,
      f"{url} {msg}")
url, msg = gov.form("/ui/policies/HOLD-STANDARD", "/ui/policies/HOLD-STANDARD", {"stageRoles0": "tenant-viewer"})
check("a last stage that cannot carry the hold out is refused", api("/api/v1/policies/HOLD-STANDARD")["version"] == after["version"]
      and msg and "VALIDATION_FAILED" in msg, msg)
url, msg = gov.form("/ui/policies/HOLD-STANDARD", "/ui/policies/HOLD-STANDARD", {"timeoutHours": str(before["timeoutSeconds"] / 3600)})
check("governor puts the timeout back", api("/api/v1/policies/HOLD-STANDARD")["timeoutSeconds"] == before["timeoutSeconds"], msg)
for p in ("/ui/policies/HOLD-STANDARD", "/ui/dashboard"):
    s, posts = viewer.posts(p)
    check("acme.viewer gets no forms on " + p, s == 200 and not posts, f"HTTP {s} {posts[:3]}")

print("\nproblems:", bad)
sys.exit(1 if bad else 0)
