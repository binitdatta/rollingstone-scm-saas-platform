#!/usr/bin/env python3
"""Signs in to the order-management UI through Keycloak (authorization code, as a browser would) and opens every page.

    python3 tools/ui-testing/crawl-order-management-ui.py                     # acme.orders on :7114, all pages
    python3 tools/ui-testing/crawl-order-management-ui.py --base http://localhost:17114 --user acme.viewer
    python3 tools/ui-testing/crawl-order-management-ui.py --pages /ui/dashboard /ui/orders
    python3 tools/ui-testing/crawl-order-management-ui.py --user platform.support --tenant ACME   # platform staff look at ACME
    python3 tools/ui-testing/crawl-order-management-ui.py --forms             # also takes one order to CLOSED by the forms

A page passes when it answers 200 without an error text. Record numbers (an order, a fulfillment order) are looked up
through the API with the scm-test-om-acme-orders client, so the API tests should have run once. Secrets come from
infrastructure/.env (SCM_DEMO_USER_PASSWORD, SCM_TEST_OM_ACME_ORDERS_SECRET): never pass them on the command line.

--forms CHANGES DATA in order-management and inventory: by the UI forms acme.agent takes order UI-<time> for MW-100045
(after one refused try with an unknown item) and places it (2 CS24 + 3 EA COLA-330-CAN from DC-CHI, reserved in
inventory), acme.finance holds it and lifts the hold, acme.orders releases it, acme.associate ships it in two goes (the
same form sent twice: counted once), acme.orders closes it. acme.viewer then checks that the same pages offer no forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the order-management UI")
ap.add_argument("--base", default="http://localhost:7114")
ap.add_argument("--user", default="acme.orders", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every order-management page)")
ap.add_argument("--forms", action="store_true", help="also take one order through the UI forms (creates data)")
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
API_TOKEN = client_token("scm-test-om-acme-orders", "SCM_TEST_OM_ACME_ORDERS_SECRET")  # only to find and check records


class LocalhostPolicy(http.cookiejar.DefaultCookiePolicy):
    """Browsers treat http://localhost as a secure context and send Secure cookies there; so do we."""
    def return_ok_secure(self, cookie, request):
        return True


class Session:
    def __init__(self, user):
        self.user = user
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy=LocalhostPolicy())))
        s, url, body = self.get(BASE + "/oauth2/authorization/keycloak")
        action = html.unescape(re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body).group(1))
        s, url, body = self.get(action, {"username": user, "password": PASSWORD, "credentialId": ""})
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
        """Posts the form on `page` whose action ends with action_suffix (CSRF and hidden fields taken from the page).
        Returns (page it landed on, first alert text) - or (None, why) when the page has no such form."""
        m = self.find(page, action_suffix)
        if not m:
            return None, "form " + action_suffix + " not found on " + page
        data = {n: html.unescape(v) for n, v in re.findall(r'<input type="hidden" name="([^"]+)" value="([^"]*)"', m.group(2))}
        data.update(fields)
        self.last = data
        return self.post(html.unescape(m.group(1)), data)

    def post(self, action, data):
        s, url, body = self.get(BASE + action, data)
        flash = re.search(r'class="alert[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,300})', body)
        return url.replace(BASE, ""), (re.sub(r"\s+", " ", flash.group(1)).strip() if flash else None)


def api(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + API_TOKEN})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


first = lambda p, k: (api(p)["content"] or [{}])[0].get(k)  # None when there is no such record yet
bad = 0
if args.pages is None or args.pages:
    main = Session(args.user)
    if args.tenant:
        body = main.get(BASE + "/ui/dashboard")[2]
        tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
        if not tid:
            sys.exit("no 'Look at' choice for " + args.tenant + " (only platform staff can switch)")
        print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)}))
    ids = {"so": first("/api/v1/orders?status=CLOSED&size=1", "orderNumber") or first("/api/v1/orders?size=1", "orderNumber"),
           "bo": first("/api/v1/orders?status=CANCELLED&size=1", "orderNumber"),
           "fo": first("/api/v1/fulfillment-orders?status=SHIPPED&size=1", "fulfillmentNumber") or first("/api/v1/fulfillment-orders?size=1", "fulfillmentNumber")}
    pages = args.pages or [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me", "/ui/approvals",
        "/ui/ref/sales-channels", "/ui/ref/sales-channels/WEB", "/ui/ref/sales-channels/new", "/ui/ref/sales-channels/WEB/edit",
        "/ui/orders", "/ui/orders?status=CLOSED", "/ui/orders?channel=WEB&q=SO-", "/ui/orders?customer=MW-100045", "/ui/orders/new",
        "/ui/orders/{so}", "/ui/orders/{bo}",
        "/ui/fulfillments", "/ui/fulfillments?status=SHIPPED", "/ui/fulfillments/{fo}",
        "/ui/backorders", "/ui/failed"]
    for p in pages:
        missing = [k for k in re.findall(r"{(\w+)}", p) if ids.get(k) is None]
        if missing:
            print(f"skip      {p:52s} (no {', '.join(missing)} record yet)")
            continue
        path = p.format(**ids)
        s, url, body = main.get(BASE + path)
        title = re.search(r"<title>([^<]*)</title>", body)
        problem = None
        if s != 200:
            problem = f"HTTP {s}"
        elif "Whitelabel" in body or "TemplateInputException" in body or "Exception" in body[:3000]:
            problem = "error text in page"
        elif url != BASE + path and "/ui/" not in url:
            problem = "redirected to " + url
        print(f"{'FAIL' if problem else ' ok '} {s} {path:52s} title={title.group(1).strip() if title else '-'!r:30s} "
              f"forms={len(re.findall(r'<form', body))} rows={len(re.findall(r'<tr', body))}" + (f"  <-- {problem}" if problem else ""))
        bad += bool(problem)

if not args.forms:
    print("\npages with problems:", bad)
    sys.exit(1 if bad else 0)


def check(label, cond, detail=""):
    global bad
    print(f"{' ok ' if cond else 'FAIL'} {label}" + (f"  ({detail})" if detail else ""))
    bad += not cond


def wait(path, pred, what, tries=30):
    for _ in range(tries):
        j = api(path)
        if pred(j):
            return j
        time.sleep(1)
    check("wait for " + what, False, "timed out")
    return api(path)


print("\nUI forms: one order from the draft to CLOSED")
t = time.strftime("%H%M%S")
so = "UI-" + t
agent, finance, orders, assoc, viewer = (Session(u) for u in ("acme.agent", "acme.finance", "acme.orders", "acme.associate", "acme.viewer"))
order_fields = {"orderNumber": so, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
                "orderType": "STANDARD", "shipName": "Midwest Grocers DC", "shipLine1": "2400 Channahon Rd", "shipCity": "Joliet",
                "shipSubdivision": "US-IL", "shipPostalCode": "60436", "shipCountry": "US", "shipFrom": "", "method": "SHIP", "serviceLevel": "STANDARD",
                "freightTotal": "12.50", "comment": "UI crawl",
                "item1": "COLA-330-CAN", "qty1": "2", "uom1": "CS24", "price1": "14.40",
                "item2": "NO-SUCH-ITEM", "qty2": "3", "uom2": "EA", "price2": "0.65"}
url, msg = agent.form("/ui/orders/new", "/ui/orders", order_fields)
check("an unknown item is refused on the form", "UNKNOWN_ITEM" in (msg or "") or "no item" in (msg or "").lower(), f"{url} {msg}")
url, msg = agent.form("/ui/orders/new", "/ui/orders", dict(order_fields, item2="COLA-330-CAN"))
check("acme.agent saves draft " + so, url == "/ui/orders/" + so, f"{url} {msg}")
url, msg = agent.form("/ui/orders/" + so, "/place", {"comment": "confirmed by phone"})
check("acme.agent places it", url == "/ui/orders/" + so, f"{url} {msg}")
check("acme.agent has no release form", agent.find("/ui/orders/" + so, "/release") is None)
o = wait(f"/api/v1/orders/{so}", lambda j: j["status"] == "ALLOCATED", "inventory reserves the order")
check("inventory holds 48 + 3 EA", [float(l["reservations"][0]["reserved"]) for l in o["lines"]] == [48.0, 3.0], str(o["status"]))

url, msg = finance.form("/ui/orders/" + so, "/holds", {"holdType": "CUSTOMER", "reasonCode": "CONFIRM_PO", "comment": "waiting for the PO copy"})
check("acme.finance puts it on a CUSTOMER hold", api(f"/api/v1/orders/{so}")["onHold"] is True, f"{url} {msg}")
url, msg = orders.form("/ui/orders/" + so, "/release", {"comment": "go"})
check("release is refused while on hold", "ORDER_ON_HOLD" in (msg or "") or "hold" in (msg or "").lower(), f"{url} {msg}")
url, msg = finance.form("/ui/orders/" + so, "/holds/CUSTOMER/release", {"comment": "PO received"})
check("acme.finance lifts the hold", api(f"/api/v1/orders/{so}")["onHold"] is False, f"{url} {msg}")
url, msg = orders.form("/ui/orders/" + so, "/release", {"comment": "go"})
o = api(f"/api/v1/orders/{so}")
check("acme.orders releases it to the warehouse", o["status"] == "RELEASED" and len(o["fulfillments"]) == 1, f"{url} {msg}")
fo = o["fulfillments"][0]["fulfillmentNumber"]

url, msg = assoc.form("/ui/fulfillments/" + fo, "/ship", {"ship_1": "2", "ship_2": "1", "trackingNumber": "1Z-UI-" + t})
again = dict(assoc.last)
check("acme.associate ships 2 CS24 + 1 EA", url == "/ui/fulfillments/" + fo, f"{url} {msg}")
url, msg = assoc.post("/ui/fulfillments/" + fo + "/ship", again)
f = api(f"/api/v1/fulfillment-orders/{fo}")
check("the same form sent twice is counted once", [float(l["shippedQty"]) for l in f["lines"]] == [2.0, 1.0], f"{msg}")
url, msg = assoc.form("/ui/fulfillments/" + fo, "/ship", {"ship_1": "", "ship_2": "2"})
check("acme.associate ships the last 2 EA", api(f"/api/v1/fulfillment-orders/{fo}")["status"] == "SHIPPED", f"{url} {msg}")
o = wait(f"/api/v1/orders/{so}", lambda j: j["status"] == "SHIPPED" and j["commandSummary"].get("PENDING", 0) == 0, "inventory issues the stock")
check("inventory issued 48 + 3 EA", [float(l["reservations"][0]["issued"]) for l in o["lines"]] == [48.0, 3.0])
url, msg = orders.form("/ui/orders/" + so, "/close", {"comment": "delivered"})
check("acme.orders closes it", api(f"/api/v1/orders/{so}")["status"] == "CLOSED", f"{url} {msg}")

for page in ("/ui/orders/" + so, "/ui/fulfillments/" + fo, "/ui/orders/new", "/ui/ref/sales-channels/WEB"):
    s, url, body = viewer.get(BASE + page)
    posts = [a for a in re.findall(r'<form[^>]*method="post"[^>]*action="([^"]+)"', body) + re.findall(r'<form[^>]*action="([^"]+)"[^>]*method="post"', body)
             if "/logout" not in a and "/ui/scope" not in a]
    check("acme.viewer gets no forms on " + page, s in (200, 403) and not posts, f"HTTP {s} {posts[:3]}")

print("\nproblems:", bad)
sys.exit(1 if bad else 0)
