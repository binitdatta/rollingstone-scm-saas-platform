#!/usr/bin/env python3
"""Waves when several things happen at once, with the real services.

    python3 tools/api-testing/test-waves-together.py          (about a minute)

 1. six people plan a wave with the same orders in the same second: one gets it, the others are told so
 2. one wave is released by four people at once: every order goes to picking exactly once
 3. the same request arrives four times at once (a double click, a retry): one wave
 4. inventory stops during a release: the wave keeps what was done and goes on when the request comes again
It stops and starts inventory, so run it only while nobody uses the system. Every order is the test's own and is cancelled at the end.
Python standard library only. Exit code 1 when something is wrong.
"""
import os, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from wave_orders import ROOT, WO, WaveOrders, http, must

started, down, failed = time.time(), False, None


def say(text):
    print(f" ok  {time.time() - started:4.0f} s  {text}", flush=True)


def service(cmd):
    r = subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), cmd, "inventory"], capture_output=True, text=True, timeout=200)
    assert r.returncode == 0, (r.stdout + r.stderr)[-300:]


o = WaveOrders("SO-TGR-" + time.strftime("%m%d%H%M%S"))


def wave(number):
    return must(number, http("GET", f"{WO}/waves/{number}", o.supervisor))


def plan(numbers, key=None, path="/waves"):
    return http("POST", WO + path, o.supervisor, {"facilityCode": "DC-CHI", "outboundNumbers": numbers, "comment": "test"}, key=key)


def together(n, f):
    with ThreadPoolExecutor(n) as pool:
        return list(pool.map(lambda _: f(), range(n)))


def codes(answers):
    return [(s, j.get("errorCode"), j.get("detail")) for s, j in answers]


try:
    obs = o.make(5)
    say("5 orders wait at DC-CHI")
    a = together(6, lambda: plan(obs[:3]))
    won = [j for s, j in a if s == 201]
    assert len(won) == 1 and all(s in (201, 409) for s, _ in a), codes(a)
    say("six plan the same orders at once: one wave, five told " + "/".join(sorted({j["errorCode"] for s, j in a if s != 201})))
    n = won[0]["waveNumber"]
    a = together(4, lambda: http("POST", f"{WO}/waves/{n}/release", o.supervisor, {"comment": "test"}))
    assert all(s in (200, 409) for s, _ in a) and any(s == 200 for s, _ in a), codes(a)
    w = wave(n)
    assert w["status"] == "RELEASED" and w["orderCounts"]["RELEASED"] == 3, (w["status"], w["orderCounts"], [x["refusal"] for x in w["orders"]])
    assert all(len(o.outbound(x)["pickRuns"]) == 1 for x in obs[:3])
    say(f"four release it at once {[s for s, _ in a]}: 3 orders, one pick run each")
    a = together(4, lambda: plan(obs[3:], "wave-together-" + n, "/waves/release"))
    good = [j for s, j in a if s == 200]
    assert good and len({j["waveNumber"] for j in good}) == 1 and all(s in (200, 409) for s, _ in a), codes(a)
    assert all(len(o.outbound(x)["pickRuns"]) == 1 for x in obs[3:])
    say(f"the same request four times at once {[s for s, _ in a]}: one wave, one pick run each")

    obs = o.make(2)
    down = True
    service("stop")
    key = "wave-stop-" + n
    s, j = plan(obs, key, "/waves/release")
    assert s == 503, (s, j)
    row = next(x for x in must("waves", http("GET", WO + "/waves?facility=DC-CHI&size=5", o.supervisor))["content"] if x["status"] == "RELEASING")
    assert row["orderCounts"]["PLANNED"] == 2, row
    say(f"inventory stopped ({j.get('errorCode')}): the wave stays {row['status']} with its 2 orders")
    service("start")
    down = False
    o.sign_in()
    j = must("the same request again", plan(obs, key, "/waves/release"))
    assert j["waveNumber"] == row["waveNumber"] and j["status"] == "RELEASED" and j["orderCounts"]["RELEASED"] == 2, (j["status"], j["orderCounts"])
    say("inventory back, the same request again: the same wave, now released")
except Exception as e:
    failed = e
    print(f"FAIL {time.time() - started:4.0f} s  {type(e).__name__}: {e}")
try:
    if down:
        service("start")
        say("inventory started again")
    o.clean()
    say(f"the {len(o.numbers)} test orders are cancelled")
except Exception as e:
    failed = failed or e
    print(f"FAIL clean-up {type(e).__name__}: {e}")
print("\nFAILED" if failed else "\nall passed")
sys.exit(1 if failed else 0)
