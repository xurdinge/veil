"""Gate builds on a real emulator check of the supported Gecko disk storage layout."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
ASSET = ROOT / 'app/src/main/assets/site-storage-contract.json'
SOURCES = [
    'app/src/main/java/app/veil/core/SiteStorage.kt',
    'app/src/main/java/app/veil/core/Engine.kt',
    'app/src/main/java/app/veil/core/LoginSites.kt',
    'app/src/main/assets/extensions/veil/background.js',
    'app/src/main/assets/extensions/veil/site-data/api.js',
    'app/src/main/assets/extensions/veil/site-data/schema.json',
    'app/src/androidTest/java/app/veil/browser/CookiePolicyTest.kt',
]

def identity():
    config = (ROOT / 'app/build.gradle.kts').read_text('utf-8')
    gecko = re.search(r'val geckoVersion = "([0-9.]+)"', config)[1]
    digest = hashlib.sha256()
    for source in SOURCES:
        digest.update(source.encode()); digest.update(b'\0')
        digest.update((ROOT / source).read_text('utf-8').replace('\r\n','\n').encode())
    return gecko, digest.hexdigest()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--record', action='store_true')
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', default='emulator-5554')
    args = parser.parse_args()
    gecko, digest = identity()
    if args.record:
        if not args.serial.startswith('emulator-'):
            raise SystemExit('Storage probes run on an emulator only.')
        ASSET.unlink(missing_ok=True)
        base = [args.adb,'-s',args.serial]
        # Remove stale success before invoking the actual test. A failed run cannot reuse old evidence.
        subprocess.run(base+['shell','run-as','app.veil','rm','-f','files/site-storage-probe.json'],check=True)
        result = subprocess.run(base+['shell','am','instrument','-w','-r','-e','class',
            'app.veil.browser.CookiePolicyTest#diskInventoryAndTargetedClearPassTheStorageContract',
            'app.veil.test/app.veil.VeilTestRunner'],capture_output=True,text=True,encoding='utf-8',errors='replace')
        print(result.stdout)
        if result.returncode or 'OK (1 test)' not in result.stdout or 'FAILURES' in result.stdout:
            raise SystemExit('Gecko storage upgrade verification failed.')
        proof = json.loads(subprocess.check_output(base+['shell','run-as','app.veil','cat','files/site-storage-probe.json'],text=True))
        if proof != dict(contract=1,gecko=gecko,passed=True,sourceSha256=digest):
            raise SystemExit('The installed test APK does not match this Gecko storage contract.')
        ASSET.write_text(json.dumps(proof,indent=2)+'\n','utf-8')
    proof = json.loads(ASSET.read_text('utf-8')) if ASSET.exists() else {}
    if proof != dict(contract=1,gecko=gecko,passed=True,sourceSha256=digest):
        raise SystemExit('Gecko storage contract is unverified. Build debug with -PsiteStorageProbe=true, install on an emulator, then run tools/check_site_storage_contract.py --record.')
    print(f'Gecko {gecko}: disk storage contract verified.')

if __name__ == '__main__':
    main()
