#!/usr/bin/env python3
"""Crawls the shipping-service UI (7116) as a logged-in demo user, the way a browser does: Keycloak login
(authorization code), then every page.

A page passes when it answers 200 without an error text. Record numbers (a shipment, a manifest) are looked up through
the API with the scm-test-ship-acme-supervisor client, so the API tests should have run once. Secrets come from
infrastructure/.env (SCM_DEMO_USER_PASSWORD and the test client secrets): never pass them on the command line.

--forms CHANGES DATA in order-management, inventory, warehouse-outbound and shipping: through the APIs order-management
releases order UIS-<time> (5 EA COLA-330-CAN from DC-CHI) and warehouse-outbound picks it into one tote and stages it;
then by the shipping UI forms acme.associate is refused PRF/FTL-REEFER (no parcel service), chooses SBX/GROUND, weighs
the tote at 80 kg and is refused by the carrier (an open exception), weighs it at 6 kg and books it (label, tracking
number); acme.supervisor voids the booking, acme.associate books again and puts it on the SBX manifest (no void or
close form for the associate); acme.supervisor closes the manifest: SHIPPED here, in warehouse-outbound and in
order-management. acme.viewer checks that the same pages offer no forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the shipping UI")
ap.add_argument("--base", default="http://localhost:7116")
ap.add_argument("--outbound", default="http://localhost:7115", help="warehouse-outbound-service (stages the --forms order)")
ap.add_argument("--om", default="http://localhost:7114", help="order-management-service (releases the --forms order)")
ap.add_argument("--user", default="acme.supervisor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every shipping page; /ui/tenants is for platform staff: --user platform.support --pages /ui/tenants)")
ap.add_argument("--forms", action="store_true", help="also take one shipment through the UI forms (creates data)")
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
WO = args.outbound.rstrip("/")
OM = args.om.rstrip("/")
PASSWORD = env("SCM_DEMO_USER_PASSWORD")
API_TOKEN = client_token("scm-test-ship-acme-supervisor", "SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET")  # only to find and check records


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
    ids = {"sh": first("/api/v1/shipments?status=SHIPPED&size=1", "shipmentNumber") or first("/api/v1/shipments?size=1", "shipmentNumber"),
           "open": first("/api/v1/shipments?status=OPEN&size=1", "shipmentNumber"),
           "ob": first("/api/v1/shipments?status=SHIPPED&size=1", "outboundNumber"),
           "mf": first("/api/v1/manifests?status=CLOSED&size=1", "manifestNumber") or first("/api/v1/manifests?size=1", "manifestNumber"),
           "mfo": first("/api/v1/manifests?status=OPEN&size=1", "manifestNumber")}
    pages = args.pages or [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me",
        "/ui/shipments", "/ui/shipments?status=OPEN", "/ui/shipments?status=SHIPPED", "/ui/shipments?carrier=SBX", "/ui/shipments?q=SH-",
        "/ui/shipments/{sh}", "/ui/shipments/{open}", "/ui/shipments/by-outbound/{ob}",
        "/ui/manifests", "/ui/manifests?status=OPEN", "/ui/manifests/{mf}", "/ui/manifests/{mfo}",
        "/ui/exceptions"]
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


print("\nUI forms: one staged order from carrier choice to shipped")
t = time.strftime("%H%M%S")
so = "UIS-" + t
tote = "UST" + t
om_token = client_token("scm-test-om-acme-orders", "SCM_TEST_OM_ACME_ORDERS_SECRET")
wo_sup = client_token("scm-test-wo-acme-supervisor", "SCM_TEST_WO_ACME_SUPERVISOR_SECRET")
wo_assoc = client_token("scm-test-wo-acme-associate", "SCM_TEST_WO_ACME_ASSOCIATE_SECRET")
call(OM, "/api/v1/orders", om_token, {
    "orderNumber": so, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
    "shipTo": {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
               "countryCode": "US"},
    "lines": [{"lineNumber": 1, "itemCode": "COLA-330-CAN", "quantity": 5, "uomCode": "EA", "unitPrice": 0.65}]}, key="uis-" + so)
call(OM, f"/api/v1/orders/{so}/place", om_token, {"comment": "UI crawl"})
wait(lambda: call(OM, f"/api/v1/orders/{so}", om_token), lambda j: j["status"] == "ALLOCATED", "inventory reserves " + so)
fo = call(OM, f"/api/v1/orders/{so}/release", om_token, {"comment": "UI crawl"})["fulfillments"][0]["fulfillmentNumber"]
found = wait(lambda: call(WO, f"/api/v1/outbound-orders?q={fo}", wo_sup), lambda j: j["totalElements"] == 1, "warehouse-outbound accepts " + fo)
ob = found["content"][0]["outboundNumber"]
o = call(WO, f"/api/v1/outbound-orders/{ob}/release", wo_sup, {"comment": "UI crawl"})
for w in [x["workNumber"] for x in o["pickRuns"][0]["work"]]:
    for p in call(WO, f"/api/v1/pick-work/{w}", wo_assoc)["pickLines"]:
        if float(p["open"]) > 0:
            call(WO, f"/api/v1/pick-work/{w}/confirm", wo_assoc, {"pickLineId": p["id"], "quantity": float(p["open"]), "containerBarcode": tote},
                 key=f"uis-{t}-{p['id']}")
wait(lambda: call(WO, f"/api/v1/outbound-orders/{ob}", wo_sup),
     lambda j: j["status"] == "PICKED" and all(c["status"] == "CONFIRMED" for c in j["inventoryCommands"]), "inventory confirms every pick")
check("warehouse-outbound staged " + ob, call(WO, f"/api/v1/containers/{tote}/handoff", wo_assoc, {})["status"] == "STAGED")


def shipment_of(number):
    try:
        return api(f"/api/v1/shipments/by-outbound/{number}")
    except urllib.error.HTTPError:
        return None


sh = wait(lambda: shipment_of(ob), lambda j: j is not None, "the shipment arrives (OutboundStaged)")
n = sh["shipmentNumber"]
check("shipment " + n + " is OPEN with one package " + tote, sh["status"] == "OPEN" and [p["packageCode"] for p in sh["packages"]] == [tote])
shp = lambda: api(f"/api/v1/shipments/{n}")
page = "/ui/shipments/" + n

assoc, sup, viewer = (Session(u) for u in ("acme.associate", "acme.supervisor", "acme.viewer"))
url, msg = assoc.form(page, "/carrier", {"carrierCode": "PRF", "serviceCode": "FTL-REEFER"})
check("PRF / FTL-REEFER is refused (no parcel service)", "MODE_NOT_PARCEL" in (msg or ""), f"{url} {msg}")
url, msg = assoc.form(page, "/carrier", {"carrierCode": "sbx", "serviceCode": "ground"})
check("acme.associate chooses SBX / GROUND", shp()["serviceCode"] == "GROUND", f"{url} {msg}")
check("the page lists SBX's services from carrier-master", "Services of SBX" in assoc.get(BASE + page)[2])
check("no Book before the tote is weighed", re.search(r'action="[^"]*/book"[^>]*>(?:\s*<input[^>]*>)*\s*<button[^>]*disabled', assoc.get(BASE + page)[2]) is not None)
url, msg = assoc.form(page, "/weigh", {"packageCode": tote, "weight": "80", "weightUom": "KG"})
check("the tote weighs 80 kg", float(shp()["packages"][0]["weight"]) == 80.0, f"{url} {msg}")
url, msg = assoc.form(page, "/book", {})
s1 = shp()
check("the carrier refuses 80 kg: OVER_WEIGHT_LIMIT, an open exception", "OVER_WEIGHT_LIMIT" in (msg or "") and s1["status"] == "OPEN"
      and any(x["status"] == "OPEN" for x in s1["exceptions"]), f"{url} {msg}")
check("the exception is on the exceptions page", n in sup.get(BASE + "/ui/exceptions")[2])
url, msg = assoc.form(page, "/weigh", {"packageCode": tote, "weight": "6", "weightUom": "KG"})
url, msg = assoc.form(page, "/book", {})
s2 = shp()
check("acme.associate books it: label and tracking number", s2["status"] == "BOOKED" and (s2["packages"][0]["trackingNumber"] or "").startswith("SBX"),
      f"{url} {msg}")
check("acme.associate gets no void form", assoc.find(page, "/void") is None)
url, msg = sup.form(page, "/void", {"comment": "label printer jammed"})
check("acme.supervisor voids the booking", shp()["status"] == "OPEN", f"{url} {msg}")
url, msg = assoc.form(page, "/book", {})
url, msg = assoc.form(page, "/manifest", {})
s3 = shp()
check("booked again and on the SBX manifest", s3["status"] == "MANIFESTED" and (s3["manifestNumber"] or "").startswith("MF-SBX-"), f"{url} {msg}")
mpage = "/ui/manifests/" + s3["manifestNumber"]
check("acme.associate gets no close form", assoc.find(mpage, "/close") is None)
url, msg = sup.form(mpage, "/close", {"comment": "UI crawl: trailer left"})
check("acme.supervisor closes the manifest: SHIPPED", shp()["status"] == "SHIPPED", f"{url} {msg}")
o = wait(lambda: call(WO, f"/api/v1/outbound-orders/{ob}", wo_sup), lambda j: j["status"] == "SHIPPED", "warehouse-outbound ships " + ob)
check("warehouse-outbound: SHIPPED with the tracking number", o["shipments"][0]["trackingNumber"] == shp()["packages"][0]["trackingNumber"])
om = wait(lambda: call(OM, f"/api/v1/orders/{so}", om_token), lambda j: j["status"] == "SHIPPED", "order-management counts it shipped")
check("order-management closes " + so, call(OM, f"/api/v1/orders/{so}/close", om_token, {"comment": "delivered"})["status"] == "CLOSED")

for p in (page, mpage, "/ui/shipments", "/ui/exceptions"):
    s, url, body = viewer.get(BASE + p)
    posts = [a for a in re.findall(r'<form[^>]*method="post"[^>]*action="([^"]+)"', body) + re.findall(r'<form[^>]*action="([^"]+)"[^>]*method="post"', body)
             if "/logout" not in a and "/ui/scope" not in a]
    check("acme.viewer gets no forms on " + p, s in (200, 403) and not posts, f"HTTP {s} {posts[:3]}")

print("\nproblems:", bad)
sys.exit(1 if bad else 0)
