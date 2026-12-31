#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Run Android simulations; --online bootstraps development dependencies only."""
from pathlib import Path
import io
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile

root = Path(__file__).resolve().parents[1]
toolchain = Path(os.environ.get('ISHRED_TOOLCHAIN', root / 'toolchain'))
env = os.environ.copy()
env['JAVA_HOME'] = str(toolchain / 'jdk')
env['PATH'] = str(toolchain / 'jdk/bin') + os.pathsep + env.get('PATH', '')
jars = root / 'build/robolectric-jars'
jars.mkdir(parents=True, exist_ok=True)
for jar in (Path.home() / '.m2/repository/org/robolectric/android-all-instrumented').rglob('*.jar'):
    link = jars / jar.name
    if not link.exists():
        link.symlink_to(jar)
source = root / 'build/test-src'
shutil.rmtree(source, ignore_errors=True)
shutil.copytree(root / 'app/src/main/java', source)
shutil.copytree(root / 'build/generated', source, dirs_exist_ok=True)
maven = env.get('ISHRED_MAVEN') or shutil.which('mvn') or '/tmp/apache-maven-3.9.11/bin/mvn'
online = '--online' in sys.argv
flags = [] if online else ['-o']
with tempfile.TemporaryDirectory(prefix='ishred-maven-') as temporary:
    settings = env.get('ISHRED_MAVEN_SETTINGS')
    if not settings and online:
        proxy = urllib.parse.urlparse(env.get('HTTPS_PROXY', env.get('https_proxy', '')))
        if proxy.hostname:
            xml = ET.Element('settings')
            proxies = ET.SubElement(xml, 'proxies')
            item = ET.SubElement(proxies, 'proxy')
            for key, value in [('id', 'network'), ('active', 'true'), ('protocol', 'http'),
                               ('host', proxy.hostname), ('port', str(proxy.port or 80)),
                               ('username', proxy.username or ''), ('password', proxy.password or '')]:
                ET.SubElement(item, key).text = value
            settings = str(Path(temporary) / 'settings.xml')
            ET.ElementTree(xml).write(settings)
            Path(settings).chmod(0o600)
    if settings:
        flags = ['-s', settings] + flags
    # Retry a development download only when online; never bypass failed runtime tests.
    refresh = ['-U'] if online else []
    subprocess.run([maven, *flags, *refresh, '-B', '-f', str(root / 'tests/pom.xml'), 'test-compile'],
                   env=env, check=True)
    target = root / 'tests/target/test-classes'
    for aar in (Path.home() / '.m2/repository/androidx').rglob('*.aar'):
        with zipfile.ZipFile(aar) as archive:
            if 'classes.jar' in archive.namelist():
                with zipfile.ZipFile(io.BytesIO(archive.read('classes.jar'))) as classes:
                    classes.extractall(target)
    # The text on screen is in the resources, so the simulation needs the ones that build.py made.
    config = target / 'com/android/tools/test_config.properties'
    config.parent.mkdir(parents=True, exist_ok=True)
    config.write_text(f'android_merged_manifest={root}/app/src/main/AndroidManifest.xml\n'
                      f'android_merged_assets={root}/app/src/main/assets\n'
                      'android_custom_package=com.jonjackson.ishred\n'
                      f'android_resource_apk={root}/build/resources.apk\n')
    subprocess.run([maven, *flags, '-B', '-f', str(root / 'tests/pom.xml'), 'test'], env=env, check=True)
