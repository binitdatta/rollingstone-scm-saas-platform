#!/usr/bin/env python3
"""Riley's case survives interruptions, with the real services and the simulated Claude (no cost).

    python3 tools/api-testing/test-ai-workers-riley-interruptions.py          (about two minutes)

One shortage in DC-NJ, one case, and then one after the other: purchase-order stopped, agent-runtime stopped, ai-workers itself
restarted, Riley paused, Riley's budget used up, inventory and approval-inbox stopped while a decision waits. The case must wait
each time, say why, go on afterwards, and stay one case. It stops and starts those services, so run it only while nobody uses the
system. Budget, pause, settings and the reorder level are put back, also when it fails.
Secrets come from infrastructure/.env. Python standard library only. Exit code 1 when a step fails.
"""
import json, os, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = dict(l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))
HITL, LLM, RT, AIW = (f"http://localhost:{p}" for p in (7118, 7119, 7120, 7122))
RILEY, W, ITEM, NJ = "scm-agent-acme-buyer", "/api/v1/workers/buyer", "COLA-ZERO-330-CAN", "DC-NJ"
RUN, started = uuid.uuid4().hex[:8], time.time()


def http(method, url, token=None, body=None, form=False):
    h = {"Idempotency-Key": f"aiw-stop-{RUN}-{uuid.uuid4().hex[:8]}"}
    if token:
        h["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        h["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
        data = urllib.parse.urlencode(body).encode() if form else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method), timeout=30) as r:
            t = r.read()
            return r.status, json.loads(t) if t else {}
    except urllib.error.HTTPError as e:
        t = e.read().decode("utf-8", "replace")
        return e.code, json.loads(t) if t.startswith("{") else {"text": t[:200]}


def token(client, key):
    s, j = http("POST", "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token",
                body={"grant_type": "client_credentials", "client_id": client, "client_secret": ENV[key].strip("'\"")}, form=True)
    if s != 200:
        sys.exit(f"no token for {client}: HTTP {s}")
    return j["access_token"]


def must(what, answer, *codes):
    s, j = answer
    if s not in (codes or (200, 201)):
        raise AssertionError(f"{what}: HTTP {s} {json.dumps(j)[:300]}")
    return j


def say(text):
    print(f" ok  {time.time() - started:4.0f} s  {text}", flush=True)


def services(cmd, *names):
    r = subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), cmd, *names], capture_output=True, text=True, timeout=150,
                       env={**os.environ, "SCM_LLM_PROVIDER_MODE": "SIMULATED"})
    if r.returncode:
        raise AssertionError(f"{cmd} {names}: {(r.stdout + r.stderr)[-300:]}")


if http("GET", LLM + "/actuator/info")[1].get("providerMode") != "SIMULATED":
    sys.exit("llm-gateway is not in SIMULATED mode: this test would cost money")
buyer, gov = token("scm-test-aiworkers-acme-buyer", "SCM_TEST_AIWORKERS_ACME_BUYER_SECRET"), token("scm-test-aiworkers-acme-governor", "SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET")
rtgov, llmgov = token("scm-test-agentrt-acme-governor", "SCM_TEST_AGENTRT_ACME_GOVERNOR_SECRET"), token("scm-test-llm-acme-governor", "SCM_TEST_LLM_ACME_GOVERNOR_SECRET")
hbuyer = token("scm-test-hitl-acme-buyer", "SCM_TEST_HITL_ACME_BUYER_SECRET")

before = must("settings", http("GET", AIW + W, gov))["settings"]
daily = next(a for a in must("budgets", http("GET", LLM + "/api/v1/budgets", llmgov))["agents"] if a["agentClientId"] == RILEY)["day"]["limit"]
if must("Riley", http("GET", RT + "/api/v1/agents/buyer", rtgov))["status"] != "ACTIVE":
    sys.exit("Riley is paused by a person: resume Riley first")
case_id = None


def levels():
    return must("levels", http("GET", AIW + W + "/levels", buyer))["levels"]


if any(x["active"] and x["note"] != "API test" for x in levels()):
    sys.exit("ACME has active reorder levels of its own: this test would give their cases simulated advice")


def level(active):
    """The test's own level, made when it is missing."""
    body = {"reorderPoint": 1000, "targetLevel": 2400, "note": "API test"}
    x = next((x for x in levels() if (x["item"], x["facility"]) == (ITEM, NJ)), None) or must("level", http("POST", AIW + W + "/levels", buyer, {**body, "item": ITEM, "facility": NJ}))
    must("level", http("PUT", f"{AIW}{W}/levels/{x['levelId']}", buyer, {**body, "active": active, "version": x["version"]}))


def look():
    return must("look", http("POST", AIW + W + "/look", buyer))["opened"]


def case():
    return must("case", http("GET", f"{AIW}{W}/cases/{case_id}", buyer))


def until(status, words, seconds=45):
    end = time.time() + seconds
    while True:
        c = case()
        if c["status"] == status and words.lower() in (c.get("waitingFor") or "").lower():
            return c
        if time.time() > end:
            raise AssertionError(f"wanted {status} / '{words}', the case is {c['status']}: {c.get('waitingFor')}")
        time.sleep(1)


def pause(on):
    v = must("Riley", http("GET", RT + "/api/v1/agents/buyer", rtgov))["rowVersion"]
    must("pause", http("POST", RT + "/api/v1/agents/buyer/" + ("pause" if on else "resume"), rtgov, {"reason": "interruption test", "rowVersion": v}))


def budget(value):
    must("budget", http("PUT", f"{LLM}/api/v1/budgets/agents/{RILEY}", llmgov, {"daily": value, "reason": "interruption test"}), 200, 409)


failed, paused, down = None, False, []
try:
    must("settings", http("PUT", AIW + W + "/settings", gov, {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100}))
    level(True)

    down = ["purchase-order"]; services("stop", *down)
    s, j = http("POST", AIW + W + "/look", buyer); assert s == 503 and j["errorCode"] == "SOURCE_UNAVAILABLE", (s, j)
    say("purchase orders stopped: a look says so and guesses nothing")
    services("start", *down); down = ["agent-runtime"]; services("stop", *down)
    opened = look(); assert len(opened) == 1, opened
    case_id = opened[0]
    until("OPEN", "agent-runtime"); say("agent-runtime stopped: the case is kept and says what it waits for")
    services("restart", "ai-workers"); assert look() == [] and case()["status"] == "OPEN"; say("ai-workers restarted: still one case")
    services("start", *down); down = []
    pause(True); paused = True; look()
    until("OPEN", "paused"); say("Riley paused: the case waits")
    budget("0.01"); pause(False); paused = False; look()
    until("OPEN", "budget"); say("budget used up: the case waits")
    budget(daily); look()
    c = until("WAITING_DECISION", "approval inbox"); say("budget back, Look now: Riley advises")
    down = ["approval-inbox", "inventory"]; services("stop", *down)
    s, j = http("POST", AIW + W + "/look", buyer); assert s == 503, (s, j)
    time.sleep(12); c = case(); assert c["status"] == "WAITING_DECISION", c["status"]
    say("inventory and the inbox stopped: the decision still waits (" + (c.get("waitingFor") or "") + ")")
    services("start", *down); down = []
    p = c["attemptList"][0]["proposals"][0]
    h = must("request", http("GET", f"{HITL}/api/v1/requests/{p['approvalId']}", hbuyer))
    assert h["status"] == "PENDING", h["status"]
    must("reject", http("POST", f"{HITL}/api/v1/requests/{p['approvalId']}/reject", hbuyer, {"actionHash": h["actionHash"], "justification": "End of the interruption test"}))
    end = time.time() + 75
    while (c := case())["status"] != "CLOSED" and time.time() < end:
        time.sleep(1)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "ADVICE_REJECTED", (c["status"], c.get("waitingFor"))
    assert look() == [], "a second case"
    say(f"decided afterwards: closed, one case, {len(c['attemptList'])} runs")
except Exception as e:
    failed = e
    print(f"FAIL {time.time() - started:4.0f} s  {type(e).__name__}: {e}")


def undo(what, f):
    global failed
    try:
        f()
        say(what)
    except Exception as e:
        failed = failed or e
        print(f"FAIL {what}: {e}")


if down:
    undo("started again: " + ", ".join(down), lambda: services("start", *down))
if paused:
    undo("Riley resumed", lambda: pause(False))
undo(f"Riley's daily budget is {daily} again", lambda: budget(daily))
undo("the settings are back", lambda: must("settings", http("PUT", AIW + W + "/settings", gov, {k: before[k] for k in ("automatic", "minUnits", "dailyTaskLimit")})))
undo("the test's reorder level is off", lambda: level(False))
print("\nFAILED" if failed else "\nall passed")
sys.exit(1 if failed else 0)
