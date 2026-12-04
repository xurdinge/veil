"""Offline regression checks for the fail-closed upstream uBO bridge contract."""
import contextlib
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest
import build_ublock as build


class UboBuildContractTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix='veil-ubo-contract-')
        self.root = Path(self.folder.name)
        # Only interface-bearing sources, never download or copy filter-list caches.
        names = ['manifest.json','background.html','js/veil-native.js','js/messaging.js','js/vapi-background.js',
                 'js/assets.js','js/background.js','js/start.js','js/static-filtering-parser.js','js/static-net-filtering.js',
                 'js/trusted-sites.js','js/trusted-tokens.js','js/storage.js','js/vapi-common.js','assets/assets.json']
        for name in names:
            target = self.root / name
            target.parent.mkdir(parents=True,exist_ok=True)
            shutil.copyfile(Path(build.OUT) / name,target)
        # The contract validates packaged paths, without reading filter bodies.
        catalog = json.loads((self.root / 'assets/assets.json').read_text(encoding='utf-8'))
        for entry in catalog.values():
            urls = entry.get('contentURL',[])
            if isinstance(urls,str): urls = [urls]
            for url in urls:
                if '://' in url: continue
                target = self.root / url.lstrip('/')
                target.parent.mkdir(parents=True,exist_ok=True)
                if not target.exists(): target.write_text('',encoding='utf-8')

    def tearDown(self):
        self.folder.cleanup()

    def test_generation_is_reproducible_and_idempotent(self):
        with contextlib.redirect_stdout(io.StringIO()):
            build.install_native_bridge(str(self.root))
            before = (self.root / 'js/veil-native.js').read_bytes()
            build.install_native_bridge(str(self.root))
            build.install_native_bridge(str(self.root),check=True)
        self.assertEqual(before,(self.root / 'js/veil-native.js').read_bytes())
        self.assertEqual((self.root / 'background.html').read_text().count('src="js/veil-native.js"'),1)

    def test_removed_dashboard_interface_blocks_build(self):
        source = self.root / 'js/messaging.js'
        source.write_text(source.read_text('utf-8').replace("case 'getLists':","case 'renamedGetLists':"),encoding='utf-8')
        with self.assertRaisesRegex(RuntimeError,'getLists'):
            build.check_native_interfaces(str(self.root))

    def test_changed_parser_interface_blocks_build(self):
        source = self.root / 'js/static-filtering-parser.js'
        source.write_text(source.read_text('utf-8').replace('hasError()','renamedHasError()'),encoding='utf-8')
        with self.assertRaisesRegex(RuntimeError,'hasError'):
            build.check_native_interfaces(str(self.root))

    def test_generated_bridge_drift_blocks_build(self):
        (self.root / 'js/veil-native.js').write_text('// stale bridge',encoding='utf-8')
        with self.assertRaisesRegex(RuntimeError,'Regenerate'):
            build.install_native_bridge(str(self.root),check=True)


if __name__ == '__main__':
    unittest.main()
