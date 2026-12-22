#!/bin/bash
# run.sh <minecraft classes jar> <dir of client libraries> <pcm> <rate>
set -e
here=$(cd "$(dirname "$0")" && pwd); out=$(mktemp -d); J=${JAVA_HOME:-/opt/jdk25}/bin; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
cp="$1:$(ls "$2"/*.jar | tr '\n' ':')"
"$J/javac" -nowarn -cp "$cp" -d "$out" "$here/SpeechSpike.java"
for mode in speech naive; do
  printf '[general]\ndrivers = wave\n[wave]\nfile = %s\n' "$out/$mode.wav" > "$out/al.conf"
  ALSOFT_CONF="$out/al.conf" ALSOFT_DRIVERS=wave "$J/java" --enable-native-access=ALL-UNNAMED -cp "$out:$cp" SpeechSpike "$3" "$4" "$mode" 2>&1 | tail -12
  python3 "$here/check.py" "$3" "$4" "$out/$mode.wav"
done
echo "recordings: $out"
