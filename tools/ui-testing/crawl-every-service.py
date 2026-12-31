#!/usr/bin/env python3
"""Opens the pages of every service that has a UI, as a signed-in demo user, by following the links a person can click.

Reading only: it follows GET links from the start page (one page per kind of link, at most --max pages per service) and
never submits a form. A page passes when it answers 200, is complete (ends with </html>) and shows no error text. The
crawl-<service>-ui.py scripts test the forms; this one catches a page that no other script opens. The password comes from
infrastructure/.env (SCM_DEMO_USER_PASSWORD). Python standard library only. Exit code 1 when a page fails.
"""
import argparse, html, http.cookiejar, os, re, sys, threading, urllib.error, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
# service: (port, users) - the first user is staff who see the governance pages, the second a tenant's own user
SERVICES = {
    "gateway": (7100, ["platform.admin"]), "platform": (7101, ["platform.admin"]), "audit": (7102, ["platform.admin", "acme.auditor"]),
    "reference": (7103, ["platform.admin", "acme.admin"]), "enterprise": (7104, ["platform.admin", "acme.admin"]),
    "item": (7105, ["acme.admin"]), "supplier": (7106, ["acme.admin"]), "warehouse": (7107, ["acme.admin"]), "customer": (7108, ["acme.admin"]),
    "carrier": (7109, ["acme.admin"]), "store": (7110, ["acme.admin"]), "inventory": (7111, ["acme.controller"]),
    "purchase-order": (7112, ["acme.procurement"]), "inbound": (7113, ["acme.admin"]), "order-management": (7114, ["acme.admin"]),
    "warehouse-outbound": (7115, ["acme.admin"]), "shipping": (7116, ["acme.admin"]), "mcp-gateway": (7117, ["acme.ai.governor", "platform.admin"]),
    "approval-inbox": (7118, ["acme.buyer", "platform.admin"]), "llm-gateway": (7119, ["acme.ai.governor", "platform.admin"]),
    "agent-runtime": (7120, ["acme.ai.operator", "platform.admin"]), "ai-audit": (7121, ["acme.auditor", "platform.admin"]),
    "ai-workers": (7122, ["acme.controller", "acme.buyer", "acme.orders", "acme.supervisor", "platform.admin"]),
}
SKIP = re.compile(r"logout|/oauth2/|/login|/download|\.(css|js|png|svg|ico|csv|gz|json|pdf)$|/events/stream|^/api/|^/v3/|swagger|/actuator|[?&]page=-1\b")   # page=-1: the greyed-out Previous button
BAD = re.compile(r"Whitelabel Error|TemplateInputException|TemplateProcessingException|Internal Server Error|Traceback \(most recent|java\.lang\.")
ap = argparse.ArgumentParser(description="Open every kind of page of every service")
ap.add_argument("services", nargs="*", help="only these (default: all): " + ", ".join(SERVICES))
ap.add_argument("--max", type=int, default=45, help="pages per service and user")
args = ap.parse_args()


def password():
    with open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") as f:
        for line in f:
            if line.startswith("SCM_DEMO_USER_PASSWORD="):
                return line.split("=", 1)[1].strip().strip("'\"")
    sys.exit("SCM_DEMO_USER_PASSWORD is not set in infrastructure/.env")


PASSWORD = password()
SIGN_IN = threading.Lock()    # Keycloak refuses the same person signing in several times at the same moment


class LocalhostPolicy(http.cookiejar.DefaultCookiePolicy):
    """Browsers treat http://localhost as a secure context and send Secure cookies there; so do we."""
    def return_ok_secure(self, cookie, request):
        return True


def kind(path):
    """Links that differ only in a record's code or number are the same kind of page."""
    p, _, q = path.partition("?")
    parts = [s if re.fullmatch(r"[a-z][a-z-]*", s) else "*" for s in p.split("/") if s]
    if len(parts) > 3 and parts[:2] == ["ui", "ref"]:
        parts[2] = p.split("/")[3]
    return "/".join(parts) + "?" + "&".join(sorted(k for k, _ in urllib.parse.parse_qsl(q)))


def sign_out(base, jar, get):
    """Sign out must work, also from a page whose session has ended; and a browser must be allowed to follow it to Keycloak."""
    s, _, body, _ = get(base + "/ui/me")
    token = re.search(r'name="_csrf" value="([^"]+)"', body)
    if s != 200 or not token:
        return [f"{s} /ui/me has no sign-out button"]
    problems = []
    with urllib.request.urlopen(base + "/", timeout=30) as r:
        policy = re.search(r"form-action([^;]*)", r.headers.get("Content-Security-Policy", ""))
        if r.headers.get("Referrer-Policy", "").strip().lower() == "no-referrer":
            problems.append("a refused form cannot return to its page: Chrome hides where it came from (Referrer-Policy: no-referrer)")
    if policy and "http://localhost:8080" not in policy.group(1):
        problems.append("Chrome blocks Sign out: form-action" + policy.group(1))
    saved = [c for c in jar if c.name.endswith("SESSION")]
    for c in saved:
        jar.clear(c.domain, c.path, c.name)
    s, url, body, _ = get(base + "/logout", {"_csrf": token.group(1)})
    if s != 200 or "/protocol/openid-connect/logout" not in url:
        problems.append(f"sign-out from a page whose session has ended: {s} {url[:80]}")
    for c in saved:
        jar.set_cookie(c)
    s, url, body, _ = get(base + "/logout", {"_csrf": token.group(1)})
    if s != 200 or url.rstrip("/") != base:
        problems.append(f"sign-out: {s} {url[:80]}")
    return problems


def crawl(job):
    name, port, user = job
    base = f"http://localhost:{port}"
    jar = http.cookiejar.CookieJar(policy=LocalhostPolicy())
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))

    def get(url, data=None):
        try:
            with op.open(urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data else None), timeout=30) as r:
                return r.status, r.url, r.read().decode("utf-8", "replace"), r.headers.get("Content-Type", "")
        except urllib.error.HTTPError as e:
            return e.code, e.url, e.read().decode("utf-8", "replace"), e.headers.get("Content-Type", "")
        except Exception as e:      # an answer that breaks off half way (a template error after the first bytes) ends here
            return 0, url, f"{type(e).__name__}: {e}", ""

    problems = []
    with SIGN_IN:
        s, url, body, _ = get(base + "/oauth2/authorization/keycloak")
        m = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body)
        if not m:
            return name, user, 0, [f"no Keycloak sign-in page ({s} {url[:80]})"]
        s, url, body, _ = get(html.unescape(m.group(1)), {"username": user, "password": PASSWORD, "credentialId": ""})
    if s and not url.startswith(base):
        return name, user, 0, [f"sign-in failed ({s} {url[:80]})"]
    first = "/ui/dashboard" if s == 0 else urllib.parse.urlparse(url).path
    queue, seen, n = [(first, "start")], set(), 0
    while queue and n < args.max:
        path, source = queue.pop(0)
        if kind(path) in seen:
            continue
        seen.add(kind(path))
        s, url, body, ctype = get(base + path)
        n += 1
        if not url.startswith(base):
            problems.append(f"{path} (linked from {source}) left the service: {url[:80]}")
            continue
        if s == 403:            # a link this person may see but not use is not a broken page
            problems.append(f"403 {path} (linked from {source})")
            continue
        if s != 200 or BAD.search(body) or ("text/html" in ctype and "</html>" not in body[-400:]):
            why = BAD.search(body)
            problems.append(f"{s} {path} (linked from {source}) {why.group(0) if why else body[:120] if s == 0 else 'not complete' if s == 200 else ''}")
            continue
        for h in re.findall(r'<a\b[^>]*\shref="([^"#]+)', body):
            u = urllib.parse.urlparse(urllib.parse.urljoin(base + path, html.unescape(h)))
            link = u.path + ("?" + u.query if u.query else "")
            if u.netloc == f"localhost:{port}" and not SKIP.search(link):
                queue.append((link, path))
    problems += sign_out(base, jar, get)
    if n < 3 and not problems:
        problems.append(f"only {n} page(s) found: the links were not followed")
    return name, user, n, problems


unknown = [s for s in args.services if s not in SERVICES]
if unknown:
    sys.exit("unknown service: " + ", ".join(unknown))
jobs = [(n, p, u) for n, (p, users) in SERVICES.items() if not args.services or n in args.services for u in users]
bad = 0
with ThreadPoolExecutor(4) as pool:
    for name, user, n, problems in pool.map(crawl, jobs):
        bad += len(problems)
        print(f"{'FAIL' if problems else ' ok '} {name:20s} {user:18s} {n:3d} pages", *("\n       " + p for p in problems), sep="", flush=True)
print(f"\nproblems: {bad}")
sys.exit(1 if bad else 0)
