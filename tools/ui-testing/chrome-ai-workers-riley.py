#!/usr/bin/env python3
"""A shortage in a real Chrome, by clicks only, as two buyers in one browser: enter a reorder level, look, read Riley's advice,
approve it in the inbox, submit, approve and issue the order, see the case close, sign out. Also: a wrong code keeps what was
typed, and every page of Riley fits a wide and a narrow screen without a blocked script or style.

    uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-riley.py [--shots <folder>]
        [--item COLA-ZERO-330-CAN --facility DC-NJ --point 1000 --target 2400] [--live]

Cancels its order and switches its level off at the end. Without --live it refuses to run while llm-gateway is LIVE; with --live
Riley's advice costs real money. Exit code 1 when a step fails.
"""
import argparse, asyncio, json, sys, urllib.request
from chrome_driver import chrome, http, token

ap = argparse.ArgumentParser()
ap.add_argument("--shots"), ap.add_argument("--item", default="COLA-ZERO-330-CAN"), ap.add_argument("--facility", default="DC-NJ")
ap.add_argument("--point", default="1000"), ap.add_argument("--target", default="2400"), ap.add_argument("--live", action="store_true")
a = ap.parse_args()
B, PO, W = "http://localhost:7122", "http://localhost:7112", "http://localhost:7122/api/v1/workers/buyer"
made = {"po": None}


def say(t):
    print(" ok ", t, flush=True)


def levels():
    return http("GET", W + "/levels", buyer)["levels"]


async def approve(p, case):
    """From the case to the approved draft, whose number goes to made['po']."""
    await p.shows("Decide in the approval inbox", 240)
    await p.click("Decide in the approval inbox")
    await p.until("location.port=='7118' && location.pathname.startsWith('/ui/requests/')", "the request")
    await p.shot("inbox-request")
    await p.click("Approve")
    if await p.js("document.body.innerText.includes('Nothing was saved')"):      # signed out in another service meanwhile: once more
        await p.click("Open the page again")
        await p.until("location.port=='7118' && location.pathname.startsWith('/ui/requests/')", "the request again")
        await p.click("Approve")
        say("signed out elsewhere: the inbox saved nothing, asked to open the page again, then approved")
    await p.go(case)
    await p.shows("is a draft: a buyer checks and submits it", 60)
    made["po"] = await p.js("document.body.innerText.match(/Order (PO-[A-Z0-9-]+) is a draft/)[1]")


async def cancel_order(p, why):
    """A buyer cancels the order in purchase orders, then looks at once instead of waiting for the next check."""
    await p.user("acme.buyer", PO)
    await p.go(PO + "/ui/orders/" + made["po"])
    await p.fill(comment=why)
    await p.click("Cancel order")
    made["po"] = None
    await p.user("acme.buyer", B)
    await p.go(B + "/ui/dashboard")
    await p.click("Look now")


async def main():
    async with chrome(a.shots) as p:
        await p.user("acme.buyer", B)
        await p.go(B + "/ui/dashboard")
        await p.click("Reorder levels")
        await p.fill(item="NO-SUCH-ITEM", facility=a.facility, reorderPoint=a.point, targetLevel=a.target)
        await p.click("Save")
        await p.shows("no supplier sells NO-SUCH-ITEM")
        assert await p.js("document.getElementById('targetLevel').value") == a.target, "what was typed is lost"
        say("a wrong code is explained and nothing has to be typed again")
        old = next((x for x in levels() if (x["item"], x["facility"]) == (a.item, a.facility)), None)
        if old:
            await p.go(B + "/ui/levels?edit=" + old["levelId"])
            await p.fill(reorderPoint=a.point, targetLevel=a.target, note="API test", active=True)
        else:
            await p.fill(item=a.item, facility=a.facility, reorderPoint=a.point, targetLevel=a.target, note="API test")
        await p.click("Save")
        await p.shows(f"Saved: {a.item} in {a.facility}")
        await p.click("Look now")
        await p.shows("1 new case")
        say("level saved, Look now: one new case")
        await p.go(B + "/ui/levels")
        await p.click("Open case")
        case = await p.js("location.href")
        await p.shows("Decide in the approval inbox", 240)
        advice = await p.js("document.querySelector('.scm-advice').innerText")
        await p.shot("case-waiting")
        say("Riley's advice: " + advice.replace("\n", " | "))
        await approve(p, case)
        say(f"approved: {made['po']} is a draft, the case says who does what next")
        if not a.live:                                          # live: only one paid run
            await cancel_order(p, "Browser test: wrong date")
            await p.go(case)
            await p.shows("was cancelled before the supplier got it", 30)
            await p.click("Ask Riley again")
            await approve(p, case)
            say(f"the draft was cancelled, Riley asked again: {made['po']}")
        link = await p.js(f"[...document.querySelectorAll('a')].find(x=>x.href.includes('/ui/orders/{made['po']}')).innerText.trim()")
        await p.click(link)
        await p.until("location.port=='7112'", "purchase orders")
        if await p.js("!document.body.innerText.includes('Submit for approval')"):
            await p.user("acme.buyer", PO)
            await p.go(PO + "/ui/orders/" + made["po"])
        await p.click("Submit for approval")
        await p.user("acme.buyer2", PO)
        await p.go(PO + "/ui/orders/" + made["po"])
        await p.click("Approve stage")
        await p.user("acme.buyer", PO)
        await p.go(PO + "/ui/orders/" + made["po"])
        await p.click("Issue to supplier")
        say("submitted, approved by a second buyer, issued")
        await p.user("acme.buyer", B)
        await p.go(case)
        await p.shows("Order issued to the supplier", 60)
        await p.shot("case-closed")
        say("the case closed by itself")
        bad = [x for x in p.console if "favicon" not in x]
        assert not bad, "browser errors: " + " | ".join(sorted(set(bad)))
        for path, name in (("/ui/dashboard", "dashboard"), ("/ui/cases", "cases"), (case[len(B):], "case"), ("/ui/levels", "levels"), ("/ui/watch", "watch"), ("/ui/guide", "guide"), ("/ui/me", "me"), ("/", "home")):
            await p.fits(B + path, name)
        say("every page fits a wide and a narrow screen, no browser errors")
        await p.go(B + "/ui/levels")
        await p.sign_out()
        await p.go(B + "/ui/levels")
        await p.until("location.port=='8080' || location.pathname=='/'", "signed out")
        say("sign-out ends the session")
        await p.user("acme.ai.governor", B)
        await p.go(B + "/ui/watch?worker=buyer")
        await p.shows("What Riley watches")
        names = await p.js("[...document.querySelectorAll('.scm-workers a')].map(a => a.innerText).join(' | ')")
        assert all(n in names for n in ("Kai", "Riley", "Morgan", "Quinn")), "the governor cannot switch between the workers: " + names
        await p.fits(B + "/ui/watch?worker=buyer", "watch-governor")
        await p.fill(dailyTaskLimit="99")
        await p.click("Save")
        await p.shows("Saved.")
        assert await p.js("document.getElementsByName('dailyTaskLimit')[0].value") == "99", "the setting was not saved"
        say("the AI governor switches between Kai and Riley and saves Riley's settings")
        if a.live:
            return
        await cancel_order(p, "End of the browser test")
        await p.shows("1 new case")
        await p.go(B + "/ui/levels")
        await p.click("Open case")
        case = await p.js("location.href")
        await approve(p, case)
        await cancel_order(p, "End of the browser test")
        await p.go(case)
        await p.fill(note="Bought elsewhere")
        await p.shot("case-attention")
        await p.click("Close the case")
        await p.shows("Bought elsewhere")
        await p.go(B + "/ui/levels")
        await p.shows("Quiet until")
        say("short again: a new case; a buyer closes it by hand and the item stays quiet")


mode = json.loads(urllib.request.urlopen("http://localhost:7119/actuator/info").read())["providerMode"]
if (mode == "LIVE") != a.live:
    sys.exit(f"llm-gateway is {mode}: " + ("this test would cost money (--live allows it)" if mode == "LIVE" else "--live needs the live Claude"))
buyer = token("scm-test-aiworkers-acme-buyer", "SCM_TEST_AIWORKERS_ACME_BUYER_SECRET")
if on := [x for x in levels() if x["active"] and x["note"] != "API test"]:
    sys.exit("ACME has active reorder levels of its own: " + ", ".join(x["item"] + " in " + x["facility"] for x in on))
gov, manager = token("scm-test-aiworkers-acme-governor", "SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET"), token("scm-test-po-acme-manager", "SCM_TEST_PO_ACME_MANAGER_SECRET")
before = {k: v for k, v in http("GET", W, gov)["settings"].items() if k in ("automatic", "minUnits", "dailyTaskLimit")}
http("PUT", W + "/settings", gov, {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100})
code = 0
try:
    asyncio.run(main())
except Exception as e:
    code = 1
    print("FAIL", type(e).__name__, e)
finally:
    if made["po"]:
        print("     cleaned up:", made["po"], http("POST", f"{PO}/api/v1/purchase-orders/{made['po']}/cancel", manager, {"comment": "End of the browser test"})["status"])
    for x in levels():
        if (x["item"], x["facility"]) == (a.item, a.facility) and x["active"]:
            http("PUT", f"{W}/levels/{x['levelId']}", buyer, {"active": False, "version": x["version"]})
    http("POST", W + "/look", buyer)        # with its level off, a case that an interrupted run left open closes
    http("PUT", W + "/settings", gov, before)
    for x in levels():                      # after a run that broke off: its order is cancelled, so a person closes the case
        if (x["item"], x["facility"]) == (a.item, a.facility) and x["openCase"]:
            try:
                http("POST", f"{W}/cases/{x['openCase']}/close", buyer, {"note": "End of the browser test"})
                print("     closed the test's open case")
            except Exception as e:
                code = 1
                print("FAIL the test left a case open:", x["openCase"], e)
sys.exit(code)
