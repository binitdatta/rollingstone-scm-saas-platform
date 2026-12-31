#!/usr/bin/env python3
"""One browser, signed in to every service: a sign-out in one service must end the sign-in in all of them.

    python3 tools/ui-testing/check-sign-out.py [port ...]      (about half a minute)

It opens every service as acme.admin, checks that the person stays signed in while nothing happens, signs out in the last service and
opens all the others: each must ask to sign in. Then it signs in as another person: each must show that person. Reading only.
Standard library only. Exit code 1 when a service still shows the person who left.
"""
import html, http.cookiejar, os, re, sys, time, urllib.error, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PW = next(l.split("=", 1)[1].strip().strip("'\"") for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if l.startswith("SCM_DEMO_USER_PASSWORD="))
PORTS = [int(p) for p in sys.argv[1:]] or list(range(7100, 7123))


class Localhost(http.cookiejar.DefaultCookiePolicy):
    def return_ok_secure(self, cookie, request):
        return True


jar = http.cookiejar.CookieJar(policy=Localhost())
web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))


def get(url, data=None):
    try:
        with web.open(urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data else None), timeout=30) as r:
            return r.status, r.url, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.url, e.read().decode("utf-8", "replace")


def sign_in(port, who):
    s, url, body = get(f"http://localhost:{port}/oauth2/authorization/keycloak")
    form = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', body)
    if form:
        s, url, body = get(html.unescape(form.group(1)), {"username": who, "password": PW, "credentialId": ""})
    return url.startswith(f"http://localhost:{port}")


def shows(port):
    """Who the profile page shows: a user name, or 'nobody' when the service asks to sign in."""
    s, url, body = get(f"http://localhost:{port}/ui/me")
    if ":8080/" in url and "kc-form-login" in body:
        return "nobody"
    m = re.search(r"\b(acme\.[a-z.0-9]+)\b", body)
    return m.group(1) if s == 200 and m else f"HTTP {s} {url[:60]}"


def everywhere(expected, what):
    bad = 0
    for p in PORTS:
        got = shows(p)
        if got != expected:
            bad += 1
            print(f"FAIL {p}: {what}: expected {expected}, the page shows {got}")
    print(f"{'ok  ' if not bad else 'FAIL'} {what}: {len(PORTS) - bad} of {len(PORTS)}", flush=True)
    return bad


bad = sum(0 if sign_in(p, "acme.admin") else 1 for p in PORTS)
time.sleep(11)
bad += everywhere("acme.admin", "still signed in after a while")
last = PORTS[-1]
token = re.search(r'name="_csrf" value="([^"]+)"', get(f"http://localhost:{last}/ui/me")[2]).group(1)
get(f"http://localhost:{last}/logout", {"_csrf": token})
time.sleep(11)
bad += everywhere("nobody", f"signed out after a sign-out in {last}")
bad += 0 if sign_in(last, "acme.auditor") else 1
bad += everywhere("acme.auditor", "the next person is shown")
sys.exit(1 if bad else 0)
