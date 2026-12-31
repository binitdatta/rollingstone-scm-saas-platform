#!/usr/bin/env python3
"""The system under pressure and with parts failing.

    python3 tools/api-testing/test-load-and-failure.py          (about three minutes)

 1. twenty customers order the same scarce item at the same moment: nothing may be promised twice
 2. thirty seconds of 24 people reading in all business services at once: no errors, and how long an answer takes
 3. inventory is down while an order is placed, order management is killed without warning, Kafka is stopped: when they are back,
    every order must have its stock exactly once and audit must have every order

It stops and starts inventory, order management and Kafka (the scm-kafka container), so run it only while nobody uses the system.
MySQL and Keycloak are not touched. Its orders are cancelled at the end. Secrets come from infrastructure/.env. Standard library only.
Exit code 1 when a check fails.
"""
import json, os, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, uuid
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = dict(l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))
OM, INV, AUDIT = "http://localhost:7114/api/v1", "http://localhost:7111/api/v1", "http://localhost:7102/api/v1"
RUN, SCARCE, PLENTY, DC = time.strftime("%H%M%S"), "POWERBANK-10K", "COLA-330-CAN", "DC-CHI"
started, failed, made = time.time(), [], []


def http(method, url, token=None, body=None):
    h = {"Idempotency-Key": uuid.uuid4().hex, "Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None, headers=h, method=method), timeout=30) as r:
            t = r.read()
            return r.status, json.loads(t) if t else {}
    except urllib.error.HTTPError as e:
        t = e.read().decode("utf-8", "replace")
        return e.code, json.loads(t) if t.startswith("{") else {"text": t[:200]}
    except OSError as e:
        return 0, {"text": str(e)}


def token(who):
    data = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": "scm-test-" + who,
                                   "client_secret": ENV["SCM_TEST_" + who.upper().replace("-", "_") + "_SECRET"].strip("'\"")}).encode()
    with urllib.request.urlopen("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", data) as r:
        return json.load(r)["access_token"]


def check(ok, text):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - started:4.0f} s  {text}", flush=True)
    if not ok:
        failed.append(text)


def service(cmd, *names):
    r = subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), cmd, *names], capture_output=True, text=True, timeout=200)
    if r.returncode:
        raise RuntimeError(f"{cmd} {names}: {(r.stdout + r.stderr)[-300:]}")


om, inv = token("om-acme-orders"), token("inventory-acme-viewer")


def free(item):
    s, j = http("GET", f"{INV}/availability/by-facility?item={item}&owner=ACME-US", inv)
    if s != 200:
        raise RuntimeError(f"availability: {s} {j}")
    return next((f["allocatable"] for f in j["facilities"] if f["facilityCode"] == DC), 0)


def draft(n, item, quantity):
    s, j = http("POST", OM + "/orders", om, {
        "orderNumber": n, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
        "shipTo": {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"},
        "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": DC}],
        "lines": [{"lineNumber": 1, "itemCode": item, "quantity": quantity, "uomCode": "EA", "unitPrice": 2}]})
    if s not in (200, 201):
        raise RuntimeError(f"order {n}: {s} {j}")
    made.append(n)


def place(n):
    return http("POST", f"{OM}/orders/{n}/place", om)


def order(n):
    return http("GET", f"{OM}/orders/{n}", om)[1]


def settled(numbers, seconds):
    """Waits until inventory has answered for every order."""
    end = time.time() + seconds
    while True:
        found = {n: order(n) for n in numbers}
        if all(o.get("status") in ("ALLOCATED", "BACKORDERED", "PARTIALLY_ALLOCATED") for o in found.values()):
            return found
        if time.time() > end:
            raise RuntimeError("not settled: " + str({n: o.get("status") for n, o in found.items() if o.get("status") not in ("ALLOCATED", "BACKORDERED")}))
        time.sleep(1)


def reserved(o):
    return sum(l["allocatedQty"] or 0 for l in o["lines"])


def scarce():
    before = free(SCARCE)
    numbers = [f"SO-LOAD-{RUN}-{i:02}" for i in range(20)]
    with ThreadPoolExecutor(20) as pool:
        list(pool.map(lambda n: draft(n, SCARCE, 1), numbers))
        answers = list(pool.map(place, numbers))
    check(all(s == 200 for s, _ in answers), f"20 orders for {before:g} pieces of {SCARCE} placed at the same moment")
    got = sum(reserved(o) for o in settled(numbers, 60).values())
    check(got == min(before, 20) and free(SCARCE) == before - got, f"promised {got:g} of {before:g}, the others wait for stock")
    return before


def reading():
    lists = [(7103, "ref-acme-viewer", "currencies"), (7105, "item-acme-viewer", "items"), (7106, "supplier-acme-viewer", "suppliers"), (7107, "warehouse-acme-viewer", "warehouses"),
             (7108, "customer-acme-viewer", "customers"), (7109, "carrier-acme-viewer", "carriers"), (7110, "store-acme-viewer", "stores"), (7111, "inventory-acme-viewer", "stock-balances"),
             (7112, "po-acme-viewer", "purchase-orders"), (7113, "inb-acme-viewer", "receipts"), (7114, "om-acme-viewer", "orders"), (7115, "wo-acme-viewer", "outbound-orders"),
             (7116, "ship-acme-viewer", "shipments"), (7118, "hitl-acme-viewer", "requests"), (7120, "agentrt-acme-viewer", "runs")]
    jobs = [(p, token(w), f"http://localhost:{p}/api/v1/{path}?size=25") for p, w, path in lists]
    times, bad, end = {}, {}, time.time() + 30

    def person(i):
        k = i
        while time.time() < end:
            p, t, url = jobs[k % len(jobs)]
            k += 1
            t0 = time.monotonic()
            s, j = http("GET", url, t)
            if s == 200:
                times.setdefault(p, []).append((time.monotonic() - t0) * 1000)
            else:
                bad[p, s] = bad.get((p, s), 0) + 1
    with ThreadPoolExecutor(24) as pool:
        list(pool.map(person, range(24)))
    every = sorted(x for v in times.values() for x in v)
    slow = max(times, key=lambda p: sorted(times[p])[int(len(times[p]) * .95)])
    p95 = every[int(len(every) * .95)]
    check(not bad, f"{len(every)} answers in 30 seconds, errors: {bad or 'none'}")
    check(p95 < 1000, f"half within {every[len(every) // 2]:.0f} ms, 95 of 100 within {p95:.0f} ms; slowest service {slow}: {sorted(times[slow])[int(len(times[slow]) * .95)]:.0f} ms")


def failing():
    before = free(PLENTY)
    a, b, c = (f"SO-FAIL-{RUN}-{x}" for x in "ABC")
    for n in (a, b, c):
        draft(n, PLENTY, 24)
    service("stop", "inventory")
    s, _ = place(a)
    time.sleep(4)
    check(s == 200 and order(a)["status"] not in ("ALLOCATED", "BACKORDERED"), f"inventory is down: the order is taken and waits ({order(a)['status']})")
    place(b)
    pid = open(os.path.join(ROOT, "logs", "order-management.pid")).read().strip()
    subprocess.run(["kill", "-9", pid], check=True)
    check(http("GET", OM + "/orders/" + a, om)[0] == 0, "order management is killed without warning, two orders are waiting")
    service("start", "inventory", "order-management")
    subprocess.run(["docker", "stop", "scm-kafka"], capture_output=True, check=True, timeout=60)
    s, _ = place(c)
    check(s == 200, "both are back and Kafka is stopped: an order can still be placed")
    found = settled([a, b, c], 120)
    check(all(reserved(o) == 24 for o in found.values()), "all three orders have their stock")
    check(free(PLENTY) == before - 72, f"reserved exactly once: {before:g} free before, {free(PLENTY):g} now")
    subprocess.run(["docker", "start", "scm-kafka"], capture_output=True, check=True, timeout=60)
    auditor, end = token("acme-auditor"), time.time() + 150
    missing = {a, b, c}
    while missing and time.time() < end:
        for n in list(missing):
            s, j = http("GET", f"{AUDIT}/audit-events?resourceId={n}&size=20", auditor)
            if s == 200 and any("lace" in (e.get("eventType") or e.get("action") or "") for e in j.get("content", [])):
                missing.discard(n)
            elif s not in (200,):
                raise RuntimeError(f"audit: {s} {j}")
        time.sleep(3)
    check(not missing, f"Kafka is back: audit has the placing of all three orders{', missing ' + str(missing) if missing else ''}")


stock = None
try:
    stock = scarce()
    reading()
    failing()
except Exception as e:
    check(False, f"{type(e).__name__}: {e}")
finally:
    subprocess.run(["docker", "start", "scm-kafka"], capture_output=True)
    service("start", "inventory", "order-management")
    left = [n for n in made if http("POST", f"{OM}/orders/{n}/cancel", om, {"reasonCode": "CUSTOMER_REQUEST", "comment": "End of the load and failure test"})[0] != 200]
    check(not left, f"{len(made) - len(left)} test orders cancelled{', not ' + str(left) if left else ''}")
    if stock is not None:
        end = time.time() + 40
        while free(SCARCE) != stock and time.time() < end:
            time.sleep(1)
        check(free(SCARCE) == stock, f"{stock:g} pieces of {SCARCE} are free again")
print("\nFAILED" if failed else "\nall passed")
sys.exit(1 if failed else 0)
