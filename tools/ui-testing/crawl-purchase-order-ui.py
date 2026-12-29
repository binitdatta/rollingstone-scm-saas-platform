#!/usr/bin/env python3
"""Signs in to the purchase order UI through Keycloak (authorization code, as a browser would) and opens every page.

    python3 tools/ui-testing/crawl-purchase-order-ui.py                     # acme.procurement on :7112, all pages
    python3 tools/ui-testing/crawl-purchase-order-ui.py --base http://localhost:17112 --user acme.buyer
    python3 tools/ui-testing/crawl-purchase-order-ui.py --user platform.admin --pages /ui/dashboard /ui/tenants
    python3 tools/ui-testing/crawl-purchase-order-ui.py --forms             # also walks one order through the UI forms

A page passes when it answers 200 without an error text. Record ids (orders, a revision, a cancellation request) are
looked up through the API with the scm-test-po-acme-manager client, so the API tests should have run once.
Secrets come from infrastructure/.env (SCM_DEMO_USER_PASSWORD, SCM_TEST_PO_ACME_MANAGER_SECRET): never pass them on
the command line.

--forms CHANGES DATA: acme.buyer creates a 100-case order UI-<time> from SUP-CANCO by the form and submits it,
acme.buyer2 approves it on "Awaiting my approval", acme.buyer issues it, and acme.associate receives 40 cases (the
same form sent twice: counted once). The order stays PARTIALLY_RECEIVED as a UI demo record.
Python standard library only. Exit code 1 when a page fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the purchase order UI")
ap.add_argument("--base", default="http://localhost:7112")
ap.add_argument("--user", default="acme.procurement", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every purchase order page)")
ap.add_argument("--forms", action="store_true", help="also walk one new order through the UI forms (creates data)")
ap.add_argument("--token-url", default="http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token")
args = ap.parse_args()


def env(key):
    with open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") as f:
        for line in f:
            if line.startswith(key + "="):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    sys.exit(f"{key} is missing in infrastructure/.env")


BASE = args.base.rstrip("/")
USER, PASSWORD = args.user, env("SCM_DEMO_USER_PASSWORD")
with urllib.request.urlopen(urllib.request.Request(args.token_url, data=urllib.parse.urlencode({
        "grant_type": "client_credentials", "client_id": "scm-test-po-acme-manager",
        "client_secret": env("SCM_TEST_PO_ACME_MANAGER_SECRET")}).encode()), timeout=30) as r:
    API_TOKEN = json.loads(r.read())["access_token"]  # only to find ids of records to open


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
        """Posts the form on `page` whose action ends with action_suffix (CSRF and hidden fields taken from the page)."""
        s, url, body = self.get(BASE + page)
        m = re.search(r'<form[^>]*action="([^"]*' + re.escape(action_suffix) + r')"[^>]*>(.*?)</form>', body, re.S)
        if not m:
            return "form " + action_suffix + " not found on " + page
        data = {n: html.unescape(v) for n, v in re.findall(r'<input type="hidden" name="([^"]+)" value="([^"]*)"', m.group(2))}
        data.update(fields)
        s, url, body = self.get(BASE + html.unescape(m.group(1)), data)
        flash = re.search(r'class="alert[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,300})', body)
        return url.replace(BASE, ""), (flash.group(1).strip() if flash else None)


def api(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + API_TOKEN})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


main = Session(USER)
get = main.get
# --- ids of real records
first = lambda p, k: (api(p)["content"] or [{}])[0].get(k)  # None when there is no such record yet
ids = {
    "po": first("/api/v1/purchase-orders?status=CLOSED&size=1", "poNumber") or "PO-DEMO-0002",
    "pcr": first("/api/v1/cancellation-requests?size=1", "requestNumber"),
}
rev = api("/api/v1/purchase-orders/" + ids["po"])["revisions"]
ids["rev"] = rev[-1]["revision"] if rev else None
pages = ["/", "/ui/dashboard", "/ui/guide", "/ui/me", "/ui/approvals",
         "/ui/ref/purchase-order-types", "/ui/ref/purchase-order-types/STANDARD", "/ui/ref/purchase-order-types/new",
         "/ui/ref/purchase-order-types/STANDARD/edit",
         "/ui/orders", "/ui/orders?status=ISSUED", "/ui/orders?supplier=SUP-CANCO&q=PM-", "/ui/orders/new",
         "/ui/orders/PO-DEMO-0001", "/ui/orders/PO-DEMO-0002", "/ui/orders/PO-DEMO-0002/revisions/1",
         "/ui/orders/{po}", "/ui/orders/{po}/revisions/{rev}", "/ui/orders/awaiting-approval",
         "/ui/expected-receipts", "/ui/expected-receipts?facility=DC-CHI&item=COLA-330-CAN", "/ui/orders?q=COLA-330", "/ui/orders?item=COLA-330-CAN", "/ui/orders?item=COLA-330-CAN&status=DRAFT", "/ui/orders?item=NO-SUCH-ITEM", "/ui/expected-receipts?facility=DC-CHI&from=2026-12-01&to=2027-12-31",
         "/ui/cancellation-requests", "/ui/cancellation-requests?status=APPLIED", "/ui/discrepancies", "/ui/discrepancies?status=WAIVED"]
if args.pages:
    pages = args.pages
bad = 0
for p in pages:
    missing = [k for k in re.findall(r"{(\w+)}", p) if ids.get(k) is None]
    if missing:
        print(f"skip      {p:60s} (no {', '.join(missing)} record yet)")
        continue
    path = p.format(**ids)
    s, url, body = get(BASE + path)
    title = re.search(r"<title>([^<]*)</title>", body)
    problem = None
    if s != 200:
        problem = f"HTTP {s}"
    elif "Whitelabel" in body or "TemplateInputException" in body or "Exception" in body[:3000]:
        problem = "error text in page"
    elif url != BASE + path and "/ui/" not in url:
        problem = "redirected to " + url
    forms = len(re.findall(r"<form", body))
    rows = len(re.findall(r"<tr", body))
    print(f"{'FAIL' if problem else ' ok '} {s} {path:60s} title={title.group(1).strip() if title else '-'!r:28s} forms={forms} rows={rows}"
          + (f"  <-- {problem}" if problem else ""))
    bad += bool(problem)

if not args.forms:
    print("\npages with problems:", bad)
    sys.exit(1 if bad else 0)

import time
print("\nUI forms: one order from draft to a partial receipt")
num = "UI-" + time.strftime("%H%M%S")
deliv = time.strftime("%Y-%m-%d", time.gmtime(time.time() + 20 * 86400))
buyer, buyer2, recv = Session("acme.buyer"), Session("acme.buyer2"), Session("acme.associate")
print("create :", buyer.form("/ui/orders/new", "/ui/orders", {
    "poNumber": num, "orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US",
    "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD", "incotermCode": "FOB",
    "item1": "COLA-330-CAN", "sku1": "CC-330-24", "qty1": "100", "uom1": "CS24", "facility1": "DC-CHI", "delivery1": deliv}))
print("submit :", buyer.form("/ui/orders/" + num, "/submit", {}))
print("self   : the buyer's own page offers Approve =", "/approve" in buyer.get(BASE + "/ui/orders/" + num)[2], "(expected False: four eyes)")
print("approve:", buyer2.form("/ui/orders/awaiting-approval", "/ui/orders/" + num + "/approve", {}))
print("issue  :", buyer.form("/ui/orders/" + num, "/issue", {}))
page = "/ui/orders/" + num
s, url, body = recv.get(BASE + page)
rid = re.search(r'name="receiptId" value="([^"]+)"', body).group(1)
# a browser that sends the same form twice sends the same receipt id: it is counted once
fields = {"receiptId": rid, "lineNumber": "1", "quantity": "40", "uomCode": "CS24", "movementType": "RECEIPT"}
print("receive:", recv.form(page, "/receipts", fields))
print("again  :", recv.form(page, "/receipts", fields))
o = api("/api/v1/purchase-orders/" + num)
print("via API:", o["status"], "received", o["lines"][0]["receivedQty"], "of", o["lines"][0]["orderedQty"], "| revisions", len(o["revisions"]),
      "| approvals", [(a["stage"], a["decision"], a["approver"]) for a in o["approvals"]])
print("\npages with problems:", bad)
sys.exit(1 if bad else 0)
