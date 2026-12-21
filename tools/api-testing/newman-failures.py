"""Prints the failing requests and assertions of a newman JSON report. arg: report.json"""
import json, sys
d = json.load(open(sys.argv[1]))
for e in d['run']['executions']:
    fails = [a for a in e.get('assertions', []) if a.get('error')]
    if not fails: continue
    r = e.get('response') or {}
    body = bytes(r.get('stream', {}).get('data', [])).decode('utf-8', 'replace') if r.get('stream') else ''
    print('##', e['item']['name'], '->', r.get('code'), '|', '; '.join(a['assertion'] for a in fails)[:200])
    print('   ', body[:400].replace('\n', ' '))
