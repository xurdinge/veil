"""Fetch the pinned en→zh-Hans model for the optional, offline Lite instrumentation test."""
import hashlib
import json
from pathlib import Path
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[1]
FOLDER = ROOT / "build/scan-translation/model-fixture"
CATALOG = ROOT / "lite/src/main/assets/translate/models.json"
CDN = "https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models-v2/"


def main():
    parts = json.loads(CATALOG.read_text(encoding="utf8"))["en_zh-Hans"]
    FOLDER.mkdir(parents=True, exist_ok=True)
    manifest = FOLDER / "fixture.json"
    if manifest.exists():
        rows = json.loads(manifest.read_text(encoding="utf8"))["models"]
    else:
        rows = [{"fileType": kind, "id": part["hash"]} for kind, part in parts.items()]
    if {r["fileType"] for r in rows} != parts.keys():
        raise ValueError("Unexpected test model files")
    for row in rows:
        part = parts[row["fileType"]]
        name = row["id"]
        if not name or any(c not in "0123456789abcdef-" for c in name):
            raise ValueError("Unexpected model file name")
        dest = FOLDER / (name + ".bin")
        if dest.exists():
            data = dest.read_bytes()
        else:
            with urlopen(CDN + part["file"], timeout=60) as response:
                data = response.read(part["size"] + 1)
        if len(data) != part["size"] or hashlib.sha256(data).hexdigest() != part["hash"]:
            raise ValueError("Invalid test model file " + dest.name)
        if not dest.exists():
            dest.write_bytes(data)
    if not manifest.exists():
        manifest.write_text(json.dumps({"models": rows}), encoding="utf8")
    print("Verified en -> zh-Hans model files:", len(rows))


if __name__ == "__main__":
    main()
