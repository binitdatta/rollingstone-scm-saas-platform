#!/usr/bin/env python3
"""A whole case in a real Chrome, by clicks only, as two people: find a count difference, let Kai judge it, reject the
advice in the approval inbox, see the case close, sign out. Also: every page of ai-workers on a wide and a narrow screen,
with no blocked script or style, and sign-out from a page whose session has ended.

    uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers.py [--shots <folder>]

Works in the test facility DC-NJ and finishes its count, no stock changes. Refuses to run while llm-gateway is LIVE.
Needs Google Chrome. Secrets come from infrastructure/.env. Exit code 1 when a step fails.
"""
import argparse, asyncio, base64, json, os, shutil, subprocess, sys, tempfile, time, urllib.parse, urllib.request, uuid
import websockets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = {k: v.strip("'\"") for k, v in (l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))}
ap = argparse.ArgumentParser()
ap.add_argument("--shots", help="folder for screenshots")
args = ap.parse_args()
B, INV, PORT = "http://localhost:7122", "http://localhost:7111/api/v1", 19422
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"


def http(method, url, token=None, body=None, form=False):
    h = {"Idempotency-Key": "aiw-chrome-" + uuid.uuid4().hex, "Content-Type": "application/x-www-form-urlencoded" if form else "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    data = (urllib.parse.urlencode(body) if form else json.dumps(body)).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method), timeout=30) as r:
        t = r.read()
        return json.loads(t) if t else {}


def token(client, key):
    return http("POST", "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token",
                body={"grant_type": "client_credentials", "client_id": client, "client_secret": ENV[key]}, form=True)["access_token"]


def say(t):
    print(" ok ", t, flush=True)


async def main(plan, task, assoc):
    prof = tempfile.mkdtemp()
    ch = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={PORT}", f"--user-data-dir={prof}", "--no-first-run", "--window-size=1440,1100", "about:blank"],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(80):
            try:
                t = [x for x in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json").read()) if x["type"] == "page"][0]
                break
            except Exception:
                await asyncio.sleep(.25)
        async with websockets.connect(t["webSocketDebuggerUrl"], max_size=None) as ws:
            n, console = 0, []

            async def cmd(m, **p):
                nonlocal n
                n += 1
                me = n
                await ws.send(json.dumps({"id": me, "method": m, "params": p}))
                while True:
                    r = json.loads(await asyncio.wait_for(ws.recv(), 30))
                    if r.get("method") == "Log.entryAdded" and r["params"]["entry"]["level"] == "error":
                        console.append(r["params"]["entry"]["text"][:200])
                    if r.get("method") == "Runtime.exceptionThrown":
                        console.append("script error: " + r["params"]["exceptionDetails"]["text"])
                    if r.get("id") == me:
                        return r.get("result", r)

            async def js(e):
                return (await cmd("Runtime.evaluate", expression=e, returnByValue=True)).get("result", {}).get("value")

            async def until(e, what, seconds=20):
                end = time.time() + seconds
                while time.time() < end:
                    try:
                        if await js("document.readyState=='complete' && !!(" + e + ")"):
                            return
                    except Exception:
                        pass
                    await asyncio.sleep(.25)
                raise AssertionError(f"{what}: not reached at {await js('location.href')} | {(await js('document.body.innerText') or '')[:300]} | {console[-3:]}")

            async def go(url):
                await js("window.__old=1")
                await cmd("Page.navigate", url=url)
                await until("!window.__old", url)

            async def click(text, scope="document"):
                hit = await js(f"(()=>{{const e=[...{scope}.querySelectorAll('a,button')].find(x=>x.innerText.trim()=={json.dumps(text)} && x.offsetParent);if(!e)return 0;window.__old=1;e.removeAttribute('target');e.click();return 1}})()")
                assert hit, f"no visible '{text}' at {await js('location.href')}"

            async def sign_in(user, base=B):
                port = base.rsplit(":", 1)[1]
                await go(base + "/oauth2/authorization/keycloak")
                await until(f"document.getElementById('kc-form-login') || (location.port=='{port}' && location.pathname.startsWith('/ui'))", "sign-in form")
                if await js("!!document.getElementById('kc-form-login')"):
                    await js(f"document.getElementById('username').value={json.dumps(user)};document.getElementById('password').value={json.dumps(ENV['SCM_DEMO_USER_PASSWORD'])};document.getElementById('kc-form-login').submit()")
                await until(f"location.port=='{port}' && location.pathname.startsWith('/ui')", f"signed in as {user}")

            async def shot(name):
                if args.shots:
                    os.makedirs(args.shots, exist_ok=True)
                    h = await js("document.documentElement.scrollHeight")
                    w = await js("innerWidth")
                    data = (await cmd("Page.captureScreenshot", format="png", captureBeyondViewport=True, clip={"x": 0, "y": 0, "width": w, "height": min(h, 3000), "scale": 1}))["data"]
                    open(os.path.join(args.shots, name + ".png"), "wb").write(base64.b64decode(data))

            for d in ("Page", "Runtime", "Log", "Network"):
                await cmd(d + ".enable")

            await sign_in("acme.controller")
            await go(B + "/ui/dashboard")
            await click("Look now")
            await until("!window.__old && /new case/.test(document.body.innerText)", "the look's answer")
            await go(B + "/ui/cases?q=" + plan)
            href = await js("(document.querySelector('a[href^=\"/ui/cases/\"]')||{}).href")
            assert href, "the new case is not listed"
            say("Look now: the case is listed")
            await go(href)
            await until("/Decide in the approval inbox/.test(document.body.innerText)", "Kai's advice (the page renews itself)", 45)
            await shot("case-waiting")
            say("the case page renews itself until Kai's advice is there")
            await click("Decide in the approval inbox")
            await until("location.port=='7118'", "the approval inbox")
            if not await js("location.pathname.startsWith('/ui/requests/')"):
                raise AssertionError("the button did not lead to the request but to " + await js("location.href"))
            await shot("inbox-request")
            say("the button leads to the request, without a second sign-in")
            ok = await js("""(()=>{const f=[...document.querySelectorAll('form')].find(x=>/\\/reject$/.test(x.action));if(!f)return 'no reject form';
                const t=f.querySelector('textarea,input[name=justification]');t.value='Checked on the shelf, end of the browser test';window.__old=1;f.requestSubmit();return ''})()""")
            assert not ok, ok
            await until("!window.__old && /rejected/i.test(document.body.innerText)", "rejected in the inbox")
            await go(href)
            for _ in range(60):
                if await js("/rejected the advice/.test(document.body.innerText)"):
                    break
                await asyncio.sleep(1)
                await go(href)
            await until("/rejected the advice/.test(document.body.innerText) && /Closed/i.test(document.body.innerText)", "the case is closed")
            await shot("case-closed")
            say("rejected in the inbox: the case is closed with the reason")

            await click("Kai's run, step by step") if await js("[...document.querySelectorAll('a')].some(x=>x.innerText.trim()==\"Kai's run, step by step\")") else None
            for path, name in (("/ui/dashboard", "dashboard"), ("/ui/cases", "cases"), (href[len(B):], "case"), ("/ui/watch", "watch"), ("/ui/guide", "guide"), ("/ui/me", "me"), ("/", "home")):
                for width in (1440, 390):
                    await cmd("Emulation.setDeviceMetricsOverride", width=width, height=1000, deviceScaleFactor=1, mobile=False)
                    await go(B + path)
                    over = await js("document.documentElement.scrollWidth - innerWidth")
                    assert over <= 1, f"{path} at {width}px is {over}px too wide"
                    await shot(f"{name}-{width}")
            await cmd("Emulation.clearDeviceMetricsOverride")
            assert not console, "browser errors: " + " | ".join(sorted(set(console)))
            say("every page fits a wide and a narrow screen, no browser errors")

            out = "document.querySelector('form[action*=logout] button').click()"
            await go(B + "/ui/dashboard")
            await js(out)
            await until("location.pathname=='/' && location.port=='7122'", "sign-out")
            await go(B + "/ui/dashboard")
            await until("location.port=='8080' || location.pathname=='/'", "signed out")
            say("sign-out ends the session")
            await sign_in("acme.ai.governor")
            await go(B + "/ui/watch")
            assert await js("!document.querySelector('fieldset').disabled"), "the governor cannot change the settings"
            for c in (await cmd("Network.getCookies", urls=[B]))["cookies"]:
                if c["name"].endswith("SESSION") and "KEYCLOAK" not in c["name"]:
                    await cmd("Network.deleteCookies", name=c["name"], url=B)
            await js(out)
            await until("location.port=='8080'", "sign-out from an ended session")
            say("sign-out also works from a page whose session has ended")
    finally:
        ch.terminate()
        ch.wait(10)
        shutil.rmtree(prof, ignore_errors=True)


if json.loads(urllib.request.urlopen("http://localhost:7119/actuator/info").read())["providerMode"] != "SIMULATED":
    sys.exit("llm-gateway is LIVE: this test would cost money")
sup, assoc = (token("scm-test-inventory-acme-" + r, f"SCM_TEST_INVENTORY_ACME_{r.upper()}_SECRET") for r in ("supervisor", "associate"))
line = {"ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK"}
gov, W = token("scm-test-aiworkers-acme-governor", "SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET"), B + "/api/v1/workers"
before = {k: v for k, v in http("GET", W, gov)["workers"][0].items() if k in ("automatic", "minUnits", "dailyTaskLimit", "watchFrom")}
http("PUT", W + "/inventory-controller/settings", gov, {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100})      # earlier tests count against the limit
plan = http("POST", INV + "/count-plans", sup, {"facilityCode": "DC-NJ", "countType": "BLIND", "locationCodes": ["WH-NJ-PICK-A-P-002"]})["planNumber"]
code = 0
try:
    task = http("POST", f"{INV}/count-plans/{plan}/release", sup)["taskList"][0]["taskId"]
    http("POST", f"{INV}/count-tasks/{task}/observations", assoc, {**line, "quantity": 7})
    asyncio.run(main(plan, task, assoc))
except Exception as e:
    code = 1
    print("FAIL", type(e).__name__, e)
finally:
    for v in http("GET", INV + "/count-variances?status=OPEN&facility=DC-NJ&size=100", sup)["content"]:
        if v["planNumber"] == plan:
            http("POST", f"{INV}/count-variances/{v['varianceId']}/reject", sup, {"comment": "End of the browser test"})
            http("POST", f"{INV}/count-tasks/{task}/observations", assoc, {**line, "quantity": 0})
    http("POST", f"{INV}/count-plans/{plan}/close", sup)
    http("PUT", W + "/inventory-controller/settings", gov, before)
    say(f"the count {plan} is finished, no stock changed, the settings are back")
sys.exit(code)
