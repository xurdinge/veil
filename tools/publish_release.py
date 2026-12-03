"""Publish a signed APK and its update manifest to this repository's GitHub Releases."""
import argparse
import hashlib
import json
import pathlib
import re
import shutil
import subprocess
import tempfile
import os
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    cli=shutil.which('gh')
    if cli is None and os.name=='nt':
        installed=pathlib.Path(os.environ['LOCALAPPDATA'])/'Programs/GitHub CLI/gh.exe'
        if installed.is_file(): cli=str(installed)
    parser.add_argument('--gh',default=cli or 'gh',help='GitHub CLI executable, already authenticated')
    parser.add_argument('--apk',type=pathlib.Path,default=ROOT/'app/build/outputs/apk/release/app-release.apk')
    parser.add_argument('--notes-file',type=pathlib.Path,required=True)
    parser.add_argument('--draft',action='store_true')
    parser.add_argument('--sdk',type=pathlib.Path,default=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT'))
    args = parser.parse_args()
    subprocess.run([sys.executable,str(ROOT/'tools/check_site_storage_contract.py')],check=True)
    with zipfile.ZipFile(args.apk) as archive:
        proof=json.loads(archive.read('assets/site-storage-contract.json'))
    if proof != json.loads((ROOT/'app/src/main/assets/site-storage-contract.json').read_text('utf-8')):
        raise SystemExit('APK storage verification does not match this checkout. Rebuild before publishing.')
    config = (ROOT/'app/build.gradle.kts').read_text(encoding='utf-8')
    version = re.search(r'versionName = "([0-9.]+)"',config)[1]
    code = int(re.search(r'versionCode = (\d+)',config)[1])
    min_sdk = int(re.search(r'minSdk = (\d+)',config)[1])
    notes = args.notes_file.read_text(encoding='utf-8')
    if notes.splitlines()[:1] != ['Veil '+version]:
        raise SystemExit(f'{args.notes_file} must start with "Veil {version}"; update the release notes first.')
    repository = re.search(r'UPDATE_REPOSITORY", "\\"([^"\\]+)',config)[1]
    tag = 'v'+version
    sdk = args.sdk
    if sdk is None:
        properties = (ROOT/'local.properties').read_text(encoding='utf-8')
        sdk = pathlib.Path(re.search(r'sdk.dir=(.+)',properties)[1].replace('\\:',':').replace('\\\\','\\').strip())
    build_tools = max((sdk/'build-tools').iterdir(),key=lambda p: tuple(int(n) for n in re.findall(r'\d+',p.name)))
    suffix = '.exe' if os.name == 'nt' else ''
    badging = subprocess.check_output([str(build_tools/('aapt2'+suffix)),'dump','badging',str(args.apk)],text=True,encoding='utf-8')
    identity = re.search(r"package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'",badging)
    if identity is None or identity.groups() != ('app.veil',str(code),version) or "native-code: 'arm64-v8a'" not in badging:
        raise SystemExit('APK package, version or ABI differs from the release configuration.')
    # Clients compare update.json with the APK they download, so both must state the APK's real minSdk.
    apk_min_sdk = re.search(r"(?m)^(?:minSdkVersion|sdkVersion):'(\d+)'",badging)
    if apk_min_sdk is None or int(apk_min_sdk[1]) != min_sdk:
        raise SystemExit('APK minSdk differs from app/build.gradle.kts.')
    subprocess.run([str(build_tools/('apksigner.bat' if os.name == 'nt' else 'apksigner')),'verify',str(args.apk)],check=True)
    if subprocess.check_output(['git','status','--porcelain'],cwd=ROOT,text=True).strip():
        raise SystemExit('Commit the working tree before publishing a release.')
    head = subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
    def gh(*cmd): return subprocess.run([args.gh,*cmd],cwd=ROOT,check=True)
    with tempfile.TemporaryDirectory(prefix='veil-release-') as folder:
        path = pathlib.Path(folder)
        apk = path/'veil-arm64-v8a.apk'; shutil.copy2(args.apk,apk)
        with apk.open('rb') as stream: digest = hashlib.file_digest(stream,'sha256').hexdigest()
        manifest = dict(schema=1,packageName='app.veil',versionCode=code,versionName=version,minSdk=min_sdk,
            url=f'https://github.com/{repository}/releases/download/{tag}/{apk.name}',size=apk.stat().st_size,sha256=digest)
        (path/'update.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        (path/'SHA256SUMS').write_text(digest+'  '+apk.name+'\n',encoding='utf-8')
        command=['release','create',tag,str(apk),str(path/'update.json'),str(path/'SHA256SUMS'),
            '--repo',repository,'--target',head,'--title','Veil '+version,'--notes-file',str(args.notes_file),'--draft']
        gh(*command)
        if not args.draft: gh('release','edit',tag,'--repo',repository,'--draft=false','--latest')

if __name__ == '__main__': main()
