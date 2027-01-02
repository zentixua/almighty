#!/usr/bin/env bash
# build.sh <an installed NeoForge 1.21.1 server> <almighty jar> <out.jar>: javac against what the server runs on.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); out=$(mktemp -d)
cp_=$( (find "$1/libraries" -name '*-srg.jar'; find "$1/libraries" -name '*.jar') | tr '\n' ':')$2   # the named game first
javac -nowarn -proc:none --release 21 -cp "$cp_" -d "$out" "$here"/src/spike/*.java
cp -r "$here/src/META-INF" "$out/"
jar --create --file "$3" -C "$out" .
