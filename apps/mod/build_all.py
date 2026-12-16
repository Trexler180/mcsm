"""Build, test and compare two clean jars per exact Fabric target, then stage an index."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
GRADLE = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")


def properties(name):
    return dict(line.strip().split("=", 1) for line in (ROOT / name).read_text().splitlines()
                if line.strip() and not line.startswith("#"))


def build(game, version):
    print(f"Building Minecraft {game}", flush=True)
    subprocess.run([str(GRADLE), "clean", "build", "--console=plain",
                    f"-Pminecraft_version={game}"], cwd=ROOT, check=True)
    jar = ROOT / "build" / game / "libs" / f"mcsm-helper-{game}-{version}.jar"
    with ZipFile(jar) as archive:
        mod = json.loads(archive.read("fabric.mod.json"))
        if (mod["id"], mod["version"], mod["depends"]["minecraft"]) != (
                "mcsm-helper", version, "=" + game):
            raise ValueError(f"Unexpected metadata in {jar}")
    return jar, hashlib.sha256(jar.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path, help="Previously published, verified index")
    parser.add_argument("--base-url", help="HTTPS directory for the new release assets")
    args = parser.parse_args()
    version = properties("gradle.properties")["mod_version"]
    base = args.base_url or f"https://github.com/Trexler180/mcsm/releases/download/helper-v{version}"
    if not base.startswith("https://"):
        parser.error("release assets require HTTPS")
    index = {"schema_version": 1, "builds": []}
    if args.previous:
        index = json.loads(args.previous.read_bytes())
        if index["schema_version"] != 1 or not isinstance(index["builds"], list):
            parser.error("unsupported previous index")
    output = ROOT / "build" / "release" / version
    output.mkdir(parents=True, exist_ok=True)
    entries = []
    for game in properties("targets.properties"):
        jar, first = build(game, version)
        jar, digest = build(game, version)
        if digest != first:
            raise ValueError(f"{game} is not reproducible: {first} vs {digest}")
        url = f"{base.rstrip('/')}/{jar.name}"
        entry = dict(mod_version=version, loader="fabric", minecraft_versions=[game],
                     protocol_version=1, url=url, sha256=digest, size=jar.stat().st_size)
        if any(old["url"] == url and old != entry for old in index["builds"]):
            raise ValueError(f"Cannot replace a released jar at {url}")
        if entry not in index["builds"]:
            entries.append(entry)
        shutil.copyfile(jar, output / jar.name)
        print(f"{game} verified {digest}", flush=True)
    # The agent takes the first match when two builds speak the same protocol.
    index["builds"] = entries + index["builds"]
    (output / "versions.json").write_bytes((json.dumps(index, indent=2) + "\n").encode())
    print(f"Staged unsigned release in {output}")


if __name__ == "__main__":
    main()
