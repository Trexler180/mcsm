#!/usr/bin/env bash
# Runs in the release job with a fresh checkout, after all targets pass.
set -euo pipefail
umask 077
tag=$GITHUB_REF_NAME
version=${tag#helper-v}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
dist=dist/$version
tool=$RUNNER_TEMP/helper-index
pub=$(sed -n 's/^Environment=MCSM_HELPER_INDEX_PUBKEY=//p' deploy/systemd/mcsm-agent.service.d/40-helper.conf)
key=$(mktemp)
trap 'rm -f "$key"' EXIT
printf '%s' "${HELPER_SIGNING_KEY:?missing release key}" > "$key"
unset HELPER_SIGNING_KEY

# Refuse to start a new history if the old branch disappears. Only the first
# release can create the branch. A concurrent update causes a non-fast-forward.
parents=()
if [[ $tag != helper-v1.1.0 ]]; then
    git fetch --depth=1 origin refs/heads/helper-index
    parents=(-p "$(git rev-parse FETCH_HEAD)")
    git show FETCH_HEAD:versions.json > previous.json
    git show FETCH_HEAD:versions.json.sig > previous.json.sig
    "$tool" verify -pubkey "$pub" previous.json
fi

python3 - "$dist" "$version" <<'PY'
from pathlib import Path
import hashlib, json, sys
dist, version = Path(sys.argv[1]), sys.argv[2]
path = dist / "versions.json"
index = json.loads(path.read_bytes())
targets = [line.split("=")[0] for line in Path("apps/mod/targets.properties").read_text().splitlines()
           if line and not line.startswith("#")]
expected = []
for game in targets:
    jar = dist / f"mcsm-helper-{game}-{version}.jar"
    expected.append(dict(mod_version=version, loader="fabric", minecraft_versions=[game],
                         protocol_version=1, size=jar.stat().st_size,
                         sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
                         url=f"https://github.com/Trexler180/mcsm/releases/download/helper-v{version}/{jar.name}"))
if not expected or index != {"schema_version": 1, "builds": expected} or len(list(dist.glob("*.jar"))) != len(expected):
    sys.exit("Release assets do not match the index")
if version != "1.1.0":
    old = json.loads(Path("previous.json").read_bytes())["builds"]
    if any(b["mod_version"] == version for b in old):
        sys.exit("This helper version has already been published")
    index["builds"].extend(old)
    path.write_bytes((json.dumps(index, indent=2) + "\n").encode())
PY

# Compare the actual GitHub uploads before signing. Never overwrite an asset.
gh release create "$tag" "$dist"/*.jar --draft --verify-tag --latest=false \
    --title "MCSM Helper $version" \
    --notes "Server-side Fabric helper. Use only the jar matching your Minecraft version, with Java 25 and Fabric API."
gh release download "$tag" --pattern '*.jar' --dir downloaded
for jar in "$dist"/*.jar; do
    cmp "$jar" "downloaded/${jar##*/}"
done
"$tool" sign -key "$key" "$dist/versions.json"
"$tool" verify -pubkey "$pub" "$dist/versions.json"
gh release upload "$tag" "$dist/versions.json" "$dist/versions.json.sig"
gh release edit "$tag" --draft=false --latest=false
for jar in "$dist"/*.jar; do
    curl --retry 5 --retry-all-errors -fsSL "https://github.com/$GITHUB_REPOSITORY/releases/download/$tag/${jar##*/}" | cmp "$jar" -
done

# One commit exposes the exact index and signature together. This branch has
# no application files or workflows and never needs a force push.
tree=$(
    for name in versions.json versions.json.sig; do
        printf '100644 blob %s\t%s\n' "$(git hash-object -w "$dist/$name")" "$name"
    done | git mktree
)
commit=$(git -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit-tree "$tree" "${parents[@]}" -m "Publish $tag")
git push origin "$commit:refs/heads/helper-index"
