#!/usr/bin/env python3
"""Opens every kind of page of every service in real Chrome and reports content that runs out of its card or off the screen.

    uv run --no-project --with websockets python tools/ui-testing/check-layout.py [port ...]      (about a minute with four Chromes)

Laptop widths 1280 and 1440. A wide table is fine when its frame scrolls; it is a fault when it covers what stands beside it. Reading only.
Exit code 1 when a page has a fault.
"""
import asyncio, json, os, re, subprocess, sys, urllib.parse
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
WHO = {"platform.admin": [7100, 7101, 7103], "acme.admin": [7104, 7105, 7106, 7107], "acme.supervisor": [7113, 7115, 7122], "acme.auditor": [7102, 7121],
       "acme.orders": [7108, 7109, 7110, 7114, 7116], "acme.controller": [7111, 7122], "acme.procurement": [7112], "acme.buyer": [7118], "acme.ai.governor": [7117, 7119, 7120]}
GROUPS = [["platform.admin", "acme.controller"], ["acme.admin", "acme.supervisor"], ["acme.orders", "acme.auditor"], ["acme.procurement", "acme.buyer", "acme.ai.governor"]]
SKIP = re.compile(r"logout|/oauth2/|/login|/download|\.(css|js|png|svg|ico|csv|gz|json|pdf)$|/events/stream|^/api/|^/v3/|swagger|/actuator|[?&]page=-1\b")
MEASURE = """(()=>{const out=[],W=document.documentElement.clientWidth;
 const frame=e=>{for(let p=e.parentElement;p&&p!==document.body;p=p.parentElement){if(/auto|scroll|hidden/.test(getComputedStyle(p).overflowX))return p}return null};
 for(const e of document.querySelectorAll('main *, body > .container *, body > .container-fluid *, .card *')){const r=e.getBoundingClientRect();if(!r.width||!r.height||e.classList.contains('row')||frame(e))continue;
  const c=e.closest('.card'),cr=c&&c!==e?c.getBoundingClientRect().right:W;const over=Math.round(r.right-Math.min(W,cr));
  if(over>3&&getComputedStyle(e).position!=='absolute'){out.push(e.tagName.toLowerCase()+(e.id?'#'+e.id:'')+' "'+(e.innerText||e.value||'').trim().slice(0,40).replace(/\\s+/g,' ')+'" '+over+'px');if(out.length>1)break}}
 return JSON.stringify({faults:out,links:[...document.querySelectorAll('a[href]')].map(a=>a.href)})})()"""


def kind(u):
    parts = [s if re.fullmatch(r"[a-z][a-z-]*", s) else "*" for s in u.path.split("/") if s]
    if len(parts) > 2 and parts[:2] == ["ui", "ref"]:
        parts = parts[:2] + ["*"]
    return "/".join(parts) + "?" + "&".join(sorted(k for k, _ in urllib.parse.parse_qsl(u.query)))


async def walk(h, users):
    from person_driver import there
    only = {int(p) for p in os.environ.get("ONLY", "").split(",") if p}
    first, bad = True, 0
    for who in users:
        ports = [p for p in WHO[who] if not only or p in only]
        for i, port in enumerate(ports):
            await h.address(f"http://localhost:{port}/")
            if await there(h, "Sign in with Keycloak"):
                await h.click("Sign in with Keycloak")
            if await h.t.js("!!document.getElementById('kc-form-login')"):
                await h.signin(who)
            elif i == 0 and not first:
                await h.switch(who)
            first = False
            queue, seen, n, faults = [f"http://localhost:{port}/ui/dashboard"], set(), 0, 0
            while queue and n < 40:
                url = queue.pop(0); u = urllib.parse.urlparse(url)
                if kind(u) in seen:
                    continue
                seen.add(kind(u)); n += 1
                await h.t.cmd("Page.navigate", url=url)
                for _ in range(100):
                    await asyncio.sleep(.05)
                    if await h.t.js(f"document.readyState==='complete'&&location.pathname==={json.dumps(u.path)}"):
                        break
                found = {}
                for w in (1440, 1280):
                    await h.t.cmd("Emulation.setDeviceMetricsOverride", width=w, height=820, deviceScaleFactor=1, mobile=False)
                    await asyncio.sleep(.05)
                    m = json.loads(await h.t.js(MEASURE)); found[w] = m["faults"]
                for w, f in found.items():
                    if f:
                        faults += 1; print(f"  {port} {u.path}?{u.query} at {w}: {'; '.join(f)}", flush=True); break
                queue += [x.split("#")[0] for x in m["links"] if x.startswith(f"http://localhost:{port}/") and not SKIP.search(x.split(f":{port}")[1].split("#")[0])]
            await h.t.cmd("Emulation.clearDeviceMetricsOverride")
            print(f" {'ok ' if not faults else 'BAD'} {port} {who} {n} pages, {faults} with faults", flush=True); bad += faults
    assert not bad, f"{bad} page(s) with content out of place"


if len(sys.argv) > 1 and sys.argv[1] == "--group":
    from person_driver import main
    sys.exit(asyncio.run(main(lambda h: walk(h, GROUPS[int(sys.argv[2])]))))
only = ",".join(a for a in sys.argv[1:])
jobs = [subprocess.Popen([sys.executable, __file__, "--group", str(g)], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                         env={**os.environ, "PORT": str(19450 + g), "ONLY": only}) for g in range(len(GROUPS))
        if not only or any(str(p) in only for who in GROUPS[g] for p in WHO[who])]
outs = [j.communicate()[0] for j in jobs]
print("".join(l + "\n" for o in outs for l in o.splitlines() if not l.startswith("notes")), end="")
sys.exit(max(j.returncode for j in jobs))
