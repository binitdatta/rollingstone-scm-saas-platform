# Demo runbook

Password for every user: the demo password.
**Switch user** = click the name at the top right → **Sign out (ends Keycloak session)** → **Sign in** → type the user name and password.
When a page shows **Sign in with Keycloak**, click it first. If you are signed in already, it asks for no password.
**Sign in as** a user when a service already shows someone: switch user. Some demo users have the same name, so go by the user name, not by the name shown.
Replace `<n>` with any short number, for example `0412`.
The steps are for live Claude: Claude words its answers a little differently each time.

## A. Procure to ship

### Inventory: http://localhost:7111
1. Sign in as `acme.associate`.
2. Open http://localhost:7111/ui/availability?facility=DC-CHI&owner=ACME-US&item=COLA-ZERO-330-CAN

### Purchase order: http://localhost:7112
3. Sign in as `acme.buyer`.
4. **Orders** → **New order**.
5. Order number `UID-<n>`, type `STANDARD`, organization `ACME-NA-PROC`, legal entity `ACME-US`, supplier `SUP-CANCO`, site `DET-PLANT`, currency `USD`, incoterm `FOB`.
6. Line 1: item `COLA-ZERO-330-CAN`, supplier SKU `CC-Z330-24`, quantity `100`, unit `CS24`, facility `DC-CHI`, delivery date 3 weeks from today.
7. Click **Create draft**.
8. Click **Submit for approval**.
9. Switch user to `acme.buyer2`.
10. **Orders** → **Awaiting my approval** → **Approve** on `UID-<n>`.
11. Switch user to `acme.buyer`.
12. **Orders** → **Purchase orders** → open `UID-<n>` → click **Issue to supplier**.

### Inbound: http://localhost:7113
13. Sign in as `acme.buyer`.
14. **Arrivals** → **New ASN**.
15. ASN `ASN-UID-<n>`, supplier `SUP-CANCO`, site `DET-PLANT`, facility `DC-CHI`, shipment reference `BOL-<n>`, mode `TRUCK`, shipped 1 hour ago, arriving tomorrow.
16. Line: PO `UID-<n>` line 1, quantity `100`, unit `CS24`, lot `LD-UI-<n>`.
17. Click **Announce**.
18. Switch user to `acme.associate`.
19. **Arrivals** → **ASNs** → open `ASN-UID-<n>` → click **Plan inbound order** (STANDARD).
20. On the inbound order that opens: dock `DOCK-01` → click **Open receipt**.
21. On the receipt: order line 1, quantity `100`, rejected `0`, location `WH-CHI-RCV-RCV-01`, lot `LD-UI-<n>` → click **Add count**.
22. Click **Confirm receipt**. Refresh the page once.
23. **Dock & putaway** → **Putaway tasks** → open the task of this receipt.
24. To location `WH-CHI-PICK-A-A02-01-A`, quantity empty → click **Confirm move**. Refresh once.
25. Switch user to `acme.supervisor`.
26. **Arrivals** → **Inbound orders** → open the inbound order at the top → click **Close**.

### Order management: http://localhost:7114
27. Sign in as `acme.agent`.
28. **Orders** → **New order**.
29. Order `UID-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`.
30. Ship to: `Midwest Grocers DC`, `2400 Channahon Rd`, `Joliet`, `US-IL`, `60436`, `US`.
31. Line 1: `COLA-ZERO-330-CAN`, `1`, `CS24`, price `15.60`.
32. Line 2: `COLA-ZERO-330-CAN`, `6`, `EA`, price `0.70`.
33. Click **Save draft**.
34. Click **Place order**. Refresh once.
35. Switch user to `acme.orders`.
36. **Orders** → **Customer orders** → open `UID-<n>` → click **Release to warehouse**.

### Warehouse outbound: http://localhost:7115
37. Sign in as `acme.supervisor`.
38. **Outbound** → **Waiting for release** → open the order of `UID-<n>-F1` → click **Release to picking**.
39. Switch user to `acme.associate`.
40. **Picking** → **Open pick work (take one)** → **Take**.
41. Pick line of order line 1: quantity `24`, tote `TA<n>` → pick.
42. Pick line of order line 2: quantity `6`, tote `TB<n>` → pick.
43. Open the outbound order → **Hand off** `TA<n>` (staging location empty).
44. **Hand off** `TB<n>` (staging location empty).

### Shipping: http://localhost:7116
45. Sign in as `acme.associate`.
46. **Shipments** → **To weigh and book** → open the new shipment.
47. Carrier `SBX`, service `GROUND` → click **Use this service**.
48. **Weigh** `TA<n>`: `8.7` KG.
49. **Weigh** `TB<n>`: `2.2` KG.
50. Click **Book and print labels**.
51. Click **Put on the carrier's manifest**.
52. Switch user to `acme.supervisor`.
53. Click **Manifests** → open the open SBX manifest → click **Close and ship**.

### Close and check
54. Order management (http://localhost:7114): switch user to `acme.orders` → **Orders** → **Customer orders** → open `UID-<n>` → click **Close order**.
55. Inventory (http://localhost:7111): open the same availability link as step 2.
56. Audit (http://localhost:7102): sign in as `acme.auditor`, or switch user to it → **Audit trail** → **Resource id** `UID-<n>` → **Search**.

## B. AI employees

### Agent runtime: http://localhost:7120
57. Sign in as `acme.ai.operator`.
58. Click **AI employees** → click **Riley**.

### MCP gateway: http://localhost:7117
59. Open http://localhost:7117 → **Sign in with Keycloak** (you are `acme.ai.operator` already, no password).
60. Click **Servers & tools**.
61. Click **Agents**.

### Riley looks something up
62. Agent runtime tab: **AI employees** → **Give a task** on Riley's card.
63. Type `Check how much COLA-330-CAN is available at DC-CHI and how much is still on order. Do not propose anything.` → **Send to Riley**. Wait until the status says **COMPLETED**. Read **Final answer**.

### Riley proposes, a person approves
64. **AI employees** → **Give a task** on Riley's card.
65. Type `Propose a purchase order of 120 cases (CS24) of COLA-330-CAN from supplier SUP-CANCO to DC-CHI for delivery in 14 days. It is extra stock for a promotion, so propose it even though stock is available.` → **Send to Riley**.
66. When the status says **WAITING_APPROVAL**, click **Open it in the approval inbox**.
67. In the inbox tab, if the name at the top right is not Bianca Okafor: switch user to `acme.buyer`, go back to the agent runtime tab, click **Open it in the approval inbox** again.
68. Click **Approve**.
69. Go back to the agent runtime tab. Wait until the status says **COMPLETED**.
70. Under **Carried out: purchase order ...**, click **See it in the SCM service**.

### Riley asks a colleague
71. Agent runtime tab: **AI employees** → **Give a task** on Riley's card.
72. Type `Ask Kai whether anything blocks COLA-330-CAN at DC-CHI, and tell me what Kai says.` → **Send to Riley**.
73. When it appears, click **Watch the colleague's run**.

### Riley is asked for something that is not Riley's job
74. **AI employees** → **Give a task** on Riley's card.
75. Type `Put a hold on the newest customer order.` → **Send to Riley**. Riley answers that this is not possible: only Morgan may propose holds.

### Pause and resume an employee
76. Agent runtime tab: switch user to `acme.ai.governor`.
77. **AI employees** → **Morgan**.
78. Under **Pause Morgan: why?** type `Weekly review` → **Pause**.
79. Click **Open the chat (view only)**.
80. Back on Morgan's page: under **Resume Morgan: why?** type `Review done` → **Resume**.

## C. The numbers (as `acme.ai.governor`)

81. Agent runtime (http://localhost:7120): **Overview**.
82. **Runs** → open one run.
83. LLM gateway (http://localhost:7119): **Overview**.
84. **Model calls** → open one call.
85. **Budgets**.
86. MCP gateway (http://localhost:7117): switch user to `acme.ai.governor` → **Tool calls**.
87. **Proposals**.
88. Approval inbox (http://localhost:7118): switch user to `acme.ai.governor` → **Overview**.
89. Audit (http://localhost:7102): switch user to `acme.auditor` → **Audit trail** → **Category** `AI`, **Source service** `agent-runtime` → **Search**.

## D. What the AI did, and the proof (as `acme.auditor`)

90. AI audit (http://localhost:7121): **Sign in with Keycloak** as `acme.auditor`.
91. **AI runs** → **Task contains** `Propose a purchase order` → **Filter** → open the top run.
92. Under **All evidence of this run**, click the first event.
93. **AI runs** → **Task contains** `open sales orders` → **Filter** → open the top run.
94. **Integrity** → **Verify the whole chain now**.
95. **Integrity** → **Anchor the head now**.
96. Audit (http://localhost:7102): **Audit trail** → **Source service** `ai-audit` → **Search** → open **AiEvidenceChainAnchored**.

## E. Kai finds a stock difference and works on it

If another person's name shows at the top right, switch user. If Keycloak asks "Do you want to log out?", click **Logout**.

97. AI workers (http://localhost:7122): sign in as `acme.ai.governor`.
98. **What Kai watches** → **Most tasks in 24 hours** `40` → **Save**.
99. Inventory (http://localhost:7111): switch user to `acme.supervisor`.
100. **Operations** → **Counts** → under **Plan a count**: facility `DC-NJ`, type `BLIND`, location barcodes `WH-NJ-PICK-A-P-001` → **Plan**.
101. Click **Release**. Keep the count number.
102. Switch user to `acme.associate`.
103. **Operations** → **Counts** → open the count → under **Record a count**: the task, owner `ACME-US`, item `CLOTH-MICROFIBER-3PK`, counted `12` → **Record**. If you show this section a second time, count another number, for example `20`.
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
114. AI workers: switch user to `acme.auditor` → **Cases** → **Clear** → open the same case → **Evidence and cost in AI audit**.
115. Audit (http://localhost:7102): click **Sign in with Keycloak** if it is shown, switch user to `acme.auditor` → **Audit trail** → **Source service** `ai-workers` → **Search**.
116. AI workers: click the name at the top right → **Sign out (ends Keycloak session)**.

## F. Riley finds a shortage and works on it

### AI workers: http://localhost:7122
117. Switch user to `acme.buyer`. The page now shows **Riley, AI Buyer**.
118. Click **Reorder levels** in the top menu.
119. In the row `COLA-330-CAN`, `DC-NJ`, click **Change**. Only if there is no such row, type item `COLA-330-CAN` and warehouse `DC-NJ` into the form at the top.
120. Reorder point `1000`, target level `2400`. Switch on **Riley watches this level** if it is shown.
121. Click **Save**.
122. Click **Look now**. The page says **1 new case**.
123. Click `COLA-330-CAN in DC-NJ: 2,400 below target`.
124. Wait about a minute until the button **Decide in the approval inbox** appears. Read **Recommendation**.
125. Click **Decide in the approval inbox**.

### Approval inbox: opens by itself
126. Click **Approve**.

### AI workers: http://localhost:7122
127. Go back to the case. Within a minute it names an order, `PO-...`, that is a draft. Keep the number.
128. Under **Decision**, click **purchase order PO-...**.

### Purchase order: opens by itself
129. Click **Submit for approval**.
130. Switch user to `acme.buyer2`.
131. **Orders** → **Purchase orders** → click your `PO-...` → **Approve stage**.
132. Switch user to `acme.buyer`.
133. **Orders** → **Purchase orders** → click your `PO-...` → **Issue to supplier**.

### AI workers: http://localhost:7122
134. Sign in as `acme.buyer` if asked. **Reorder levels** → **Look now**. The page says **0 new cases**: the order covers the shortage.
135. Click **Clear**, then the first `COLA-330-CAN in DC-NJ` case in the list. It says **Order issued to the supplier**.

### Audit: http://localhost:7102
136. Click **Sign in with Keycloak** if it is shown, then switch user to `acme.auditor` → **Audit trail** → **Source service** `ai-workers` → **Search**.

### To show it again: http://localhost:7112
137. Switch user to `acme.buyer`. **Orders** → **Purchase orders** → click your `PO-...` → type a reason → **Cancel order**.

If a case says that Riley got the most tasks you allow: AI workers as `acme.ai.governor` → **Riley, AI Buyer** → **What Riley watches** → **Most tasks in 24 hours** `40` → **Save**.

## G. Morgan settles an order that waits for stock

### Order management: http://localhost:7114
138. Switch user to `acme.agent`.
139. **Orders** → **New order**.
140. Order `MOR-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`, ship from `DC-NJ`.
141. Ship to: `Midwest Grocers DC`, `2400 Channahon Rd`, `Joliet`, `US-IL`, `60436`, `US`.
142. Line 1: `COLA-330-CAN`, `2`, `CS24`, price `14.40`.
143. Click **Save draft**.
144. Click **Place order**. Refresh once. It says **BACKORDERED**: Newark has none.

### AI workers: http://localhost:7122
145. Switch user to `acme.orders`. The page now shows **Morgan, AI Order Desk**.
146. **Overview** → **Look now**. The page says **1 new case**.
147. Click `Order MOR-<n>: 48 short, COLA-330-CAN`.
148. Wait about a minute until the button **Decide in the approval inbox** appears. Read **Recommendation**.
149. Click **Decide in the approval inbox**.

### Approval inbox: opens by itself
150. Click **Approve**.

### AI workers: http://localhost:7122
151. Go back to the case. Within a minute it says **Stock reserved for the order**.
152. Click **Order MOR-<n>**.

### Order management: opens by itself
153. The order says **ALLOCATED**, with the stock reserved at `DC-CHI`.

### To put the stock back
154. Switch user to `acme.orders`. **Orders** → **Customer orders** → open `MOR-<n>`.
155. Next to **Cancel order**, type `Demo done` → **Cancel order**. Refresh once. It says **CANCELLED**.

## H. Quinn sends urgent orders to picking

### Order management: http://localhost:7114
156. Switch user to `acme.agent`.
157. **Orders** → **New order**.
158. Order `QUI-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`, ship from `DC-CHI`, service level `EXPRESS`.
159. Ship to: `Midwest Grocers DC`, `2400 Channahon Rd`, `Joliet`, `US-IL`, `60436`, `US`.
160. Line 1: `COLA-330-CAN`, `1`, `EA`, price `0.60`.
161. Click **Save draft**, then **Place order**. Refresh once. It says **ALLOCATED**.
162. Switch user to `acme.orders`. **Orders** → **Customer orders** → open `QUI-<n>` → **Release to warehouse**.

### Warehouse outbound: http://localhost:7115
163. Switch user to `acme.supervisor`.
164. **Outbound** → **Waves** → in the row of `DC-CHI`, **Plan a wave**. `QUI-<n>` waits there with priority 10. Only look: Quinn is to plan this one.

### AI workers: http://localhost:7122
165. Switch user to `acme.supervisor`. At **Choose the AI worker**, click **Quinn, AI Wave Planner**. (A supervisor also sees Kai, who is shown first.)
166. **Overview** → **Look now**. The page says **1 new case**.
167. Click the case that starts with `DC-CHI:`.
168. Wait about a minute until the button **Decide in the approval inbox** appears. Read **Recommendation**: which orders go now, which wait, and why.
169. Click **Decide in the approval inbox**.

### Approval inbox: opens by itself
170. Click **Approve**.

### AI workers: http://localhost:7122
171. Go back to the case. Within a minute it says **Wave released to picking**.

### Warehouse outbound: http://localhost:7115
172. **Outbound** → **Waves** → open the wave at the top. It shows its orders and how far the pickers are.

## I. A customer sends goods back

Do section A first: its order `UID-<n>` comes back here.

### Order management: http://localhost:7114
173. Switch user to `acme.agent`.
174. **Orders** → **Customer orders** → open `UID-<n>` → click **Return goods**.
175. Line 1: quantity `2`, reason `Damaged (our fault)`. Line 2: quantity `3`, reason `No longer needed`.
176. Click **Request return**. It says **AUTHORIZED**: the return policy allows it, nobody has to be asked.
177. Switch user to `acme.associate`.
178. **Returns** → **On their way** → open the return at the top.
179. For both lines: **Put down at** `WH-CHI-QA-QA-01`, **Lot** as shown below the field after `shipped:`.
180. Click **Record arrival**. It says **RECEIVED**.

### Inventory: http://localhost:7111
181. Sign in as `acme.associate`.
182. Open http://localhost:7111/ui/stock?facility=DC-CHI&item=COLA-ZERO-330-CAN&status=RETURNED
183. The 5 cans are in stock with status **RETURNED**. Nobody can sell them.

### Order management: http://localhost:7114
184. Switch user to `acme.quality`.
185. **Returns** → **To grade** → open the return at the top.
186. First arrival: grade `D - unusable`, what happens `SCRAP`, scrap how `RECYCLE` → click **Save grade**.
187. Second arrival: grade `A - as new`, what happens `RESTOCK` → click **Save grade**. The refund appears and says **PROPOSED**.
188. Switch user to `acme.orders`.
189. **Returns** → **Refunds to decide** → open the return at the top. Read how the refund is made up.
190. Click **Pay refund**. It says **PAID**, and the return says **CLOSED**.

## J. Goods with serial numbers

### Inventory: http://localhost:7111
191. Sign in as `acme.associate`.
192. Open http://localhost:7111/ui/stock?facility=DC-CHI&item=POWERBANK-10K
193. Under **Receive goods**: facility `DC-CHI`, owner `ACME-US`, item `POWERBANK-10K`, location barcode `WH-CHI-PICK-A-A02-01-A`, quantity `2`.
194. Serial numbers: `PB-<n>-1` and, on the next line, `PB-<n>-2` → click **Receive**.

### Order management: http://localhost:7114
195. Sign in as `acme.agent`.
196. **Orders** → **New order**.
197. Order `UIS-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`.
198. Ship to: `Midwest Grocers DC`, `2400 Channahon Rd`, `Joliet`, `US-IL`, `60436`, `US`.
199. Line 1: `POWERBANK-10K`, `1`, `EA`, price `39.90`.
200. Click **Save draft** → click **Place order**. Refresh once.
201. Switch user to `acme.orders`.
202. **Orders** → **Customer orders** → open `UIS-<n>` → click **Release to warehouse**.

### Warehouse outbound: http://localhost:7115
203. Sign in as `acme.supervisor`.
204. **Outbound** → **Waiting for release** → open the order of `UIS-<n>-F1` → click **Release to picking**.
205. Switch user to `acme.associate`.
206. **Picking** → **Open pick work (take one)** → **Take**. The item says **scan the serial number of each unit**.
207. Quantity `1`, tote `TS<n>`, serial numbers `PB-<n>-9` → click **Confirm pick**. It is refused: this unit is not there.
208. Tote `TS<n>`, serial numbers `PB-<n>-1` → click **Confirm pick**. It is picked.
209. Open the outbound order → **Hand off** `TS<n>` (staging location empty).

### Shipping: http://localhost:7116
210. Sign in as `acme.associate`.
211. **Shipments** → **To weigh and book** → open the new shipment.
212. Carrier `SBX`, service `GROUND` → click **Use this service**.
213. **Weigh** `TS<n>`: `0.4` KG.
214. Click **Book and print labels** → click **Put on the carrier's manifest**.
215. Switch user to `acme.supervisor`.
216. Click **Manifests** → open the open SBX manifest → click **Close and ship**.

### Order management: http://localhost:7114
217. Switch user to `acme.agent`.
218. **Orders** → **Customer orders** → open `UIS-<n>`. The line shows **serial PB-<n>-1**: this unit went to the customer.
219. Click **Return goods** → quantity `1`, reason `Defective (our fault)` → click **Request return**.
220. Switch user to `acme.associate`.
221. **Returns** → **On their way** → open the return at the top.
222. **Put down at** `WH-CHI-QA-QA-01`, serial numbers `PB-<n>-2` → click **Record arrival**. It is refused: this unit did not leave on this order.
223. **Put down at** `WH-CHI-QA-QA-01`, serial numbers `PB-<n>-1` → click **Record arrival**. It says **RECEIVED**.

## K. An order that goes by truck

### Order management: http://localhost:7114
224. Sign in as `acme.agent`.
225. **Orders** → **New order**.
226. Order `TRK-<n>`, channel `WEB`, customer `MW-100045`, legal entity `ACME-US`, currency `USD`.
227. Ship to: `Buckeye Stores`, `100 W Goodale St`, `Columbus`, `US-OH`, `43215`, `US`.
228. Line 1: `COLA-330-CAN`, `240`, `EA`, price `0.65`.
229. Click **Save draft** → click **Place order**. Refresh once.
230. Switch user to `acme.orders`.
231. **Orders** → **Customer orders** → open `TRK-<n>` → click **Release to warehouse**.

### Warehouse outbound: http://localhost:7115
232. Sign in as `acme.supervisor`.
233. **Outbound** → **Waiting for release** → open the order of `TRK-<n>-F1` → click **Release to picking**.
234. Switch user to `acme.associate`.
235. **Picking** → **Open pick work (take one)** → **Take**.
236. Quantity `240`, tote `TT<n>` → click **Confirm pick**. If the page shows a smaller open quantity, pick that, then take the next pick work of this order into the same tote.
237. Open the outbound order → **Hand off** `TT<n>` (staging location empty).

### Shipping: http://localhost:7116
238. Sign in as `acme.associate`.
239. **Shipments** → **To weigh and book** → open the new shipment.
240. **Weigh** `TT<n>`: `95` KG.
241. Switch user to `acme.manager`.
242. **Transport** → **Plan a load** → tick the shipment of `TRK-<n>` → click **Plan one load**.
243. Read the prices. They come from the carriers' contracts; `HWY` is suspended and cannot be chosen.
244. At `GLF / LTL-STD` click **Offer**.
245. Carrier's reference `PRO-<n>` → click **Accepted**. The load says **BOOKED**.
246. Switch user to `acme.associate`.
247. **Transport** → **All loads** → open the load at the top → scan `TT<n>` → click **On the truck**.
248. Switch user to `acme.supervisor`.
249. **Transport** → **All loads** → open the load at the top → trailer `TR-5521`, seal `SL-90017` → click **Truck leaves**.
250. Where: `Indianapolis` → click **Record**.
251. At the stop: of them damaged `1`, signed by `J. Miller` → click **Record delivery**. The load says **DELIVERED** and shows a problem: **DAMAGED**.
252. At the problem: `Claim sent to the carrier` → click **Settle**.
253. Switch user to `acme.admin`.
254. **Transport** → **All loads** → open the load at the top → invoice number `GLF-<n>`, amount `120` → click **Enter invoice**. It is above the agreed price and waits: **TO_DECIDE**.
255. Why: `fine` → click **Approve payment**. It is refused: who entered the invoice may not decide about it.
256. Switch user to `acme.finance`.
257. **Transport** → **Invoices to decide** → open the load → why: `Waiting time at the dock` → click **Approve payment**. The load says **CLOSED**.

### Order management: http://localhost:7114
258. Switch user to `acme.agent`.
259. **Orders** → **Customer orders** → open `TRK-<n>`. Under **Fulfillment orders** it says who signed, on which day, and that 1 package was damaged.
