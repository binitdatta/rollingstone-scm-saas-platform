# Demo runbook

Password for every user: the demo password.
**Switch user** = click the name at the top right → **Sign out (ends Keycloak session)** → **Sign in** → type the user name and password.
Replace `<n>` with any short number, for example `0412`.

## A. Procure to ship

### Inventory: http://localhost:7111
1. Sign in as `acme.associate`.
2. Open http://localhost:7111/ui/availability?facility=DC-CHI&owner=ACME-US&item=COLA-ZERO-330-CAN

### Purchase order: http://localhost:7112
3. Sign in as `acme.buyer`.
4. Click **New order**.
5. Order number `UID-<n>`, type `STANDARD`, organization `ACME-NA-PROC`, legal entity `ACME-US`, supplier `SUP-CANCO`, site `DET-PLANT`, currency `USD`, incoterm `FOB`.
6. Line 1: item `COLA-ZERO-330-CAN`, supplier SKU `CC-Z330-24`, quantity `100`, unit `CS24`, facility `DC-CHI`, delivery date 3 weeks from today.
7. Click **Create draft**.
8. Click **Submit for approval**.
9. Switch user to `acme.buyer2`.
10. Click **Awaiting my approval** → **Approve** on `UID-<n>`.
11. Switch user to `acme.buyer`.
12. Open `UID-<n>` → click **Issue to supplier**.

### Inbound: http://localhost:7113
13. Sign in as `acme.buyer`.
14. Click **New ASN**.
15. ASN `ASN-UID-<n>`, supplier `SUP-CANCO`, site `DET-PLANT`, facility `DC-CHI`, shipment reference `BOL-<n>`, mode `TRUCK`, shipped 1 hour ago, arriving tomorrow.
16. Line: PO `UID-<n>` line 1, quantity `100`, unit `CS24`, lot `LD-UI-<n>`.
17. Click **Announce**.
18. Switch user to `acme.associate`.
19. Open the ASN → click **Plan inbound order** (STANDARD).
20. Open the inbound order → dock `DOCK-01` → click **Open receipt**.
21. On the receipt: order line 1, quantity `100`, rejected `0`, location `WH-CHI-RCV-RCV-01`, lot `LD-UI-<n>` → click **Add count**.
22. Click **Confirm receipt**. Refresh the page once.
23. Click **Putaway tasks** → open the task of this receipt.
24. To location `WH-CHI-PICK-A-A02-01-A`, quantity empty → click **Confirm move**. Refresh once.
25. Switch user to `acme.supervisor`.
26. Open the inbound order → click **Close**.

### Order management: http://localhost:7114
27. Sign in as `acme.agent`.
28. Click **New order**.
29. Order `UID-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`.
30. Ship to: `Midwest Grocers DC`, `2400 Channahon Rd`, `Joliet`, `US-IL`, `60436`, `US`.
31. Line 1: `COLA-ZERO-330-CAN`, `1`, `CS24`, price `15.60`.
32. Line 2: `COLA-ZERO-330-CAN`, `6`, `EA`, price `0.70`.
33. Click **Save draft**.
34. Click **Place order**. Refresh once.
35. Switch user to `acme.orders`.
36. Click **Release to warehouse**.

### Warehouse outbound: http://localhost:7115
37. Sign in as `acme.supervisor`.
38. Click **Waiting for release** → open the order of `UID-<n>-F1` → click **Release to picking**.
39. Switch user to `acme.associate`.
40. Click **Open pick work (take one)** → **Take**.
41. Pick line of order line 1: quantity `24`, tote `TA<n>` → pick.
42. Pick line of order line 2: quantity `6`, tote `TB<n>` → pick.
43. Open the outbound order → **Hand off** `TA<n>` (staging location empty).
44. **Hand off** `TB<n>` (staging location empty).

### Shipping: http://localhost:7116
45. Sign in as `acme.associate`.
46. Click **To weigh and book** → open the new shipment.
47. Carrier `SBX`, service `GROUND` → click **Use this service**.
48. **Weigh** `TA<n>`: `8.7` KG.
49. **Weigh** `TB<n>`: `2.2` KG.
50. Click **Book and print labels**.
51. Click **Put on the carrier's manifest**.
52. Switch user to `acme.supervisor`.
53. Click **Manifests** → open the open SBX manifest → click **Close and ship**.

### Close and check
54. Order management (http://localhost:7114): switch user to `acme.orders` → open `UID-<n>` → click **Close order**.
55. Inventory (http://localhost:7111): open the same availability link as step 2.
56. Audit (http://localhost:7102): sign in as `acme.auditor` → **Resource id** `UID-<n>` → **Search**.

## B. AI employees

### Agent runtime: http://localhost:7120
57. Sign in as `acme.ai.operator`.
58. Click **AI employees** → click **Riley**.

### MCP gateway: http://localhost:7117
59. Open http://localhost:7117 (signs in as `acme.ai.operator`).
60. Click **Servers & tools**.
61. Click **Agents**.

### Riley looks something up
62. Agent runtime tab: **AI employees** → **Give a task** on Riley's card.
63. **Scripted demos** → **Look something up** → **Run this demo**.

### Riley proposes, a person approves
64. **AI employees** → **Give a task** on Riley's card.
65. **Scripted demos** → **Propose a purchase order** → **Run this demo**.
66. When it says **Waiting for approval**, click **Open it in the approval inbox**.
67. In the inbox tab, if the name at the top right is not Bianca Okafor: switch user to `acme.buyer`, go back to the agent runtime tab, click **Open it in the approval inbox** again.
68. Click **Approve**.
69. Go back to the agent runtime tab. Wait until the run says **Completed**.
70. Click the purchase order link in the **Decision** entry.

### Riley asks a colleague
71. Agent runtime tab: **AI employees** → **Give a task** on Riley's card.
72. **Scripted demos** → **Ask a colleague** → **Run this demo**.
73. Click **Watch the colleague's run**.

### Riley tries a tool it does not have
74. **AI employees** → **Give a task** on Riley's card.
75. **Scripted demos** → **Try a tool Riley is not given** → **Run this demo**.

### Pause and resume an employee
76. Agent runtime tab: switch user to `acme.ai.governor`.
77. **AI employees** → **Morgan**.
78. Reason `Weekly review` → **Pause**.
79. Click **Open the chat (view only)**.
80. Back on Morgan's page: reason `Review done` → **Resume**.

## C. The numbers (as `acme.ai.governor`)

81. Agent runtime (http://localhost:7120): **Overview**.
82. **Runs** → open one run.
83. LLM gateway (http://localhost:7119): **Overview**.
84. **Model calls** → open one call.
85. **Budgets**.
86. MCP gateway (http://localhost:7117): switch user to `acme.ai.governor` → **Tool calls**.
87. **Proposals**.
88. Approval inbox (http://localhost:7118): switch user to `acme.ai.governor` → **Overview**.
89. Audit (http://localhost:7102): as `acme.auditor` → **Category** `AI`, **Source service** `agent-runtime` → **Search**.

## D. What the AI did, and the proof (as `acme.auditor`)

90. AI audit (http://localhost:7121): **Sign in with Keycloak** as `acme.auditor`.
91. **AI runs** → **Task contains** `Propose a purchase order` → **Filter** → open the top run.
92. Under **All evidence of this run**, click the first event.
93. **AI runs** → **Task contains** `open sales orders` → **Filter** → open the top run.
94. **Integrity** → **Verify the whole chain now**.
95. **Integrity** → **Anchor the head now**.
96. Audit (http://localhost:7102): as `acme.auditor` → **Source service** `ai-audit` → **Search** → open **AiEvidenceChainAnchored**.

## E. Kai finds a stock difference and works on it

If another person's name shows at the top right, switch user. If Keycloak asks "Do you want to log out?", click **Logout**.

97. AI workers (http://localhost:7122): sign in as `acme.ai.governor`.
98. **What Kai watches** → **Most tasks in 24 hours** `40` → **Save**.
99. Inventory (http://localhost:7111): switch user to `acme.supervisor`.
100. **Operations** → **Counts** → under **Plan a count**: facility `DC-NJ`, type `BLIND`, location barcodes `WH-NJ-PICK-A-P-001` → **Plan**.
101. Click **Release**. Keep the count number.
102. Switch user to `acme.associate`.
103. **Operations** → **Counts** → open the count → under **Record a count**: the task, owner `ACME-US`, item `CLOTH-MICROFIBER-3PK`, counted `12` → **Record**.
104. AI workers: switch user to `acme.controller`.
105. **Overview** → **Look now**.
106. Open the case with your count number.
107. Wait until **Decide in the approval inbox** shows. Read **What Kai saw** and **Recommendation**.
108. Click **Decide in the approval inbox** → **Approve**.
109. Only if Kai advised to count again: repeat steps 102 to 108. Open the case that says **round 2**.
110. AI workers: open the case again. It names a correction, `ADJ-...`.
111. Inventory: switch user to `acme.manager`.
112. **Operations** → **Adjustments (approvals)** → open that correction → **Approve and post**.
113. AI workers: switch user to `acme.controller` → **Cases** → **Clear** (shows closed cases too) → open the case. It says **Stock corrected**.
114. Click **Evidence and cost in AI audit**. Sign in as `acme.auditor` if asked.
115. Audit (http://localhost:7102): as `acme.auditor` → **Source service** `ai-workers` → **Search**.
116. AI workers: click the name at the top right → **Sign out (ends Keycloak session)**.

## F. Riley finds a shortage and works on it

117. AI workers (http://localhost:7122): switch user to `acme.ai.governor`.
118. **Riley** → **What Riley watches** → **Most tasks in 24 hours** `40` → **Save**.
119. Switch user to `acme.buyer`.
120. **Reorder levels** → item `COLA-330-CAN`, warehouse `DC-NJ`, reorder point `1000`, target level `2400` → **Save**.
121. Only if the list below already has `COLA-330-CAN` in `DC-NJ`: click **Change** in that row instead → reorder point `1000`, target level `2400`, switch on **Riley watches this level** → **Save**.
122. **Look now**.
123. **Reorder levels** → **Open case** in the row `COLA-330-CAN`.
124. Wait until **Decide in the approval inbox** shows. Read **What Riley saw** and **Recommendation**.
125. Click **Decide in the approval inbox** → **Approve**.
126. AI workers: open the case again. It names an order, `PO-...`, that is a draft.
127. Click the order's name → **Submit for approval**.
128. Switch user to `acme.buyer2`.
129. **Orders** → **Purchase orders** → open the same order → **Approve stage**.
130. Switch user to `acme.buyer`.
131. **Orders** → **Purchase orders** → open the same order → **Issue to supplier**.
132. AI workers: sign in as `acme.buyer` if asked → **Cases** → **Clear** (shows closed cases too) → open the case. It says **Order issued to the supplier**.
133. **Reorder levels**: the row says **Covered**, with 2,400 on order.
134. **Look now**: 0 new cases, because the order covers the shortage.
135. Audit (http://localhost:7102): as `acme.auditor` → **Source service** `ai-workers` → **Search**.
136. To show it again another day: purchase order (http://localhost:7112), as `acme.buyer` → open the order → type a reason → **Cancel order**.
