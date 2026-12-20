#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Build and sign IShred offline. Python 3 + bundled Linux x86_64 toolchain."""
from pathlib import Path
import os, subprocess, shutil, zipfile, hashlib, secrets
ROOT=Path(__file__).resolve().parents[1]
TC=Path(os.environ.get('ISHRED_TOOLCHAIN',ROOT/'toolchain')).resolve()
BT=TC/'sdk/build-tools/37.0.0'
JAVA=TC/'jdk/bin/java'
PLATFORM=TC/'sdk/platforms/android-37.2/android.jar'
ENV=os.environ.copy();ENV['JAVA_HOME']=str(TC/'jdk');ENV['PATH']=str(TC/'jdk/bin')+os.pathsep+ENV.get('PATH','')
def run(*args):subprocess.run([str(a) for a in args],env=ENV,check=True)
import re
VERSION=re.search(r'versionName="([^"]+)"',(ROOT/'app/src/main/AndroidManifest.xml').read_text()).group(1)
def build():
    out=ROOT/'build';shutil.rmtree(out,ignore_errors=True);(out/'classes').mkdir(parents=True);(out/'generated').mkdir()
    src=ROOT/'app/src/main'
    (src/'assets').mkdir(exist_ok=True)
    run(BT/'aapt2','compile','--dir',src/'res','-o',out/'res.zip')
    run(BT/'aapt2','link','-o',out/'resources.apk','--manifest',src/'AndroidManifest.xml','-I',PLATFORM,'--java',out/'generated','--min-sdk-version','29','--target-sdk-version','35','-A',src/'assets',out/'res.zip')
    sources=sorted((src/'java').rglob('*.java'))+sorted((out/'generated').rglob('*.java'))
    run(JAVA,'-jar',TC/'ecj-3.42.0.jar','-1.8','-encoding','UTF-8','-nowarn','-classpath',PLATFORM,'-d',out/'classes',*sources)
    with zipfile.ZipFile(out/'classes.jar','w') as archive:
        for p in (out/'classes').rglob('*.class'):archive.write(p,p.relative_to(out/'classes'))
    run(JAVA,'-Xmx1g','-cp',BT/'lib/d8.jar','com.android.tools.r8.D8','--release','--min-api','29','--lib',PLATFORM,'--output',out,out/'classes.jar')
    shutil.copyfile(out/'resources.apk',out/'unsigned.apk')
    with zipfile.ZipFile(out/'unsigned.apk','a',compression=zipfile.ZIP_DEFLATED) as archive:
        for p in out.glob('classes*.dex'):archive.write(p,p.name)
    run(BT/'zipalign','-f','-P','16','4',out/'unsigned.apk',out/'aligned.apk')
    private=ROOT/'private';private.mkdir(exist_ok=True)
    key=private/'IShred_Signing_Key.p12';password=private/'signing-password.txt'
    if not key.exists() and (private/'ishred-release.jks').exists():key=private/'ishred-release.jks'  # same key, JKS copy
    if not key.exists():
        if password.exists():raise RuntimeError('Signing key missing; restore your private recovery bundle. Refusing to silently rotate identity.')
        password.write_text(secrets.token_urlsafe(36)+'\n');password.chmod(0o600)
        run(TC/'jdk/bin/keytool','-genkeypair','-keystore',key,'-storetype','PKCS12','-storepass:file',password,'-keypass:file',password,'-alias','ishred','-keyalg','RSA','-keysize','4096','-validity','10000','-dname','CN=Jonathan Jackson, OU=IShred, O=Jonathan Jackson, C=GB')
        key.chmod(0o600)
    final=ROOT/f'dist/IShred_{VERSION}.apk';final.parent.mkdir(exist_ok=True)
    run(JAVA,'-jar',BT/'lib/apksigner.jar','sign','--ks',key,'--ks-key-alias','ishred','--ks-pass','file:'+str(password),'--v1-signing-enabled','true','--v2-signing-enabled','true','--v3-signing-enabled','true','--out',final,out/'aligned.apk')
    run(JAVA,'-jar',BT/'lib/apksigner.jar','verify','--verbose','--print-certs',final)
    run(BT/'zipalign','-c','-P','16','4',final)
    (ROOT/'dist/SHA256SUMS.txt').write_text(hashlib.sha256(final.read_bytes()).hexdigest()+'  '+final.name+'\n')
    print('BUILT',final)
if __name__=='__main__':build()
