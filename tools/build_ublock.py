#!/usr/bin/env python3
"""Assemble uBlock Origin (Firefox flavour) as a GeckoView built-in extension.

Mirrors uBO's tools/make-firefox.sh, but pulls files through jsDelivr because
GitHub is not reachable from the build machine.

Usage:  python -I tools/build_ublock.py [--version 1.76.4]
Output: app/src/main/assets/extensions/ublock/
"""
import argparse
import concurrent.futures as cf
import json
import os
import re
import shutil
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "extensions", "ublock")
JSD = "https://cdn.jsdelivr.net/gh"
KEEP_LOCALES = {"en", "zh_CN", "zh_TW"}

# Extra lists bundled offline and enabled by default (asset key -> source URL).
EXTRA_LISTS = {
    "CHN-0": "https://filters.adtidy.org/extension/ublock/filters/224.txt",
    "adguard-mobile": "https://filters.adtidy.org/extension/ublock/filters/11.txt",
    # "Open in app" banners, very common on Chinese mobile sites.
    "adguard-mobile-app-banners": "https://filters.adtidy.org/extension/ublock/filters/20.txt",
}


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "veil-build"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read()
        except Exception:  # noqa: BLE001 - retry on any network error
            if attempt == 3:
                raise
    raise RuntimeError(url)


def flat_list(repo: str, ref: str) -> list[str]:
    data = json.loads(fetch(f"https://data.jsdelivr.com/v1/packages/gh/{repo}@{ref}?structure=flat"))
    return [f["name"] for f in data["files"]]


def wanted_ubo(path: str) -> str | None:
    """Map a uBO repo path to its location in the built extension, or None."""
    p = path.lstrip("/")
    if p == "LICENSE.txt":
        return p
    if p == "assets/assets.json":
        return "assets/assets.json"
    if re.fullmatch(r"src/[^/]+\.html", p):
        return p[len("src/"):]
    for d in ("css", "img", "lib", "web_accessible_resources"):
        if p.startswith(f"src/{d}/"):
            return p[len("src/"):]
    if p.startswith("src/_locales/"):
        loc = p.split("/")[2]
        return p[len("src/"):] if loc in KEEP_LOCALES else None
    if re.fullmatch(r"src/js/[^/]+\.js", p):
        return p[len("src/"):]
    for d in ("resources", "codemirror", "scriptlets", "wasm"):
        if p.startswith(f"src/js/{d}/"):
            return p[len("src/"):]
    if re.fullmatch(r"platform/common/[^/]+\.js", p):
        return "js/" + p.split("/")[-1]
    if re.fullmatch(r"platform/common/[^/]+\.json", p):
        return p.split("/")[-1]
    if re.fullmatch(r"platform/firefox/[^/]+\.json", p):
        return p.split("/")[-1]
    if re.fullmatch(r"platform/firefox/[^/]+\.js", p):
        return "js/" + p.split("/")[-1]
    return None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", default="1.76.4")
    args = ap.parse_args()
    ver = args.version

    jobs: list[tuple[str, str]] = []  # (url, dest relative path)
    for path in flat_list("gorhill/uBlock", ver):
        dest = wanted_ubo(path)
        if dest:
            jobs.append((f"{JSD}/gorhill/uBlock@{ver}{path}", dest))

    main_files = set(flat_list("uBlockOrigin/uAssets", "master"))
    for path in main_files:
        # urlhaus-filter (12 MB) is not bundled: uBO downloads it on its first list update.
        for d in ("pgl.yoyo.org", "publicsuffix.org"):
            if path.startswith(f"/thirdparties/{d}/"):
                jobs.append((f"{JSD}/uBlockOrigin/uAssets@master{path}", "assets" + path))
    prod = {
        "/thirdparties/easylist.txt": "assets/thirdparties/easylist/easylist.txt",
        "/thirdparties/easyprivacy.txt": "assets/thirdparties/easylist/easyprivacy.txt",
    }
    for n in ("badlists.txt", "badware.min.txt", "filters.min.txt", "privacy.min.txt",
              "quick-fixes.min.txt", "unbreak.min.txt"):
        prod[f"/filters/{n}"] = f"assets/ublock/{n}"
    for src, dest in prod.items():
        jobs.append((f"{JSD}/uBlockOrigin/uAssets@gh-pages{src}", dest))
    for key, url in EXTRA_LISTS.items():
        jobs.append((url, f"assets/thirdparties/veil/{key}.txt"))

    if os.path.isdir(OUT):
        shutil.rmtree(OUT)

    def run(job: tuple[str, str]) -> str:
        url, dest = job
        target = os.path.join(OUT, *dest.split("/"))
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as f:
            f.write(fetch(url))
        return dest

    with cf.ThreadPoolExecutor(16) as ex:
        for i, _ in enumerate(ex.map(run, jobs), 1):
            if i % 100 == 0:
                print(f"  {i}/{len(jobs)}")
    print(f"fetched {len(jobs)} files")

    # make-firefox.sh: drop the 128px png, stamp the version, keep sidebar for stable only.
    icon = os.path.join(OUT, "img", "icon_128.png")
    if os.path.exists(icon):
        os.remove(icon)
    mpath = os.path.join(OUT, "manifest.json")
    with open(mpath, encoding="utf-8") as f:
        manifest = json.load(f)
    # Local revision: keep compiled filtering snapshots ready for short sessions.
    manifest["version"] = f"{ver}.1" if re.fullmatch(r"\d+\.\d+\.\d+", ver) else ver
    if re.fullmatch(r"\d+\.\d+\.\d+", ver):
        manifest.pop("sidebar_action", None)
    with open(mpath, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, sort_keys=True, ensure_ascii=False)

    # Enable the bundled extra lists and point them at the local copies first.
    apath = os.path.join(OUT, "assets", "assets.json")
    with open(apath, encoding="utf-8") as f:
        assets = json.load(f)
    for key in EXTRA_LISTS:
        entry = assets[key]
        entry["off"] = False
        remote = entry.get("contentURL")
        remote = [remote] if isinstance(remote, str) else list(remote or [])
        entry["contentURL"] = [f"assets/thirdparties/veil/{key}.txt"] + remote
    with open(apath, "w", encoding="utf-8") as f:
        json.dump(assets, f, indent=1, ensure_ascii=False)

    patches = {
        "js/background.js": ("selfieDelayInSeconds: 53,", "selfieDelayInSeconds: 3,"),
        "js/start.js": ('    if ( lastVersionInt === 0 ) {\n        vAPI.net.unsuspend({ all: true, discard: true });\n        return;\n    }', "    // Veil: uBO is built in, so its first installation is the browser's first launch. Keep\n    // network requests suspended until the filter lists are loaded, as on any later launch.\n    if ( lastVersionInt === 0 ) { return; }"),
        "js/storage.js": (
            "    const create = async function() {\n        vAPI.alarms.clear('createSelfie');",
            "    const create = async function() {\n"
            "        // Veil uses a short delay for brief browsing sessions. Never snapshot a\n"
            "        // partially loaded engine, even when loading takes longer than the delay.\n"
            "        if ( µb.readyToFilter !== true || staticNetFilteringEngine.notReady ) {\n"
            "            createTimer.offon({ sec: µb.hiddenSettings.selfieDelayInSeconds });\n"
            "            return;\n"
            "        }\n"
            "        vAPI.alarms.clear('createSelfie');",
        ),
    }
    for relative, (before, after) in patches.items():
        path = os.path.join(OUT, *relative.split('/'))
        with open(path, encoding="utf-8") as f:
            content = f.read()
        if content.count(before) != 1:
            raise RuntimeError(f"uBO startup patch needs updating: {relative}")
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write(content.replace(before, after))

    print("uBO", ver, "->", OUT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
