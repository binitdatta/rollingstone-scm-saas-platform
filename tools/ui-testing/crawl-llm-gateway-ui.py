#!/usr/bin/env python3
"""Crawls the llm-gateway UI (7119) as a logged-in demo user, the way a browser does: Keycloak login (authorization
code + PKCE), then every page.

A page passes when it answers 200 without an error text. Record ids are looked up through the REST API with the
scm-test-llm-acme-viewer client, so the API tests should have run once (they make the model calls). Secrets come from
infrastructure/.env (SCM_DEMO_USER_PASSWORD and the client secrets): never pass them on the command line.

--forms CHANGES DATA and puts it back (as acme.ai.governor): gives scm-test-llm-acme-agent-1 Sonnet 5.5 through the
agent page and resets it to the tenant default, changes its daily budget and restores it, and checks the flash messages
and the REST API after each step. With --user acme.viewer it checks that the pages offer no change forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the llm-gateway UI")
ap.add_argument("--base", default="http://localhost:7119")
ap.add_argument("--user", default="acme.ai.governor", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every page; /ui/tenants is for platform staff)")
ap.add_argument("--forms", action="store_true", help="also change a model and a budget through the forms, then put them back")
ap.add_argument("--token-url", default="http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token")
args = ap.parse_args()
A1 = "scm-test-llm-acme-agent-1"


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
API_TOKEN = client_token("scm-test-llm-acme-viewer", "SCM_TEST_LLM_ACME_VIEWER_SECRET")   # only to find and check records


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
main = Session(args.user)
if args.tenant:
    body = main.get(BASE + "/ui/dashboard")[2]
    tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
    if not tid:
        sys.exit("no 'Look at' choice for " + args.tenant + " (only platform staff can switch)")
    print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)}))
ids = {"request": first("/api/v1/requests?size=1", "requestId"), "fallback": None, "refused": first("/api/v1/requests?status=REFUSED_BUDGET&size=1", "requestId"),
       "error": first("/api/v1/requests?status=PROVIDER_ERROR&size=1", "requestId"), "agent": A1}
for x in api("/api/v1/requests?status=COMPLETED&size=100")["content"]:
    if x["servedModel"] and x["servedModel"] != x["routedModel"]:
        ids["fallback"] = x["requestId"]
        break
if args.tenant and args.tenant != "ACME":
    m = re.search(r'href="/ui/requests/([0-9a-f-]{36})"', main.get(BASE + "/ui/requests")[2])
    ids = {"request": m.group(1) if m else None, "fallback": None, "refused": None, "error": None, "agent": "scm-test-llm-globex-agent"}
staff = args.user.startswith("platform.")
pages = args.pages or ["/", "/ui/dashboard", "/ui/agents", "/ui/agents/{agent}", "/ui/requests", "/ui/requests?status=COMPLETED",
                       "/ui/requests?status=REFUSED_BUDGET", "/ui/requests?model=claude-sonnet-5-5", "/ui/requests?agent={agent}", "/ui/requests?page=1",
                       "/ui/requests/{request}", "/ui/requests/{fallback}", "/ui/requests/{refused}", "/ui/requests/{error}",
                       "/ui/budgets", "/ui/models", "/ui/routing", "/ui/me", "/ui/guide"] + (["/ui/tenants"] if staff else [])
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
    elif 'style="' in body:
        problem = "inline style (the CSP blocks it)"
    print(f"{'FAIL' if problem else ' ok '} {s} {path:60s} title={title.group(1).strip() if title else '-'!r:40s} "
          f"forms={len(re.findall(r'<form', body))} rows={len(re.findall(r'<tr', body))}" + (f"  <-- {problem}" if problem else ""))
    bad += bool(problem)

if not args.forms and not staff:
    s, acts = main.posts(f"/ui/agents/{A1}")
    can = "acme.ai.governor" == args.user or "admin" in args.user
    offered = any(a.endswith("/model") for a in acts)
    cond = offered == can
    print(f"{' ok ' if cond else 'FAIL'} change forms on the agent page: {'offered' if offered else 'none'} (expected {'offered' if can else 'none'})")
    bad += not cond


def step(label, result, want, check=None):
    global bad
    url, flash = result
    good = flash is not None and want in flash and (check() if check else True)
    print(f"{' ok ' if good else 'FAIL'} {label}: {flash!r}")
    bad += not good


if args.forms:
    gov_api = lambda: api(f"/api/v1/agents/{A1}")
    page = f"/ui/agents/{A1}"
    before = gov_api()
    step("give agent 1 Sonnet 5.5", main.form(page, "/model", {"model": "claude-sonnet-5-5", "reason": "UI crawl: routine work"}), "now uses claude-sonnet-5-5",
         lambda: gov_api()["model"] == "claude-sonnet-5-5")
    step("back to the tenant default", main.form(page, "/model", {"model": "__default__", "reason": "UI crawl: back to default"}), "tenant default",
         lambda: gov_api()["modelSource"] == "tenant default")
    old_day = (before.get("day") or {}).get("limit") or "10"
    new_day = "7.00" if float(old_day) != 7 else "6.00"
    step("change agent 1's daily budget", main.form(page, "/budget", {"daily": new_day, "monthly": "", "reason": "UI crawl: budget form"}), "Budget changed",
         lambda: float(gov_api()["day"]["limit"]) == float(new_day))
    step("restore it", main.form(page, "/budget", {"daily": f"{float(old_day):.2f}", "monthly": "", "reason": "UI crawl: restored"}), "Budget changed",
         lambda: float(gov_api()["day"]["limit"]) == float(old_day))
    step("refused: daily above monthly", main.form(page, "/budget", {"daily": "999", "monthly": "1", "reason": "UI crawl: inverted"}), "cannot be larger")

print("FAILED:", bad) if bad else print("all pages and steps ok")
sys.exit(1 if bad else 0)
