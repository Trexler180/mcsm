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
previous=()
if [[ $tag != helper-v1.1.0 ]]; then
    git fetch --depth=1 origin refs/heads/helper-index
    parents=(-p "$(git rev-parse FETCH_HEAD)")
    git show FETCH_HEAD:versions.json > previous.json
    git show FETCH_HEAD:versions.json.sig > previous.json.sig
    "$tool" verify -pubkey "$pub" previous.json
    previous=(--previous previous.json)
fi

python3 apps/mod/build_all.py --verify "$dist" "${previous[@]}"

# Compare the actual GitHub uploads before signing. Never overwrite an asset.
gh release create "$tag" "$dist"/*.jar --draft --verify-tag --latest=false \
    --title "MCSM Helper $version" \
    --notes "Server-side helper for Java 25. Use the Bukkit plugin for Spigot, Paper or Purpur. For mods choose the matching Forge, NeoForge or Quilt jar, or the unsuffixed Fabric jar. Fabric and Quilt require Fabric API. Check versions.json for exact supported combinations."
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
