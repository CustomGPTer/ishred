#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Create public-source and private offline-recovery archives. Never include user data."""
from pathlib import Path
import os,zipfile,sys,re
r=Path(__file__).resolve().parents[1];V=re.search(r'versionName="([^"]+)"',(r/'app/src/main/AndroidManifest.xml').read_text()).group(1);tc=Path(os.environ.get('ISHRED_TOOLCHAIN',r/'toolchain')).resolve()
def sources():
    for folder in ['app','tools','docs','tests/src']:
        for p in sorted((r/folder).rglob('*')):
            if p.is_file() and '__pycache__' not in p.parts and not ('--pending-validation' in sys.argv and p.name in {'VALIDATION.md','Recovery_Rebuild_Verification.txt'}):yield p,p.relative_to(r)
    for name in ['README.md','tests/pom.xml','tests/CoreTests.java']:
        p=r/name
        if p.exists():yield p,p.relative_to(r)
def create(path,private):
    with zipfile.ZipFile(path,'w',zipfile.ZIP_DEFLATED,compresslevel=3,allowZip64=True) as archive:
        for p,rel in sources():archive.write(p,Path('IShred')/rel)
        if private:
            for p in sorted((r/'private').iterdir()):
                if p.is_file():archive.write(p,Path('IShred/private')/p.name)
            for name in [f'IShred_{V}.apk','SHA256SUMS.txt']:archive.write(r/'dist'/name,Path('IShred/dist')/name)
            for p in sorted(tc.rglob('*')):
                if p.is_file():archive.write(p,Path('IShred/toolchain')/p.relative_to(tc))
    print(path.name,path.stat().st_size,flush=True)
create(r/f'dist/IShred_{V}_Source_Code.zip',False)
create(r/f'dist/IShred_{V}_Private_Recovery.zip',True)
