#!/usr/bin/env python3
"""The wave pages of warehouse-outbound (7115) in real Chrome, click by click, as a supervisor and as a viewer.

    uv run --no-project --with websockets python tools/ui-testing/chrome-waves.py        SHOTS=<folder> keeps the pictures

It makes four orders at DC-CHI, SO-WUI-<time>-01 to -04, plans a wave of three by ticking them, takes one out, releases the wave, plans another
and cancels it. The orders are cancelled at the end, also when a step fails. No AI, no cost.
"""
import asyncio, os, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE, os.path.join(HERE, "..", "api-testing")]
from person_driver import go, main, nav, there
from wave_orders import WaveOrders

o = WaveOrders("SO-WUI-" + time.strftime("%m%d%H%M%S"))
OB = []


def ok(step):
    print(" ok ", step, flush=True)


def box(number):
    return f"document.querySelector('input[value=\"{number}\"]')"


async def number(h):
    return (await h.t.js("location.pathname")).split("/")[-1]


async def steps(h):
    OB.extend(o.make(4))
    await go(h, "http://localhost:7115", "acme.supervisor")
    await nav(h, "Waves"); await h.see("Waiting for release"); await h.shot("w1-waves"); await h.click("Plan a wave", ["DC-CHI"])
    for x in OB:
        await h.see(x)
    await h.shot("w2-plan-top"); await h.click("Plan the wave"); await h.see("Tick at least one order"); await h.shot("w3-nothing-ticked"); ok("nothing ticked: " + (await h.t.js("document.querySelector('.alert')?.innerText") or "").strip()[:160])
    if (await h.t.js("location.pathname")).startswith("/ui/waves/WV-"):
        raise AssertionError("a wave was planned although nobody ticked an order")
    for x in OB[:3]:
        await h.mouse(box(x), x)
    await h.shot("w4-ticked"); await h.click("Plan the wave"); await h.see("PLANNED"); first = await number(h); await h.shot("w5-planned"); ok("planned " + first)
    await h.click("Take out", [OB[2]]); await h.see("REMOVED"); await h.shot("w6-taken-out"); ok("one order taken out")
    await h.click("Release the wave"); await h.see("0 of 2 (0 %)"); await h.see("RELEASED"); await h.shot("w7-released"); ok("released")
    if await there(h, "Release the wave") or await there(h, "Cancel the wave") or await there(h, "Take out"):
        raise AssertionError("a released wave still offers buttons")
    await h.click(OB[0]); await h.see(first); await h.shot("w8-order"); ok("the order names its wave")
    await nav(h, "Waves"); await h.click("Plan a wave", ["DC-CHI"]); await h.mouse(box(OB[2]), OB[2]); await h.click("Plan the wave"); await h.see("PLANNED"); second = await number(h)
    await h.mouse("[...document.getElementsByName('comment')].find(e=>e.placeholder.startsWith('Why cancel'))", "why cancel"); await h.t.cmd("Input.insertText", text="Not today")
    await h.click("Cancel the wave"); await h.see("CANCELLED"); await h.shot("w9-cancelled"); ok("cancelled " + second)
    await nav(h, "Waves"); await h.see(first); await h.shot("w10-list")
    await h.switch("acme.viewer"); await nav(h, "Waves"); await h.click("See the orders", ["DC-CHI"]); await h.see(OB[3])
    if await there(h, "Plan the wave"):
        raise AssertionError("a viewer is offered to plan a wave")
    await h.shot("w11-viewer"); ok("a viewer sees the orders and no buttons")


code = asyncio.run(main(steps))
o.clean()
print(" ok  the orders are cancelled")
sys.exit(code)
