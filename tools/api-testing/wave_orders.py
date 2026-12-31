"""Test orders that wait to be picked at DC-CHI, and their clean-up. Used by the tests of waves and of Quinn.

Each order is one can of COLA-330-CAN with service level EXPRESS (priority 10): the simulated Quinn takes only urgent orders when there
are any, so a test never touches somebody else's order. Clean-up: what still waits is cancelled, what is with the pickers is reported
short, then the sales order is cancelled.

    python3 tools/api-testing/wave_orders.py check              is it safe to run the simulated Quinn now? (no urgent order of somebody else waits)
    python3 tools/api-testing/wave_orders.py clean <prefix>     cancels every order whose number starts with this test prefix

Secrets come from infrastructure/.env. Python standard library only.
"""
import json, os, re, sys, time, urllib.error, urllib.parse, urllib.request, uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = dict(l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))
OM, WO = "http://localhost:7114/api/v1", "http://localhost:7115/api/v1"
KEYCLOAK = "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token"


def http(method, url, token=None, body=None, form=False, key=None, timeout=60, version=None):
    h = {"Idempotency-Key": key or "wave-test-" + uuid.uuid4().hex, "Accept": "application/json, text/event-stream"}
    if version is not None:
        h["If-Match"] = f'"{version}"'
    if token:
        h["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        h["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
        data = urllib.parse.urlencode(body).encode() if form else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method), timeout=timeout) as r:
            t = r.read()
            return r.status, json.loads(t) if t else {}
    except urllib.error.HTTPError as e:
        t = e.read().decode("utf-8", "replace")
        return e.code, json.loads(t) if t.startswith("{") else {"text": t[:200]}


def token(client, key=None):
    key = key or "SCM_" + client[4:].upper().replace("-", "_") + "_SECRET"
    s, j = http("POST", KEYCLOAK, body={"grant_type": "client_credentials", "client_id": client, "client_secret": ENV[key].strip("'\"")}, form=True)
    if s != 200:
        raise SystemExit(f"no token for {client}: HTTP {s}")
    return j["access_token"]


def must(what, answer, *codes):
    s, j = answer
    if s not in (codes or (200, 201)):
        raise AssertionError(f"{what}: HTTP {s} {json.dumps(j)[:300]}")
    return j


def wait(what, check, seconds=45):
    end = time.time() + seconds
    while True:
        v = check()
        if v:
            return v
        if time.time() > end:
            raise AssertionError("not reached: " + what)
        time.sleep(1)


class WaveOrders:
    def __init__(self, prefix, level="EXPRESS"):
        self.prefix, self.level, self.numbers = prefix, level, {}          # sales order -> outbound order
        self.sign_in()

    def sign_in(self):
        """Tokens last five minutes: a long test signs in again."""
        self.orders, self.supervisor, self.associate = token("scm-test-om-acme-orders"), token("scm-test-wo-acme-supervisor"), token("scm-test-wo-acme-associate")

    def sales(self, n):
        return must(n, http("GET", f"{OM}/orders/{n}", self.orders))

    def outbound(self, number):
        return must(number, http("GET", f"{WO}/outbound-orders/{number}", self.supervisor))

    def make(self, count):
        """Orders that wait at the warehouse; returns their outbound numbers."""
        new = []
        for _ in range(count):
            n = f"{self.prefix}-{len(self.numbers) + 1:02d}"
            must("order", http("POST", OM + "/orders", self.orders, {
                "orderNumber": n, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
                "shipTo": {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"},
                "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-CHI", "serviceLevel": self.level}],
                "lines": [{"lineNumber": 1, "itemCode": "COLA-330-CAN", "quantity": 1, "uomCode": "EA", "unitPrice": 0.60}]}))
            self.numbers[n] = None
            must("place", http("POST", f"{OM}/orders/{n}/place", self.orders))
            new.append(n)
        for n in new:
            wait(n + " has its stock", lambda: self.sales(n)["status"] == "ALLOCATED")
            must("release", http("POST", f"{OM}/orders/{n}/release", self.orders, {}))
        wait("the orders at the warehouse", lambda: self.arrived(new))
        return [self.numbers[n] for n in new]

    def arrived(self, new):
        for o in must("waiting", http("GET", WO + "/waves/candidates?facility=DC-CHI", self.supervisor))["orders"]:
            if o["orderNumber"] in self.numbers:
                self.numbers[o["orderNumber"]] = o["outboundNumber"]
        return all(self.numbers[n] for n in new)

    def find(self):
        """The orders of this prefix that are there already, e.g. those a newman run made."""
        for o in must("orders", http("GET", f"{OM}/orders?q={self.prefix}&size=100", self.orders))["content"]:
            if o["orderNumber"].startswith(self.prefix):
                self.numbers.setdefault(o["orderNumber"], None)
        for n in self.numbers:
            for o in must("outbound", http("GET", f"{WO}/outbound-orders?q={n}", self.supervisor))["content"]:
                if o["orderNumber"] == n:
                    self.numbers[n] = o["outboundNumber"]
        return self

    def clean(self):
        """Every order of this test ends CANCELLED, whatever happened to it."""
        self.sign_in()
        self.arrived([])
        mine = set(filter(None, self.numbers.values()))
        for state in ("PLANNED", "RELEASING"):
            for w in must("waves", http("GET", f"{WO}/waves?facility=DC-CHI&status={state}&size=50", self.supervisor))["content"]:
                members = {x["outboundNumber"] for x in must("wave", http("GET", f"{WO}/waves/{w['waveNumber']}", self.supervisor))["orders"]}
                if members <= mine:
                    must("cancel the wave", http("POST", f"{WO}/waves/{w['waveNumber']}/cancel", self.supervisor, {"comment": "end of a test"}))
        for ob in filter(None, self.numbers.values()):
            o = self.outbound(ob)
            if o["status"] == "RECEIVED":
                must("cancel at the warehouse", http("POST", f"{WO}/outbound-orders/{ob}/cancel", self.supervisor, {"reasonCode": "OTHER", "comment": "end of a test"}))
            for work in [w for run in o["pickRuns"] for w in run["work"]] if o["status"] in ("RELEASED", "PICKING") else ():
                url = f"{WO}/pick-work/{work['workNumber']}"
                if work["status"] == "OPEN":
                    must("claim", http("POST", url + "/claim", self.associate, {}))
                for line in must("work", http("GET", url, self.associate))["pickLines"]:
                    must("short", http("POST", url + "/short", self.associate, {"pickLineId": line["id"], "reasonCode": "OTHER", "comment": "end of a test"}))
        for n, ob in self.numbers.items():
            if ob:
                wait(n + " came back from the warehouse", lambda: self.sales(n)["status"] in ("BACKORDERED", "CANCELLED"))
            if self.sales(n)["status"] != "CANCELLED":
                must("cancel " + n, http("POST", f"{OM}/orders/{n}/cancel", self.orders, {"reasonCode": "CUSTOMER_REQUEST", "comment": "end of a test"}))


def strangers():
    """Orders the simulated Quinn would take although no test made them: urgent, or due within 24 hours."""
    soon = time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(time.time() + 86400))
    rows = must("waiting", http("GET", WO + "/waves/candidates?facility=DC-CHI", token("scm-test-wo-acme-supervisor")))["orders"]
    return [o["orderNumber"] for o in rows if not o["blocked"] and (o["priority"] < 50 or (o["shipBy"] or "9999") <= soon)]


if __name__ == "__main__":
    if sys.argv[1:] == ["check"]:
        if found := strangers():
            sys.exit("urgent orders wait at DC-CHI that no test made, so Quinn's test does not start: " + ", ".join(found))
    elif len(sys.argv) == 3 and sys.argv[1] == "clean" and re.fullmatch(r"SO-[A-Z]{3}-[0-9A-Z]{6,}", sys.argv[2]):
        w = WaveOrders(sys.argv[2]).find()
        w.clean()
        print(f"{len(w.numbers)} test orders of {w.prefix} are cancelled")
    else:
        sys.exit(__doc__)
