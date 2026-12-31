"""Walks demo steps in Chrome like a person: real mouse and keyboard events, visible things only, browser tabs, addresses typed only where the
steps give one. Fails when something is not visible, covered or missing. Used by walk-demo-*.py and chrome-ai-workers-morgan.py."""
import asyncio, base64, json, os, shutil, subprocess, sys, tempfile, time, urllib.request
import websockets
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from chrome_driver import CHROME, ENV, http, token
PORT=int(os.environ.get("PORT","19430")); OUT=os.environ.get("SHOTS") or tempfile.mkdtemp(prefix="scm-walk-"); os.makedirs(OUT,exist_ok=True); PW=ENV["SCM_DEMO_USER_PASSWORD"]
FIND="""(t,sel,row)=>{const vis=e=>{const r=e.getBoundingClientRect();return r.width>0&&r.height>0&&getComputedStyle(e).visibility!='hidden'};
 let root=[document]; if(row){root=[...document.querySelectorAll('tr')].filter(x=>row.every(k=>x.innerText.includes(k)))}
 const n=s=>s.trim().replace(/\\s+/g,' ');
 return root.flatMap(r=>[...r.querySelectorAll(sel)]).filter(e=>vis(e)&&(t.endsWith('*')?n(e.innerText).startsWith(t.slice(0,-1)):n(e.innerText)==t))}"""
class Tab:
    def __init__(s,id,ws): s.id,s.ws,s.n=id,ws,0
    async def cmd(s,m,**p):
        s.n+=1; me=s.n; await s.ws.send(json.dumps({"id":me,"method":m,"params":p}))
        while True:
            r=json.loads(await asyncio.wait_for(s.ws.recv(),30))
            if r.get("id")==me: return r.get("result",r)
    async def js(s,e): return (await s.cmd("Runtime.evaluate",expression=e,returnByValue=True)).get("result",{}).get("value")
def pages(): return [x for x in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json").read()) if x["type"]=="page"]
class Human:
    def __init__(s): s.tabs={}; s.t=None; s.k=0; s.notes=[]
    async def tab(s,id):
        if id not in s.tabs:
            w=next(x for x in pages() if x["id"]==id)["webSocketDebuggerUrl"]; t=Tab(id,await websockets.connect(w,max_size=None)); s.tabs[id]=t
            await t.cmd("Page.enable"); await t.cmd("Runtime.enable")
        s.t=s.tabs[id]; await s.t.cmd("Page.bringToFront")
    async def settle(s):
        await asyncio.sleep(.5)
        for _ in range(120):
            if await s.t.js("document.readyState")=="complete" and not str(await s.t.js("location.href")).startswith("about:"): await asyncio.sleep(.25); return
            await asyncio.sleep(.25)
        raise AssertionError("page never finished loading")
    async def address(s,u): await s.t.cmd("Page.navigate",url=u); await s.settle()
    async def text(s): return await s.t.js("document.body.innerText") or ""
    async def see(s,t,sec=20):
        end=time.time()+sec
        while time.time()<end:
            if t.lower() in (await s.text()).lower(): return
            await asyncio.sleep(.5)
        raise AssertionError(f"I do not see '{t}' at {await s.t.js('location.href')}\n"+(await s.text())[:900])
    async def mouse(s,expr,what):
        await s.t.js(f"{expr}.scrollIntoView({{block:'center',behavior:'instant'}})"); await asyncio.sleep(.35)
        b=await s.t.js(f"(()=>{{const e={expr},r=e.getClientRects()[0],x=r.x+r.width/2,y=r.y+r.height/2,h=document.elementFromPoint(x,y);return [x,y,!!h&&(e.contains(h)||h.contains(e))]}})()")
        assert b and b[2],f"'{what}' is covered or outside the window"
        for ty in ("mouseMoved","mousePressed","mouseReleased"): await s.t.cmd("Input.dispatchMouseEvent",type=ty,x=b[0],y=b[1],button="none" if ty=="mouseMoved" else "left",clickCount=0 if ty=="mouseMoved" else 1)
    async def click(s,t,row=None,sel="a,button"):
        q=f"({FIND})({json.dumps(t)},{json.dumps(sel)},{json.dumps(row)})"
        n=await s.t.js(q+".length")
        assert n,f"I do not see '{t}'"+(f" in the row {row}" if row else "")+f" at {await s.t.js('location.href')}\n"+(await s.text())[:900]
        if n>1: s.notes.append(f"'{t}' is there {n} times at {await s.t.js('location.pathname')}")
        before={x["id"] for x in pages()}
        await s.mouse(q+"[0]",t); await asyncio.sleep(.6)
        new=[x["id"] for x in pages() if x["id"] not in before]
        if new: await s.tab(new[0])
        await s.settle(); return bool(new)
    async def write(s,name,v):
        await s.mouse(f"document.getElementsByName('{name}')[0]",name)
        await s.t.js("document.activeElement.select()"); await s.t.cmd("Input.insertText",text=v)
        assert await s.t.js("document.activeElement.value")==v,name
    async def shot(s,n):
        d=(await s.t.cmd("Page.captureScreenshot",format="png"))["data"]; open(f"{OUT}/{n}.png","wb").write(base64.b64decode(d))
    async def signin(s,u):
        """From wherever the service shows a sign-in: type name and password."""
        if not await s.t.js("!!document.getElementById('kc-form-login')"):
            for t in ("Sign in with Keycloak","Sign in"):
                if await s.t.js(f"({FIND})({json.dumps(t)},'a,button',null).length"): await s.click(t); break
        assert await s.t.js("!!document.getElementById('kc-form-login')"),f"no sign-in form at {await s.t.js('location.href')}\n"+(await s.text())[:500]
        await s.write("username",u); await s.write("password",PW); await s.mouse("document.getElementById('kc-login')","Sign In"); await s.settle()
        assert "8080" not in await s.t.js("location.host"),"sign-in refused: "+(await s.text())[:300]
    async def signout(s):
        await s.mouse("[...document.querySelectorAll('button.dropdown-toggle')].pop()","my name"); await asyncio.sleep(.5)
        await s.click("Sign out (ends Keycloak session)")
        if await s.t.js("location.host")=="localhost:8080":
            s.notes.append("Keycloak asked 'Do you want to log out?'"); await s.mouse("document.getElementById('kc-logout')","Logout"); await s.settle()
    async def switch(s,u): await s.signout(); await s.signin(u)
async def main(steps):
    prof=tempfile.mkdtemp(); ch=subprocess.Popen([CHROME,"--headless=new",f"--remote-debugging-port={PORT}",f"--user-data-dir={prof}","--no-first-run","--window-size=1440,820","about:blank"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    h=Human()
    try:
        for _ in range(60):
            try: await h.tab(pages()[0]["id"]); break
            except Exception: await asyncio.sleep(.25)
        await steps(h)
    except Exception as e:
        try: await h.shot("FAILED")
        except Exception: pass
        print("FAIL",type(e).__name__,e); return 1
    finally:
        print("notes:",sorted(set(h.notes))); ch.terminate()
        try: ch.wait(10)
        except subprocess.TimeoutExpired: ch.kill(); ch.wait(10)       # a busy machine
        shutil.rmtree(prof,ignore_errors=True)
    return 0

# ------------------------------------------------ forms, menus and tabs
VIS="[...document.getElementsByName('%s')].find(e=>e.getBoundingClientRect().height>0&&e.type!='hidden')"
async def fill(h,name,v,scope=None):
    e=VIS%name if not scope else f"{scope}.querySelector('[name={name}]')"
    tag=await h.t.js(f"({e}||{{}}).tagName+':'+({e}||{{}}).type"); assert tag and "undefined" not in tag,f"no field {name} at {await h.t.js('location.href')}\n"+(await h.text())[:700]
    if tag.startswith("SELECT"):
        got=await h.t.js(f"(()=>{{const e={e},o=[...e.options].find(o=>o.value=={json.dumps(v)}||o.text.trim().startsWith({json.dumps(v)}));if(!o)return 'options: '+[...e.options].map(o=>o.text.trim()).join(' | ');e.value=o.value;e.dispatchEvent(new Event('change',{{bubbles:true}}));return 'OK'}})()")
        assert got=="OK",(name,v,got); return
    await h.mouse(e,name)
    if "date" in tag:
        x=v; keys=x.strftime("%m%d%Y"); await h.t.js("document.activeElement.value=''")
        b=await h.t.js(f"(()=>{{const r={e}.getBoundingClientRect();return [r.x+14,r.y+r.height/2]}})()")
        for ty in ("mousePressed","mouseReleased"): await h.t.cmd("Input.dispatchMouseEvent",type=ty,x=b[0],y=b[1],button="left",clickCount=1)
        async def key(c):
            for ty in ("keyDown","keyUp"): await h.t.cmd("Input.dispatchKeyEvent",type=ty,key=c,text=c if ty=="keyDown" else "",windowsVirtualKeyCode=ord(c.upper()))
        for c in keys: await key(c)
        if "datetime" in tag:
            for ty in ("rawKeyDown","keyUp"): await h.t.cmd("Input.dispatchKeyEvent",type=ty,key="Tab",code="Tab",windowsVirtualKeyCode=9)
            for c in x.strftime("%I%M%p"): await key(c)
        got=await h.t.js(f"{e}.value"); want=x.strftime("%Y-%m-%dT%H:%M") if "datetime" in tag else x.strftime("%Y-%m-%d"); assert got==want,(name,got,want); return
    await h.t.js("document.activeElement.select()"); await h.t.cmd("Input.insertText",text=v); assert await h.t.js("document.activeElement.value")==v,name
MENU=set()
async def nav(h,t,row=None):
    if row or await h.t.js(f"({FIND})({json.dumps(t)},'a,button',null).length"): await h.click(t,row); return
    q=f"[...document.querySelectorAll('.dropdown-menu a')].find(a=>a.innerText.trim()=={json.dumps(t)}||a.textContent.trim().replace(/\\s+/g,' ')=={json.dumps(t)})"
    top=await h.t.js(f"({q})?.closest('.dropdown').querySelector('.dropdown-toggle').innerText.trim()"); assert top,f"no '{t}' in any menu at {await h.t.js('location.href')}"
    MENU.add(f"{await h.t.js('location.port')}: {top} -> {t}"); await h.click(top); await h.click(t)

async def there(h,t,sel='a,button'): return await h.t.js(f"({FIND})({json.dumps(t)},{json.dumps(sel)},null).length")
async def enter(h,who):
    if await there(h,"Sign in with Keycloak"): await h.click("Sign in with Keycloak")
    if await h.t.js("!!document.getElementById('kc-form-login')"): await h.signin(who)
    else: await h.switch(who)
async def go(h,url,who):
    """A new tab with this service, signed in as this person."""
    n=json.loads(urllib.request.urlopen(urllib.request.Request(f"http://127.0.0.1:{PORT}/json/new?"+url,method="PUT")).read())["id"]
    await h.tab(n); await h.settle(); await enter(h,who); return n
