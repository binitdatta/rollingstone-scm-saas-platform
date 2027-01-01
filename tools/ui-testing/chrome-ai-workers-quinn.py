#!/usr/bin/env python3
"""Section H of docs/demo-runbook-steps.md in real Chrome, click by click: Quinn sends urgent orders to picking as one wave.

    uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-quinn.py        SHOTS=<folder> keeps the pictures

It makes one urgent order, SO-QUI-<time>-01, and cancels it at the end, also when a step fails. A proposal that holds any other order is not
approved: the test stops there. With llm-gateway LIVE it costs a few cents; then set SCM_SPEND=yes.
"""
import asyncio, json, os, sys, time, urllib.request
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE, os.path.join(HERE, "..", "api-testing")]
from person_driver import fill, go, main, nav, there
from wave_orders import WaveOrders, http, must, strangers, token

if json.load(urllib.request.urlopen("http://localhost:7119/actuator/info"))["providerMode"] != "SIMULATED" and os.environ.get("SCM_SPEND") != "yes":
    sys.exit("llm-gateway is LIVE: this would cost money")
if others := strangers():
    sys.exit("urgent orders wait at DC-CHI that no test made: " + ", ".join(others))
if must("cases", http("GET", "http://localhost:7122/api/v1/workers/wave-planner/cases?status=ALL_OPEN", token("scm-test-aiworkers-acme-supervisor")))["totalElements"]:
    sys.exit("Quinn has an open case already: decide or close it first")
PREFIX = "SO-QUI-" + time.strftime("%m%d%H%M%S")
ORDER = PREFIX + "-01"


def ok(step):
    print(" ok ", step, flush=True)


async def steps(h):
    await go(h, "http://localhost:7114", "acme.agent")
    await nav(h, "New order")
    for k, v in dict(orderNumber=ORDER, channelCode="WEB", customerAccountNumber="MW-100045", legalEntityCode="ACME-US", currencyCode="USD", shipFrom="DC-CHI", serviceLevel="EXPRESS",
                     shipName="Midwest Grocers DC", shipLine1="2400 Channahon Rd", shipCity="Joliet", shipSubdivision="US-IL", shipPostalCode="60436", shipCountry="US",
                     item1="COLA-330-CAN", qty1="1", uom1="EA", price1="0.60").items():
        await fill(h, k, v)
    await h.click("Save draft"); await h.click("Place order"); await asyncio.sleep(3)
    await h.t.cmd("Page.reload"); await h.settle(); await h.see("ALLOCATED"); ok("order placed " + ORDER)
    await h.switch("acme.orders"); await nav(h, "Customer orders"); await h.click(ORDER); await h.click("Release to warehouse"); await asyncio.sleep(4); ok("released to the warehouse")

    wo = await go(h, "http://localhost:7115", "acme.supervisor")
    await nav(h, "Waves"); await h.shot("h-waves"); await h.click("Plan a wave", ["DC-CHI"]); await h.see(ORDER); await h.shot("h-plan"); ok("the order waits at DC-CHI")

    aw = await go(h, "http://localhost:7122", "acme.supervisor")
    await nav(h, "Overview"); await h.click("Quinn, AI Wave Planner"); await h.click("Look now"); await h.see("Quinn looked"); await h.see("1 new case"); await h.shot("h-look"); ok("Quinn found it")
    await h.click("DC-CHI: *"); await h.see("Decide in the approval inbox", 180); await h.see("Release 1 order at DC-CHI"); await h.shot("h-case"); ok("Quinn advises one order")
    await h.click("Decide in the approval inbox")
    if await there(h, "Sign in with Keycloak"):
        await h.click("Sign in with Keycloak")
    await h.see("Approve"); await h.see(ORDER); await h.shot("h-inbox"); await h.click("Approve"); await h.settle(); await h.shot("h-approved"); ok("approved")
    await h.tab(aw); await h.see("Wave released to picking", 90); await h.shot("h-closed"); ok("the case is closed")
    await h.tab(wo); await nav(h, "Waves"); await h.see("RELEASED"); await h.click("WV-*"); await h.see(ORDER); await h.shot("h-wave"); ok("the wave is in the warehouse")


URL, governor = "http://localhost:7122/api/v1/workers/wave-planner", lambda: token("scm-test-aiworkers-acme-governor")
before = {k: v for k, v in must("settings", http("GET", URL, governor()))["settings"].items() if k in ("automatic", "minUnits", "dailyTaskLimit")}
must("settings", http("PUT", URL + "/settings", governor(), {**before, "dailyTaskLimit": 100}))      # earlier tests count against the limit
try:
    code = asyncio.run(main(steps))
finally:
    must("settings", http("PUT", URL + "/settings", governor(), before))
    print(" ok  the settings are back")
    WaveOrders(PREFIX).find().clean()
    print(" ok  the order is cancelled")
sys.exit(code)
