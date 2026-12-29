#!/bin/sh
# End-to-end check of voice against ElevenLabs Scribe v2 Realtime with the mod's own code (ElevenLabs.mint and the
# client's ScribeStream): mints a single-use token with the owner's key, streams a WAV file in real time and prints
# partial and committed transcripts.
#   ELEVENLABS_API_KEY=sk_... tools/voice_smoke.sh [file.wav] [language: auto|ru|en|...] [model: auto|<id>]
# Without a key it shows the provider's refusal (a dummy key). The WAV must be 16-bit mono PCM at 16000, 22050, 24000,
# 44100 or 48000 Hz; SMOKE_EXPECT=en,ru names the languages to expect, as the client does with auto. src/test/resources/voice/{ru,en}.wav are spoken samples (espeak-ng).
set -e
cd "$(dirname "$0")/.."
./gradlew -q :1.21.1-neoforge:testClasses
node=versions/1.21.1-neoforge/build/classes/java
gson=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/com.google.code.gson/gson" -name 'gson-2*.jar' ! -name '*sources*' | sort | tail -1)
exec java -cp "$node/main:$node/test:$gson" ua.zentix.almighty.voice.VoiceSmoke "${1:-src/test/resources/voice/ru.wav}" "${2:-auto}" "${3:-auto}"
