"""Builds docs/Rollingstone SCM - System Guide.pdf from this folder.

    platform-services/agent-runtime/.venv/bin/python docs/system-guide/build.py

The user interface steps of section 5 come from docs/demo-runbook-steps.md.
Needs Google Chrome. Diagrams: architecture.html and ai-flow.html, rendered to img/ with Chrome's --screenshot.
"""
import asyncio, base64, html, json, re, shutil, subprocess, tempfile, urllib.request
from pathlib import Path
import websockets

HERE = Path(__file__).resolve().parent
DOCS = HERE.parent
OUT = DOCS / "Rollingstone SCM - System Guide.pdf"
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
def md(s):
    s = html.escape(s, quote=False)
    s = re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", s)
    s = re.sub(r"`(.+?)`", r"<code>\1</code>", s)
    return re.sub(r"(https?://[^\s)]+)", r'<a href="\1">\1</a>', s)

def table(head, rows, widths=None, cls=""):
    col = "".join(f'<col style="width:{w}%">' for w in widths) if widths else ""
    return (f'<table class="{cls}"><colgroup>{col}</colgroup><thead><tr>' + "".join(f"<th>{h}</th>" for h in head) + "</tr></thead><tbody>"
            + "".join("<tr>" + "".join(f"<td>{md(str(c))}</td>" for c in r) + "</tr>" for r in rows) + "</tbody></table>")

def fig(name, caption, cls=""):
    return f'<figure class="{cls}"><img src="img/{name}"><figcaption>{md(caption)}</figcaption></figure>'

# ---- steps ----------------------------------------------------------------------------------------------------------
src = (DOCS / "demo-runbook-steps.md").read_text()
parts = {m[0]: m[1] for m in re.findall(r"^## ([A-K])\. [^\n]*\n(.*?)(?=^## |\Z)", src, re.S | re.M)}
B = parts["B"]
for step, mark in ((r"66\. ", "@@run"), (r"68\. ", "@@inbox"), (r"70\. ", "@@order")):
    B, k = re.subn(rf"(?m)^({step}.*)$", rf"\1\n{mark}", B)
    assert k == 1, step
D = parts["D"]
D = re.sub(r"^93\. .*\n", "@@audit\n", D, flags=re.M)
D = re.sub(r"^(94\. .*\n)", r"\1@@integrity\n", D, flags=re.M)
FIGS = {"@@audit": fig("audit-run.jpg", "The evidence of Riley's run: 5 Claude calls, 6 tool calls, 1 approved change, $0.149926. One tool call failed because Riley used a wrong owner code; Riley then found the stock another way.", "shot"),
        "@@integrity": fig("integrity.jpg", "The Integrity page, with the checks of the evidence chain.", "shot"),
        "@@run": fig("run-decision.jpg", "From proposal to final answer, 29 December 2026.", "shot tall"),
        "@@inbox": fig("approval.jpg", "The same request in the approval inbox, after acme.buyer approved it.", "shot"),
        "@@order": fig("order.jpg", "The purchase order the approval created: PO-261229-QRA0XX, a draft that still needs the normal purchasing approval.", "shot")}
n = 0
def steps(text):
    global n
    out, open_ = [], False
    first = re.search(r"^(\d+)\. ", text, re.M)            # the guide counts on: "repeat steps 104 to 110" must follow
    shift = n + 1 - int(first[1]) if first and int(first[1]) > 1 else 0
    text = re.sub(r"steps (\d+) to (\d+)", lambda m: f"steps {int(m[1]) + shift} to {int(m[2]) + shift}", text)
    for line in text.strip().splitlines():
        line = line.strip()
        m = re.match(r"\d+\. (.*)", line)
        if m:
            n += 1
            if not open_: out.append(f'<ol start="{n}">'); open_ = True
            out.append(f'<li value="{n}">{md(m[1])}</li>')
            continue
        if open_: out.append("</ol>"); open_ = False
        if line.startswith("### "): out.append(f"<h4>{md(line[4:])}</h4>")
        elif line in FIGS: out.append(FIGS[line])
        elif line: out.append(f"<p>{md(line)}</p>")
    if open_: out.append("</ol>")
    return "\n".join(out)

SA = steps(parts["A"]); SB = steps(B); SC = steps(parts["C"]); SD = steps(D); SE = steps(parts["E"]); SF = steps(parts["F"]); SG = steps(parts["G"]); SH = steps(parts["H"]); SI = steps(parts["I"]); SJ = steps(parts["J"]); SK = steps(parts["K"])

# ---- content --------------------------------------------------------------------------------------------------------
F = [("platform-management-service", 7101, "The control plane: tenants and their status. Every other service uses the tenant id published here."),
 ("audit-service", 7102, "The central, append-only audit trail of all services: stored once, searched and exported."),
 ("api-gateway", 7100, "The front door for API clients. Routes per tenant are kept in MySQL and changed only with a second person's approval."),
 ("reference-data-service", 7103, "Countries, currencies and exchange rates, units of measure, payment terms, Incoterms, calendars, reason codes."),
 ("enterprise-service", 7104, "Legal entities, organizations, regions and facilities, and the networks between them."),
 ("item-service", 7105, "Items, packaging, barcodes, kits, tariff codes, and handling, temperature and hazmat profiles."),
 ("supplier-service", 7106, "Suppliers and their sites, qualification, contracts, lead times and contract prices."),
 ("warehouse-config-service", 7107, "Warehouse layout: zones, aisles, racks, locations, dock doors, equipment and strategies."),
 ("customer-master-service", 7108, "Customers, accounts, addresses, delivery preferences, credit holds and consent."),
 ("carrier-master-service", 7109, "Carriers, their services and limits, lanes, rate cards and compliance documents."),
 ("store-master-service", 7110, "Retail stores: departments, opening hours, assortments, supply sources and online-order services."),
 ("inventory-service", 7111, "Stock by facility, item, location, lot and status, with an append-only ledger of every change.")]
P1 = [("purchase-order-service", 7112, "Purchase orders: submit, approve, issue to the supplier, change, receive and close."),
 ("inbound-service", 7113, "Supplier shipping notices, receipts at the dock and putaway into storage."),
 ("order-management-service", 7114, "Customer orders: draft, place with stock reserved, hold, backorder, release and close. Customer returns: request, arrival, grading and refund."),
 ("warehouse-outbound-service", 7115, "Released orders: waves, pick work, picking into totes and hand-off to shipping."),
 ("shipping-service", 7116, "Shipments: weigh, book a carrier, print labels, and ship by closing the manifest. Truck loads: plan, price, offer, load, follow to the signed delivery, check the invoice. Carriers are simulated.")]
P2 = [("mcp-gateway", 7117, "The only door AI employees use to reach the business services. Checks the grant and records every tool call."),
 ("approval-inbox", 7118, "Where people approve or reject what AI employees propose. Approved changes are carried out as the person who approved."),
 ("llm-gateway", 7119, "The only door to Claude. Checks budgets, picks the model and records the tokens and cost of every call."),
 ("agent-runtime", 7120, "Where AI employees work: tasks, live runs, questions to colleagues, schedules and pause."),
 ("ai-audit", 7121, "Tamper-evident evidence of every AI run, put back together from the events of the other services.")]
P3 = [("ai-workers", 7122, "The daily work of Kai, Riley, Morgan and Quinn. Plain rules find the cases, the AI employee advises, a person decides, and the service follows each case to its result.")]
svc = lambda rows: table(["Service", "Port", "What it does"], [(f"**{a}**", b, c) for a, b, c in rows], [28, 8, 64])

DBS = [("platform-management-service","scm_platform_db",20),("audit-service","scm_audit_db",12),("api-gateway","scm_gateway_db",17),("reference-data-service","scm_reference_db",24),
 ("enterprise-service","scm_enterprise_db",25),("item-service","scm_item_db",24),("supplier-service","scm_supplier_db",24),("warehouse-config-service","scm_warehouse_config_db",28),
 ("customer-master-service","scm_customer_db",26),("carrier-master-service","scm_carrier_db",29),("store-master-service","scm_store_db",27),("inventory-service","scm_inventory_db",34),
 ("purchase-order-service","scm_purchase_order_db",31),("inbound-service","scm_inbound_db",32),("inbound-service","scm_asn_db",27),("order-management-service","scm_order_management_db",35),("order-management-service","scm_returns_db",35),
 ("warehouse-outbound-service","scm_warehouse_outbound_order_db",30),("warehouse-outbound-service","scm_picking_db",29),("warehouse-outbound-service","scm_wave_db",37),("shipping-service","scm_shipping_db",36),("shipping-service","scm_transportation_execution_db",34),("mcp-gateway","scm_mcp_registry_db",32),
 ("approval-inbox","scm_ai_hitl_db",32),("llm-gateway","scm_llm_gateway_db",32),("llm-gateway","scm_ai_cost_db",32),("agent-runtime","scm_ai_agent_registry_db",33),("agent-runtime","scm_ai_orchestration_db",36),("ai-audit","scm_ai_audit_db",32),
 ("ai-workers","scm_ai_inventory_db",32),("ai-workers","scm_ai_procurement_db",33),("ai-workers","scm_ai_fulfillment_db",33),("ai-workers","scm_ai_wave_db",33)]
assert len(DBS) == 33

PAGES = json.loads((HERE / "pages.json").read_text()) if (HERE / "pages.json").exists() else {}
toc = [("s1", "1", "Phases", 0), ("s2", "2", "Services in each phase", 0), ("s3", "3", "Architecture", 0), ("s4", "4", "Layers", 0),
 ("s4a", "4.A", "Keycloak", 1), ("s4b", "4.B", "MySQL databases", 1), ("s4c", "4.C", "Spring Boot services", 1), ("s4d", "4.D", "Python MCP servers", 1), ("s4e", "4.E", "Python agentic UI", 1), ("s4f", "4.F", "Other parts", 1),
 ("s5", "5", "Testing the whole system in the browser", 0), ("s5a", "5.A", "Procure to ship", 1), ("s5b", "5.B", "The AI employees complete tasks", 1), ("s5c", "5.C", "The numbers", 1), ("s5d", "5.D", "What the AI did, and the proof", 1), ("s5e", "5.E", "Kai and a stock difference", 1), ("s5f", "5.F", "Riley and a shortage", 1), ("s5g", "5.G", "Morgan and an order that waits for stock", 1), ("s5h", "5.H", "Quinn and the orders to pick", 1), ("s5i", "5.I", "A customer sends goods back", 1), ("s5j", "5.J", "Goods with serial numbers", 1), ("s5k", "5.K", "An order that goes by truck", 1)]
TOC = "".join(f'<a class="toc l{l}" href="#{i}"><span>{num}</span><b>{t}</b><i></i><em>{PAGES.get(i, "")}</em></a>' for i, num, t, l in toc)

BODY = f"""
<section class="cover"><div class="brand">Rollingstone SCM</div><h1>System Guide</h1><p class="sub">Phases, services, architecture, layers, and a step-by-step test of the whole system in the browser</p>
<div class="facts"><div><b>23</b>services</div><div><b>33</b>databases</div><div><b>4</b>AI employees</div><div><b>26</b>AI tools</div></div><p class="date">1 January 2027<br>Phases 1, 2 and 3 built, Phase 4 started</p></section>

<section><h2 class="plain">Contents</h2>{TOC}</section>

<section id="s1"><h2><span>1</span>Phases</h2>
<p>Rollingstone SCM is a supply chain system that many companies (tenants) share, each seeing only its own data. It is built one service at a time, in phases.</p>
{table(["Phase", "What it adds", "Status"], [
 ("**Foundation**", "The platform itself, the master data every business step relies on, and inventory. 12 services.", "Complete"),
 ("**Phase 1: Procure to ship**", "The transactions: buy, receive, store, sell, pick and ship. 5 services.", "Complete"),
 ("**Phase 2: AI workforce foundation**", "AI employees that work with Claude, propose changes, wait for a person's approval and leave evidence. 5 services.", "Complete. Signed off 29 December 2026 with live Claude."),
 ("**Phase 3: AI workers**", "The AI inventory controller, AI buyer and AI order desk clerk take on full daily work: they find their own cases and follow them to the result. 1 service.", "Complete. Signed off 31 December 2026 with live Claude."),
 ("**Phase 4: Backlog**", "AI wave planner, customer returns and transportation; then store replenishment, demand planning, cycle counting and quality, billing, EDI and portals. Ranked again every month.", "Started. The wave planner, returns, serial numbers at picking and transportation are built.")], [27, 50, 23])}
<p>In Phase 2 three AI employees do a task when a person gives it to them. In Phase 3 they also find their own work. Phase 4 adds a fourth, Quinn, who plans the waves for the pickers, and customer returns: from the request to the refund. Goods with serial numbers are followed unit by unit, from the pick to the customer and back. Heavy orders go by truck: at the contract price, to the signed delivery, with the carrier's invoice checked.</p></section>

<section id="s2"><h2><span>2</span>Services in each phase</h2>
<h3>Foundation</h3>{svc(F)}
<h3>Phase 1: Procure to ship</h3>{svc(P1)}
<h3>Phase 2: AI workforce foundation</h3>{svc(P2)}
<h3>Phase 3: AI workers</h3>{svc(P3)}
<h3>Phase 4: Backlog</h3><p>Phase 4 has no service of its own so far. The wave planner is part of warehouse-outbound-service and ai-workers, customer returns are part of order-management-service.</p></section>

<section id="s3"><h2><span>3</span>Architecture</h2>
{fig("architecture.png", "The system at a glance. The number on each box is the service's port.", "wide")}
<h3>How it fits together</h3>
<ul><li><b>One job per service.</b> Each service has its own web pages, REST API and database. No service reads another service's database; it calls the API or listens to events.</li>
<li><b>Tenants stay apart.</b> The tenant comes from the signed-in person's token, never from what they type.</li>
<li><b>Nothing gets lost between services.</b> A change and its event are saved together, and the event is then sent to Kafka. If the receiving service is down, it catches up later. Repeated messages do no harm.</li>
<li><b>Important changes need two people.</b> For example, the person who submits a purchase order cannot approve it.</li>
<li><b>Everything is audited.</b> Services send audit events to audit-service.</li></ul>
<h3>How an AI employee completes a task</h3>
{fig("ai-flow.png", "From a task in plain words to a finished change with evidence.", "wide")}
<ul><li><b>AI employees never change business data themselves.</b> They propose; a person approves.</li>
<li><b>The approver's own rights apply.</b> The change is made as the person who approved, so they can only approve what they may do.</li>
<li><b>Spending has a hard stop.</b> llm-gateway refuses a Claude call that would go over the daily or monthly budget.</li></ul>
<h3>How an AI worker follows a case</h3>
{table(["Worker", "Finds", "Proposes", "Who decides"], [("**Kai**, stock","Counts that differ from the books, and differences with another system","Accept the count, count again, or reject it","Inventory controller"),("**Riley**, buying","Stock below the reorder level the buyers set","A purchase order with the best supplier for that warehouse","Buyer"),("**Morgan**, orders","Customer orders that wait for stock","Reserve again, ship from another warehouse, ship the reserved part, or wait until a day","Order manager"),("**Quinn**, waves","Orders that wait at a warehouse to be picked","Which orders go to picking together now","Warehouse supervisor or manager")], [16, 30, 34, 20])}
<ul><li><b>Finding costs nothing.</b> Plain rules find the cases. Claude is asked only once a case needs judgement.</li>
<li><b>One problem, one case.</b> A case is followed until the stock, the purchase order or the customer order shows the result.</li>
<li><b>Nothing is forced.</b> When no proposal makes sense, the AI worker says so and what a person should do.</li></ul>
{fig("morgan-case.jpg", "A case of Morgan with live Claude, 31 December 2026: found, judged, approved and carried out.", "shot")}</section>

<section id="s4"><h2><span>4</span>Layers</h2>
<h3 id="s4a">A. Keycloak: who may do what</h3>
<p>Keycloak 26.2.5 signs in every person, service and AI employee. Everything lives in one realm, <code>rollingstone-scm</code>.</p>
<ul><li><b>People</b> sign in once and can then open all 23 services. Their token carries their tenant and roles.</li>
<li><b>37 roles</b> describe jobs, such as <code>procurement-buyer</code>, <code>warehouse-supervisor</code>, <code>ai-agent-operator</code> and <code>auditor</code>.</li>
<li><b>Each service</b> accepts only tokens that were issued for it.</li>
<li><b>Each AI employee</b> has its own identity, such as <code>scm-agent-acme-buyer</code>, and the role <code>ai-agent</code>.</li>
<li><b>Token exchange</b> lets mcp-gateway act for the AI employee, and approval-inbox for the person who approved.</li></ul>
<p>The people used in section 5, all of tenant ACME:</p>
{table(["User name", "Name", "Role"], [("`acme.buyer`","Bianca Okafor","Buyer"),("`acme.buyer2`","Daniel Reyes","Buyer (second person)"),("`acme.associate`","Arjun Mehta","Warehouse associate"),("`acme.supervisor`","Grace Okafor","Warehouse supervisor"),("`acme.agent`","Avery Agent","Customer service agent"),("`acme.orders`","Priya Nair","Order manager"),("`acme.ai.operator`","Omar Haddad","AI operator: gives AI employees tasks"),("`acme.ai.governor`","Grace Okafor","AI governance: budgets, grants, pause"),("`acme.controller`","Tom Hughes","Inventory controller"),("`acme.auditor`","Priya Nair","Auditor")], [28, 27, 45], "tight")}
<h3 id="s4b" class="new">B. MySQL databases</h3>
<p>One MySQL server holds {len(DBS)} databases with {sum(d[2] for d in DBS)} tables. Each database belongs to one service. Each service creates and updates its own tables when it starts.</p>
{table(["Service", "Database", "Tables"], [(a, f"`{b}`", c) for a, b, c in DBS], [42, 46, 12], "tight")}
<h3 id="s4c">C. Spring Boot services: the REST servers</h3>
<p>The 17 services of the foundation and Phase 1 are Java 21 applications on Spring Boot 4.2. One of them, api-gateway, uses Spring Cloud Gateway to forward API clients to the right service. Each one offers:</p>
<ul><li><b>A REST API</b> under <code>/api/v1</code>, protected by Keycloak tokens, with its documentation in the browser.</li>
<li><b>Web pages</b> for people, on the same port.</li>
<li><b>An intern guide</b> that explains the service, in its top menu.</li>
<li><b>Safe changes:</b> a repeated request is not carried out twice, and two people cannot overwrite each other's work.</li></ul>
<h3 id="s4d">D. Python MCP servers: the AI employees' tools</h3>
<p>MCP is an open standard for giving AI models tools. mcp-gateway (port 7117) runs four MCP servers with 26 tools. Nineteen tools only read. Seven propose a change, which goes to the approval inbox.</p>
{table(["Server", "Reads", "Proposes"], [("**inventory**","`get_item_availability` `list_stock_balances` `list_inventory_holds` `list_inventory_transactions` `find_stock_by_facility` `list_count_variances` `get_count_variance` `get_inventory_reconciliation`","`propose_inventory_adjustment` `propose_variance_decision` `propose_stock_count`"),("**orders**","`get_sales_order` `list_sales_orders` `list_backorders` `list_fulfillment_orders`","`propose_order_hold` `propose_backorder_plan`"),("**procurement**","`get_purchase_order` `list_purchase_orders` `list_expected_receipts` `find_supply_options`","`propose_purchase_order`"),("**warehouse**","`list_waiting_orders` `list_waves` `get_wave`","`propose_wave`")], [15, 53, 32])}
<p>An AI employee can use a tool only if it was granted to that employee. Governance staff can switch a tool or a grant off.</p>
<h3 id="s4e">E. Python agentic UI: where people work with AI employees</h3>
<p>The six AI services are written in Python 3.12, with Flask web pages. agent-runtime (port 7120) is the main one: you give a task and watch every step live. It uses LangGraph to save each step, so a run can wait for days for an approval and then continue. ai-workers (port 7122) shows the cases the AI employees find themselves.</p>
{table(["AI employee", "Job", "May ask", "Proposes"], [("**Riley**, AI Buyer","Checks stock, purchase orders and expected receipts","Kai","Purchase orders"),("**Morgan**, AI Order Desk","Finds backorders and orders at risk, and explains why","Kai, Riley","Order holds, plans for orders that wait for stock"),("**Kai**, AI Inventory Controller","Keeps stock records right: lots, holds, transactions","Riley","Inventory adjustments, answers to count differences"),("**Quinn**, AI Wave Planner","Decides which waiting orders are picked together, and why","-","Waves")], [27, 39, 14, 20])}
<p>Tenant GLOBEX has its own AI buyer, which sees only GLOBEX data.</p>
{fig("employees.jpg", "The AI employees page of agent-runtime.", "shot")}
<h3 id="s4f">F. Other parts</h3>
{table(["Part", "What it is for"], [("**Apache Kafka 4.1**","Carries events between services: 19 topics, one per publishing service, and the shared audit topic `scm.audit.events.v1`. Runs in Docker."),("**Claude API**","The AI model behind the AI employees, reached only through llm-gateway. The default model is Claude Opus 5.5. The live runs of 29 December 2026 cost between $0.10 and $0.33 each."),("**Simulated Claude**","llm-gateway can answer without Claude, for tests and practice at no cost."),("**Budgets**","For ACME: $25 a day and $250 a month in total, and $10 a day and $100 a month for each AI employee."),("**Evidence chain**","ai-audit links every piece of evidence to the one before it, checks the chain daily and places a signed copy of its latest entry in audit-service."),("**Test tools**","Postman collections test the APIs, and browser scripts test the web pages.")], [24, 76])}</section>

<section id="s5"><h2><span>5</span>Testing the whole system in the browser</h2>
<p>Password for every user: the demo password.<br><b>Switch user</b> = click the name at the top right → <b>Sign out (ends Keycloak session)</b> → <b>Sign in</b> → type the user name and password.<br>Replace <code>&lt;n&gt;</code> with any short number, for example <code>0412</code>.</p>
<h3 id="s5a">A. Procure to ship</h3>{SA}
<h3 id="s5b" class="new">B. The AI employees complete tasks</h3>{SB}
<h3 id="s5c">C. The numbers</h3><p>Sign in as <code>acme.ai.governor</code> unless a step names another user.</p>{SC}
<h3 id="s5d">D. What the AI did, and the proof</h3>{SD}
<h3 id="s5e" class="new">E. Kai and a stock difference</h3>{SE}
<h3 id="s5f">F. Riley and a shortage</h3>{SF}
<h3 id="s5g">G. Morgan and an order that waits for stock</h3>{SG}
<h3 id="s5h">H. Quinn and the orders to pick</h3>{SH}
<h3 id="s5i">I. A customer sends goods back</h3>{SI}
<h3 id="s5j">J. Goods with serial numbers</h3>{SJ}
<h3 id="s5k">K. An order that goes by truck</h3>{SK}</section>
"""
CSS = """
@page{size:Letter;margin:19mm 17mm 18mm}@page:first{margin:0}
*{box-sizing:border-box;-webkit-print-color-adjust:exact;print-color-adjust:exact}
body{margin:0;font:10.4pt/1.5 "Helvetica Neue",Arial,sans-serif;color:#1f2a44}
section{break-before:page}section.cover{break-before:auto;height:279.3mm;padding:62mm 24mm 0;color:#fff;background:linear-gradient(150deg,#0b1a45,#1f3a93 60%,#3b5bdb)}
.brand{font-size:15pt;letter-spacing:.4px;opacity:.85}.cover h1{font-size:46pt;line-height:1.1;margin:4mm 0 6mm;font-weight:700}.sub{font-size:14pt;line-height:1.45;max-width:130mm;margin:0;opacity:.92}
.facts{display:flex;gap:13mm;margin:24mm 0 26mm}.facts div{font-size:11pt}.facts b{display:block;font-size:27pt;line-height:1.2}.date{font-size:11pt;opacity:.9}
h2{font-size:21pt;line-height:1.2;color:#14295f;margin:0 0 6mm;padding-bottom:3mm;border-bottom:2px solid #3b5bdb}h2 span{color:#3b5bdb;margin-right:5mm}
h3{font-size:13.5pt;color:#1f3a93;margin:7.5mm 0 2.5mm;break-after:avoid}h4{font-size:11pt;margin:4.5mm 0 1.5mm;color:#14295f;break-after:avoid}h3.new{break-before:page;margin-top:0}
p{margin:0 0 3mm;orphans:3;widows:3}ul,ol{margin:0 0 3mm;padding-left:7mm}li{margin-bottom:1.3mm;break-inside:avoid}ol{padding-left:9mm}ol li::marker{color:#3b5bdb;font-weight:600}
a{color:#2447b8;text-decoration:none}code{font:9pt Menlo,monospace;background:#eef2fb;border-radius:3px;padding:.3mm 1mm;overflow-wrap:anywhere}
table{width:100%;border-collapse:collapse;margin:0 0 4mm;font-size:9.6pt;table-layout:fixed}thead{display:table-header-group}th{background:#14295f;color:#fff;text-align:left;padding:2mm 2.4mm;font-weight:600}td{padding:1.9mm 2.4mm;border-bottom:1px solid #dbe1f0;vertical-align:top;overflow-wrap:break-word}tr{break-inside:avoid}tbody tr:nth-child(even){background:#f7f9fd}
.tight td{padding:.92mm 2.4mm}td code{background:none;padding:0;font-size:8.6pt}
figure{margin:3mm 0 5mm;break-inside:avoid}figure img{width:100%;display:block}figcaption{font-size:9pt;color:#5a6480;margin-top:1.8mm}.shot img{border:1px solid #cfd7ea;border-radius:2mm}figure.tall{width:56%}
a.toc{display:flex;align-items:baseline;gap:3mm;color:#1f2a44;padding:1.7mm 0;font-size:11.5pt}.toc span{width:12mm;color:#3b5bdb;font-weight:600}.toc b{font-weight:600}.toc i{flex:1;border-bottom:1px dotted #a9b4d0}.toc em{font-style:normal}.toc.l1{padding-left:12mm;font-size:10.4pt}.toc.l1 b{font-weight:400}
"""
page = HERE / "guide.html"
page.write_text(f'<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>Rollingstone SCM - System Guide</title><style>{CSS}</style></head><body>{BODY}</body></html>')

async def main():
    prof = tempfile.mkdtemp(); port = 19361
    ch = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={port}", f"--user-data-dir={prof}", "--no-first-run", page.as_uri()], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(60):
            try: t = [x for x in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/json").read()) if x["type"] == "page"][0]; break
            except Exception: await asyncio.sleep(.25)
        async with websockets.connect(t["webSocketDebuggerUrl"], max_size=None) as ws:
            async def cmd(i, m, **p):
                await ws.send(json.dumps({"id": i, "method": m, "params": p}))
                while True:
                    r = json.loads(await asyncio.wait_for(ws.recv(), 60))
                    if r.get("id") == i: return r["result"]
            for k in range(40):
                r = await cmd(100 + k, "Runtime.evaluate", expression="document.readyState=='complete' && document.images.length>0 && [...document.images].every(i=>i.complete&&i.naturalWidth>0)", returnByValue=True)
                if r["result"].get("value"): break
                await asyncio.sleep(.25)
            else: raise SystemExit("an image did not load")
            foot = '<div style="width:100%;font:8px Helvetica,Arial;color:#6b7694;padding:0 17mm;display:flex;justify-content:space-between"><span>Rollingstone SCM · System Guide</span><span class="pageNumber"></span></div>'
            r = await cmd(900, "Page.printToPDF", preferCSSPageSize=True, printBackground=True, displayHeaderFooter=True, headerTemplate="<span></span>", footerTemplate=foot, generateDocumentOutline=True, generateTaggedPDF=True)
            OUT.write_bytes(base64.b64decode(r["data"]))
    finally:
        ch.terminate(); ch.wait(10); shutil.rmtree(prof, ignore_errors=True)
    print(OUT, OUT.stat().st_size, "steps", n)
asyncio.run(main())
