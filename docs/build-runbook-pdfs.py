"""Builds the runbook PDFs in this folder from their text files, so that a PDF never says something else than its text.

    uv run --no-project --with websockets --with markdown python docs/build-runbook-pdfs.py

Needs Google Chrome.
"""
import asyncio, base64, datetime, html, json, re, shutil, subprocess, tempfile, urllib.request
from pathlib import Path

import markdown
import websockets

DOCS = Path(__file__).resolve().parent
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
BOOKS = [("setup-runbook.md", "Setup Runbook"), ("demo-runbook.md", "Full Demo Runbook"), ("demo-walkthrough.md", "Procure-to-Ship Walkthrough")]
CSS = """
@page{size:Letter;margin:18mm 17mm}*{box-sizing:border-box;-webkit-print-color-adjust:exact;print-color-adjust:exact}
body{margin:0;font:10.3pt/1.5 "Helvetica Neue",Arial,sans-serif;color:#1f2a44}
.head{background:linear-gradient(120deg,#0b1a45,#1f3a93 60%,#3b5bdb);color:#fff;border-radius:3mm;padding:9mm 9mm 8mm;margin-bottom:7mm}
.head small{font-size:10.5pt;opacity:.85}.head h1{margin:1mm 0 0;font-size:25pt;line-height:1.2;color:#fff}
h2{font-size:16.5pt;color:#14295f;border-bottom:2px solid #3b5bdb;padding-bottom:1.6mm;margin:9mm 0 3mm;break-after:avoid}
h3{font-size:12.6pt;color:#1f3a93;margin:6mm 0 2mm;break-after:avoid}hr{display:none}
p{margin:0 0 3mm;orphans:3;widows:3}ul,ol{margin:0 0 3mm;padding-left:7mm}li{margin-bottom:1.1mm}a{color:#2447b8;text-decoration:none}
code{font:8.9pt Menlo,monospace;background:#eef2fb;border-radius:3px;padding:.3mm 1mm;overflow-wrap:break-word}td code{padding:0;background:none}
pre{background:#f4f6fc;border:1px solid #dbe1f0;border-radius:2mm;padding:3mm;white-space:pre-wrap;break-inside:avoid;margin:0 0 3mm}
pre code{background:none;padding:0;font-size:7.9pt}pre.wide code{font-size:6.3pt}
table{width:100%;border-collapse:collapse;margin:0 0 4mm;font-size:9.3pt}thead{display:table-header-group}
th{background:#14295f;color:#fff;text-align:left;padding:1.8mm 2.2mm}td{padding:1.6mm 2.2mm;border-bottom:1px solid #dbe1f0;vertical-align:top}
tr{break-inside:avoid}tbody tr:nth-child(even){background:#f7f9fd}
"""


def lists_apart(text: str) -> str:
    """A list right under a sentence is a list on GitHub; this converter needs an empty line between them."""
    out, code = [], False
    item = re.compile(r"([-*]|\d+\.) ")
    for line in text.splitlines():
        if line.startswith("```"):
            code = not code
        before = out[-1] if out else ""
        if not code and item.match(line) and before.strip() and not item.match(before) and not before.startswith((" ", "#", "|", "```")):
            out.append("")
        out.append(line)
    return "\n".join(out) + "\n"


async def pdf(page: Path, out: Path, name: str, port: int) -> None:
    prof = tempfile.mkdtemp()
    ch = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={port}", f"--user-data-dir={prof}", "--no-first-run", page.as_uri()],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(80):
            try:
                t = [x for x in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/json").read()) if x["type"] == "page"][0]
                break
            except Exception:
                await asyncio.sleep(.25)
        async with websockets.connect(t["webSocketDebuggerUrl"], max_size=None) as ws:
            await asyncio.sleep(.5)
            foot = ('<div style="width:100%;font:8px Helvetica,Arial;color:#6b7694;padding:0 17mm;display:flex;justify-content:space-between">'
                    f'<span>Rollingstone SCM · {name}</span><span class="pageNumber"></span></div>')
            await ws.send(json.dumps({"id": 1, "method": "Page.printToPDF", "params": dict(
                preferCSSPageSize=True, printBackground=True, displayHeaderFooter=True, headerTemplate="<span></span>", footerTemplate=foot,
                generateDocumentOutline=True, generateTaggedPDF=True)}))
            while (r := json.loads(await asyncio.wait_for(ws.recv(), 60))).get("id") != 1:
                pass
        out.write_bytes(base64.b64decode(r["result"]["data"]))
    finally:
        ch.terminate()
        ch.wait(20)
        shutil.rmtree(prof, ignore_errors=True)
    print(out.name, out.stat().st_size)


async def main() -> None:
    day = datetime.date.today().strftime("%-d %B %Y")
    for i, (src, name) in enumerate(BOOKS):
        text = re.sub(r"^# .*\n", "", (DOCS / src).read_text(), count=1)
        text = lists_apart(text)
        body = markdown.markdown(text, extensions=["tables", "fenced_code", "sane_lists"])
        body = re.sub(r"<pre>(?=<code[^>]*>(?:(?!</code>).)*?[^\n]{100})", "<pre class=wide>", body, flags=re.S)
        page = Path(tempfile.mkdtemp()) / "page.html"
        page.write_text(f'<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>Rollingstone SCM - {html.escape(name)}</title><style>{CSS}</style></head>'
                        f'<body><div class="head"><small>Rollingstone SCM · {day}</small><h1>{html.escape(name)}</h1></div>{body}</body></html>')
        await pdf(page, DOCS / f"Rollingstone SCM - {name}.pdf", name, 19371 + i)
        shutil.rmtree(page.parent)


asyncio.run(main())
