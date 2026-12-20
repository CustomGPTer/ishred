#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
from pathlib import Path
import os,subprocess
r=Path(__file__).resolve().parents[1];tc=Path(os.environ.get('ISHRED_TOOLCHAIN',r/'toolchain'));out=r/'build/core-tests';out.mkdir(parents=True,exist_ok=True);source=r/'app/src/main/java/com/jonjackson/ishred'
subprocess.run([str(tc/'jdk/bin/java'),'-jar',str(tc/'ecj-3.42.0.jar'),'-1.8','-nowarn','-d',str(out),str(source/'Patterns.java'),str(source/'EraseCore.java'),str(r/'tests/CoreTests.java')],check=True)
subprocess.run([str(tc/'jdk/bin/java'),'-cp',str(out),'com.jonjackson.ishred.CoreTests'],check=True)
