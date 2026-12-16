"""Reproduce all helper jars and stage an exact loader/version index."""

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
DESCRIPTORS = {
    "fabric": ("fabric.mod.json", "McsmHelper"),
    "quilt": ("fabric.mod.json", "quilt/QuiltHelper"),
    "forge": ("META-INF/mods.toml", "forge/ForgeHelper"),
    "neoforge": ("META-INF/neoforge.mods.toml", "neoforge/NeoForgeHelper"),
    "bukkit": ("plugin.yml", "bukkit/HelperPlugin"),
}


def properties(name):
    return dict(line.split("=", 1) for line in (ROOT / name).read_text(encoding="utf-8").splitlines()
                if line and not line.startswith("#"))


def targets():
    games = properties("targets.properties")
    platforms = properties("platforms.properties")
    if not games or games.keys() != platforms.keys():
        raise ValueError("Platform and game targets disagree")
    for game in games:
        _, _, _, _, _, plugins, quilt = platforms[game].split(",")
        variants = {"fabric": ["fabric"], "forge": ["forge"], "neoforge": ["neoforge"],
                    "bukkit": plugins.split("+")}
        if quilt != "-":
            variants["quilt"] = ["quilt"]
        yield game, variants


def filename(game, version, variant):
    suffix = "" if variant == "fabric" else "-" + variant
    return f"mcsm-helper-{game}-{version}{suffix}.jar"


def check(jar, game, version, variant):
    descriptor, entry = DESCRIPTORS[variant]
    with ZipFile(jar) as z:
        names = set(z.namelist())
        descriptors = names.intersection(d for d, _ in DESCRIPTORS.values())
        if descriptors != {descriptor} or f"com/mcsm/helper/{entry}.class" not in names:
            raise ValueError(f"Wrong loader in {jar.name}")
        if z.read("mcsm-helper.properties").decode().splitlines() != [
                "version=" + version, "minecraft=" + game]:
            raise ValueError(f"Wrong target in {jar.name}")
        meta = z.read(descriptor).decode()
        if variant in ("fabric", "quilt"):
            mod = json.loads(meta)
            if mod["depends"]["minecraft"] != "=" + game or mod["version"] != version:
                raise ValueError(f"Invalid loader dependencies in {jar.name}")
        elif version not in meta or (variant != "bukkit" and f'[{game}]' not in meta):
            raise ValueError(f"Invalid metadata in {jar.name}")
    return hashlib.sha256(jar.read_bytes()).hexdigest()


def build(game, version, variants):
    print(f"Building Minecraft {game}", flush=True)
    subprocess.run([str(GRADLE), "clean", "build", "--console=plain",
                    f"-Pminecraft_version={game}"], cwd=ROOT, check=True)
    folder = ROOT / "build" / game / "libs"
    return {variant: check(folder / filename(game, version, variant), game, version, variant)
            for variant in variants}


def entries(folder, version, base):
    result = []
    names = set()
    for game, variants in targets():
        for variant, loaders in variants.items():
            jar = folder / filename(game, version, variant)
            digest = check(jar, game, version, variant)
            names.add(jar.name)
            for loader in loaders:
                result.append(dict(mod_version=version, loader=loader, minecraft_versions=[game],
                                   protocol_version=1, url=f"{base.rstrip('/')}/{jar.name}",
                                   sha256=digest, size=jar.stat().st_size))
    if names != {jar.name for jar in folder.glob("*.jar")}:
        raise ValueError("Unexpected release assets")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path, help="Previously published, verified index")
    parser.add_argument("--base-url", help="HTTPS directory for the new release assets")
    parser.add_argument("--verify", type=Path, help="Recheck staged jars and index without rebuilding")
    args = parser.parse_args()
    version = properties("gradle.properties")["mod_version"]
    base = args.base_url or f"https://github.com/Trexler180/mcsm/releases/download/helper-v{version}"
    if not base.startswith("https://"):
        parser.error("release assets require HTTPS")
    output = args.verify or ROOT / "build" / "release" / version
    if not args.verify:
        output.mkdir(parents=True, exist_ok=True)
        for game, variants in targets():
            first = build(game, version, variants)
            second = build(game, version, variants)
            if first != second:
                raise ValueError(f"{game} is not reproducible: {first} vs {second}")
            for variant in variants:
                name = filename(game, version, variant)
                shutil.copyfile(ROOT / "build" / game / "libs" / name, output / name)
            print(f"{game} verified {len(variants)} jars", flush=True)
    index = {"schema_version": 1, "builds": entries(output, version, base)}
    path = output / "versions.json"
    if args.verify and json.loads(path.read_bytes()) != index:
        parser.error("Release assets do not match the candidate index")
    if args.previous:
        previous = json.loads(args.previous.read_bytes())
        if previous["schema_version"] != 1 or not isinstance(previous["builds"], list):
            parser.error("unsupported previous index")
        urls = {e["url"] for e in index["builds"]}
        if any(e["url"] in urls or e["mod_version"] == version for e in previous["builds"]):
            parser.error("refusing to replace a released build")
        # Deployed agents take the first match when two builds speak protocol 1.
        index["builds"].extend(previous["builds"])
    path.write_bytes((json.dumps(index, indent=2) + "\n").encode())
    print(f"Verified {len(index['builds'])} index entries")


if __name__ == "__main__":
    main()
