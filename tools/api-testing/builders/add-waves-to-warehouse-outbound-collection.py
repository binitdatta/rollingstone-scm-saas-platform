#!/usr/bin/env python3
"""Writes folder "7b Waves" of the warehouse-outbound collection: run it after build-warehouse-outbound-service-collection.py.

It copies the requests that make order B in folder 7 for three more orders (C, D, E). Run it from the repository root, again
and again if you like. Standard library only.

    python3 tools/api-testing/builders/add-waves-to-warehouse-outbound-collection.py
"""
import json,copy
F='postman/warehouse-outbound-service/warehouse-outbound-service.postman_collection.json'
raw=open(F).read(); c=json.loads(raw)
c['item']=[f for f in c['item'] if not f['name'].startswith('7b')]
seven=next(i for i,f in enumerate(c['item']) if f['name'].startswith('7 '))
src=c['item'][seven]['item']
def named(part): return next(i for i in src if part in i['name'])
def clone(part,x):
    s=json.dumps(named(part)); s=s.replace('-WB','-W'+x).replace('wo-om-b-','wo-om-'+x.lower()+'-').replace('fB','f'+x).replace('obB','ob'+x).replace('keyB','key'+x).replace('cancel order B','cancel order '+x)
    i=json.loads(s); i.pop('id',None)
    if 'draft' in part: i['request']['body']['raw']=i['request']['body']['raw'].replace('"quantity": 3','"quantity": 1')
    return i
items=[]
for x in 'CDE':
    for p in ('draft SO-','place SO-','inventory reserved','release SO-','warehouse-outbound made'): items.append(clone(p,x))
def req(name,method,url,tok,test,body=None,key=None):
    h=[]
    if key: h.append({'key':'Idempotency-Key','value':key})
    if body is not None: h.append({'key':'Content-Type','value':'application/json'})
    r={'method':method,'header':h,'url':url,'auth':{'type':'bearer','bearer':[{'key':'token','value':'{{'+tok+'}}','type':'string'}]}}
    if body is not None: r['body']={'mode':'raw','raw':body if isinstance(body,str) else json.dumps(body,indent=2),'options':{'raw':{'language':'json'}}}
    items.append({'name':name,'request':r,'event':[{'listen':'test','script':{'type':'text/javascript','exec':test.strip().split('\n')}}]})
def ok(code,more=''): return f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));\nconst j = pm.response.json();\n'+more
def bad(code,err): return ok(code,f'pm.test("errorCode {err}", () => pm.expect(j.errorCode).to.eql("{err}"));')
W='{{baseUrl}}/api/v1/waves'
def plan(name,tok,test,orders=None,key=None,fac='DC-CHI',**kw):
    b={'facilityCode':fac}; 
    if orders is not None: b['outboundNumbers']=['{{ob'+o+'}}' if len(o)==1 else o for o in orders]
    b.update(kw); req(name,'POST',W,tok,test,b,key)
req('Orders waiting per facility','GET',W+'/waiting','tViewer',ok(200,'const f = j.find(x => x.facilityCode === "DC-CHI");\npm.test("DC-CHI has at least the 3 orders of this run waiting", () => pm.expect(f && f.waiting).to.be.at.least(3));'))
req('What can go into a wave at DC-CHI','GET',W+'/candidates?facility=DC-CHI','tViewer',ok(200,'''const mine = ["obC","obD","obE"].map(k => pm.collectionVariables.get(k));
pm.test("the 3 orders of this run are free", () => pm.expect(j.orders.filter(o => mine.includes(o.outboundNumber) && o.blocked === null && o.lines === 1 && Number(o.units) === 1).length).to.eql(3));
pm.test("the warehouse's wave templates with their limits", () => pm.expect(j.templates.find(t => t.code === "ECOM-AM").maxOrders).to.be.a("number"));
pm.test("pick work not finished is counted", () => pm.expect(j.pickWork.OPEN).to.be.a("number"));
const p = j.orders.map(o => o.priority);
pm.test("no order without ship-by stands before a more urgent one", () => { const n = j.orders.filter(o => !o.shipBy).map(o => o.priority); pm.expect(n).to.eql([...n].sort((a, b) => a - b)); });'''))
req('NEG candidates without a facility','GET',W+'/candidates','tViewer',bad(400,'MISSING_PARAMETER'))
plan('NEG a viewer cannot plan a wave','tViewer',bad(403,'ACCESS_DENIED'),['C'],'wv-n1-{{runId}}')
plan('NEG an associate cannot plan a wave','tAssoc','pm.test("HTTP 403", () => pm.response.to.have.status(403));',['C'],'wv-n2-{{runId}}')
plan('NEG a wave needs an Idempotency-Key','tSup','pm.test("HTTP 428 or 400", () => pm.expect(pm.response.code).to.be.oneOf([400, 428]));',['C'])
plan('NEG a wave needs a facility','tSup',bad(400,'VALIDATION_FAILED'),['C'],'wv-n3-{{runId}}',fac='')
plan('NEG more than 50 orders asked','tSup',bad(400,'VALIDATION_FAILED'),None,'wv-n4-{{runId}}',maxOrders=51)
plan('NEG an outbound order that does not exist','tSup',bad(422,'UNKNOWN_ORDER'),['OB-NOPE'],'wv-n5-{{runId}}')
plan('NEG an order of another facility','tSup',bad(422,'OTHER_FACILITY'),['C'],'wv-n6-{{runId}}',fac='DC-NJ')
plan('NEG a wave template the warehouse does not have','tSup',bad(422,'UNKNOWN_TEMPLATE'),['C'],'wv-n7-{{runId}}',templateCode='NOPE')
plan('NEG a facility where nothing waits','tSup',bad(409,'NOTHING_TO_PLAN'),None,'wv-n8-{{runId}}',fac='NO-SUCH-DC')
P=ok(201,'''pm.test("PLANNED with 3 orders", () => pm.expect([j.status, j.orderCounts.PLANNED]).to.eql(["PLANNED", 3]));
pm.test("the template's type", () => pm.expect(j.waveType).to.eql("ECOMMERCE"));
pm.collectionVariables.set("wv1", j.waveNumber);''')
plan('Supervisor plans a wave of C, D and E','tSup',P,['C','D','E'],'wv-1-{{runId}}',templateCode='ECOM-AM',comment='API test')
plan('Same request again (same key): one wave','tSup',ok(200,'pm.test("the same wave", () => pm.expect(j.waveNumber).to.eql(pm.collectionVariables.get("wv1")));'),['C','D','E'],'wv-1-{{runId}}',templateCode='ECOM-AM',comment='API test')
plan('NEG an order is in one open wave only','tSup',bad(409,'ORDER_NOT_FREE'),['C'],'wv-2-{{runId}}')
req('NEG an order of a planned wave is not released on its own','POST','{{baseUrl}}/api/v1/outbound-orders/{{obC}}/release','tSup',bad(409,'ORDER_IN_WAVE'),{})
req('NEG GLOBEX cannot see the wave','GET',W+'/{{wv1}}','tGlobex','pm.test("HTTP 404", () => pm.response.to.have.status(404));')
req('NEG GLOBEX cannot release the wave','POST',W+'/{{wv1}}/release','tGlobex','pm.test("HTTP 404", () => pm.response.to.have.status(404));',{})
req('NEG an associate cannot release the wave','POST',W+'/{{wv1}}/release','tAssoc','pm.test("HTTP 403", () => pm.response.to.have.status(403));',{})
req('Supervisor takes E out of the wave','POST',W+'/{{wv1}}/orders/{{obE}}/remove','tSup',ok(200,'pm.test("2 planned, 1 removed", () => pm.expect([j.orderCounts.PLANNED, j.orderCounts.REMOVED]).to.eql([2, 1]));'),{'comment':'ships later'})
req('NEG E is not in the wave any more','POST',W+'/{{wv1}}/orders/{{obE}}/remove','tSup',bad(409,'NOT_IN_WAVE'),{})
req('Supervisor puts C on hold','POST','{{baseUrl}}/api/v1/outbound-orders/{{obC}}/holds','tSup','pm.test("HTTP 200", () => pm.response.to.have.status(200));',{'holdType':'QUALITY','reasonCode':'CHECK'})
req('Supervisor releases the wave: D goes, C is refused because of its hold','POST',W+'/{{wv1}}/release','tSup',ok(200,'''pm.test("RELEASED: 1 released, 1 refused", () => pm.expect([j.status, j.orderCounts.RELEASED, j.orderCounts.REFUSED, j.orderCounts.PLANNED]).to.eql(["RELEASED", 1, 1, 0]));
const c = j.orders.find(o => o.outboundNumber === pm.collectionVariables.get("obC"));
pm.test("the reason is with the order", () => pm.expect(c.refusal).to.match(/hold/i));
pm.test("the history shows every step", () => pm.expect(j.history.map(h => h.to)).to.eql(["PLANNED", "RELEASING", "RELEASED"]));'''),{'comment':'go'})
req('NEG released twice','POST',W+'/{{wv1}}/release','tSup',bad(409,'INVALID_TRANSITION'),{})
req('NEG a released wave is not cancelled','POST',W+'/{{wv1}}/cancel','tSup',bad(409,'INVALID_TRANSITION'),{})
req('D is released to picking','GET','{{baseUrl}}/api/v1/outbound-orders/{{obD}}','tViewer',ok(200,'pm.test("RELEASED with a pick run", () => pm.expect([j.status, j.pickRuns.length]).to.eql(["RELEASED", 1]));'))
plan('NEG an order on hold goes into no wave','tSup',bad(409,'ORDER_NOT_FREE'),['C'],'wv-3-{{runId}}')
req('The hold of C is lifted','POST','{{baseUrl}}/api/v1/outbound-orders/{{obC}}/holds/QUALITY/release','tSup','pm.test("HTTP 200", () => pm.response.to.have.status(200));',{})
plan('Two orders planned again: C and E','tSup',ok(201,'pm.test("2 orders", () => pm.expect(j.orderCounts.PLANNED).to.eql(2));\npm.collectionVariables.set("wv2", j.waveNumber);'),['C','E'],'wv-4-{{runId}}')
req('Supervisor cancels that wave','POST',W+'/{{wv2}}/cancel','tSup',ok(200,'pm.test("CANCELLED, both orders out", () => pm.expect([j.status, j.orderCounts.REMOVED]).to.eql(["CANCELLED", 2]));'),{'comment':'not today'})
plan('A wave of one order: E','tSup',ok(201,'pm.collectionVariables.set("wv3", j.waveNumber);'),['E'],'wv-5-{{runId}}')
req('NEG the last order does not leave a wave','POST',W+'/{{wv3}}/orders/{{obE}}/remove','tSup',bad(409,'LAST_ORDER'),{})
req('That wave is cancelled too','POST',W+'/{{wv3}}/cancel','tSup',ok(200,'pm.test("CANCELLED", () => pm.expect(j.status).to.eql("CANCELLED"));'),{})
def loop(name,url,tok,cond,more=''):
    t=named('Inventory gave everything back')['event'][0]['script']['exec']; t='\n'.join(t).replace('"reached: Number(j.released) === 3"',json.dumps('reached: '+cond)).replace('Number(j.released) === 3',cond)
    req(name,'GET',url,tok,t+'\n'+more)
req("D's pick work",'GET','{{baseUrl}}/api/v1/outbound-orders/{{obD}}','tAssoc',ok(200,'pm.collectionVariables.set("wD", j.pickRuns[0].work[0].workNumber);\npm.test("one pick work", () => pm.expect(j.pickRuns[0].work.length).to.eql(1));'))
req("Associate claims D's pick work",'POST','{{baseUrl}}/api/v1/pick-work/{{wD}}/claim','tAssoc',ok(200,'pm.collectionVariables.set("plD", j.pickLines[0].id);'),{})
req('Associate reports it short (nothing leaves the shelf in this test)','POST','{{baseUrl}}/api/v1/pick-work/{{wD}}/short','tAssoc','pm.test("HTTP 200", () => pm.response.to.have.status(200));','{"pickLineId": {{plD}}, "reasonCode": "OTHER", "comment": "API test: nothing to pick"}')
loop('The wave is complete',W+'/{{wv1}}','tViewer','j.complete === true','pm.test("100 percent", () => pm.expect(j.progressPercent).to.eql(100));')
RL=W+'/release'
def rel(name,tok,test,orders,key,**kw): req(name,'POST',RL,tok,test,{'facilityCode':'DC-CHI','outboundNumbers':['{{ob'+o+'}}' for o in orders],**kw},key)
rel('NEG a viewer cannot plan and release','tViewer',bad(403,'ACCESS_DENIED'),'E','wv-r0-{{runId}}')
rel('Plan and release in one step (what an approval of the AI wave planner does)','tSup',ok(200,'pm.test("RELEASED with 1 order", () => pm.expect([j.status, j.orderCounts.RELEASED]).to.eql(["RELEASED", 1]));\npm.collectionVariables.set("wv4", j.waveNumber);'),'E','wv-r1-{{runId}}',comment='API test')
rel('Same request again (same key): the same wave, released once','tSup',ok(200,'pm.test("the same wave", () => pm.expect(j.waveNumber).to.eql(pm.collectionVariables.get("wv4")));\npm.test("one release", () => pm.expect(j.history.map(h => h.to)).to.eql(["PLANNED", "RELEASING", "RELEASED"]));'),'E','wv-r1-{{runId}}',comment='API test')
rel('NEG the same key for another wave','tSup','pm.test("HTTP 409 or 422", () => pm.expect(pm.response.code).to.be.oneOf([409, 422]));','C','wv-r1-{{runId}}',comment='API test')
rel('Approved too late: the only order is with the pickers already, so the wave has nothing to release','tSup',ok(200,'pm.test("CANCELLED, 1 refused", () => pm.expect([j.status, j.orderCounts.REFUSED]).to.eql(["CANCELLED", 1]));\npm.test("the reason", () => pm.expect(j.orders[0].refusal).to.match(/RELEASED/));'),'E','wv-r2-{{runId}}')
req("E's pick work",'GET','{{baseUrl}}/api/v1/outbound-orders/{{obE}}','tAssoc',ok(200,'pm.collectionVariables.set("wE", j.pickRuns[0].work[0].workNumber);\npm.test("one pick work", () => pm.expect(j.pickRuns[0].work.length).to.eql(1));'))
req("Associate claims E's pick work",'POST','{{baseUrl}}/api/v1/pick-work/{{wE}}/claim','tAssoc',ok(200,'pm.collectionVariables.set("plE", j.pickLines[0].id);'),{})
req('Associate reports E short too','POST','{{baseUrl}}/api/v1/pick-work/{{wE}}/short','tAssoc','pm.test("HTTP 200", () => pm.response.to.have.status(200));','{"pickLineId": {{plE}}, "reasonCode": "OTHER", "comment": "API test: nothing to pick"}')
for x in 'C':
    i=clone('Supervisor cancels the rest of B',x); i['name']=f'Clean up: {x} cancelled at the warehouse'; items.append(i)
req('Waves of DC-CHI, newest first','GET',W+'?facility=DC-CHI&size=5','tViewer',ok(200,'pm.test("the last wave of this run is first or near it", () => pm.expect(j.content.map(w => w.waveNumber)).to.include(pm.collectionVariables.get("wv3")));'))
req('NEG unknown wave status','GET',W+'?status=NOPE','tViewer',bad(400,'INVALID_FILTER'))
req('NEG unknown wave','GET',W+'/WV-NOPE','tViewer','pm.test("HTTP 404", () => pm.response.to.have.status(404));')
for x in 'CDE':
    # wait until order management knows the warehouse gave the order back, then cancel it there
    items_n=len(items); loop(f'order-management: {x} came back from the warehouse','{{omUrl}}/api/v1/orders/SO-{{runId}}-W'+x,'tOrders','j.status === "BACKORDERED"')
    items.append(clone('order-management: cancel order B',x))
c['item'].insert(seven+1,{'name':'7b Waves','item':items})
aud=next(i for f in c['item'] for i in f['item'] if i['name'].startswith('Outbound events are audit evidence'))
e=aud['event'][0]['script']['exec']; aud['event'][0]['script']['exec']=[l.replace('"OutboundStatusChanged"]','"OutboundStatusChanged", "WavePlanned", "WaveOrderRemoved", "WaveReleased", "WaveCancelled"]') if 'WavePlanned' not in l else l for l in e]
lst=next(i for f in c['item'] for i in f['item'] if i['name']=='Outbound orders of this run')
lst['event'][0]['script']['exec']=[l.replace('j.totalElements = 2','j.totalElements = 5').replace('eql(2)','eql(5)') for l in lst['event'][0]['script']['exec']]
# keep the file's own style
ind=2 if raw.split('\n')[1].startswith('  "') else 1
open(F,'w').write(json.dumps(c,indent=ind,ensure_ascii=False)+('\n' if raw.endswith('\n') else ''))
