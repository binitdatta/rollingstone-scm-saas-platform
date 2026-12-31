#!/usr/bin/env python3
"""Crawls the agent-runtime UI (7120) as a logged-in demo user, the way a browser does: Keycloak login (authorization
code + PKCE), then every page, including the live view's JSON feed.

A page passes when it answers 200 without an error text or an inline style. Record ids are looked up through the REST
API with the scm-test-agentrt-acme-viewer client, so the API tests should have run once (they make the runs). Secrets
come from infrastructure/.env (SCM_DEMO_USER_PASSWORD and the client secrets): never pass them on the command line.

--chat gives Riley (the AI Buyer) a task through the chat form, follows the live view until the run ends, and checks
the timeline. Only against a SIMULATED llm-gateway (checked): the task carries a "simulate:" line, no cost.
--demos clicks every "Run this demo" button on the four chat pages (simulated Claude only, checked) and follows each run;
the purchase order proposal is approved in the approval inbox with scm-test-hitl-acme-buyer, as a buyer would, and the run
must then finish with a link to the purchase order (one DRAFT PO per crawl).
--forms CHANGES DATA and puts it back (as acme.ai.governor): pauses and resumes Morgan (order desk) through the
employee page and checks Riley's identity, with the flash messages and the REST API after each step; switches the
seeded "Holds review" schedule on and off again and changes nothing else about it.
--fire (as acme.ai.governor, simulated Claude only, checked) creates a schedule "every 5 minutes" for Kai through the
form, switched on, waits (up to 6 minutes) until the runtime's own scheduler starts it, follows the run, then archives it.
With --user acme.viewer it checks that the pages offer neither the chat form nor governance forms.
Python standard library only. Exit code 1 when a page or a step fails.
"""
import argparse, html, http.cookiejar, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ap = argparse.ArgumentParser(description="Crawl the agent-runtime UI")
ap.add_argument("--base", default="http://localhost:7120")
ap.add_argument("--user", default="acme.ai.operator", help="demo user (password SCM_DEMO_USER_PASSWORD)")
ap.add_argument("--tenant", help="platform staff: switch the session to this tenant code first (the 'Look at' form)")
ap.add_argument("--pages", nargs="*", help="only these paths (default: every page; /ui/tenants is for platform staff)")
ap.add_argument("--chat", action="store_true", help="give Riley a task through the chat form and follow the live view (simulated Claude only)")
ap.add_argument("--forms", action="store_true", help="pause and resume an employee and check an identity through the forms")
ap.add_argument("--fire", action="store_true", help="create a 5-minute schedule, wait for the scheduler to start it, archive it "
                "(simulated Claude only; takes up to 6 minutes)")
ap.add_argument("--demos", action="store_true", help="click every scripted demo on the chat pages (simulated Claude only); "
                "approves the purchase order proposal in the inbox as the buyer would (creates one DRAFT PO and cancels it)")
ap.add_argument("--inbox", default="http://localhost:7118")
ap.add_argument("--po", default="http://localhost:7112", help="purchase-order-service, to cancel the PO --demos creates")
ap.add_argument("--llm", default="http://localhost:7119")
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
API_TOKEN = client_token("scm-test-agentrt-acme-viewer", "SCM_TEST_AGENTRT_ACME_VIEWER_SECRET")   # only to find and check records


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
        for name, inner in re.findall(r'<textarea[^>]*name="([^"]+)"[^>]*>(.*?)</textarea>', m.group(2), re.S):
            data[name] = html.unescape(inner)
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
        return s, [a or b for a, b in acts if (a or b) not in ("/logout", "/ui/scope")]


def api(path, token=None, base=None):
    req = urllib.request.Request((base or BASE) + path, headers={"Authorization": "Bearer " + (token or API_TOKEN)})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


bad = 0


def check(label, cond, detail=""):
    global bad
    print(f"{' ok ' if cond else 'FAIL'} {label}" + (f"  <-- {detail}" if detail and not cond else ""))
    bad += not cond


main = Session(args.user)
if args.tenant:
    body = main.get(BASE + "/ui/dashboard")[2]
    tid = re.search(r'<option value="([^"]+)"[^>]*>\s*' + re.escape(args.tenant) + r' \(', body)
    if not tid:
        sys.exit("no 'Look at' choice for " + args.tenant + " (only platform staff can switch)")
    print("look at", args.tenant, "->", main.form("/ui/dashboard", "/ui/scope", {"tenantId": tid.group(1)}))

runs = api("/api/v1/runs?size=100")["content"]
ids = {"run": next((r["runId"] for r in runs if r["status"] == "COMPLETED" and not r["parentRunId"]), None),
       "child": next((r["runId"] for r in runs if r["parentRunId"]), None),
       "waited": next((r["runId"] for r in runs if r["status"] == "CANCELLED"), None),
       "failed": next((r["runId"] for r in runs if r["status"] == "FAILED"), None),
       "schedule": next((x["scheduleId"] for x in api("/api/v1/schedules") if x["name"] == "Holds review"), None)}
if args.tenant and args.tenant != "ACME":
    m = re.search(r'href="/ui/runs/([0-9a-f-]{36})"', main.get(BASE + "/ui/runs")[2])
    m2 = re.search(r'href="/ui/schedules/(\d+)"', main.get(BASE + "/ui/schedules")[2])
    ids = {"run": m.group(1) if m else None, "child": None, "waited": None, "failed": None, "schedule": m2.group(1) if m2 else None}
staff = args.user.startswith("platform.")
acme = not args.tenant or args.tenant == "ACME"
employees = ["buyer", "order-desk", "inventory-controller", "wave-planner"] if acme else ["buyer"]
pages = args.pages or (["/", "/ui/dashboard", "/ui/agents"] + [f"/ui/agents/{e}" for e in employees] + [f"/ui/chat/{e}" for e in employees]
                       + ["/ui/runs", "/ui/runs?agent=buyer", "/ui/runs?status=COMPLETED", "/ui/runs?status=ACTIVE", "/ui/runs?mine=1", "/ui/runs?page=1",
                          "/ui/runs/{run}", "/ui/runs/{child}", "/ui/runs/{waited}", "/ui/runs/{failed}", "/ui/runs/{run}/live.json?after=0",
                          "/ui/schedules", "/ui/schedules/{schedule}", "/ui/me", "/ui/guide"] + (["/ui/tenants"] if staff else []))
for p in pages:
    missing = [k for k in re.findall(r"{(\w+)}", p) if ids.get(k) is None]
    if missing:
        print(f"skip      {p:60s} (no {', '.join(missing)} run yet)")
        continue
    path = p.format(**ids)
    s, url, body = main.get(BASE + path)
    problem = None
    if s != 200:
        problem = f"HTTP {s}"
    elif "Traceback" in body or "jinja2.exceptions" in body or "Internal Server Error" in body:
        problem = "error text in page"
    elif url.split("?")[0] != (BASE + path).split("?")[0] and not (path == "/" and url == BASE + "/ui/dashboard"):   # signed in: / opens the overview
        problem = "redirected to " + url
    elif 'style="' in body:
        problem = "inline style (the CSP blocks it)"
    elif path.endswith(".json"):
        try:
            j = json.loads(body)
            problem = None if j.get("eventsHtml") and j.get("statusHtml") else "live feed without timeline"
        except ValueError:
            problem = "live feed is not JSON"
    title = re.search(r"<title>([^<]*)</title>", body)
    print(f"{'FAIL' if problem else ' ok '} {s} {path:60s} title={title.group(1).strip() if title else '-'!r:40s} "
          f"forms={len(re.findall(r'<form', body))} timeline={len(re.findall(r'class=.scm-ev ', body))}" + (f"  <-- {problem}" if problem else ""))
    bad += bool(problem)

if not staff and acme:
    chat = main.get(BASE + "/ui/chat/buyer")[2]      # the demo cards stay as forms without buttons: count what can be sent
    sendable = 'id="task"' in chat or "Run this demo" in chat or "Send this task" in chat
    may_task = args.user in ("acme.ai.operator", "acme.ai.governor", "acme.buyer", "acme.admin")
    check(f"chat form for Riley: {'offered' if sendable else 'none'} (expected {'offered' if may_task else 'none'})", sendable == may_task)
    s, acts = main.posts("/ui/agents/order-desk")
    may_govern = args.user in ("acme.ai.governor", "acme.admin")
    offered = any(a.endswith("/pause") or a.endswith("/resume") for a in acts)
    check(f"governance forms: {'offered' if offered else 'none'} (expected {'offered' if may_govern else 'none'})", offered == may_govern)
    s, acts = main.posts("/ui/schedules")
    check(f"new schedule form: {'offered' if '/ui/schedules' in acts else 'none'} (expected {'offered' if may_govern else 'none'})",
          ('/ui/schedules' in acts) == may_govern)
    if ids["schedule"]:
        s, acts = main.posts(f"/ui/schedules/{ids['schedule']}")
        offered = any(a.endswith(("/enable", "/disable", "/run-now", "/change", "/archive")) for a in acts)
        check(f"schedule forms: {'offered' if offered else 'none'} (expected {'offered' if may_govern else 'none'})", offered == may_govern)

if args.chat:
    try:
        mode = json.loads(urllib.request.urlopen(args.llm.rstrip("/") + "/actuator/info", timeout=5).read()).get("providerMode")
    except Exception as e:
        sys.exit(f"llm-gateway info not readable ({e}); --chat needs a SIMULATED llm-gateway")
    if mode != "SIMULATED":
        sys.exit("llm-gateway is not SIMULATED: --chat would call the Claude API and cost money. Stopping.")
    task = ("How much COLA-330-CAN is available at DC-CHI? (UI crawl)\n"
            'simulate:tool get_item_availability {"facility": "DC-CHI", "owner": "ACME-US", "item": "COLA-330-CAN"}')
    url, flash = main.form("/ui/chat/buyer", "/ui/chat/buyer", {"task": task})
    m = re.match(r"/ui/runs/([0-9a-f-]{36})$", url or "")
    check("the chat form starts a run and opens its live view", bool(m), f"landed on {url} ({flash})")
    if m:
        rid, after, html_parts, j = m.group(1), 0, [], {}
        for _ in range(60):
            s, _, body = main.get(f"{BASE}/ui/runs/{rid}/live.json?after={after}")
            j = json.loads(body)
            html_parts.append(j.get("eventsHtml") or "")
            after = j.get("lastSeq") or after
            if j.get("final"):
                break
            time.sleep(1)
        timeline = "".join(html_parts)
        check(f"the live view followed the run to its end: {j.get('status')}", j.get("status") == "COMPLETED")
        for kind in ("MODEL_CALL", "TOOL_CALL", "TOOL_RESULT", "FINAL"):
            check(f"the live view showed {kind}", f"scm-ev-{kind}" in timeline)
        r = api(f"/api/v1/runs/{rid}")
        check("the API agrees: the person who typed it, one tool call", r["initiator"] == args.user and [t["tool"] for t in r["toolCalls"]] == ["get_item_availability"],
              f"{r['initiator']} {r['toolCalls']}")
        page = main.get(f"{BASE}/ui/chat/buyer")[2]
        check("the chat shows the task and Riley's answer", "UI crawl" in page and "Watch every step" in page)


def simulated_or_exit(flag):
    try:
        mode = json.loads(urllib.request.urlopen(args.llm.rstrip("/") + "/actuator/info", timeout=5).read()).get("providerMode")
    except Exception as e:
        sys.exit(f"llm-gateway info not readable ({e}); {flag} needs a SIMULATED llm-gateway")
    if mode != "SIMULATED":
        sys.exit(f"llm-gateway is not SIMULATED: {flag} would call the Claude API and cost money. Stopping.")


def follow(rid, stop=("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT", "WAITING_APPROVAL"), seconds=60):
    after, parts, j = 0, [], {}
    for _ in range(seconds):
        j = json.loads(main.get(f"{BASE}/ui/runs/{rid}/live.json?after={after}")[2])
        parts.append(j.get("eventsHtml") or "")
        after = j.get("lastSeq") or after
        if j.get("status") in stop:
            break
        time.sleep(1)
    return j.get("status"), "".join(parts)


if args.demos:
    simulated_or_exit("--demos")
    inbox_token = client_token("scm-test-hitl-acme-buyer", "SCM_TEST_HITL_ACME_BUYER_SECRET")
    for emp in ("buyer", "order-desk", "inventory-controller", "wave-planner"):
        body = main.get(f"{BASE}/ui/chat/{emp}")[2]
        labels = re.findall(r'<form method="post" action="/ui/chat/' + emp + r'" class="scm-example mb-2">.*?<div class="fw-semibold">([^<]+)</div>', body, re.S)
        check(f"{emp}: scripted demos offered ({len(labels)})", len(labels) >= 2)
        for i, label in enumerate(labels):
            forms = re.findall(r'(<form method="post" action="/ui/chat/' + emp + r'" class="scm-example mb-2">.*?</form>)', main.get(f"{BASE}/ui/chat/{emp}")[2], re.S)
            f = forms[i]
            data = {"_csrf": re.search(r'name="_csrf" value="([^"]+)"', f).group(1),
                    "task": html.unescape(re.search(r'<textarea name="task" hidden>(.*?)</textarea>', f, re.S).group(1))}
            s, url, _ = main.get(f"{BASE}/ui/chat/{emp}", data)
            m = re.search(r"/ui/runs/([0-9a-f-]{36})$", url)
            if not m:
                check(f"{emp} / {label}: the button opens the live view", False, url); continue
            rid = m.group(1)
            status, timeline = follow(rid)
            if "purchase order" in label.lower():
                check(f"{emp} / {label}: waits for a person ({status})", status == "WAITING_APPROVAL" and "scm-ev-PROPOSAL" in timeline)
                pid = api(f"/api/v1/runs/{rid}")["approvalWaits"][0]["proposalId"]
                pr = api(f"/api/v1/proposals/{pid}", inbox_token, args.inbox)
                req = urllib.request.Request(f"{args.inbox}/api/v1/requests/{pr['approvalId']}/approve", method="POST",
                                             data=json.dumps({"actionHash": pr["actionHash"], "justification": "UI crawl: demo approved"}).encode(),
                                             headers={"Authorization": "Bearer " + inbox_token, "Content-Type": "application/json"})
                with urllib.request.urlopen(req, timeout=60) as r:
                    decided = json.loads(r.read())
                check(f"{emp} / {label}: the buyer approves in the inbox: {decided.get('status')}", decided.get("status") == "EXECUTED", json.dumps(decided)[:300])
                status, timeline = follow(rid, stop=("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT"), seconds=60)
                w = api(f"/api/v1/runs/{rid}")["approvalWaits"][0]
                check(f"{emp} / {label}: the run finished after the decision ({status}), with a link to the PO",
                      status == "COMPLETED" and w["decision"] == "EXECUTED" and bool(w.get("resultRef")) and "/ui/orders/" in timeline, json.dumps(w)[:300])
                po = (decided.get("result") or {}).get("poNumber")
                if po:
                    req = urllib.request.Request(f"{args.po}/api/v1/purchase-orders/{po}/cancel", method="POST",
                                                 data=json.dumps({"comment": "agent-runtime UI crawl cleanup"}).encode(),
                                                 headers={"Authorization": "Bearer " + client_token("scm-test-po-acme-manager", "SCM_TEST_PO_ACME_MANAGER_SECRET"),
                                                          "Content-Type": "application/json"})
                    with urllib.request.urlopen(req, timeout=30) as r:
                        check(f"{emp} / {label}: cleanup, the DRAFT {po} is cancelled", json.loads(r.read())["status"] == "CANCELLED")
            elif "colleague" in label.lower():
                r = api(f"/api/v1/runs/{rid}")
                kids = [x for x in r.get("children", [])]
                check(f"{emp} / {label}: {status}, the colleague answered in a run of its own",
                      status == "COMPLETED" and "scm-ev-COLLEAGUE_ASK" in timeline and len(kids) == 1 and kids[0]["status"] == "COMPLETED", json.dumps(kids)[:300])
                if kids:
                    title = main.get(f"{BASE}/ui/runs/{kids[0]['runId']}")[2]
                    t = re.search(r"<title>([^<]*)</title>", title).group(1)
                    check(f"{emp} / {label}: the colleague's run title is the plain question", "simulate:" not in t, t)
            elif "not given" in label.lower():
                check(f"{emp} / {label}: {status}, refused by the runtime", status == "COMPLETED" and "not one of this employee&#39;s tools" in timeline.replace("'", "&#39;"))
            else:
                tc = api(f"/api/v1/runs/{rid}")["toolCalls"]
                check(f"{emp} / {label}: {status}, one tool call that worked", status == "COMPLETED" and len(tc) == 1 and not tc[0]["isError"], json.dumps(tc)[:300])


def step(label, result, want, cond=None):
    global bad
    url, flash = result
    good = flash is not None and want in flash and (cond() if cond else True)
    print(f"{' ok ' if good else 'FAIL'} {label}: {flash!r}")
    bad += not good


if args.forms:
    status = lambda: api("/api/v1/agents/order-desk")["status"]
    if status() == "PAUSED":
        main.form("/ui/agents/order-desk", "/resume", {"reason": "UI crawl: start clean"})
    step("pause Morgan through the form", main.form("/ui/agents/order-desk", "/pause", {"reason": "UI crawl: pause test"}), "is paused",
         lambda: status() == "PAUSED")
    page = main.get(BASE + "/ui/chat/order-desk")[2]
    check("the chat says Morgan is paused and offers nothing to send", "takes no new tasks" in page and 'id="task"' not in page
          and "Run this demo" not in page and "Send this task" not in page)
    step("resume Morgan", main.form("/ui/agents/order-desk", "/resume", {"reason": "UI crawl: pause test done"}), "active again",
         lambda: status() == "ACTIVE")
    step("refused: a reason too short", main.form("/ui/agents/order-desk", "/pause", {"reason": "x"}), "3 to 500 characters", lambda: status() == "ACTIVE")
    step("check Riley's identity", main.form("/ui/agents/buyer", "/identity-check", {}), "both gateway audiences")

    if ids["schedule"]:
        sch = f"/ui/schedules/{ids['schedule']}"
        on = lambda: api(f"/api/v1/schedules/{ids['schedule']}")["enabled"]
        if on():
            main.form(sch, "/disable", {"reason": "UI crawl: start clean"})
        step("refused: switch on without a reason", main.form(sch, "/enable", {"reason": "no"}), "3 to 500 characters", lambda: not on())
        step("switch the Holds review schedule on", main.form(sch, "/enable", {"reason": "UI crawl: schedule test"}), "Switched on: next run",
             lambda: on() and api(f"/api/v1/schedules/{ids['schedule']}")["nextRunAt"])
        step("switch it off again", main.form(sch, "/disable", {"reason": "UI crawl: schedule test done"}), "Switched off", lambda: not on())

if args.fire:
    simulated_or_exit("--fire")
    name = "UI crawl " + time.strftime("%H%M%S")
    url, flash = main.form("/ui/schedules", "/ui/schedules", {
        "agent": "inventory-controller", "name": name, "frequency": "EVERY_N_MINUTES", "intervalMinutes": "5", "timeZone": "America/Chicago",
        "task": "Scheduled availability check (UI crawl).\n"
                'simulate:tool get_item_availability {"facility": "DC-CHI", "owner": "ACME-US", "item": "COLA-330-CAN"}',
        "reason": "UI crawl: scheduler test", "enabled": "on"})
    m = re.match(r"/ui/schedules/(\d+)$", url or "")
    check("the form creates a switched-on schedule", bool(m) and "is created and on" in (flash or ""), f"landed on {url} ({flash})")
    if m:
        sid = m.group(1)
        first = api(f"/api/v1/schedules/{sid}")
        print("      due at", first["nextRunLocal"], "- waiting for the scheduler")
        end, g = time.time() + 360, first
        while time.time() < end and not g["lastOutcome"]:
            time.sleep(10)
            g = api(f"/api/v1/schedules/{sid}")
        check(f"the scheduler started it on time: {g['lastOutcome']}", g["lastOutcome"] == "STARTED" and g["fires"][0]["kind"] == "SCHEDULED"
              and g["fires"][0]["dueAt"] == first["nextRunAt"], json.dumps(g["fires"][:1])[:300])
        if g["lastRunId"]:
            follow(g["lastRunId"])
            r = api(f"/api/v1/runs/{g['lastRunId']}")
            check(f"its run: {r['status']}, started by '{r['initiator']}', one tool call", r["status"] == "COMPLETED" and r["initiator"] == "Schedule: " + name
                  and [t["tool"] for t in r["toolCalls"]] == ["get_item_availability"], json.dumps({k: r.get(k) for k in ("status", "initiator")}))
            page = main.get(f"{BASE}/ui/schedules/{sid}")[2]
            check("the schedule page links the run", f'/ui/runs/{g["lastRunId"]}' in page and "on schedule" in page)
        step("archive it", main.form(f"/ui/schedules/{sid}", "/archive", {"reason": "UI crawl: scheduler test done"}), "Archived",
             lambda: api(f"/api/v1/schedules/{sid}")["status"] == "ARCHIVED")

print("FAILED:", bad) if bad else print("all pages and steps ok")
sys.exit(1 if bad else 0)
