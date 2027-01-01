#!/usr/bin/env python3
"""A truck load in real Chrome, click by click: section K of docs/demo-runbook-steps.md, from the order to the approved invoice of the carrier.

    uv run --no-project --with websockets python tools/ui-testing/chrome-transport.py        SHOTS=<folder> keeps the pictures

240 cans leave DC-CHI for Columbus; one box arrives damaged. Extra, not in the demo: the carrier declines first, and a delay. No AI, no cost.
"""
import asyncio, datetime, os, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE]
from person_driver import fill, go, main, nav, there

N = time.strftime("%m%d%H%M%S")
SO, TOTE = "TRK-" + N, "TT" + N


def ok(step):
    print(" ok ", step, flush=True)


async def flash(h):
    return (await h.t.js("document.querySelector('.alert')?.innerText") or "").strip().replace("\n", " ")[:200]


async def no(h, what):
    if await there(h, what):
        raise AssertionError(f"'{what}' is offered to somebody who may not do it")


async def steps(h):
    # ---- order management
    await go(h, "http://localhost:7114", "acme.agent"); await nav(h, "New order")
    for k, v in {"orderNumber": SO, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipName": "Buckeye Stores",
                 "shipLine1": "100 W Goodale St", "shipCity": "Columbus", "shipSubdivision": "US-OH", "shipPostalCode": "43215", "shipCountry": "US",
                 "item1": "COLA-330-CAN", "qty1": "240", "uom1": "EA", "price1": "0.65"}.items():
        await fill(h, k, v)
    await h.click("Save draft"); await h.see("DRAFT"); await h.click("Place order"); await asyncio.sleep(3); await h.address(await h.t.js("location.href")); await h.see("ALLOCATED")
    await h.switch("acme.orders"); await nav(h, "Customer orders"); await h.click(SO); await h.click("Release to warehouse"); await h.see(SO + "-F1"); ok("ordered and released")
    orders_tab, order = h.t.id, await h.t.js("location.href")

    # ---- warehouse
    await asyncio.sleep(3); await go(h, "http://localhost:7115", "acme.supervisor"); await nav(h, "Waiting for release")
    await h.click(await h.t.js(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{SO}')).querySelector('a').innerText.trim()")); await h.click("Release to picking"); await h.see("RELEASED")
    outbound = await h.t.js("location.href")
    works = await h.t.js("[...new Set([...document.querySelectorAll('a')].map(a=>a.innerText.trim()).filter(t=>/^PR-.*-\\d\\d$/.test(t)))]")
    await h.switch("acme.associate")
    for work in works:
        await nav(h, "Open pick work (take one)"); await h.mouse(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{work}')).querySelector('button')", "Take"); await h.settle()
        while await there(h, "Confirm pick"):
            await fill(h, "quantity", await h.t.js("document.querySelector('select[name=pickLineId] option').innerText.match(/\\((\\d+)/)[1]"))
            await fill(h, "containerBarcode", TOTE); await h.click("Confirm pick"); await h.see("into " + TOTE)
    await h.address(outbound); await h.click("Hand off"); await h.see("STAGED"); ok("picked and handed off")

    # ---- shipping: weigh
    await asyncio.sleep(3); await go(h, "http://localhost:7116", "acme.associate"); await nav(h, "To weigh and book")
    ship = await h.t.js(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{SO}'))?.querySelector('a').innerText.trim()")
    await h.click(ship); await fill(h, "weight", "95"); await h.click("Weigh"); await h.see("95"); await h.shot("t01-weighed"); ok(f"{ship} weighed")
    await nav(h, "Plan a load"); await no(h, "Plan one load")

    # ---- plan and offer
    await h.switch("acme.manager"); await nav(h, "Plan a load"); await h.shot("t02-waiting")
    await h.click("Plan one load"); await h.see("Tick the shipments"); ok("nothing ticked: " + await flash(h))
    await h.mouse(f"document.querySelector('input[value=\\'{ship}\\']')", "tick"); await h.click("Plan one load"); await h.see("planned: compare"); await h.shot("t03-prices")
    load = await h.t.js("location.pathname.split('/').pop()"); ok("planned: " + await flash(h))
    page = await h.t.js("location.href")
    row = "[...document.querySelectorAll('button[data-offer=\"GLF/LTL-STD\"]')][0]"
    await h.mouse(row, "Offer GLF"); await h.settle(); await h.see("TENDERED"); await h.shot("t04-offered")
    await fill(h, "reason", "no truck free"); await h.click("Declined"); await h.see("The carrier declined"); ok("extra: declined: " + await flash(h))
    await h.mouse(row, "Offer GLF"); await h.settle(); await h.see("TENDERED")
    await fill(h, "carrierReference", "PRO-" + N); await h.click("Accepted"); await h.see("is booked"); await h.shot("t05-booked"); ok("accepted: " + await flash(h))
    await h.click(ship); await h.see("goes by truck on load"); await no(h, "Book and print labels"); await no(h, "Weigh"); await h.shot("t06-shipment")

    # ---- dock
    await h.switch("acme.associate"); await nav(h, "All loads"); await h.click(load); await no(h, "Truck leaves"); await no(h, "Cancel load")
    await fill(h, "packageCode", TOTE); await h.click("On the truck"); await h.see("is on the truck (1 of 1)"); ok("loaded: " + await flash(h))
    await h.switch("acme.supervisor"); await nav(h, "All loads"); await h.click(load); await h.shot("t07-loaded")
    await fill(h, "trailerNumber", "TR-5521"); await fill(h, "sealNumber", "SL-90017"); await h.click("Truck leaves"); await h.see("IN_TRANSIT"); ok("left: " + await flash(h))

    # ---- on the road and delivered
    await nav(h, "On the road"); await h.click(load); await fill(h, "place", "Indianapolis"); await h.click("Record"); await h.see("Indianapolis"); ok("progress")
    agreed = datetime.date.fromisoformat(await h.t.js("[...document.querySelectorAll('dt')].find(e=>e.innerText=='Delivery agreed').nextElementSibling.innerText.trim()"))
    await fill(h, "eventType", "DELAYED"); await fill(h, "expectedDelivery", agreed + datetime.timedelta(days=2)); await fill(h, "comment", "snow"); await h.click("Record")
    await h.see("2 day(s) after the day agreed"); await h.shot("t08-late"); ok("extra: two days late")
    await fill(h, "damaged", "1"); await fill(h, "receivedBy", "J. Miller"); await h.click("Record delivery"); await h.see("the whole load is delivered"); await h.see("DAMAGED"); await h.shot("t09-delivered"); ok("signed, damaged: " + await flash(h))
    await h.mouse("document.querySelector('form[action*=settle] input[name=comment]')", "how"); await h.t.cmd("Input.insertText", text="Claim sent to the carrier"); await h.click("Settle"); await h.see("RESOLVED"); ok("settled")
    await no(h, "Approve payment")

    # ---- invoice
    await h.switch("acme.admin"); await nav(h, "All loads"); await h.click(load)
    await fill(h, "invoiceNumber", "GLF-" + N); await fill(h, "amount", "120"); await h.click("Enter invoice"); await h.see("TO_DECIDE"); await h.see("above the agreed"); await h.shot("t10-invoice"); ok("invoice: " + await flash(h))
    await fill(h, "comment", "fine"); await h.click("Approve payment"); await h.see("somebody else decides"); ok("four eyes: " + await flash(h))
    await h.switch("acme.finance"); await nav(h, "Invoices to decide"); await h.shot("t11-to-decide"); await h.click(load)
    await no(h, "Cancel load"); await fill(h, "comment", "Waiting time at the dock, agreed by phone"); await h.click("Approve payment"); await h.see("CLOSED"); await h.shot("t12-closed"); ok("finance: " + await flash(h))
    await nav(h, "Dashboard") if await there(h, "Dashboard") else await h.address("http://localhost:7116/"); await h.shot("t13-dashboard")

    # ---- order management
    await h.tab(orders_tab); await h.address(order); await h.see("signed by J. Miller"); await h.see("1 damaged"); await h.shot("t14-order"); ok("the order shows the delivery")
    print(SO, load)


sys.exit(asyncio.run(main(steps)))
