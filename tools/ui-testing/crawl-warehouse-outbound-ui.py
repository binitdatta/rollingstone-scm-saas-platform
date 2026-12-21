#!/usr/bin/env python3
"""Crawls the warehouse-outbound-service UI (7115) as a logged-in demo user, the way a browser does: Keycloak login
(authorization code), then every page.

A page passes when it answers 200 without an error text. Record numbers (an outbound order, a pick work) are looked up
through the API with the scm-test-wo-acme-supervisor client, so the API tests should have run once. Secrets come from
infrastructure/.env (SCM_DEMO_USER_PASSWORD, SCM_TEST_WO_ACME_SUPERVISOR_SECRET, SCM_TEST_OM_ACME_ORDERS_SECRET): never
pass them on the command line.

--forms CHANGES DATA in order-management, inventory and warehouse-outbound: order-management (API) releases order
UIW-<time> (1 CS24 + 3 EA COLA-330-CAN from DC-CHI); by the UI forms acme.supervisor holds the outbound order, is
refused a release while on hold, lifts the hold and releases it to picking; acme.associate claims the work (acme.picker2
then gets no form on it), reports 1 EA short, picks the rest into one tote (one form sent twice: counted once) and hands
the tote off: STAGED, the page links to its shipment in shipping-service, which the crawl books with SBX/GROUND,
manifests and closes through shipping's API. The order is SHIPPED and order-management counts it shipped with 1 EA backordered; the crawl cancels that EA and closes
the order through order-management's API. acme.viewer checks that the same pages offer no forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the warehouse-outbound UI")
ap.add_argument("--base", default="http://localhost:7115")
ap.add_argument("--om", default="http://localhost:7114", help="order-management-service (releases the --forms order)")
ap.add_argument("--shipping", default="http://localhost:7116", help="shipping-service (ships the --forms order)")
ap.add_argument("--user", default="acme.supervisor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every warehouse-outbound page)")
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
OM = args.om.rstrip("/")
SHIPPING = args.shipping.rstrip("/")
PASSWORD = env("SCM_DEMO_USER_PASSWORD")
API_TOKEN = client_token("scm-test-wo-acme-supervisor", "SCM_TEST_WO_ACME_SUPERVISOR_SECRET")  # only to find and check records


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


def call(base, path, token, body=None, key=None, method=None):
    headers = {"Authorization": "Bearer " + token}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if key:
        headers["Idempotency-Key"] = key
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method or ("POST" if body is not None else "GET"))
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


def api(path):
    return call(BASE, path, API_TOKEN)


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
    ids = {"ob": first("/api/v1/outbound-orders?status=SHIPPED&size=1", "outboundNumber") or first("/api/v1/outbound-orders?size=1", "outboundNumber"),
           "cx": first("/api/v1/outbound-orders?status=CANCELLED&size=1", "outboundNumber"),
           "pw": first("/api/v1/pick-work?status=COMPLETED&size=1", "workNumber") or first("/api/v1/pick-work?size=1", "workNumber")}
    pages = args.pages or [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me", "/ui/approvals",
        "/ui/ref/pick-strategies", "/ui/ref/pick-strategies/DC-CHI-DISCRETE", "/ui/ref/pick-strategies/new",
        "/ui/ref/pick-strategies/DC-CHI-DISCRETE/edit",
        "/ui/outbound", "/ui/outbound?status=SHIPPED", "/ui/outbound?q=SO-", "/ui/outbound/{ob}", "/ui/outbound/{cx}",
        "/ui/pick-work", "/ui/pick-work?mine=true", "/ui/pick-work?status=COMPLETED", "/ui/pick-work/{pw}",
        "/ui/failed"]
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


def wait(fetch, pred, what, tries=30):
    j = None
    for _ in range(tries):
        j = fetch()
        if pred(j):
            return j
        time.sleep(1)
    check("wait for " + what, False, "timed out")
    return j


print("\nUI forms: one outbound order from release to shipment")
t = time.strftime("%H%M%S")
so = "UIW-" + t
om_token = client_token("scm-test-om-acme-orders", "SCM_TEST_OM_ACME_ORDERS_SECRET")
call(OM, "/api/v1/orders", om_token, {
    "orderNumber": so, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
    "shipTo": {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
               "countryCode": "US"},
    "lines": [{"lineNumber": 1, "itemCode": "COLA-330-CAN", "quantity": 1, "uomCode": "CS24", "unitPrice": 14.40},
              {"lineNumber": 2, "itemCode": "COLA-330-CAN", "quantity": 3, "uomCode": "EA", "unitPrice": 0.65}]}, key="uiw-" + so)
call(OM, f"/api/v1/orders/{so}/place", om_token, {"comment": "UI crawl"})
wait(lambda: call(OM, f"/api/v1/orders/{so}", om_token), lambda j: j["status"] == "ALLOCATED", "inventory reserves " + so)
fo = call(OM, f"/api/v1/orders/{so}/release", om_token, {"comment": "UI crawl"})["fulfillments"][0]["fulfillmentNumber"]
check("order-management released " + so + " as " + fo, bool(fo))
found = wait(lambda: api(f"/api/v1/outbound-orders?q={fo}"), lambda j: j["totalElements"] == 1, "warehouse-outbound accepts " + fo)
ob = found["content"][0]["outboundNumber"]
check("warehouse-outbound made outbound order " + ob, found["content"][0]["status"] == "RECEIVED")

sup, assoc, picker2, viewer = (Session(u) for u in ("acme.supervisor", "acme.associate", "acme.picker2", "acme.viewer"))
page = "/ui/outbound/" + ob
check("acme.associate gets no release or hold form", assoc.find(page, "/release") is None and assoc.find(page, "/hold") is None)
url, msg = sup.form(page, "/hold", {"holdType": "QUALITY", "reasonCode": "SEAL_CHECK", "comment": "check the seals"})
check("acme.supervisor puts it on a QUALITY hold", api(f"/api/v1/outbound-orders/{ob}")["onHold"] is True, f"{url} {msg}")
url, msg = sup.form(page, "/release", {"comment": "go"})
check("release to picking is refused while on hold", "ON_HOLD" in (msg or "") or "hold" in (msg or "").lower(), f"{url} {msg}")
url, msg = sup.form(page, "/holds/QUALITY/release", {"comment": "seals fine"})
check("acme.supervisor lifts the hold", api(f"/api/v1/outbound-orders/{ob}")["onHold"] is False, f"{url} {msg}")
url, msg = sup.form(page, "/release", {"comment": "go"})
o = api(f"/api/v1/outbound-orders/{ob}")
check("acme.supervisor releases it to picking", o["status"] == "RELEASED" and len(o["pickRuns"]) == 1, f"{url} {msg}")
works = [w["workNumber"] for w in o["pickRuns"][0]["work"]] if o["pickRuns"] else []
tote = "UT" + t

shorted = False
replayed = False
for i, w in enumerate(works):
    wp = "/ui/pick-work/" + w
    url, msg = assoc.form(wp, "/claim", {"worker": ""})
    check("acme.associate claims " + w, api(f"/api/v1/pick-work/{w}")["status"] == "ASSIGNED", f"{url} {msg}")
    if i == 0:
        check("acme.picker2 gets no claim, pick or short form on acme.associate's work",
              all(picker2.find(wp, x) is None for x in ("/claim", "/confirm", "/short")))
    for p in api(f"/api/v1/pick-work/{w}")["pickLines"]:
        open_qty = float(p["open"])
        if not shorted and p["orderLineNumber"] == 2 and open_qty >= 1:
            url, msg = assoc.form(wp, "/short", {"pickLineId": str(p["id"]), "quantity": "1", "reasonCode": "DAMAGED", "comment": "one dented can"})
            shorted = True
            check("acme.associate reports 1 EA DAMAGED", any(float(s["quantity"]) == 1 for s in api(f"/api/v1/pick-work/{w}")["shortPicks"]), f"{url} {msg}")
            open_qty -= 1
        if open_qty <= 0:
            continue
        qty = ("%f" % open_qty).rstrip("0").rstrip(".")
        url, msg = assoc.form(wp, "/confirm", {"pickLineId": str(p["id"]), "quantity": qty, "containerBarcode": tote.lower(),
                                              "lotCode": p.get("lotCode") or "", "lpn": p.get("lpn") or ""})
        check(f"acme.associate picks {qty} {p['uom']} of pick line {p['id']} into {tote}", url == wp, f"{url} {msg}")
        if not replayed:
            again = dict(assoc.last)
            assoc.post(wp + "/confirm", again)
            replayed = True
            now = next(x for x in api(f"/api/v1/pick-work/{w}")["pickLines"] if x["id"] == p["id"])
            check("the same form sent twice is counted once", float(now["picked"]) == float(p["picked"]) + open_qty, str(now["picked"]))
check("a short pick was reported", shorted)

o = wait(lambda: api(f"/api/v1/outbound-orders/{ob}"),
         lambda j: j["status"] == "PICKED" and all(c["status"] == "CONFIRMED" for c in j["inventoryCommands"]), "inventory confirms every pick")
check("picked 24 + 2 EA, 1 EA short", [float(l["picked"]) for l in o["lines"]] == [24.0, 2.0] and float(o["lines"][1]["short"]) == 1.0,
      str([(l["picked"], l["short"]) for l in o["lines"]]))
url, msg = assoc.form(page, "/handoff", {"barcode": tote, "location": ""})
check("acme.associate hands the tote off to staging", api(f"/api/v1/outbound-orders/{ob}")["status"] == "STAGED", f"{url} {msg}")
check("the STAGED page offers no hold and no ship form", sup.find(page, "/hold") is None and assoc.find(page, "/ship") is None)
check("the STAGED page links to its shipment in shipping-service", "/ui/shipments/by-outbound/" + ob in assoc.get(BASE + page)[2])
ship_assoc = client_token("scm-test-ship-acme-associate", "SCM_TEST_SHIP_ACME_ASSOCIATE_SECRET")
ship_sup = client_token("scm-test-ship-acme-supervisor", "SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET")


def shipment_of(number):
    try:
        return call(SHIPPING, f"/api/v1/shipments/by-outbound/{number}", ship_assoc)
    except urllib.error.HTTPError:
        return None


sh = wait(lambda: shipment_of(ob), lambda j: j is not None, "shipping-service makes the shipment")
if sh:
    n = sh["shipmentNumber"]
    call(SHIPPING, f"/api/v1/shipments/{n}/carrier", ship_assoc, {"carrierCode": "SBX", "serviceCode": "GROUND"}, method="PUT")
    for pk in sh["packages"]:
        call(SHIPPING, f"/api/v1/shipments/{n}/packages/{pk['packageCode']}/weight", ship_assoc, {"weight": 8.2, "weightUom": "KG"})
    call(SHIPPING, f"/api/v1/shipments/{n}/book", ship_assoc, {})
    mf = call(SHIPPING, f"/api/v1/shipments/{n}/manifest", ship_assoc, {})["manifestNumber"]
    call(SHIPPING, f"/api/v1/manifests/{mf}/close", ship_sup, {"comment": "UI crawl"})
    o = wait(lambda: api(f"/api/v1/outbound-orders/{ob}"), lambda j: j["status"] == "SHIPPED", "ShipmentShipped ships the order here")
    check("shipping-service shipped it (" + n + " on " + mf + ")", o["status"] == "SHIPPED" and o["shipments"][0]["status"] == "SHIPPED",
          str(o["shipments"][:1]))

om = wait(lambda: call(OM, f"/api/v1/orders/{so}", om_token), lambda j: j["status"] == "PARTIALLY_SHIPPED", "order-management counts the shipment")
check("order-management: 1 CS24 + 2 EA shipped, 1 EA backordered",
      [float(l["shippedQty"]) for l in om["lines"]] == [1.0, 2.0] and float(om["lines"][1].get("backorderedQty") or 0) == 1.0,
      str([(l["shippedQty"], l.get("backorderedQty")) for l in om["lines"]]))
call(OM, f"/api/v1/orders/{so}/cancel-line", om_token, {"lineNumber": 2, "reasonCode": "CUSTOMER_REQUEST"}, key="uiw-cl-" + so)
wait(lambda: call(OM, f"/api/v1/orders/{so}", om_token), lambda j: j["status"] == "SHIPPED", "the backordered EA is cancelled")
check("order-management closes " + so, call(OM, f"/api/v1/orders/{so}/close", om_token, {"comment": "delivered"})["status"] == "CLOSED")

for p in (page, "/ui/pick-work/" + works[0] if works else "/ui/pick-work", "/ui/ref/pick-strategies/DC-CHI-DISCRETE"):
    s, url, body = viewer.get(BASE + p)
    posts = [a for a in re.findall(r'<form[^>]*method="post"[^>]*action="([^"]+)"', body) + re.findall(r'<form[^>]*action="([^"]+)"[^>]*method="post"', body)
             if "/logout" not in a and "/ui/scope" not in a]
    check("acme.viewer gets no forms on " + p, s in (200, 403) and not posts, f"HTTP {s} {posts[:3]}")

print("\nproblems:", bad)
sys.exit(1 if bad else 0)
