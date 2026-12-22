#!/usr/bin/env bash
# Spike: the npm package `npx` would run. usage: pack-npm.sh <built copy of the repo> <outdir>
# Two differences from today's host: the plugin travels inside the package, and the box finds the installed packages
# where npm puts them (beside the package, not under it). Everything else is the current build, unchanged.
set -euo pipefail
src=$1 out=$2 s=$(mktemp -d)
trap 'rm -rf "$s"' EXIT
cp -R "$src/mcp/gm/host/"{package.json,README.md,host.example.toml,almighty-gm-host.service} "$s/"
mkdir -p "$s/dist" "$s/plugin" && cp -R "$src/mcp/gm/host/dist/src" "$s/dist/src"
cp -R "$src/plugin/almighty" "$s/plugin/almighty" && rm -rf "$s/plugin/almighty/evals" && cp "$src/LICENSE" "$s/"
sed -i "s#path.resolve(HERE, '..', '..', '..', '..', '..', 'plugin', 'almighty')#path.resolve(HERE, '..', '..', 'plugin', 'almighty')#" "$s/dist/src/config.js"
if [ -z "${KEEP_PACKAGES_BUG:-}" ]; then
  sed -i "s#^const PACKAGES = .*#const PACKAGES = path.resolve(path.dirname(fileURLToPath(import.meta.resolve('@anthropic-ai/claude-agent-sdk'))), '..', '..');#" "$s/dist/src/box.js"
fi
node -e 'const f=process.argv[1],p=JSON.parse(require("fs").readFileSync(f));p.version=process.argv[2];delete p.private;delete p.devDependencies;delete p.scripts;p.files=["dist","plugin","host.example.toml","almighty-gm-host.service"];require("fs").writeFileSync(f,JSON.stringify(p,null,2))' "$s/package.json" "${VERSION:-0.0.0-spike.1}"
mkdir -p "$out" && (cd "$s" && npm pack --silent --pack-destination "$out")
