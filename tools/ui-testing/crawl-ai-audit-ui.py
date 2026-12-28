#!/usr/bin/env python3
"""Crawls the ai-audit UI (7121) as a logged-in demo user, the way a browser does: Keycloak login (authorization code +
PKCE), then every page.

A page passes when it answers 200 without an error text and is not redirected. Record ids (a run, its events, a check)
are looked up through the REST API with the scm-test-aiaudit-acme-auditor client, so ACME must have AI evidence (run
the API tests once). Secrets come from infrastructure/.env (SCM_DEMO_USER_PASSWORD and the client secrets): never pass
them on the command line.

    python3 tools/ui-testing/crawl-ai-audit-ui.py                                  # acme.auditor, every page
    python3 tools/ui-testing/crawl-ai-audit-ui.py --user acme.ai.operator          # reads, no Verify / Anchor buttons
    python3 tools/ui-testing/crawl-ai-audit-ui.py --user platform.support --tenant GLOBEX
    python3 tools/ui-testing/crawl-ai-audit-ui.py --user acme.viewer --forbidden   # no ai-audit role: every page 403
    python3 tools/ui-testing/crawl-ai-audit-ui.py --forms                          # also press Verify and Anchor

--forms ADDS EVIDENCE: it presses "Verify the whole chain now" (a check is kept) and "Anchor the head now" (an anchor is
kept and sent to audit-service; when nothing is new since the last anchor the button is disabled and the crawl says so).
Nothing is ever changed or removed. Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
ap = argparse.ArgumentParser(description="Crawl the ai-audit UI")
ap.add_argument("--base", default="http://localhost:7121")
ap.add_argument("--user", default="acme.auditor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform people: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--forbidden", action="store_true", help="the user has no ai-audit role: expect 403 on the signed-in pages")
ap.add_argument("--forms", action="store_true", help="also press Verify and Anchor (adds a check and maybe an anchor)")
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
API_TOKEN = client_token("scm-test-aiaudit-acme-auditor", "SCM_TEST_AIAUDIT_ACME_AUDITOR_SECRET")   # only to find records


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
        print("login ok as", user, "->", url.replace(BASE, ""), f"(HTTP {s})")

    def get(self, url, data=None):
        req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data is not None else None)
        try:
            with self.opener.open(req, timeout=60) as r:
                return r.status, r.geturl(), r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            return e.code, e.geturl() or url, e.read().decode("utf-8", "replace")

    def form(self, page, action_suffix, fields=None):
        """Submit the form on `page` whose action ends with action_suffix, as a browser does. Returns (url, flash, body)."""
        body = self.get(BASE + page)[2]
        m = re.search(r'<form[^>]*action="([^"]*' + re.escape(action_suffix) + r')"[^>]*>(.*?)</form>', body, re.S)
        if not m:
            return None, "form " + action_suffix + " not found on " + page, ""
        data = {}
        for tag in re.findall(r"<input\b[^>]*>", m.group(2)):
            name, value = re.search(r'name="([^"]+)"', tag), re.search(r'value="([^"]*)"', tag)
            if name:
                data[name.group(1)] = html.unescape(value.group(1)) if value else ""
        data.update(fields or {})
        s, url, body = self.get(BASE + html.unescape(m.group(1)), data)
        flash = re.search(r'class="alert alert-(?:success|danger|info)[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{5,400})', body)
        return url.replace(BASE, ""), (re.sub(r"\s+", " ", flash.group(1)).strip() if flash else None), body


def api(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + API_TOKEN})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


bad = 0


def check(label, cond, detail=""):
    global bad
    print(f"{' ok ' if cond else 'FAIL'} {label}" + (f"  ({detail})" if detail else ""))
    bad += not cond


def page(path, expect=200, must=()):
    global bad
    s, url, body = main.get(BASE + path)
    title = re.search(r"<title>([^<]*)</title>", body)
    problem = None
    if s != expect:
        problem = f"HTTP {s}, expected {expect}"
    elif "Traceback" in body or "jinja2.exceptions" in body or "Internal Server Error" in body:
        problem = "error text in page"
    elif expect == 200 and url.split("?")[0] != (BASE + path).split("?")[0]:
        problem = "redirected to " + url
    elif re.search(r"<script>|\sstyle=\"|\son[a-z]+=\"", body):
        problem = "inline script, style or handler (the CSP forbids them)"
    else:
        missing = [t for t in must if t not in body]
        problem = ("missing: " + ", ".join(missing)) if missing else None
    print(f"{'FAIL' if problem else ' ok '} {s} {path:70s} title={title.group(1).strip() if title else '-'!r:40s} "
          f"rows={len(re.findall(r'<tr', body))}" + (f"  <-- {problem}" if problem else ""))
    bad += bool(problem)
    return body


main = Session(args.user)
if args.forbidden:
    for p in ("/ui/dashboard", "/ui/runs", "/ui/events", "/ui/integrity"):
        page(p, 403)
    page("/", 200)
    print("\npages with problems:", bad)
    sys.exit(1 if bad else 0)

staff = args.user.startswith(("platform.", "security."))
if args.tenant:
    body = main.get(BASE + "/ui/dashboard")[2]
    tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
    if not tid:
        sys.exit("no 'Look at' choice for " + args.tenant + " (only platform people can switch)")
    print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)})[:2])

# Record ids: ACME's from the API; for another tenant, from that tenant's own pages (and ACME's must not be found there).
acme_run = (api("/api/v1/traces?size=1")["content"] or [{}])[0].get("runId")
if args.tenant and args.tenant != "ACME":
    m = re.search(r'href="/ui/runs/([0-9a-f-]{36})"', main.get(BASE + "/ui/runs")[2])
    ids = {"run": m.group(1) if m else None}
else:
    tool_runs = api("/api/v1/traces?status=COMPLETED&size=50")["content"]
    ids = {"run": next((r["runId"] for r in tool_runs if r["counts"]["toolCalls"] > 0), acme_run)}
    denied = api("/api/v1/traces?denied=true&size=1")["content"]
    ids["denied"] = denied[0]["runId"] if denied else None
    waiting = api("/api/v1/traces?status=WAITING_APPROVAL&size=1")["content"]
    ids["waiting"] = waiting[0]["runId"] if waiting else None
if ids.get("run"):
    run_page = main.get(BASE + "/ui/runs/" + ids["run"])[2]
    ev = re.findall(r'href="/ui/events/([0-9a-f-]{36})"', run_page)
    ids["event"] = ev[0] if ev else None
    ids["lastEvent"] = ev[-1] if ev else None
check_page = main.get(BASE + "/ui/integrity")[2]
m = re.search(r'href="/ui/checks/([0-9a-f-]{36})"', check_page)
ids["check"] = m.group(1) if m else None

checker = any(r in args.user for r in ("auditor", "governor", "admin", "security"))
pages = [
    ("/", ()), ("/ui/dashboard", ("Evidence chain", "Latest AI runs", "Where the evidence comes from")),
    ("/ui/runs", ("AI runs",)), ("/ui/runs?status=COMPLETED", ()), ("/ui/runs?status=ACTIVE", ()), ("/ui/runs?denied=true", ()),
    ("/ui/runs?q=COLA", ()), ("/ui/runs?agent=scm-agent-acme-order-desk", ()), ("/ui/runs?page=1", ()),
    ("/ui/runs/{run}", ("Timeline across the services", "bar bar-agent-runtime", "All evidence of this run")),
    ("/ui/runs/{denied}", ("Refused",)), ("/ui/runs/{waiting}", ("Proposals and decisions",)),
    ("/ui/events", ("Evidence",)), ("/ui/events?service=llm-gateway", ()), ("/ui/events?service=mcp-gateway&outcome=DENIED", ()),
    ("/ui/events?type=AgentRunCompleted", ()), ("/ui/events?run={run}", ("of run",)), ("/ui/events?page=1", ()),
    ("/ui/events/{event}", ("As received", "Its place in the chain", "The evidence, as received")), ("/ui/events/{lastEvent}", ("As received",)),
    ("/ui/integrity", ("How the chain works", "Verifications", "Anchors")), ("/ui/checks/{check}", ("Issues",)),
    ("/ui/me", ("Verify and anchor",)), ("/ui/guide", ("Words you will meet",)),
] + ([("/ui/tenants", ("ACME", "GLOBEX", "Evidence intake"))] if staff else [])
for p, must in pages:
    missing = [k for k in re.findall(r"{(\w+)}", p) if ids.get(k) is None]
    if missing:
        print(f"skip      {p:70s} (no {', '.join(missing)} record yet)")
        continue
    page(p.format(**ids), 200, must)

integ = main.get(BASE + "/ui/integrity")[2]
check(("a checker sees" if checker else "a reader does not see") + " the Verify button", ("Verify the whole chain now" in integ) == checker)
for p in ("/ui/runs/not-a-uuid", "/ui/runs/00000000-0000-4000-8000-000000000001", "/ui/events/00000000-0000-4000-8000-000000000001",
          "/ui/checks/00000000-0000-4000-8000-000000000001", "/nope") + (("/ui/runs/" + acme_run,) if args.tenant and args.tenant != "ACME" and acme_run else ()):
    page(p, 404)
if not staff:
    page("/ui/tenants", 403)

if args.forms:
    if not checker:
        url, flash, _ = main.form("/ui/integrity", "/ui/integrity/verify")
        check("a reader has no Verify form", url is None, flash or "")
    else:
        url, flash, body = main.form("/ui/integrity", "/ui/integrity/verify")
        check("Verify: the check is shown", bool(url) and url.startswith("/ui/checks/") and "All evidence is as it was received" in body, f"{url} / {flash}")
        check("Verify: the flash says how many entries", bool(flash) and flash.startswith("Verified: all"), flash or "")
        integ = main.get(BASE + "/ui/integrity")[2]
        if re.search(r'<button[^>]*type="submit"[^>]*disabled[^>]*>\s*<i[^>]*></i>Anchor the head now', integ):
            print(" ok  Anchor: nothing new since the last anchor, the button is disabled")
        else:
            url, flash, body = main.form("/ui/integrity", "/ui/integrity/anchor")
            check("Anchor: the head is anchored", bool(flash) and flash.startswith("Anchored entry #"), flash or "")
            url, flash, body = main.form("/ui/integrity", "/ui/integrity/anchor")
            check("Anchor: now there is nothing new", url is not None and "disabled" in main.get(BASE + "/ui/integrity")[2], flash or "")

print("\npages with problems:", bad)
sys.exit(1 if bad else 0)
