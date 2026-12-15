#!/usr/bin/env bash
# Packs the built GM host as the release asset almighty-gm-host-<version>.tar.gz (docs/install/gm-host.md).
#
#   scripts/pack_gm_host.sh <version> <outdir>
#
# Run after `npm ci && npm run build` (or `npm test`) in mcp/gm/host. The archive keeps the repository's layout under
# one top folder, almighty-gm-host-<version>/: the host finds its plugin at the repository root's plugin/almighty
# (five folders up from dist/src/config.js), and the systemd unit expects /srv/almighty/mcp/gm/host, so an owner
# unpacks it with --strip-components=1 into /srv/almighty. node_modules is left out: `npm ci --omit=dev` installs the packages for
# the owner's machine (the sandbox runtime ships per-architecture helpers). The plugin is copied from git (tracked
# files only, without evals/), so a local pack picks up no stray files. The README's links to the docs point at this
# release's tag (docs-style.md: what ships with a release links the docs at its tag). The archive is checked after
# packing.
set -euo pipefail

version=${1:?usage: pack_gm_host.sh <version> <outdir>}
out=${2:?usage: pack_gm_host.sh <version> <outdir>}
root=$(cd "$(dirname "$0")/.." && pwd)
host=$root/mcp/gm/host
name=almighty-gm-host-$version

[ -f "$host/dist/src/main.js" ] || { echo "pack_gm_host: build the host first (npm ci && npm run build in mcp/gm/host)" >&2; exit 1; }

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
dest=$stage/$name
mkdir -p "$dest/mcp/gm/host/dist" "$dest/plugin"
cp -R "$host/dist/src" "$dest/mcp/gm/host/dist/src"
cp "$host/package.json" "$host/package-lock.json" "$host/host.example.toml" "$host/almighty-gm-host.service" \
  "$host/almighty-gm-host-update.service" "$host/almighty-gm-host-update.timer" "$dest/mcp/gm/host/"
sed "s#https://github.com/zentixua/almighty/blob/main/docs/#https://github.com/zentixua/almighty/blob/v$version/docs/#g" \
  "$host/README.md" > "$dest/mcp/gm/host/README.md"
git -C "$root" archive HEAD plugin/almighty ':(exclude)plugin/almighty/evals' | tar -x -C "$dest"
cp "$root/LICENSE" "$dest/"

mkdir -p "$out"
archive=$(cd "$out" && pwd)/$name.tar.gz
tar -czf "$archive" -C "$stage" --owner=0 --group=0 --sort=name "$name"

# What an owner needs is there, and nothing that should not be (installed packages, tests, sources).
list=$(tar -tzf "$archive")
for f in mcp/gm/host/dist/src/main.js mcp/gm/host/dist/src/box-run.js mcp/gm/host/package-lock.json \
  mcp/gm/host/host.example.toml mcp/gm/host/almighty-gm-host.service mcp/gm/host/almighty-gm-host-update.service \
  mcp/gm/host/almighty-gm-host-update.timer plugin/almighty/.claude-plugin/plugin.json LICENSE; do
  grep -qx "$name/$f" <<<"$list" || { echo "pack_gm_host: $f is missing from $archive" >&2; exit 1; }
done
if grep -E "/(node_modules|test|evals|src/[^/]+\.ts)(/|$)" <<<"$list" | grep -v '^.*/dist/src/' >&2; then
  echo "pack_gm_host: the files above do not belong in $archive" >&2; exit 1
fi
# Read whole first: under pipefail, tar | grep -q could end in SIGPIPE and skip the check.
readme=$(tar -xOzf "$archive" "$name/mcp/gm/host/README.md")
if grep -q "blob/main/docs/" <<<"$readme"; then
  echo "pack_gm_host: the README in $archive still links main's docs" >&2; exit 1
fi
echo "$archive"
