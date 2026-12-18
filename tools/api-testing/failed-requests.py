#!/usr/bin/env python3
"""Lists the requests that failed in a newman JSON report: request, status, failed assertions and the response body.

    ./run-inventory-service.sh --reporters cli,json --reporter-json-export reports/inventory-service.json
    python3 failed-requests.py reports/inventory-service.json
"""
import json,sys
d=json.load(open(sys.argv[1]))
seen=set()
for e in d['run']['executions']:
    fails=[a for a in e.get('assertions',[]) if a.get('error')]
    name=e['item']['name']
    if not fails or name in seen: continue
    seen.add(name)
    r=e.get('response',{})
    body=bytes(r.get('stream',{}).get('data',[])).decode('utf-8','replace') if r.get('stream') else ''
    print('##',name,'|',e['request']['method'],'/'.join(e['request']['url']['path']),'->',r.get('code'))
    print('   fails:',[a['assertion'] for a in fails][:4], [a['error'].get('message','')[:120] for a in fails][:2])
    print('   body:',body[:300].replace('\n',' '))
