#!/usr/bin/env python3
"""Signed APK dependency payload and actual merged Shizuku provider verification."""
import re,struct,sys,zipfile
from pathlib import Path
apk,manifest=sys.argv[1:]
text=Path(manifest).read_text()
assert len(re.findall(r'A: android:name\([^)]*\)="rikka\.shizuku\.ShizukuProvider"',text))==1,'Exactly one official provider required'
assert 'dev.n2k02.nshield.shizuku' in text
assert 'dev.n2k02.updater.AutoUpdateJobService' in text and 'android.permission.BIND_JOB_SERVICE' in text
abis=('arm64-v8a','armeabi-v7a','x86','x86_64')
libs=('libnshield.so','libn2k02_network_jni.so','libn2k02_updater_metadata.so')
with zipfile.ZipFile(apk) as z:
    for abi in abis:
        for lib in libs:
            n=f'lib/{abi}/{lib}';d=z.read(n)
            assert d[:4]==b'\x7fELF' and d[4] in (1,2) and d[5] in (1,2),n
            e='<' if d[5]==1 else '>';q=d[4]==2
            off=struct.unpack_from(e+('Q' if q else 'I'),d,32 if q else 28)[0]
            entsize,count=struct.unpack_from(e+'HH',d,54 if q else 42)
            align=[struct.unpack_from(e+('Q' if q else 'I'),d,off+i*entsize+(48 if q else 28))[0] for i in range(count) if struct.unpack_from(e+'I',d,off+i*entsize)[0]==1]
            assert align and min(align)>=16384,(n,align)
            print(n,'ELF LOAD 16KiB verified')
print('NSHIELD_SHARED_SIGNED_APK_ABIS_AND_PROVIDER_OK')
