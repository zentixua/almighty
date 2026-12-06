#!/bin/bash
# Build the Incoming archive (issue #618) from one commit of zentixua/almighty, the same layout as d2fdab2:
#   build-incoming.sh <almighty checkout> <commit> <out dir>
# Needs JDK 25 (JAVA_HOME) for Gradle. Writes <out>/almighty-1.0.0-<short>.zip, its .sha256, SHA256SUMS.inner,
# INSTALL.md and README.md.
set -euo pipefail
REPO=$(cd "$1" && pwd); COMMIT=$2; OUT=$(mkdir -p "$3" && cd "$3" && pwd)
HERE=$(cd "$(dirname "$0")" && pwd)
FULL=$(git -C "$REPO" rev-parse "$COMMIT"); SHORT=${FULL:0:7}
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
git -C "$REPO" worktree add -q --detach "$WORK/src" "$FULL"
(cd "$WORK/src" && ./gradlew build -q)
NAME=almighty-1.0.0-$SHORT; D=$WORK/$NAME
mkdir -p "$D/mods" "$D/almighty"
cp "$WORK"/src/versions/*/build/libs/almighty-1.0.0+*.jar "$D/mods/"
rm -f "$D"/mods/*-sources.jar "$D"/mods/*-dev*.jar
git -C "$REPO" archive "$FULL" LICENSE README.md README.ru.md docs mcp/gm/host plugin/almighty | tar -x -C "$D/almighty"
sed -e "s/@FULL@/$FULL/g" -e "s/@SHORT@/$SHORT/g" "$HERE/INSTALL.template.md" > "$D/INSTALL.md"
(cd "$D" && find . -type f ! -name SHA256SUMS | sort | xargs sha256sum > SHA256SUMS)
(cd "$WORK" && zip -qr "$OUT/$NAME.zip" "$NAME")
(cd "$OUT" && sha256sum "$NAME.zip" > "$NAME.zip.sha256")
cp "$D/INSTALL.md" "$OUT/INSTALL.md"; cp "$D/SHA256SUMS" "$OUT/SHA256SUMS.inner"
cat > "$OUT/README.md" <<R
# Almighty Incoming archive (issue #618)

- \`$NAME.zip\`: snapshot of zentixua/almighty main at $SHORT (mod jars, GM host, plugin, docs, INSTALL.md)
- \`INSTALL.md\`: the same instructions as inside the zip (fresh install and "Update an existing install")
- \`$NAME.zip.sha256\`: checksum of the zip; \`SHA256SUMS.inner\`: checksums of every file inside
R
git -C "$REPO" worktree remove --force "$WORK/src"
ls -la "$OUT"
