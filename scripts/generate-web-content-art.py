#!/usr/bin/env python3
"""Build the on-demand thumbnail/detail bundle used by the web clients."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "src/main/resources/webapp"
ASSETS = WEB / "assets"
MANIFEST = ROOT / "scripts/web-content-art-manifest.json"
TARGETS = {
    "fish": {"thumb": (192, 18_000), "full": (512, 65_000)},
    "achievements": {"thumb": (192, 24_000)},
    "shop": {"thumb": (144, 20_000)},
    "baits": {"thumb": (144, 20_000)},
    "hook-baits": {"thumb": (144, 20_000)},
    "keepnet": {"thumb": (144, 20_000)},
    "backgrounds": {"thumb": (640, 60_000)},
}
VERSION_PATTERN = r"(  const CONTENT_ART_VERSION = ')[a-f0-9]+(';)"

def digest(data):
    return hashlib.sha256(data).hexdigest()


def inputs():
    return {p.relative_to(ASSETS).as_posix(): p for category in TARGETS
            for p in sorted((ASSETS / category).glob("*.png"))}


def pack(version, entries):
    return {"revision": version, "entries": entries}


def corpus_revision(entries):
    return digest(json.dumps(entries, sort_keys=True, separators=(",", ":")).encode())[:12]


def encode(src_item, staging):
    name, path = src_item
    raw = path.read_bytes()
    assert raw[:8] == b"\x89PNG\r\n\x1a\n" and raw[12:16] == b"IHDR", name
    w, h = struct.unpack(">II", raw[16:24])
    row = {"source_sha256": digest(raw), "variants": {}}
    for variant, (cap, budget) in TARGETS[path.parent.name].items():
        rel = (Path(variant) / name).with_suffix(".webp")
        out = staging / rel
        out.parent.mkdir(parents=True, exist_ok=True)
        geometry = [] if max(w, h) <= cap else ["-resize", str(cap), "0"] if w >= h else ["-resize", "0", str(cap)]
        for quality in (82, 74, 66):
            subprocess.run(["cwebp", "-quiet", "-m", "4", "-q", str(quality),
                            "-alpha_q", "100", "-metadata", "none", *geometry,
                            str(path), "-o", str(out)], check=True)
            data = out.read_bytes()
            if len(data) <= budget:
                break
        else:
            raise SystemExit(f"{name} {variant} exceeds {budget} bytes")
        row["variants"][variant] = {"path": rel.as_posix(), "bytes": len(data), "sha256": digest(data)}
    return name, row


def check_inventory_art(paths):
    # A manifest built from globs alone cannot detect a missing catalog icon.
    catalog = json.loads((WEB.parent / "bait-catalog-v1.json").read_text())
    codes = {
        "baits": {bait["code"] for bait in catalog["baits"]},
        "hook-baits": {bait["code"] for bait in catalog["baits"]},
        "keepnet": {fish["category"] for fish in catalog["species"]},
    }
    android = ROOT / "mobile/android-app/app/src/main/assets"
    for folder, names in codes.items():
        for code in sorted(names):
            key = f"{folder}/{code}.png"
            if key not in paths or not (ASSETS / "originals" / key).is_file():
                raise SystemExit(f"Missing inventory PNG or source: {key}")
            with paths[key].open("rb") as stream:
                if struct.unpack(">II", stream.read(24)[16:24]) != (1024, 1024):
                    raise SystemExit(f"Unexpected inventory icon dimensions: {key}")
            mobile = android / folder / f"{code}.webp"
            if not mobile.is_file() or mobile.read_bytes()[8:12] != b"WEBP":
                raise SystemExit(f"Missing or invalid Android icon: {mobile}")


def check(data, paths):
    check_inventory_art(paths)
    entries = data["entries"]
    version = corpus_revision(entries)
    if version != data["revision"] or list(entries) != list(paths):
        raise SystemExit("Content manifest and PNG inventory differ; regenerate")
    shared = (WEB / "scripts/shared.js").read_text()
    if f"  const CONTENT_ART_VERSION = '{version}';" not in shared:
        raise SystemExit("Content manifest and shared.js version differ")
    for name, row in entries.items():
        path = paths[name]
        if digest(path.read_bytes()) != row["source_sha256"]:
            raise SystemExit(f"Source changed: {name}")
        specs = TARGETS[path.parent.name]
        if set(row["variants"]) != set(specs):
            raise SystemExit(f"Missing variants: {name}")
        for role, variant in row["variants"].items():
            expected = (Path(role) / name).with_suffix(".webp").as_posix()
            blob = (ASSETS / "web-content" / version / expected).read_bytes()
            if (expected != variant["path"] or blob[8:12] != b"WEBP" or
                    digest(blob) != variant["sha256"] or len(blob) != variant["bytes"] or
                    len(blob) > specs[role][1]):
                raise SystemExit(f"Invalid variant: {name} {role}")
    print(f"Verified {len(entries)} sources, {sum(len(x['variants']) for x in entries.values())} WebP variants ({version})")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--check", action="store_true")
    args = p.parse_args()
    paths = inputs()
    if args.check:
        return check(json.loads(MANIFEST.read_text()), paths)
    with tempfile.TemporaryDirectory() as tmp, ThreadPoolExecutor(max_workers=4) as pool:
        stage = Path(tmp)
        entries = dict(pool.map(lambda item: encode(item, stage), paths.items()))
        version = corpus_revision(entries)
        dest = ASSETS / "web-content" / version
        if not dest.exists():
            shutil.copytree(stage, dest)
    shared = WEB / "scripts/shared.js"
    new, count = re.subn(VERSION_PATTERN, lambda m: m[1] + version + m[2], shared.read_text())
    if count != 1:
        raise SystemExit("Expected one CONTENT_ART_VERSION declaration")
    shared.write_text(new)
    data = pack(version, entries)
    MANIFEST.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n")
    check(data, paths)


if __name__ == "__main__":
    main()
