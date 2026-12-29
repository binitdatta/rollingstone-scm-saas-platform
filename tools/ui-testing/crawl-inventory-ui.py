#!/usr/bin/env python3
"""Signs in to the inventory UI through Keycloak (authorization code, as a browser would) and opens every page.

    python3 tools/ui-testing/crawl-inventory-ui.py                          # acme.controller on :7111, all pages
    python3 tools/ui-testing/crawl-inventory-ui.py --base http://localhost:17111 --user acme.supervisor
    python3 tools/ui-testing/crawl-inventory-ui.py --user platform.admin --pages /ui/dashboard /ui/tenants /ui/ref/stock-statuses
    python3 tools/ui-testing/crawl-inventory-ui.py --forms                  # also posts receive / move / adjust forms

A page passes when it answers 200 without an error text. Record ids (a movement, an allocation, ...) are looked up
through the API with the scm-test-inventory-acme-controller client, so the API tests should have run once.
Secrets come from infrastructure/.env (SCM_DEMO_USER_PASSWORD, SCM_TEST_INVENTORY_ACME_CONTROLLER_SECRET): never pass
them on the command line.

--forms CHANGES DATA: it receives 3 cloths on tote UI-CRAWL-TOTE at WH-NJ-PICK-A-P-002 (DC-NJ), moves 1 and asks for
a -2 adjustment that waits for approval. The next run-inventory-service.sh cleans DC-NJ up again.
Python standard library only. Exit code 1 when a page fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the inventory UI")
ap.add_argument("--base", default="http://localhost:7111")
ap.add_argument("--user", default="acme.controller", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every inventory page)")
ap.add_argument("--forms", action="store_true", help="also post receive / move / adjust forms (changes DC-NJ stock)")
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
        "grant_type": "client_credentials", "client_id": "scm-test-inventory-acme-controller",
        "client_secret": env("SCM_TEST_INVENTORY_ACME_CONTROLLER_SECRET")}).encode()), timeout=30) as r:
    API_TOKEN = json.loads(r.read())["access_token"]  # only to find ids of records to open


class LocalhostPolicy(http.cookiejar.DefaultCookiePolicy):
    """Browsers treat http://localhost as a secure context and send Secure cookies there; so do we."""
    def return_ok_secure(self, cookie, request):
        return True


jar = http.cookiejar.CookieJar(policy=LocalhostPolicy())
opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))


def get(url, data=None):
    req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data is not None else None)
    try:
        with opener.open(req, timeout=30) as r:
            return r.status, r.geturl(), r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, url, e.read().decode("utf-8", "replace")


def api(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + API_TOKEN})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


# --- login
s, url, body = get(BASE + "/oauth2/authorization/keycloak")
action = html.unescape(re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body).group(1))
s, url, body = get(action, {"username": USER, "password": PASSWORD, "credentialId": ""})
if not url.startswith(BASE):
    text = re.sub(r"<[^>]+>", " ", re.sub(r"(?s)<(script|style).*?</\1>", "", body))
    print("KEYCLOAK PAGE:", re.sub(r"\s+", " ", text)[:700]); sys.exit(1)
print("login ok ->", url.replace(BASE, ""))

# --- ids of real records
first = lambda p, k: (api(p)["content"] or [{}])[0].get(k)  # None when there is no such record yet
ids = {
    "bal": first("/api/v1/stock-balances?facility=DC-CHI&size=1", "id"),
    "tx": "TX-OPENING-ACME",
    "mov": first("/api/v1/movements?size=1", "movementNumber"),
    "alloc": first("/api/v1/allocations?size=1", "allocationKey"),
    "hold": first("/api/v1/holds?size=1", "holdNumber"),
    "adj": first("/api/v1/adjustments?size=1", "adjustmentNumber"),
    "plan": first("/api/v1/count-plans?size=1", "planNumber"),
    "recall": first("/api/v1/recalls?size=1", "recallNumber"),
    "snap": first("/api/v1/snapshots?size=1", "id"),
    "recon": first("/api/v1/reconciliations?size=1", "runNumber"),
    "lot": first("/api/v1/lots?q=L-COLA-2611", "id"),
    "hu": first("/api/v1/handling-units?q=LPN-CHI-000001", "id"),
}
pages = ["/", "/ui/dashboard", "/ui/guide", "/ui/me", "/ui/approvals", "/ui/ref/inventory-owners", "/ui/ref/inventory-owners/ACME-US", "/ui/ref/inventory-owners/new",
         "/ui/ref/stock-statuses", "/ui/ref/stock-statuses/AVAILABLE", "/ui/ref/lots", "/ui/ref/lots/{lot}",
         "/ui/ref/handling-units", "/ui/ref/handling-units/{hu}",
         "/ui/stock", "/ui/stock?facility=DC-CHI&item=COLA-330-CAN", "/ui/stock/{bal}",
         "/ui/availability", "/ui/availability?facility=DC-CHI&item=COLA-330-CAN", "/ui/availability?facility=DC-CHI&owner=ACME-US&item=COLA-330-CAN",
         "/ui/locations", "/ui/locations?facility=DC-CHI&barcode=WH-CHI-PICK-A-A02-01-A", "/ui/locations?serial=PB-1001",
         "/ui/lots/{lot}/trace", "/ui/handling-units/{hu}/contents",
         "/ui/transactions", "/ui/transactions/{tx}", "/ui/movements", "/ui/movements/{mov}",
         "/ui/allocations", "/ui/allocations/{alloc}", "/ui/holds", "/ui/holds/{hold}",
         "/ui/adjustments", "/ui/adjustments?status=", "/ui/adjustments/{adj}", "/ui/counts", "/ui/counts/{plan}",
         "/ui/recalls", "/ui/recalls/{recall}", "/ui/control", "/ui/snapshots/{snap}", "/ui/reconciliations/{recon}"]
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
    print(f"{'FAIL' if problem else ' ok '} {s} {path:60s} title={title.group(1).strip() if title else '-'!r:45s} forms={forms} rows={rows}"
          + (f"  <-- {problem}" if problem else ""))
    bad += bool(problem)

# --- a few UI forms (CSRF token from the page)

def form_post(page, action_suffix, fields):
    s, url, body = get(BASE + page)
    m = re.search(r'action="([^"]*' + re.escape(action_suffix) + r')".*?name="_csrf" value="([^"]+)"', body, re.S)
    if not m:
        return None, "form not found on " + page
    data = dict(fields, _csrf=m.group(2))
    idem = re.search(r'action="[^"]*' + re.escape(action_suffix) + r'".*?name="idem" value="([^"]+)"', body, re.S)
    if idem:
        data["idem"] = idem.group(1)
    s, url, body = get(BASE + html.unescape(m.group(1)), data)
    flash = re.search(r'class="alert[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,200})', body)
    return s, (url.replace(BASE, ""), flash.group(1).strip() if flash else None)

if not args.forms:
    print("\npages with problems:", bad)
    sys.exit(1 if bad else 0)
print("\nUI forms")
r = form_post("/ui/stock", "/ui/stock/receive",
              {"facilityCode": "DC-NJ", "ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK", "locationCode": "WH-NJ-PICK-A-P-002",
               "quantity": "3", "lpn": "UI-CRAWL-TOTE", "huType": "TOTE", "reference": "UI crawl"})
print("receive 3 cloths:", r)
bal = api("/api/v1/stock-balances?facility=DC-NJ&lpn=UI-CRAWL-TOTE")["content"]
print("  balance via API:", [(b["id"], b["onHand"]) for b in bal])
if bal:
    bid = bal[0]["id"]
    print("move 1 (UI):", form_post(f"/ui/stock/{bid}", f"/ui/stock/{bid}/move",
                                    {"toLocationCode": "WH-NJ-PICK-A-P-001", "quantity": "1", "confirm": "true"}))
    print("adjust -2 (UI):", form_post(f"/ui/stock/{bid}", f"/ui/stock/{bid}/adjust", {"quantityDelta": "-2", "reasonCode": "UI_CRAWL"}))
    print("  balance after:", api(f"/api/v1/stock-balances/{bid}")["onHand"], "on hand (an adjustment waits for a second person)")
print("\npages with problems:", bad)
sys.exit(1 if bad else 0)
