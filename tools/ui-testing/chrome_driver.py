"""A small driver for a real, headless Chrome (DevTools protocol): open, click by visible text, fill a form, switch user.
Used by chrome-ai-workers-riley.py. Needs Google Chrome and the package websockets. Secrets come from infrastructure/.env.
"""
import asyncio, base64, contextlib, json, os, shutil, subprocess, tempfile, time, urllib.parse, urllib.request, uuid
import websockets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ENV = {k: v.strip("'\"") for k, v in (l.strip().split("=", 1) for l in open(os.path.join(ROOT, "infrastructure", ".env"), encoding="utf-8") if "=" in l and not l.startswith("#"))}
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
KEYCLOAK = "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token"


def http(method, url, token=None, body=None, form=False):
    h = {"Idempotency-Key": "chrome-" + uuid.uuid4().hex, "Content-Type": "application/x-www-form-urlencoded" if form else "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    data = (urllib.parse.urlencode(body) if form else json.dumps(body)).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method), timeout=30) as r:
        t = r.read()
        return json.loads(t) if t else {}


def token(client, key):
    return http("POST", KEYCLOAK, body={"grant_type": "client_credentials", "client_id": client, "client_secret": ENV[key]}, form=True)["access_token"]


class Page:
    def __init__(self, ws, shots):
        self.ws, self.shots, self.n, self.console = ws, shots, 0, []

    async def cmd(self, m, **p):
        self.n += 1
        me = self.n
        await self.ws.send(json.dumps({"id": me, "method": m, "params": p}))
        while True:
            r = json.loads(await asyncio.wait_for(self.ws.recv(), 30))
            if r.get("method") == "Log.entryAdded" and r["params"]["entry"]["level"] == "error":
                self.console.append(r["params"]["entry"]["text"][:200])
            if r.get("method") == "Runtime.exceptionThrown":
                self.console.append("script error: " + r["params"]["exceptionDetails"]["text"])
            if r.get("id") == me:
                return r.get("result", r)

    async def js(self, e):
        return (await self.cmd("Runtime.evaluate", expression=e, returnByValue=True)).get("result", {}).get("value")

    async def until(self, e, what, seconds=20):
        end = time.time() + seconds
        while time.time() < end:
            if await self.js("document.readyState=='complete' && !!(" + e + ")"):
                return
            await asyncio.sleep(.25)
        raise AssertionError(f"{what}: not reached at {await self.js('location.href')} | {(await self.js('document.body.innerText') or '')[:500]} | {self.console[-3:]}")

    async def shows(self, text, seconds=20):
        await self.until(f"document.body.innerText.includes({json.dumps(text)})", f"the text '{text}'", seconds)

    async def go(self, url):
        await self.js("window.__old=1")
        await self.cmd("Page.navigate", url=url)
        await self.until("!window.__old", url)

    async def click(self, text):
        """The visible link or button with this text, as a person sees it; a new tab opens in this one."""
        hit = await self.js("(()=>{const e=[...document.querySelectorAll('a,button')].find(x=>x.innerText.trim()==" + json.dumps(text) + " && x.offsetParent);if(!e)return 0;"
                            "window.__old=1;e.removeAttribute('target');e.click();return 1})()")
        assert hit, f"no visible '{text}' at {await self.js('location.href')}: {(await self.js('document.body.innerText') or '')[:300]}"
        await self.until("!window.__old", f"the page after '{text}'")

    async def fill(self, **values):
        for k, v in values.items():
            done = await self.js(f"(()=>{{const e=document.getElementsByName({json.dumps(k)})[0];if(!e||!e.offsetParent)return 0;"
                                 f"if(e.type=='checkbox'){{if(e.checked!={json.dumps(v)})e.click()}}else e.value={json.dumps(v)};return 1}})()")
            assert done, f"no visible field {k} at {await self.js('location.href')}"

    async def user(self, name, base):
        """Be this person at this service: sign out whoever is there, sign in."""
        port = base.rsplit(":", 1)[1]
        for _ in range(3):
            await self.go(base + "/oauth2/authorization/keycloak")
            await self.until(f"document.getElementById('kc-form-login') || (location.port=='{port}' && location.pathname.startsWith('/ui'))", "sign-in form")
            if await self.js("!!document.getElementById('kc-form-login')"):
                await self.js(f"document.getElementById('username').value={json.dumps(name)};document.getElementById('password').value={json.dumps(ENV['SCM_DEMO_USER_PASSWORD'])};"
                              "window.__old=1;document.getElementById('kc-login').click()")
                await self.until(f"!window.__old && location.port=='{port}' && location.pathname.startsWith('/ui')", f"signed in as {name}")
            await self.go(base + "/ui/me")
            if await self.js(f"new RegExp({json.dumps(name.replace('.', chr(92) + '.') + '(?![0-9])')}).test(document.body.innerText)"):
                return
            await self.sign_out()
        raise AssertionError(f"cannot become {name} at {base}")

    async def sign_out(self):
        await self.js("window.__old=1;document.querySelector('form[action*=logout] button').click()")
        await self.until("!window.__old", "sign-out")
        if await self.js("location.port=='8080' && !!document.getElementById('kc-logout')"):
            await self.js("window.__old=1;document.getElementById('kc-logout').click()")
            await self.until("!window.__old", "sign-out confirmed")

    async def fits(self, url, name):
        for width in (1440, 390):
            await self.cmd("Emulation.setDeviceMetricsOverride", width=width, height=1000, deviceScaleFactor=1, mobile=False)
            await self.go(url)
            over = await self.js("document.documentElement.scrollWidth - innerWidth")
            await self.shot(f"{name}-{width}")
            assert over <= 1, f"{url} at {width}px is {over}px too wide"
        await self.cmd("Emulation.clearDeviceMetricsOverride")

    async def shot(self, name):
        if self.shots:
            os.makedirs(self.shots, exist_ok=True)
            h, w = await self.js("document.documentElement.scrollHeight"), await self.js("innerWidth")
            data = (await self.cmd("Page.captureScreenshot", format="png", captureBeyondViewport=True, clip={"x": 0, "y": 0, "width": w, "height": min(h, 3000), "scale": 1}))["data"]
            with open(os.path.join(self.shots, name + ".png"), "wb") as f:
                f.write(base64.b64decode(data))


@contextlib.asynccontextmanager
async def chrome(shots=None, port=19423):
    prof = tempfile.mkdtemp()
    ch = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={port}", f"--user-data-dir={prof}", "--no-first-run", "--window-size=1440,1100", "about:blank"],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for i in range(80):
            try:
                t = [x for x in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/json").read()) if x["type"] == "page"][0]
                break
            except Exception:
                if i == 79:
                    raise
                await asyncio.sleep(.25)
        async with websockets.connect(t["webSocketDebuggerUrl"], max_size=None) as ws:
            p = Page(ws, shots)
            for d in ("Page", "Runtime", "Log", "Network"):
                await p.cmd(d + ".enable")
            yield p
    finally:
        ch.terminate()
        ch.wait(10)
        shutil.rmtree(prof, ignore_errors=True)
