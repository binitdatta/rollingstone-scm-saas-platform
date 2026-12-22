#!/usr/bin/env python3
"""The end-to-end demo through the UIs: procure to ship, every step by a person on the form of the service that owns it.

    python3 tools/ui-testing/crawl-end-to-end-demo-ui.py

This CHANGES DATA in purchase-order, inbound, inventory, order-management, warehouse-outbound and shipping, the same
way the API demo (tools/api-testing/run-end-to-end-demo.sh) does, and follows docs/demo-walkthrough.md step by step:

    acme.buyer     raises purchase order UID-<time> (100 CS24 COLA-ZERO-330-CAN from SUP-CANCO to DC-CHI), submits it
    acme.buyer2    approves it (four eyes)                                                          purchase-order 7112
    acme.buyer     issues it, then keys the supplier's ASN (lot LD-UI-<time>)                       purchase-order, inbound 7113
    acme.associate plans the inbound order, opens a receipt, counts 100 CS24, confirms it, puts it away in
                   WH-CHI-PICK-A-A02-01-A                                                           inbound -> inventory 7111
    acme.supervisor closes the inbound order
    acme.agent     takes customer order UID-<time> for MW-100045 (1 CS24 + 6 EA) and places it      order-management 7114
    acme.orders    releases it to the warehouse
    acme.supervisor releases the outbound order to picking                                          warehouse-outbound 7115
    acme.associate claims the pick work, picks the case into tote A and the cans into tote B, hands both totes off
    acme.associate chooses SBX / GROUND, weighs both totes, books and manifests the shipment        shipping 7116
    acme.supervisor closes the manifest: SHIPPED in shipping, warehouse-outbound and order-management
    acme.orders    closes the customer order

Each step is checked through the APIs (the test clients of each service). The lot starts with LD- like the API demo's,
so both demos keep finding only demo lots of COLA-ZERO-330-CAN at DC-CHI. Secrets come from infrastructure/.env
(SCM_DEMO_USER_PASSWORD and the test client secrets): never pass them on the command line.
Python standard library only. Exit code 1 when a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Drive the end-to-end demo through the six UIs")
ap.add_argument("--po", default="http://localhost:7112")
ap.add_argument("--inbound", default="http://localhost:7113")
ap.add_argument("--inventory", default="http://localhost:7111")
ap.add_argument("--om", default="http://localhost:7114")
ap.add_argument("--outbound", default="http://localhost:7115")
ap.add_argument("--shipping", default="http://localhost:7116")
ap.add_argument("--token-url", default="http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token")
args = ap.parse_args()
PO, INB, INV, OM, WO, SHP = (u.rstrip("/") for u in (args.po, args.inbound, args.inventory, args.om, args.outbound, args.shipping))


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


PASSWORD = env("SCM_DEMO_USER_PASSWORD")
# API clients, only to find and check records
T = {"po": client_token("scm-test-po-acme-buyer", "SCM_TEST_PO_ACME_BUYER_SECRET"),
     "inb": client_token("scm-test-inb-acme-supervisor", "SCM_TEST_INB_ACME_SUPERVISOR_SECRET"),
     "inv": client_token("scm-test-inventory-acme-associate", "SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET"),
     "om": client_token("scm-test-om-acme-orders", "SCM_TEST_OM_ACME_ORDERS_SECRET"),
     "wo": client_token("scm-test-wo-acme-supervisor", "SCM_TEST_WO_ACME_SUPERVISOR_SECRET"),
     "ship": client_token("scm-test-ship-acme-supervisor", "SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET")}


def api(base, path, token):
    req = urllib.request.Request(base + path, headers={"Authorization": "Bearer " + T[token]})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


class LocalhostPolicy(http.cookiejar.DefaultCookiePolicy):
    """Browsers treat http://localhost as a secure context and send Secure cookies there; so do we."""
    def return_ok_secure(self, cookie, request):
        return True


class Person:
    """One demo user with one browser: signs in to Keycloak once, then each UI picks up the Keycloak session (SSO)."""

    def __init__(self, user):
        self.user = user
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy=LocalhostPolicy())))
        self.signed_in = set()

    def get(self, url, data=None):
        req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data is not None else None)
        try:
            with self.opener.open(req, timeout=30) as r:
                return r.status, r.geturl(), r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            return e.code, url, e.read().decode("utf-8", "replace")

    def sign_in(self, base):
        if base in self.signed_in:
            return
        s, url, body = self.get(base + "/oauth2/authorization/keycloak")
        login = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body)
        if login:  # first service: the Keycloak login page; afterwards Keycloak's session cookie signs us straight in
            s, url, body = self.get(html.unescape(login.group(1)), {"username": self.user, "password": PASSWORD, "credentialId": ""})
        if not url.startswith(base):
            text = re.sub(r"<[^>]+>", " ", re.sub(r"(?s)<(script|style).*?</\1>", "", body))
            sys.exit(f"{self.user} could not sign in to {base}: " + re.sub(r"\s+", " ", text)[:500])
        self.signed_in.add(base)

    def page(self, base, path):
        self.sign_in(base)
        return self.get(base + path)

    def find(self, base, page, action_suffix):
        s, url, body = self.page(base, page)
        return re.search(r'<form[^>]*action="([^"]*' + re.escape(action_suffix) + r')"[^>]*>(.*?)</form>', body, re.S)

    def form(self, base, page, action_suffix, fields):
        """Posts the form on `page` whose action ends with action_suffix (CSRF and hidden fields taken from the page).
        Returns (path it landed on, first alert text) - or (None, why) when the page has no such form."""
        m = self.find(base, page, action_suffix)
        if not m:
            return None, "form " + action_suffix + " not found on " + page
        data = {n: html.unescape(v) for n, v in re.findall(r'<input type="hidden" name="([^"]+)" value="([^"]*)"', m.group(2))}
        data.update(fields)
        s, url, body = self.get(base + html.unescape(m.group(1)), data)
        flash = re.search(r'class="alert[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,300})', body)
        return url.replace(base, ""), (re.sub(r"\s+", " ", flash.group(1)).strip() if flash else None)


bad = 0


def check(label, cond, detail=""):
    global bad
    print(f"{' ok ' if cond else 'FAIL'} {label}" + (f"  ({detail})" if detail and not cond else ""))
    bad += not cond
    return cond


def wait(fetch, pred, what, tries=30):
    j = None
    for _ in range(tries):
        j = fetch()
        if j is not None and pred(j):
            return j
        time.sleep(1)
    check("wait for " + what, False, "timed out")
    return j


def step(title):
    print("\n" + title)


t = time.strftime("%H%M%S")
PO_NO, ASN, LOT, SO = "UID-" + t, "ASN-UID-" + t, "LD-UI-" + t, "UID-" + t
TA, TB = "UTD" + t + "A", "UTD" + t + "B"
ITEM, BIN = "COLA-ZERO-330-CAN", "WH-CHI-PICK-A-A02-01-A"
day = lambda d: time.strftime("%Y-%m-%d", time.gmtime(time.time() + d * 86400))
AV = f"/api/v1/availability?facility=DC-CHI&owner=ACME-US&item={ITEM}"
buyer, buyer2, assoc, sup, agent, orders = (Person(u) for u in
                                            ("acme.buyer", "acme.buyer2", "acme.associate", "acme.supervisor", "acme.agent", "acme.orders"))
before = api(INV, AV, "inv")
print(f"DC-CHI before: {ITEM} on hand {before['onHand']}, can promise {before['allocatable']}")

# ----------------------------------------------------------------------------------------------- buy
step("1 Buy - purchase-order-service " + PO)
url, msg = buyer.form(PO, "/ui/orders/new", "/ui/orders", {
    "poNumber": PO_NO, "orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US",
    "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD", "incotermCode": "FOB",
    "item1": ITEM, "sku1": "CC-Z330-24", "qty1": "100", "uom1": "CS24", "facility1": "DC-CHI", "delivery1": day(20)})
check("acme.buyer raises " + PO_NO + " (100 CS24 " + ITEM + ")", url == "/ui/orders/" + PO_NO, f"{url} {msg}")
url, msg = buyer.form(PO, "/ui/orders/" + PO_NO, "/submit", {})
check("acme.buyer submits it; no approve form for its own buyer", buyer.find(PO, "/ui/orders/" + PO_NO, "/approve") is None, f"{url} {msg}")
url, msg = buyer2.form(PO, "/ui/orders/awaiting-approval", "/ui/orders/" + PO_NO + "/approve", {})
check("acme.buyer2 approves it on 'Awaiting my approval'", api(PO, "/api/v1/purchase-orders/" + PO_NO, "po")["status"] == "APPROVED", f"{url} {msg}")
url, msg = buyer.form(PO, "/ui/orders/" + PO_NO, "/issue", {})
check("acme.buyer issues it to SUP-CANCO", api(PO, "/api/v1/purchase-orders/" + PO_NO, "po")["status"] == "ISSUED", f"{url} {msg}")

# ----------------------------------------------------------------------------------------------- receive
step("2 Receive - inbound-service " + INB)
url, msg = buyer.form(INB, "/ui/asns/new", "/ui/asns", {
    "asnNumber": ASN, "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "facilityCode": "DC-CHI",
    "shipmentReference": "BOL-UID-" + t, "transportMode": "TRUCK", "carrierCode": "",
    "shippedAt": time.strftime("%Y-%m-%dT%H:%M", time.gmtime(time.time() - 3600)),
    "expectedArrival": time.strftime("%Y-%m-%dT%H:%M", time.gmtime(time.time() + 86400)),
    "po1": PO_NO, "poLine1": "1", "schedule1": "", "qty1": "100", "uom1": "CS24", "lot1": LOT, "expiry1": day(270)})
check("acme.buyer keys the supplier's ASN " + ASN + " (lot " + LOT + ")", url == "/ui/asns/" + ASN, f"{url} {msg}")
url, msg = assoc.form(INB, "/ui/asns/" + ASN, "/ui/inbound-orders", {"orderTypeCode": "STANDARD"})
ib = (re.search(r"/ui/inbound-orders/([^?/]+)", url or "") or [None, None])[1]
check("acme.associate plans the inbound order from the ASN", ib is not None, f"{url} {msg}")
url, msg = assoc.form(INB, "/ui/inbound-orders/" + str(ib), "/receipts", {"dockCode": "DOCK-01"})
rcv = (re.search(r"/ui/receipts/([^?/]+)", url or "") or [None, None])[1]
check("opens a receipt at dock 1", rcv is not None, f"{url} {msg}")
url, msg = assoc.form(INB, "/ui/receipts/" + str(rcv), "/lines", {
    "orderLineNumber": "1", "quantity": "100", "rejectedQty": "0", "receivingLocationCode": "WH-CHI-RCV-RCV-01",
    "lotCode": LOT, "expiresOn": day(270), "lpn": "", "asnPackageCode": ""})
check("counts 100 CS24", url == "/ui/receipts/" + str(rcv), f"{url} {msg}")
url, msg = assoc.form(INB, "/ui/receipts/" + str(rcv), "/confirm", {"comment": "UI demo"})
r = wait(lambda: api(INB, "/api/v1/receipts/" + str(rcv), "inb"), lambda j: j["commandSummary"].get("CONFIRMED", 0) == 2,
         "inventory and purchase-order confirm the receipt")
check("confirmed: inventory took 2400 EA, the purchase order 100 CS24", r is not None and r["commandSummary"].get("CONFIRMED") == 2)
po = wait(lambda: api(PO, "/api/v1/purchase-orders/" + PO_NO, "po"), lambda j: j["status"] == "RECEIVED", PO_NO + " RECEIVED")
check(PO_NO + " is RECEIVED in purchase-order-service", po is not None and po["status"] == "RECEIVED")
pw = wait(lambda: api(INB, "/api/v1/putaway-tasks?size=50", "inb"),
          lambda j: any(w["receiptNumber"] == rcv and w["status"] == "OPEN" for w in j["content"]), "the putaway task to open")
pw = next((w["workNumber"] for w in (pw or {}).get("content", []) if w["receiptNumber"] == rcv), None)
url, msg = assoc.form(INB, "/ui/putaway-tasks/" + str(pw), "/confirm", {"toLocationCode": BIN, "quantity": ""})
w = wait(lambda: api(INB, "/api/v1/putaway-tasks/" + str(pw), "inb"), lambda j: j["status"] == "COMPLETED", "putaway COMPLETED")
check("acme.associate puts it away in " + BIN, w is not None and w["status"] == "COMPLETED", f"{msg}")
url, msg = sup.form(INB, "/ui/inbound-orders/" + str(ib), "/close", {"comment": "received in full"})
check("acme.supervisor closes inbound order " + str(ib), api(INB, "/api/v1/inbound-orders/" + str(ib), "inb")["status"] == "CLOSED", f"{url} {msg}")
mid = api(INV, AV, "inv")
check("inventory: DC-CHI can promise 2400 EA more", float(mid["allocatable"]) == float(before["allocatable"]) + 2400,
      f"{before['allocatable']} -> {mid['allocatable']}")

# ----------------------------------------------------------------------------------------------- sell
step("3 Sell - order-management-service " + OM)
url, msg = agent.form(OM, "/ui/orders/new", "/ui/orders", {
    "orderNumber": SO, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
    "orderType": "STANDARD", "shipName": "Midwest Grocers DC", "shipLine1": "2400 Channahon Rd", "shipCity": "Joliet",
    "shipSubdivision": "US-IL", "shipPostalCode": "60436", "shipCountry": "US", "shipFrom": "", "method": "SHIP", "serviceLevel": "STANDARD",
    "freightTotal": "0", "comment": "UI demo",
    "item1": ITEM, "qty1": "1", "uom1": "CS24", "price1": "15.60", "item2": ITEM, "qty2": "6", "uom2": "EA", "price2": "0.70"})
check("acme.agent takes order " + SO + " for MW-100045 (1 CS24 + 6 EA)", url == "/ui/orders/" + SO, f"{url} {msg}")
url, msg = agent.form(OM, "/ui/orders/" + SO, "/place", {"comment": "UI demo"})
o = wait(lambda: api(OM, "/api/v1/orders/" + SO, "om"), lambda j: j["status"] == "ALLOCATED", "inventory reserves " + SO)
check("acme.agent places it: inventory reserves 24 + 6 EA", o is not None and o["status"] == "ALLOCATED", f"{msg}")
url, msg = orders.form(OM, "/ui/orders/" + SO, "/release", {"comment": "go"})
o = api(OM, "/api/v1/orders/" + SO, "om")
check("acme.orders releases it to the warehouse", o["status"] == "RELEASED" and len(o["fulfillments"]) == 1, f"{url} {msg}")
fo = o["fulfillments"][0]["fulfillmentNumber"] if o["fulfillments"] else None

# ----------------------------------------------------------------------------------------------- pick
step("4 Pick and stage - warehouse-outbound-service " + WO)
found = wait(lambda: api(WO, f"/api/v1/outbound-orders?q={fo}", "wo"), lambda j: j["totalElements"] == 1, "warehouse-outbound accepts " + str(fo))
ob = found["content"][0]["outboundNumber"] if found and found["totalElements"] else None
check("the fulfillment order arrived as outbound order " + str(ob), ob is not None)
page = "/ui/outbound/" + str(ob)
url, msg = sup.form(WO, page, "/release", {"comment": "UI demo wave"})
o = api(WO, f"/api/v1/outbound-orders/{ob}", "wo")
check("acme.supervisor releases it to picking", o["status"] == "RELEASED" and len(o["pickRuns"]) == 1, f"{url} {msg}")
lots = set()
for w in ([x["workNumber"] for x in o["pickRuns"][0]["work"]] if o["pickRuns"] else []):
    wp = "/ui/pick-work/" + w
    url, msg = assoc.form(WO, wp, "/claim", {"worker": ""})
    check("acme.associate claims " + w, api(WO, f"/api/v1/pick-work/{w}", "wo")["status"] == "ASSIGNED", f"{url} {msg}")
    for p in api(WO, f"/api/v1/pick-work/{w}", "wo")["pickLines"]:
        if float(p["open"]) <= 0:
            continue
        lots.add(p.get("lotCode"))
        tote = TA if int(p["orderLineNumber"]) == 1 else TB
        qty = ("%f" % float(p["open"])).rstrip("0").rstrip(".")
        url, msg = assoc.form(WO, wp, "/confirm", {"pickLineId": str(p["id"]), "quantity": qty, "containerBarcode": tote,
                                                  "lotCode": p.get("lotCode") or "", "lpn": p.get("lpn") or ""})
        check(f"picks {qty} EA of order line {p['orderLineNumber']} from {p['location']} (lot {p.get('lotCode')}) into {tote}", url == wp, f"{url} {msg}")
check("every pick is a demo lot of " + ITEM + " (" + ", ".join(sorted(str(x) for x in lots)) + ")", lots and all(str(x).startswith("LD-") for x in lots))
o = wait(lambda: api(WO, f"/api/v1/outbound-orders/{ob}", "wo"),
         lambda j: j["status"] == "PICKED" and all(c["status"] == "CONFIRMED" for c in j["inventoryCommands"]), "inventory confirms every pick")
check("PICKED: 24 + 6 EA", o is not None and [float(l["picked"]) for l in o["lines"]] == [24.0, 6.0])
for tote in (TA, TB):
    url, msg = assoc.form(WO, page, "/handoff", {"barcode": tote, "location": ""})
check("acme.associate hands both totes off: STAGED", api(WO, f"/api/v1/outbound-orders/{ob}", "wo")["status"] == "STAGED", f"{url} {msg}")

# ----------------------------------------------------------------------------------------------- ship
step("5 Ship - shipping-service " + SHP)
sh = wait(lambda: api(SHP, f"/api/v1/shipments/by-outbound/{ob}", "ship"), lambda j: True, "shipping-service makes the shipment")
n = sh["shipmentNumber"] if sh else None
check("shipment " + str(n) + " arrived with two packages", sh is not None and len(sh["packages"]) == 2)
sp = "/ui/shipments/" + str(n)
url, msg = assoc.form(SHP, sp, "/carrier", {"carrierCode": "SBX", "serviceCode": "GROUND"})
check("acme.associate chooses SBX / GROUND", api(SHP, "/api/v1/shipments/" + str(n), "ship")["serviceCode"] == "GROUND", f"{url} {msg}")
for tote, kg in ((TA, "8.7"), (TB, "2.2")):
    url, msg = assoc.form(SHP, sp, "/weigh", {"packageCode": tote, "weight": kg, "weightUom": "KG"})
check("weighs tote A at 8.7 kg and tote B at 2.2 kg",
      all(p["status"] == "WEIGHED" for p in api(SHP, "/api/v1/shipments/" + str(n), "ship")["packages"]), f"{url} {msg}")
url, msg = assoc.form(SHP, sp, "/book", {})
s = api(SHP, "/api/v1/shipments/" + str(n), "ship")
check("books SBX: a label and a tracking number per package", s["status"] == "BOOKED" and all(p["trackingNumber"] for p in s["packages"]), f"{url} {msg}")
url, msg = assoc.form(SHP, sp, "/manifest", {})
mf = api(SHP, "/api/v1/shipments/" + str(n), "ship").get("manifestNumber")
check("puts it on DC-CHI's SBX manifest " + str(mf), mf is not None, f"{url} {msg}")
url, msg = sup.form(SHP, "/ui/manifests/" + str(mf), "/close", {"comment": "UI demo: SBX collected"})
check("acme.supervisor closes the manifest: SHIPPED", api(SHP, "/api/v1/shipments/" + str(n), "ship")["status"] == "SHIPPED", f"{url} {msg}")

# ----------------------------------------------------------------------------------------------- every service agrees
step("6 Every service agrees")
o = wait(lambda: api(WO, f"/api/v1/outbound-orders/{ob}", "wo"), lambda j: j["status"] == "SHIPPED", "warehouse-outbound SHIPPED")
check("warehouse-outbound: " + str(ob) + " SHIPPED", o is not None and o["status"] == "SHIPPED")
o = wait(lambda: api(OM, "/api/v1/orders/" + SO, "om"), lambda j: j["status"] == "SHIPPED", "order-management SHIPPED")
check("order-management: " + SO + " SHIPPED", o is not None and o["status"] == "SHIPPED")
url, msg = orders.form(OM, "/ui/orders/" + SO, "/close", {"comment": "delivered"})
check("acme.orders closes " + SO, api(OM, "/api/v1/orders/" + SO, "om")["status"] == "CLOSED", f"{url} {msg}")
after = api(INV, AV, "inv")
check("inventory: 2400 EA in, 30 EA out", float(after["onHand"]) == float(before["onHand"]) + 2370 and float(after["allocated"]) == float(before["allocated"]),
      f"on hand {before['onHand']} -> {after['onHand']}, allocated {before['allocated']} -> {after['allocated']}")

print("\nOpen them in a browser:")
for label, url in (("purchase order", f"{PO}/ui/orders/{PO_NO}"), ("ASN", f"{INB}/ui/asns/{ASN}"), ("inbound order", f"{INB}/ui/inbound-orders/{ib}"),
                   ("customer order", f"{OM}/ui/orders/{SO}"), ("outbound order", f"{WO}/ui/outbound/{ob}"),
                   ("shipment", f"{SHP}/ui/shipments/{n}"), ("manifest", f"{SHP}/ui/manifests/{mf}")):
    print(f"  {label:15s} {url}")
print("\nproblems:", bad)
sys.exit(1 if bad else 0)
