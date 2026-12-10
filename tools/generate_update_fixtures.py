"""Generate verification-only APKs using this checkout's current debug signer."""
import argparse
import os
import pathlib
import re
import subprocess
import tempfile
import json

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sdk',type=pathlib.Path,required=True)
    parser.add_argument('--keystore',type=pathlib.Path,required=True)
    parser.add_argument('--output',type=pathlib.Path,required=True)
    args=parser.parse_args()
    root=pathlib.Path(__file__).resolve().parents[1]
    build_config=(root/'app/build.gradle.kts').read_text()
    next_code=int(re.search(r'versionCode = (\d+)',build_config)[1])+1
    gecko=re.search(r'val geckoVersion = "([0-9.]+)"',build_config)[1]
    tools=max((args.sdk/'build-tools').iterdir(),key=lambda p:tuple(int(n) for n in re.findall(r'\d+',p.name)))
    platform=max((args.sdk/'platforms').glob('android-*/android.jar'),key=lambda p:tuple(int(n) for n in re.findall(r'\d+',p.parent.name)))
    suffix='.exe' if os.name=='nt' else ''
    keytool=pathlib.Path(os.environ['JAVA_HOME'])/'bin'/('keytool'+suffix)
    output=args.output/'update';output.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='veil-update-fixtures-') as folder:
        temp=pathlib.Path(folder);foreign=temp/'foreign.jks'
        subprocess.run([str(keytool),'-genkeypair','-keystore',str(foreign),'-storepass','android','-keypass','android',
            '-alias','androiddebugkey','-keyalg','RSA','-validity','30','-dname','CN=Veil Fixture'],check=True,capture_output=True)
        for name,package,version,key in [('valid','app.veil',next_code,args.keystore),('wrong-signer','app.veil',next_code,foreign),
            ('wrong-package','app.veil.other',next_code,args.keystore),('old-version','app.veil',1,args.keystore),
            ('no-storage-contract','app.veil',next_code,args.keystore)]:
            (output/(name+'.apk.idsig')).unlink(missing_ok=True)
            manifest=temp/'AndroidManifest.xml'
            manifest.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}" android:versionCode="{version}" android:versionName="1.0.{version}"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="36"/><application android:hasCode="false" android:label="Update fixture"/></manifest>')
            unsigned=temp/(name+'-unsigned.apk')
            assets=temp/name; assets.mkdir()
            if name != 'no-storage-contract':
                (assets/'site-storage-contract.json').write_text(json.dumps(dict(contract=1,gecko=gecko,passed=True,sourceSha256='0'*64)))
            subprocess.run([str(tools/('aapt2'+suffix)),'link','--manifest',str(manifest),'-I',str(platform),'-A',str(assets),'-o',str(unsigned)],check=True)
            subprocess.run([str(tools/('apksigner.bat' if os.name=='nt' else 'apksigner')),'sign','--ks',str(key),
                '--ks-key-alias','androiddebugkey','--ks-pass','pass:android','--key-pass','pass:android',
                '--v4-signing-enabled','false','--out',str(output/(name+'.apk')),str(unsigned)],check=True)

if __name__=='__main__': main()
