#!/usr/bin/env python3
"""The return pages of order-management (7114) in real Chrome, click by click: customer service, dock, quality, order manager, viewer.

    uv run --no-project --with websockets python tools/ui-testing/chrome-returns.py        SHOTS=<folder> keeps the pictures

It ships one order from DC-CHI first (SO-RUI-<time>) and returns it in two returns: one the policy authorizes, one an order manager decides.
Everything is graded fit for sale but 1 cloth, which is scrapped. No AI, no cost.
"""
import asyncio, os, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE, os.path.join(HERE, "..", "api-testing")]
from person_driver import fill, go, main, nav, there
from shipped_orders import put_away, ship

SO = "SO-RUI-" + time.strftime("%m%d%H%M%S")
GRADE = "[...document.querySelectorAll('form')].filter(f=>f.action.endsWith('/grade'))[0]"


def ok(step):
    print(" ok ", step, flush=True)


async def none(h, *texts):
    for t in texts:
        if await there(h, t):
            raise AssertionError(f"'{t}' is offered although it should not be, at " + await h.t.js("location.href"))


async def flash(h):
    return (await h.t.js("document.querySelector('.alert')?.innerText") or "").strip().replace("\n", " ")[:170]


async def steps(h):
    picked = ship(SO, [("COLA-330-CAN", 6, 0.65), ("CLOTH-MICROFIBER-3PK", 60, 12.5)], taxTotal=20, freightTotal=15)
    lot = picked["COLA-330-CAN"][0][0]
    ok("shipped " + SO)
    await go(h, "http://localhost:7114", "acme.agent")
    await h.see("Returns"); await h.shot("r01-dashboard")
    await nav(h, "Customer orders"); await h.click(SO); await h.shot("r02-order"); await h.click("Return goods"); await h.see("Can come back"); await h.shot("r03-form")
    await h.click("Request return"); await h.see("Enter the quantity"); ok("nothing entered: " + await flash(h))
    await fill(h, "qty_1", "2"); await h.click("Request return"); await h.see("reason is required"); ok("no reason: " + await flash(h))
    if await h.t.js("document.getElementsByName('qty_1')[0].value") != "2":
        raise AssertionError("the form forgot what was typed")
    await fill(h, "reason_1", "DAMAGED"); await fill(h, "qty_2", "3"); await fill(h, "reason_2", "NO_LONGER_NEEDED"); await fill(h, "trackingNumber", "1ZRUI"); await h.shot("r04-filled")
    await h.click("Request return"); await h.see("is authorized by the return policy"); rma = (await h.t.js("location.pathname")).split("/")[-1]; await h.shot("r05-authorized"); ok(rma + ": " + await flash(h))
    await none(h, "Record arrival", "Authorize return", "Save grade")
    await nav(h, "New return"); await fill(h, "order", SO); await h.click("Look up"); await fill(h, "qty_2", "55"); await fill(h, "reason_2", "WRONG_ITEM"); await h.click("Request return")
    await h.see("An order manager has to decide"); big = (await h.t.js("location.pathname")).split("/")[-1]; await h.shot("r06-to-decide"); ok(big + ": " + await flash(h))
    await none(h, "Authorize return", "Reject return")

    await h.switch("acme.associate"); await nav(h, "On their way"); await h.click(rma); await h.see("Goods arrived"); await h.shot("r07-arrival-form")
    await fill(h, "location_1", "NO-SUCH-PLACE"); await fill(h, "lot_1", lot); await fill(h, "location_2", "WH-CHI-QA-QA-01"); await h.click("Record arrival")
    await h.see("Inventory refused something"); await h.shot("r08-refused"); ok("wrong location: " + await flash(h))
    await fill(h, "locationCode", "WH-CHI-QA-QA-01"); await h.click("Correct and send"); await h.see("Corrected and sent"); await h.see("IN_STOCK"); await h.shot("r09-in-stock"); ok("corrected")
    await none(h, "Save grade", "Pay refund")

    await h.switch("acme.quality"); await nav(h, "To grade"); await h.click(rma); await h.see("What you saw"); await h.shot("r10-grade")
    await fill(h, "grade", "C", GRADE); await h.click("Save grade"); await h.see("GRADE_NOT_SELLABLE"); ok("damaged, for sale: " + await flash(h))
    await fill(h, "disposition", "RESTOCK", GRADE); await h.click("Save grade"); await h.see("DONE")
    await fill(h, "quantity", "1", GRADE); await fill(h, "grade", "D", GRADE); await fill(h, "disposition", "SCRAP", GRADE); await fill(h, "disposalMethod", "RECYCLE", GRADE)
    await fill(h, "comment", "torn", GRADE); await h.click("Save grade"); await h.see("SCRAP (RECYCLE)"); await h.shot("r11-one-scrapped")
    await h.click("Save grade"); await h.see("PROPOSED"); await h.shot("r12-refund-proposed"); ok("graded: " + await flash(h))
    await none(h, "Pay refund", "Save grade")

    await h.switch("acme.orders"); await nav(h, "Refunds to decide"); await h.click(rma); await h.see("Pay refund"); await h.click("Pay refund"); await h.see("simulated provider"); await h.see("CLOSED"); await h.shot("r13-closed"); ok("paid: " + await flash(h))
    await nav(h, "To decide"); await h.click(big); await h.click("Authorize return"); await h.see("AUTHORIZED"); await h.shot("r14-approved"); ok("approved: " + await flash(h))
    await h.switch("acme.supervisor"); await nav(h, "On their way"); await h.click(big); await fill(h, "location_1", "WH-CHI-QA-QA-01"); await h.click("Record arrival"); await h.see("IN_STOCK")
    await fill(h, "disposition", "SCRAP", GRADE); await fill(h, "disposalMethod", "DESTROY", GRADE); await h.click("Save grade"); await h.see("FOUR_EYES"); ok("receiver scraps: " + await flash(h))
    await h.click("Save grade"); await h.see("PROPOSED"); await h.shot("r15-supervisor")
    await h.switch("acme.orders"); await nav(h, "Refunds to decide"); await h.click(big)
    await h.mouse("[...document.querySelectorAll('form')].find(f=>f.action.endsWith('/reject')).querySelector('input[name=comment]')", "why nothing")
    await h.t.cmd("Input.insertText", text="Credited by phone"); await h.click("Reject refund"); await h.see("nothing is paid back"); await h.see("CLOSED"); ok("refund rejected: " + await flash(h))
    await nav(h, "Customer orders"); await h.click(SO); await h.see(rma); await h.see(big); await h.shot("r16-order-with-returns"); ok("the order lists its returns")
    await nav(h, "Return policies"); await h.see("STANDARD"); await h.shot("r17-policies"); await h.click("B2B"); await h.see("Restocking"); await h.shot("r18-policy")
    await h.switch("acme.viewer"); await nav(h, "All returns"); await h.click(rma)
    await none(h, "Record arrival", "Pay refund", "Save grade", "Save tracking", "Send again"); await h.shot("r19-viewer"); ok("a viewer sees it and no buttons")


code = asyncio.run(main(steps))
for i in ("COLA-330-CAN", "CLOTH-MICROFIBER-3PK"):
    put_away(i)
print(" ok  what came back is put away")
sys.exit(code)
