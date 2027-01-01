#!/usr/bin/env python3
"""Read actual prior public experimental APK metadata. The fixture is never published."""
import json,re,sys
releases=json.load(sys.stdin)
if releases and isinstance(releases[0],list):releases=[r for page in releases for r in page]
selected=[]
for r in releases:
    if r.get('draft') or not r.get('prerelease'):continue
    code=re.findall(r'(?m)^Version code:\s*(\d+)\s*$',r.get('body') or '')
    assets=[a for a in r['assets'] if a['name'].endswith('.apk') and re.fullmatch(r'sha256:[0-9a-f]{64}',a.get('digest') or '')]
    if len(code)!=1 or len(assets)!=1:continue
    if not re.fullmatch(r'NShield \d+\.\d-experimental\.\d+',r.get('name','')):continue
    a=assets[0]
    if not a.get('browser_download_url','').startswith('https://github.com/N2K02/NShield/releases/download/'):continue
    selected.append((int(code[0]),a['digest'][7:],a['browser_download_url']))
assert selected,'No verified previous experimental release for realistic self-update fixture'
code,digest,url=max(selected)
assert 1<code<=int(sys.argv[1]),'Do not validate an outdated build against newer release'
print(json.dumps({'targetCode':code,'fixtureCode':code-1,'digest':digest,'url':url}))
