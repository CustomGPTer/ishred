#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Static release checks; never reads or deletes user data."""
from pathlib import Path
import os,subprocess,xml.etree.ElementTree as ET,zipfile,hashlib,re
r=Path(__file__).resolve().parents[1];tc=Path(os.environ.get('ISHRED_TOOLCHAIN',r/'toolchain'));apk=r/('dist/IShred_'+re.search(r'versionName="([^"]+)"',(r/'app/src/main/AndroidManifest.xml').read_text()).group(1)+'.apk')
ns='{http://schemas.android.com/apk/res/android}';manifest=ET.parse(r/'app/src/main/AndroidManifest.xml').getroot();permissions={e.attrib[ns+'name'] for e in manifest.findall('uses-permission')}
for forbidden in ['INTERNET','ACCESS_NETWORK_STATE','RECEIVE_BOOT_COMPLETED','QUERY_ALL_PACKAGES','READ_SMS','WRITE_SMS','READ_CALL_LOG','WRITE_CALL_LOG']:
    assert 'android.permission.'+forbidden not in permissions,forbidden
assert manifest.find('uses-sdk').attrib[ns+'minSdkVersion']=='29'
app=manifest.find('application');assert app.attrib[ns+'allowBackup']=='false';assert app.attrib[ns+'usesCleartextTraffic']=='false'
assert all(e.attrib.get(ns+'exported')=='false' for e in app.findall('service')+app.findall('receiver'))
with zipfile.ZipFile(apk) as archive:
    names=archive.namelist();assert 'classes.dex' in names
    assert not any(name.endswith(('.p12','.jks','.keystore')) or 'password' in name.lower() or name.startswith('lib/') for name in names)
    assert archive.testzip() is None
assert hashlib.sha256(apk.read_bytes()).hexdigest()==(r/'dist/SHA256SUMS.txt').read_text().split()[0]
badging=subprocess.check_output([str(tc/'sdk/build-tools/37.0.0/aapt2'),'dump','badging',str(apk)],text=True)
assert "package: name='"+manifest.attrib['package']+"'" in badging
assert "versionCode='"+manifest.attrib[ns+'versionCode']+"'" in badging
assert "versionName='"+manifest.attrib[ns+'versionName']+"'" in badging
assert re.search(r"(?m)^(?:minSdkVersion|sdkVersion):'29'$", badging)
assert 'android.permission.INTERNET' not in badging
certificates=subprocess.check_output([str(tc/'jdk/bin/java'),'-jar',str(tc/'sdk/build-tools/37.0.0/lib/apksigner.jar'),'verify','--print-certs',str(apk)],text=True)
assert '01dfd450807f79dd0a9f4679767f3db868d3ed3abe34132a608cea8c62a31cad' in certificates
subprocess.run([str(tc/'jdk/bin/java'),'-jar',str(tc/'sdk/build-tools/37.0.0/lib/apksigner.jar'),'verify','--min-sdk-version','29','--max-sdk-version','29',str(apk)],check=True)
subprocess.run([str(tc/'sdk/build-tools/37.0.0/zipalign'),'-c','-P','16','4',str(apk)],check=True)
print('PASS: compiled package/version/minimum SDK, offline manifest, original signing identity, Android 10 signing, alignment, payload, no signing secrets in APK, and SHA-256 checks')
