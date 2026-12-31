#!/usr/bin/env python3
"""Section G of docs/demo-runbook-steps.md in real Chrome, click by click: Morgan settles an order that waits for stock.

    uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-morgan.py        SHOTS=<folder> keeps the pictures

It makes one order, MOR-<time>, and cancels it at the end. With llm-gateway LIVE it costs a few cents; then set SCM_SPEND=yes.
"""
import asyncio, json, os, sys, time, urllib.request
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from person_driver import FIND, enter, fill, go, main, nav, there

if json.load(urllib.request.urlopen("http://localhost:7119/actuator/info"))["providerMode"] != "SIMULATED" and os.environ.get("SCM_SPEND") != "yes":
    sys.exit("llm-gateway is LIVE: this would cost money")
ORDER = "MOR-" + time.strftime("%m%d%H%M%S")


def ok(step, text=""):
    print(" ok ", step, text, flush=True)


async def steps(h):
    om = await go(h, "http://localhost:7114", "acme.agent")
    await nav(h, "New order")
    for k, v in dict(orderNumber=ORDER, channelCode="WEB", customerAccountNumber="MW-100045", legalEntityCode="ACME-US", currencyCode="USD", shipFrom="DC-NJ",
                     shipName="Midwest Grocers DC", shipLine1="2400 Channahon Rd", shipCity="Joliet", shipSubdivision="US-IL", shipPostalCode="60436", shipCountry="US",
                     item1="COLA-330-CAN", qty1="2", uom1="CS24", price1="14.40").items():
        await fill(h, k, v)
    await h.shot("142"); await h.click("Save draft"); await h.click("Place order"); await asyncio.sleep(3)
    await h.t.cmd("Page.reload"); await h.settle(); await h.see("BACKORDERED"); await h.shot("144"); ok(144, ORDER)

    aw = await go(h, "http://localhost:7122", "acme.orders")
    await nav(h, "Overview"); await h.see("Morgan, AI Order Desk"); await h.click("Look now"); await h.see("1 new case"); await h.shot("146"); ok(146)
    await h.click(f"Order {ORDER}: 48 short, COLA-330-CAN"); await h.see("Decide in the approval inbox", 180); await h.shot("148"); ok(148)
    await h.click("Decide in the approval inbox")
    if await there(h, "Sign in with Keycloak"):
        await h.click("Sign in with Keycloak")
    await h.see("Approve"); await h.shot("149"); await h.click("Approve"); await h.settle(); await h.shot("150"); ok(150)
    await h.tab(aw); await h.see("Stock reserved for the order", 90); await h.shot("151"); ok(151)
    await h.click("Order " + ORDER); await h.see("ALLOCATED"); await h.see("DC-CHI"); await h.shot("153"); ok(153)
    await h.switch("acme.orders"); await nav(h, "Customer orders"); await h.click(ORDER); ok(154)
    comment = "[...document.getElementsByName('comment')].find(e=>e.placeholder.startsWith('Why cancel the whole'))"
    await h.mouse(comment, "why cancel"); await h.t.cmd("Input.insertText", text="Demo done"); await h.click("Cancel order"); await asyncio.sleep(3)
    await h.t.cmd("Page.reload"); await h.settle(); await h.see("CANCELLED"); await h.shot("155"); ok(155)


sys.exit(asyncio.run(main(steps)))
