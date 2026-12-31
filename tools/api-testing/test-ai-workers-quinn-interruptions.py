#!/usr/bin/env python3
"""Quinn's case survives interruptions, with the real services and the simulated Claude (no cost).

    python3 tools/api-testing/test-ai-workers-quinn-interruptions.py          (about three minutes)

One urgent order at DC-CHI, one case, and then one after the other: warehouse-outbound stopped, agent-runtime stopped, ai-workers itself
restarted, Quinn paused, Quinn's budget used up, the inbox stopped while a decision waits, and inventory stopped while the approved wave is
released. The case must wait each time, say why, go on afterwards, stay one case and make one wave. It stops and starts those services, so
run it only while nobody uses the system. Budget, pause and settings are put back and the order is cancelled, also when it fails.
Secrets come from infrastructure/.env. Python standard library only. Exit code 1 when a step fails.
"""
import os, subprocess, sys, time
from wave_orders import ROOT, WO, WaveOrders, http, must, strangers, token

HITL, LLM, RT, AIW = (f"http://localhost:{p}" for p in (7118, 7119, 7120, 7122))
QUINN, W = "scm-agent-acme-wave-planner", "/api/v1/workers/wave-planner"
started, case_id, tokens = time.time(), None, {}


def t(client):
    """A token that is still good: they last five minutes."""
    if client not in tokens or time.time() - tokens[client][1] > 200:
        tokens[client] = (token("scm-test-" + client), time.time())
    return tokens[client][0]


def say(text):
    print(f" ok  {time.time() - started:4.0f} s  {text}", flush=True)


def services(cmd, *names):
    r = subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), cmd, *names], capture_output=True, text=True, timeout=200,
                       env={**os.environ, "SCM_LLM_PROVIDER_MODE": "SIMULATED"})
    if r.returncode:
        raise AssertionError(f"{cmd} {names}: {(r.stdout + r.stderr)[-300:]}")


def sup(method, path, body=None):
    return http(method, AIW + W + path, t("aiworkers-acme-supervisor"), body)


def look():
    return must("look", sup("POST", "/look"))["opened"]


def case():
    return must("case", sup("GET", f"/cases/{case_id}"))


def until(status, words, seconds=60):
    end = time.time() + seconds
    while True:
        c = case()
        if c["status"] == status and words.lower() in (c.get("waitingFor") or "").lower():
            return c
        if time.time() > end:
            raise AssertionError(f"wanted {status} / '{words}', the case is {c['status']}: {c.get('waitingFor')}")
        time.sleep(1)


def pause(on):
    gov = t("agentrt-acme-governor")
    v = must("Quinn", http("GET", RT + "/api/v1/agents/wave-planner", gov))["rowVersion"]
    must("pause", http("POST", RT + "/api/v1/agents/wave-planner/" + ("pause" if on else "resume"), gov, {"reason": "interruption test", "rowVersion": v}))


def budget(value):
    must("budget", http("PUT", f"{LLM}/api/v1/budgets/agents/{QUINN}", t("llm-acme-governor"), {"daily": value, "reason": "interruption test"}), 200, 409)


def settings(values):
    must("settings", http("PUT", AIW + W + "/settings", t("aiworkers-acme-governor"), values))


if http("GET", LLM + "/actuator/info")[1].get("providerMode") != "SIMULATED":
    sys.exit("llm-gateway is not in SIMULATED mode: this test would cost money")
if must("cases", sup("GET", "/cases?status=ALL_OPEN"))["totalElements"]:
    sys.exit("Quinn has open cases: this test would give them simulated advice")
if others := strangers():
    sys.exit("urgent orders wait at DC-CHI that no test made: " + ", ".join(others))
if must("Quinn", http("GET", RT + "/api/v1/agents/wave-planner", t("agentrt-acme-governor")))["status"] != "ACTIVE":
    sys.exit("Quinn is paused by a person: resume Quinn first")
before = must("settings", http("GET", AIW + W, t("aiworkers-acme-governor")))["settings"]
daily = next(a for a in must("budgets", http("GET", LLM + "/api/v1/budgets", t("llm-acme-governor")))["agents"] if a["agentClientId"] == QUINN)["day"]["limit"]

failed, paused, down = None, False, []
o = WaveOrders("SO-QST-" + time.strftime("%m%d%H%M%S"))
try:
    settings({"automatic": False, "minUnits": 1, "dailyTaskLimit": 100})
    ob = o.make(1)[0]

    down = ["warehouse-outbound"]; services("stop", *down)
    s, j = sup("POST", "/look"); assert s == 503 and j["errorCode"] == "SOURCE_UNAVAILABLE", (s, j)
    say("the warehouse stopped: a look says so and guesses nothing")
    services("start", *down); down = ["agent-runtime"]; services("stop", *down)
    opened = look(); assert len(opened) == 1, opened
    case_id = opened[0]
    until("OPEN", "agent-runtime"); say("agent-runtime stopped: the case is kept and says what it waits for")
    services("restart", "ai-workers"); assert look() == [] and case()["status"] == "OPEN"; say("ai-workers restarted: still one case")
    services("start", *down); down = []
    pause(True); paused = True; look()
    until("OPEN", "paused"); say("Quinn paused: the case waits")
    budget("0.01"); pause(False); paused = False; look()
    until("OPEN", "budget"); say("budget used up: the case waits")
    budget(daily); look()
    c = until("WAITING_DECISION", "approval inbox", 90); say("budget back, Look now: Quinn advises")
    down = ["approval-inbox"]; services("stop", *down)
    time.sleep(12); c = case(); assert c["status"] == "WAITING_DECISION", c["status"]
    say("the inbox stopped: the decision still waits (" + (c.get("waitingFor") or "") + ")")
    services("start", *down)

    url = f"{HITL}/api/v1/requests/{c['attemptList'][0]['proposals'][0]['approvalId']}"
    h = must("request", http("GET", url, t("hitl-acme-manager")))
    assert h["status"] == "PENDING" and [x["order"] for x in h["payload"]["orders"]] == [ob], (h["status"], h["payload"]["orders"])     # never somebody else's order
    down = ["inventory"]; services("stop", *down)
    s, j = http("POST", url + "/approve", t("hitl-acme-manager"), {"actionHash": h["actionHash"], "justification": "Interruption test"})
    h = must("request", http("GET", url, t("hitl-acme-manager")))
    o.sign_in()
    waves = [w for w in must("waves", http("GET", WO + "/waves?facility=DC-CHI&status=RELEASING&size=50", o.supervisor))["content"]]
    say(f"approved while inventory is stopped: HTTP {s}, the request is {h['status']}, waves half way: {len(waves)}")
    assert o.outbound(ob)["status"] == "RECEIVED" and case()["status"] != "CLOSED"
    services("start", *down); down = []
    if h["status"] == "EXECUTION_FAILED":
        h = must("carry out again", http("POST", url + "/retry", t("hitl-acme-manager"), {}))
    end = time.time() + 120
    while (c := case())["status"] != "CLOSED" and time.time() < end:
        time.sleep(1)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "WAVE_RELEASED", (c["status"], c.get("waitingFor"), h["status"])
    x = o.outbound(ob)
    assert x["status"] == "RELEASED" and len(x["pickRuns"]) == 1, (x["status"], len(x["pickRuns"]))
    assert look() == [], "a second case"
    say(f"inventory back: one wave, one pick run, the case is closed after {len(c['attemptList'])} runs ({c['result']['text']})")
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
    undo("Quinn resumed", lambda: pause(False))
undo(f"Quinn's daily budget is {daily} again", lambda: budget(daily))
undo("the settings are back", lambda: settings({k: before[k] for k in ("automatic", "minUnits", "dailyTaskLimit")}))
undo("the test's order is cancelled", o.clean)
print("\nFAILED" if failed else "\nall passed")
sys.exit(1 if failed else 0)
