#!/usr/bin/env python3
"""Goods with serial numbers in real Chrome, click by click: section J of docs/demo-runbook-steps.md, from the receipt to the return, and a
supervisor who names the serial number of a pick that inventory refused.

    uv run --no-project --with websockets python tools/ui-testing/chrome-serial-numbers.py        SHOTS=<folder> keeps the pictures

Three new POWERBANK-10K come in at DC-CHI, two leave, one comes back. It reads and writes one row of MySQL (see "before"). No AI, no cost.
"""
import asyncio, os, subprocess, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE, os.path.join(HERE, "..", "api-testing")]
from person_driver import fill, go, main, nav, there
from shipped_orders import WO, box_of, leave, to_picking
from wave_orders import ENV, http, must, token, wait

N = time.strftime("%m%d%H%M%S")
SO, TOTE, ONE, TWO, THREE = "UIS-" + N, "TS" + N, f"PB-{N}-1", f"PB-{N}-2", f"PB-{N}-3"
STOCK = "http://localhost:7111/ui/stock?facility=DC-CHI&item=POWERBANK-10K"


def ok(step):
    print(" ok ", step, flush=True)


async def flash(h):
    return (await h.t.js("document.querySelector('.alert')?.innerText") or "").strip().replace("\n", " ")[:200]


def value(name):
    return f"document.getElementsByName('{name}')[0].value"


async def steps(h):
    # ---- inventory: the goods come in
    await go(h, "http://localhost:7111", "acme.associate")
    await h.address(STOCK); await h.shot("s01-stock")
    for k, v in {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "itemCode": "POWERBANK-10K", "locationCode": "WH-CHI-PICK-A-A02-01-A", "quantity": "3"}.items():
        await fill(h, k, v)
    await h.mouse("[...document.querySelectorAll('textarea[name=serialNumbers]')].find(e=>e.getBoundingClientRect().height>0)", "serial numbers")
    await h.t.cmd("Input.insertText", text="\n".join((ONE, TWO, THREE))); await h.shot("s02-receive")
    await h.click("Receive"); await h.see("Received"); ok("three power banks received: " + await flash(h))

    # ---- order management: an order for one
    await go(h, "http://localhost:7114", "acme.agent"); await nav(h, "New order")
    for k, v in {"orderNumber": SO, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipName": "Midwest Grocers DC",
                 "shipLine1": "2400 Channahon Rd", "shipCity": "Joliet", "shipSubdivision": "US-IL", "shipPostalCode": "60436", "shipCountry": "US",
                 "item1": "POWERBANK-10K", "qty1": "1", "uom1": "EA", "price1": "39.90"}.items():
        await fill(h, k, v)
    await h.click("Save draft"); await h.see("DRAFT"); await h.click("Place order"); await asyncio.sleep(3); await h.address(await h.t.js("location.href")); await h.see("ALLOCATED")
    await h.switch("acme.orders"); await nav(h, "Customer orders"); await h.click(SO); await h.click("Release to warehouse"); await h.see(SO + "-F1"); ok("ordered and released: " + await flash(h))
    orders_tab = h.t.id

    # ---- warehouse: release, then pick with the serial number
    await asyncio.sleep(3); await go(h, "http://localhost:7115", "acme.supervisor"); await nav(h, "Waiting for release")
    await h.click(await h.t.js(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{SO}')).querySelector('a').innerText.trim()")); await h.click("Release to picking"); await h.see("RELEASED")
    outbound = await h.t.js("location.href")
    work = await h.t.js("[...document.querySelectorAll('a')].map(a=>a.innerText.trim()).find(t=>/^PR-.*-\\d\\d$/.test(t))")
    await h.switch("acme.associate"); await nav(h, "Open pick work (take one)"); await h.shot("s03-open-work"); await h.mouse(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{work}')).querySelector('button')", "Take"); await h.settle(); await h.see("scan the serial number of each unit"); await h.see("Confirm a pick"); await h.shot("s04-pick-form")
    await fill(h, "quantity", "1"); await fill(h, "containerBarcode", TOTE); await h.click("Confirm pick"); await h.see("SERIALS_REQUIRED"); ok("no serial number: " + await flash(h))
    await fill(h, "containerBarcode", TOTE); await fill(h, "serialNumbers", f"PB-{N}-9"); await h.click("Confirm pick"); await h.see("SERIAL_NOT_HERE"); await h.shot("s05-wrong-unit"); ok("a unit that is not there: " + await flash(h))
    if (await h.t.js(value("quantity")), await h.t.js(value("serialNumbers"))) != ("1", f"PB-{N}-9"):
        raise AssertionError("the form forgot what was scanned")
    await fill(h, "containerBarcode", TOTE); await h.mouse("document.getElementById('serialNumbers')", "serial numbers"); await h.t.js("document.activeElement.select()")
    await h.t.cmd("Input.insertText", text=ONE)
    for ty in ("keyDown", "keyUp"):  # a scanner ends every label with Enter: that must not send the form
        await h.t.cmd("Input.dispatchKeyEvent", type=ty, key="Enter", code="Enter", windowsVirtualKeyCode=13, text="\r" if ty == "keyDown" else "")
    if await there(h, "Confirm pick") != 1 or await h.t.js(value("serialNumbers")) != ONE + "\n":
        raise AssertionError("Enter after the label sent the form")
    await h.click("Confirm pick"); await h.see("Picked 1 into " + TOTE); await h.see("serial " + ONE); await h.see("ISSUED"); await h.shot("s06-picked"); ok("the right unit: " + await flash(h))
    await h.address(outbound); await h.see("serial " + ONE); await h.click("Hand off"); await h.see("STAGED"); await h.shot("s07-staged"); ok("handed off")

    # ---- shipping
    await asyncio.sleep(3); await go(h, "http://localhost:7116", "acme.associate"); await nav(h, "To weigh and book")
    await h.click(await h.t.js(f"[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('{SO}')).querySelector('a').innerText.trim()"))
    await fill(h, "carrierCode", "SBX"); await fill(h, "serviceCode", "GROUND"); await h.click("Use this service"); await fill(h, "weight", "0.4"); await h.click("Weigh")
    await h.click("Book and print labels"); await h.see("BOOKED"); await h.click("Put on the carrier's manifest"); await h.see("MANIFESTED")
    await h.switch("acme.supervisor"); await h.click("Manifests")
    await h.click(await h.t.js("[...document.querySelectorAll('tr')].find(r=>r.innerText.includes('SBX')&&r.innerText.includes('OPEN')).querySelector('a').innerText.trim()"))
    await h.click("Close and ship"); await h.see("CLOSED"); ok("shipped: " + await flash(h))

    # ---- order management: what left, and what comes back
    await asyncio.sleep(3); await h.tab(orders_tab); await h.switch("acme.agent"); await nav(h, "Customer orders"); await h.click(SO); await h.see("SHIPPED"); await h.see("serial " + ONE); await h.shot("s08-order")
    ok("the order shows the unit that left")
    await h.click("Return goods"); await fill(h, "qty_1", "1"); await fill(h, "reason_1", "DEFECTIVE"); await h.click("Request return"); await h.see("AUTHORIZED")
    rma = (await h.t.js("location.pathname")).split("/")[-1]
    await h.switch("acme.associate"); await nav(h, "On their way"); await h.click(rma); await h.see("shipped: " + ONE); await h.shot("s09-arrival")
    await fill(h, "location_1", "WH-CHI-QA-QA-01"); await fill(h, "serials_1", TWO); await h.click("Record arrival"); await h.see("SERIAL_NOT_SHIPPED"); await h.shot("s10-other-unit"); ok("another unit: " + await flash(h))
    await fill(h, "location_1", "WH-CHI-QA-QA-01"); await fill(h, "serials_1", ONE); await h.click("Record arrival"); await h.see("IN_STOCK"); await h.shot("s11-arrived"); ok("the right unit is back: " + await flash(h))

    # ---- before: an order that was released before serial numbers were asked for
    old = "UIS-OLD-" + N
    ob, ((w, p),) = to_picking(old, [("POWERBANK-10K", 1, 39.9)])
    subprocess.run(["mysql", "-h127.0.0.1", "-u" + ENV["SCM_LOCAL_DB_USER"].strip("'\""), "-e", f"update scm_picking_db.pick_line set serial_required = 0 where id = {int(p['id'])}"],
                   check=True, env={**os.environ, "MYSQL_PWD": ENV["SCM_LOCAL_DB_PASSWORD"].strip("'\"")})
    assoc = token("scm-test-wo-acme-associate")
    must("old pick", http("POST", f"{WO}/pick-work/{w}/confirm", assoc, {"pickLineId": p["id"], "quantity": 1, "containerBarcode": box_of(old)}))
    wait("refused", lambda: must("work", http("GET", f"{WO}/pick-work/{w}", assoc))["confirmations"][0]["status"] == "FAILED")
    url = f"http://localhost:7115/ui/pick-work/{w}"
    await go(h, "http://localhost:7115", "acme.associate"); await h.address(url); await h.see("FAILED")
    if await there(h, "Correct and send"):
        raise AssertionError("an associate is offered the correction")
    await h.switch("acme.supervisor"); await h.address(url); await h.shot("s12-refused-pick"); await fill(h, "serialNumbers", THREE); await h.click("Correct and send"); await h.see("sent to inventory again")
    await h.see("ISSUED"); await h.see("serial " + THREE); await h.shot("s13-corrected"); ok("a supervisor names the unit: " + await flash(h))
    leave(old, ob); ok("and it leaves")


sys.exit(asyncio.run(main(steps)))
