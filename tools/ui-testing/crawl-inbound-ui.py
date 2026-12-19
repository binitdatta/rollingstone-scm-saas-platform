#!/usr/bin/env python3
"""Signs in to the inbound UI through Keycloak (authorization code, as a browser would) and opens every page.

    python3 tools/ui-testing/crawl-inbound-ui.py                       # acme.supervisor on :7113, all pages
    python3 tools/ui-testing/crawl-inbound-ui.py --base http://localhost:17113 --user acme.viewer
    python3 tools/ui-testing/crawl-inbound-ui.py --pages /ui/dashboard /ui/receipts
    python3 tools/ui-testing/crawl-inbound-ui.py --user platform.support --tenant ACME   # platform staff look at ACME
    python3 tools/ui-testing/crawl-inbound-ui.py --forms --po-url http://localhost:7112   # also receives one shipment by the forms

A page passes when it answers 200 without an error text. Record numbers (an ASN, an inbound order, a receipt, a putaway
task) are looked up through the API with the scm-test-inb-acme-manager client, so the API tests should have run once.
Secrets come from infrastructure/.env (SCM_DEMO_USER_PASSWORD, SCM_TEST_INB_ACME_MANAGER_SECRET and, for --forms,
SCM_TEST_PO_ACME_BUYER_SECRET / SCM_TEST_PO_ACME_BUYER2_SECRET): never pass them on the command line.

--forms CHANGES DATA in purchase-order, inbound and inventory: it buys PO UI-<time> (100 CS24 COLA-330-CAN from SUP-CANCO
to DC-CHI) through the purchase-order API, then by the UI forms acme.buyer announces ASN-UI-<time> (after one refused
try above the open quantity), acme.associate plans the inbound order, opens a receipt, counts 60 cases with 2 damaged
(the same form sent twice: counted once), confirms it and puts the stock away, and acme.supervisor closes the order short
and resolves the DAMAGE discrepancy. acme.viewer then checks that the same pages offer no forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the inbound UI")
ap.add_argument("--base", default="http://localhost:7113")
ap.add_argument("--po-url", default="http://localhost:7112", help="purchase-order-service, for --forms")
ap.add_argument("--user", default="acme.supervisor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every inbound page)")
ap.add_argument("--forms", action="store_true", help="also receive one shipment through the UI forms (creates data)")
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
API_TOKEN = client_token("scm-test-inb-acme-manager", "SCM_TEST_INB_ACME_MANAGER_SECRET")  # only to find records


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

    def form(self, page, action_suffix, fields):
        """Posts the form on `page` whose action ends with action_suffix (CSRF and hidden fields taken from the page).
        Returns (page it landed on, first alert text) - or (None, why) when the page has no such form."""
        s, url, body = self.get(BASE + page)
        m = re.search(r'<form[^>]*action="([^"]*' + re.escape(action_suffix) + r')"[^>]*>(.*?)</form>', body, re.S)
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


def api(path, base=None, token=None, method="GET", body=None, key=None):
    headers = {"Authorization": "Bearer " + (token or API_TOKEN), "Content-Type": "application/json"}
    if key:
        headers["Idempotency-Key"] = key
    req = urllib.request.Request((base or BASE) + path, method=method, headers=headers,
                                 data=json.dumps(body).encode() if body is not None else None)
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
    ids = {"asn": first("/api/v1/asns?status=CLOSED&size=1", "asnNumber") or first("/api/v1/asns?size=1", "asnNumber"),
           "ib": first("/api/v1/inbound-orders?status=CLOSED&size=1", "inboundNumber") or first("/api/v1/inbound-orders?size=1", "inboundNumber"),
           "rcv": first("/api/v1/receipts?status=CONFIRMED&size=1", "receiptNumber"),
           "pw": first("/api/v1/putaway-tasks?status=COMPLETED&size=1", "workNumber") or first("/api/v1/putaway-tasks?size=1", "workNumber")}
    pages = args.pages or [
        "/", "/ui/dashboard", "/ui/guide", "/ui/me", "/ui/approvals",
        "/ui/ref/inbound-order-types", "/ui/ref/inbound-order-types/STANDARD", "/ui/ref/inbound-order-types/new",
        "/ui/ref/inbound-order-types/STANDARD/edit",
        "/ui/asns", "/ui/asns?status=CLOSED", "/ui/asns?supplier=SUP-CANCO&q=ASN-", "/ui/asns/new", "/ui/asns/{asn}",
        "/ui/inbound-orders", "/ui/inbound-orders?status=CLOSED", "/ui/inbound-orders/{ib}",
        "/ui/receipts", "/ui/receipts?status=CONFIRMED", "/ui/receipts/{rcv}",
        "/ui/putaway-tasks", "/ui/putaway-tasks?status=COMPLETED", "/ui/putaway-tasks/{pw}",
        "/ui/discrepancies", "/ui/discrepancies?status=RESOLVED", "/ui/receipt-commands/failed"]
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


print("\nUI forms: one shipment from the ASN to storage")
t = time.strftime("%H%M%S")
po, asn, lot = "UI-" + t, "ASN-UI-" + t, "L-UI-" + t
day = lambda d: time.strftime("%Y-%m-%d", time.gmtime(time.time() + d * 86400))
PB = args.po_url.rstrip("/")
b1, b2 = client_token("scm-test-po-acme-buyer", "SCM_TEST_PO_ACME_BUYER_SECRET"), client_token("scm-test-po-acme-buyer2", "SCM_TEST_PO_ACME_BUYER2_SECRET")
api("/api/v1/purchase-orders", PB, b1, "POST", {
    "poNumber": po, "orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US",
    "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD", "incotermCode": "FOB", "orderDate": day(0),
    "lines": [{"itemCode": "COLA-330-CAN", "supplierSku": "CC-330-24", "quantity": 100, "uomCode": "CS24", "facilityCode": "DC-CHI",
               "deliveryDate": day(20)}]}, key="ui-po-" + po)
api(f"/api/v1/purchase-orders/{po}/submit", PB, b1, "POST")
api(f"/api/v1/purchase-orders/{po}/approve", PB, b2, "POST", {"comment": "ui crawl"})
check("bought " + po + " through the purchase-order API", api(f"/api/v1/purchase-orders/{po}/issue", PB, b1, "POST")["status"] == "ISSUED")

buyer, assoc, sup, viewer = Session("acme.buyer"), Session("acme.associate"), Session("acme.supervisor"), Session("acme.viewer")
asn_fields = {"asnNumber": asn, "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "facilityCode": "DC-CHI",
              "shipmentReference": "BOL-" + t, "transportMode": "TRUCK", "carrierCode": "",
              "shippedAt": time.strftime("%Y-%m-%dT%H:%M", time.gmtime()), "expectedArrival": time.strftime("%Y-%m-%dT%H:%M", time.gmtime(time.time() + 86400)),
              "po1": po, "poLine1": "1", "schedule1": "", "qty1": "200", "uom1": "CS24", "lot1": lot, "expiry1": day(200)}
url, msg = buyer.form("/ui/asns/new", "/ui/asns", asn_fields)
check("ASN above the open quantity is refused on the form", "ASN_QUANTITY_EXCEEDS_OPEN" in (msg or "") or "more than" in (msg or ""), f"{url} {msg}")
url, msg = buyer.form("/ui/asns/new", "/ui/asns", dict(asn_fields, qty1="100"))
check("acme.buyer announces " + asn, url == "/ui/asns/" + asn, f"{url} {msg}")

url, msg = assoc.form("/ui/asns/" + asn, "/ui/inbound-orders", {"orderTypeCode": "STANDARD"})
ib = (re.search(r"/ui/inbound-orders/([^?/]+)", url or "") or [None, None])[1]
check("acme.associate plans the inbound order from the ASN page", ib is not None, f"{url} {msg}")
url, msg = assoc.form("/ui/inbound-orders/" + ib, "/receipts", {"dockCode": "DOCK-1"})
rcv = (re.search(r"/ui/receipts/([^?/]+)", url or "") or [None, None])[1]
check("opens a receipt", rcv is not None, f"{url} {msg}")
check("the ASN is ARRIVED", api("/api/v1/asns/" + asn)["status"] == "ARRIVED")
line = {"orderLineNumber": "1", "quantity": "60", "rejectedQty": "2", "receivingLocationCode": "WH-CHI-RCV-RCV-01",
        "lotCode": lot, "expiresOn": day(200), "lpn": "", "asnPackageCode": ""}
url, msg = assoc.form("/ui/receipts/" + rcv, "/lines", line)
same = dict(assoc.last)  # the browser sends the same form (same formKey) again
assoc.post(f"/ui/receipts/{rcv}/lines", same)
r = api("/api/v1/receipts/" + rcv)
check("counts 60 with 2 damaged; the same form twice is one line", len(r["lines"]) == 1 and float(r["lines"][0]["quantity"]) == 60,
      f"lines={len(r['lines'])} {msg}")
url, msg = assoc.form("/ui/receipts/" + rcv, "/confirm", {"comment": "ui crawl"})
r = wait("/api/v1/receipts/" + rcv, lambda j: j["commandSummary"].get("CONFIRMED", 0) == 2, "both receipt commands CONFIRMED")
cmds = {c["target"]: (c["status"], c["quantity"]) for c in r["lines"][0]["commands"]}
check("confirmed: inventory got 58 × 24 stock units, the PO 60 cases",
      float(cmds.get("INVENTORY", (0, 0))[1]) == 1392 and float(cmds.get("PURCHASE_ORDER", (0, 0))[1]) == 60, str(cmds))
s, _, body = assoc.get(BASE + "/ui/receipts/" + rcv)
check("receipt page shows CONFIRMED and both targets", "scm-status-CONFIRMED" in body and "purchase order" in body and s == 200)
pw = wait("/api/v1/putaway-tasks?q=&size=50", lambda j: any(w["receiptNumber"] == rcv and w["status"] == "OPEN" for w in j["content"]),
          "the putaway task to open")["content"]
pw = next((w["workNumber"] for w in pw if w["receiptNumber"] == rcv), None)
url, msg = assoc.form("/ui/putaway-tasks/" + pw, "/confirm", {"toLocationCode": "WH-CHI-PICK-A-A01-01-A", "quantity": ""})
w = wait("/api/v1/putaway-tasks/" + pw, lambda j: j["status"] == "COMPLETED", "putaway COMPLETED")
check("puts it away to WH-CHI-PICK-A-A01-01-A in one scan", w["status"] == "COMPLETED", f"{w['status']} {w['confirmedQty']}/{w['plannedQty']} {msg}")

url, msg = sup.form("/ui/inbound-orders/" + ib, "/close", {"comment": "40 cases short, supplier to credit"})
o = api("/api/v1/inbound-orders/" + ib)
check("acme.supervisor closes the order short", o["status"] == "CLOSED", f"{o['status']} {msg}")
check("the ASN is CLOSED", api("/api/v1/asns/" + asn)["status"] == "CLOSED")
d = next((x for x in api("/api/v1/discrepancies?status=OPEN&size=100")["content"] if x["receiptNumber"] == rcv and x["type"] == "DAMAGE"), None)
check("a DAMAGE discrepancy is open", d is not None)
if d:
    url, msg = sup.form("/ui/discrepancies?status=OPEN", f"/ui/discrepancies/{d['id']}/resolve",
                        {"resolution": "RESOLVED", "resolutionCode": "CARRIER-CLAIM", "note": "claim filed with the carrier"})
    d2 = next((x for x in api("/api/v1/discrepancies?size=100")["content"] if x["id"] == d["id"]), {})
    check("resolves it on the discrepancies page", d2.get("status") == "RESOLVED", f"{d2.get('status')} {msg}")

for p in ["/ui/asns/" + asn, "/ui/inbound-orders/" + ib, "/ui/receipts/" + rcv, "/ui/putaway-tasks/" + pw, "/ui/discrepancies", "/ui/asns/new"]:
    s, _, body = viewer.get(BASE + p)
    posts = [a for a in re.findall(r'<form[^>]*method="post"[^>]*action="([^"]+)"', body) + re.findall(r'<form[^>]*action="([^"]+)"[^>]*method="post"', body)
             if "/logout" not in a]
    check("acme.viewer sees no forms on " + p, s == 200 and not posts, ", ".join(posts))
print("\nproblems:", bad)
sys.exit(1 if bad else 0)
