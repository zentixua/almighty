# Voice: the game master and its bots speak aloud (#741, related #663)

**Postponed by Artem (22.12.2026).** Not part of this update: not in PLAN.md, the merge order or the release. A draft kept
for later; the critic did not review it, and nothing should be built from it.

Marks: (run) done for this design, (read) in code or a primary source on 2026-12-22, (assumed) neither.

## Decision

One optional field on a `say` delivery: `voice: {name?, at?}`. The server buys the speech once from ElevenLabs with the
key it already holds, and sends the sound over the existing `almighty:ui` channel to those recipients whose client has
the client part. The client plays it with Minecraft's own sound engine. The text always goes to everyone, first.
No new tool, channel, mod dependency, library or mixin. Size M.

## What people get

- **Player with the jar:** hears the line about half a second after the text (assumed, see Latency); a bot's or a
  creature's line comes from where it stands and moves with it. Volume is vanilla's "Voice" slider; 0 is silence.
  Pressing the talk key silences the game master at once.
- **Player without the jar:** exactly today's text. Vanilla's Narrator (Ctrl+B, "Narrates All" or "System") already
  reads the game master's lines aloud for free with the computer's own voice: `say` is a system message and
  `ChatListener` hands those to the narrator on 1.21.1 and 26.3 (read). The docs should simply say so.
- **Owner:** nothing new to install. The same key, two caps, about $0.3 to $0.4 per 10 minutes of speech.
- **Game master:** says "Guard speaks in George's voice" by naming the voice in the call. Which character has which
  voice, and whether to speak at all, is the people's words and the agent's memory file, not a table of ours.

Example: `{"to": "to/@near(10,64,5,24)", "as": "Guard", "text": "Halt!", "voice": {"name": "George", "at": "Guard"}}`

## The code today (read)

- `act/Deliveries.java`: `parse` accepts only `to, text, component, style, as, buttons`; `deliver` resolves every
  audience and text before the first line goes out and lists `received`. Rules use the same parser
  (`rules/Declarative.java:235`), so a field added here also works in rules.
- `Deliveries.java:284`: below the owner, `as` refuses any online player's name. Bots are players, so an agent cannot
  speak as its own bot today.
- `voice/`: speech to text only. The server mints a single-use token, the client streams to ElevenLabs. The key is in
  `config/almighty/voice.key`, never sent to a client. `VoiceQuota` counts minutes of listening, not characters.
- `ui/UiProtocol.java:39`: JSON text, at most 8192 characters a message; unknown types and `hello` features ignored,
  so new message types need no version bump. `ui/UiChannel.reaches` already excludes bots and vanilla clients.
- The client part has no sound output at all.

## Speech service

ElevenLabs, the provider already used. The same API key works for text to speech if it was not created with
restricted permissions (assumed: not tried with a key; a refusal must read "the key lacks text to speech").

| Model | $ per 1,000 characters | Median latency (theirs, no network) | Languages |
|---|---|---|---|
| `eleven_v4_turbo` (proposed default) | 0.04 | ~100 ms | 90+ |
| `eleven_v4` | 0.08 | not stated | 90+ |
| `eleven_flash_v2_5` | 0.04 | ~100 ms | 32, Russian and English included |

All (read): [prices](https://elevenlabs.io/pricing/api), [models](https://elevenlabs.io/docs/overview/models),
[capabilities](https://elevenlabs.io/docs/capabilities/text-to-speech). Russian on v4 Turbo is assumed from "90+".

- **Cost of 10 minutes:** 167 Russian characters gave 12.4 s in our sample (run, Piper), so about 8,100 characters:
  $0.32 on v4 Turbo, $0.65 on v4. ElevenLabs' own figure (10,000 characters ≈ 10 minutes) gives $0.40 and $0.80.
  The number of hearers does not change it: the server buys once and sends copies.
- **Free plan:** 20,000 characters a month on Turbo-class models, about 20 minutes; non-commercial use only; no
  Voice Library voices through the API (read: pricing page, [terms](https://elevenlabs.io/terms-of-use)). The terms
  bar users under 18 from the service: the owner is the user, not the players (our reading, not legal advice).
- **Call:** `POST /v1/text-to-speech/{voice_id}/stream?output_format=pcm_24000`
  ([reference](https://elevenlabs.io/docs/api-reference/text-to-speech/stream)). Only `pcm_44100` is documented as
  needing Pro. `say` has the whole text at once, so their WebSocket input streaming is not needed.
- **Voices:** `GET /v2/voices` gives names, labels and descriptions. Cached like the model list. An unknown name is a
  400 that lists the available ones, which also shows the agent what exists; `status`'s `voice` block names them too.

**Latency** (assumed, sum of parts): model 100 ms + network 20 to 200 + server tick 50 + client buffer 200 ≈ 0.4 to
0.6 s after the text. The client's share was run (playing 2 to 51 ms after the 300 ms simulated first audio, the
first 200 ms arriving together). Real first-audio time was **not** measured: no paid calls were allowed.

## Audio path

1. `Deliveries.deliver` sends the text as today, then gives `voice/Speech` the plain text, voice, place and the
   recipients that said `speech` in `hello`. Nobody can hear it: nothing is bought.
2. `Speech` streams the HTTP answer off-thread, cuts it into 100 ms messages and, on the server tick, sends each hearer
   what is due plus up to 2 s ahead. So a stop also stops traffic, and a burst never floods a connection.
3. New messages, server to client: `speech.start {n, rate, at}`, `speech.audio {n, pcm}` (base64), `speech.end {n}`,
   `speech.stop {n}`. `at` is an entity id, a position, or absent (heard in the head, not placed).
4. The client part queues lines per speaker and plays them through a vanilla `SoundInstance`, category `VOICE`.

**Codec: none.** Raw 24 kHz PCM, measured on the sample speech, zlib level 6 per message as Minecraft compresses (run):

| 100 ms messages at 24 kHz | KB/s for one hearer | Largest message |
|---|---|---|
| raw binary | 48.0 | 4,800 bytes |
| binary + zlib | 40.0 | |
| JSON with base64 | 64.4 | 6,439 characters (limit 8,192) |
| **JSON with base64 + zlib (on the wire)** | **43.7** | |

The existing JSON channel costs only 9 % more than a second, binary channel would, so there is no reason to add one.
Ten hearers of one line take about 3.5 Mbit/s while it plays; a home connection should cope (assumed).
Opus would be 4.0 KB/s (run, ffmpeg, 32 kbit/s) but the game ships no Opus or MP3 decoder on any node (read: version
manifests of 1.21.1, 26.1.2, 26.3; only `org.jcraft:jorbis` and `lwjgl-stb`, both Vorbis, which ElevenLabs does not
offer). A pure Java decoder, Concentus 1.0.2, is 421,531 bytes, last released in May 2024. Not worth it now. If a real
server shows the traffic hurts, `pcm_16000` (29.6 KB/s, run) is a one-word change; Opus comes after that.

**Playback without a mixin on every node (read):**

- NeoForge patches `SoundInstance.getStream(SoundBufferLibrary, Sound, boolean)` for exactly this: present in the
  21.1.264, 26.1.2.130 and 26.3.0.118 userdev patches.
- Fabric API (already required) has `FabricSoundInstance.getAudioStream(...)`, in both cached `fabric-sound-api-v1`
  jars (2.0.4 and 2.0.8).
- `SoundSource.VOICE` exists on every node (labelled "Voice/Speech" on 1.21.1, "Narrator/Voice" on 26.x).

**Two traps the build must respect:**

- An empty read ends a sound for good. `Channel.pumpBuffers` refills only as many buffers as were played, so a `null`
  while the network is late loses that slot, the source stops and the engine drops it. The stream must return 50 ms of
  silence instead. If a long client freeze still stops the source, the client starts a new instance with the rest.
- The streaming pool has 2 to 8 channels, shared with music. No free channel: the text stands, no sound.

## Spike (run)

`spikes/voice/SpeechSpike.java`: vanilla's real `Library` and `Channel` from the client jars, headless, OpenAL Soft
writing a WAV. PCM passes through the real message shape at 1.5× speed; the network stalls from 4.0 to 7.5 s and the
client freezes once for 300 ms. The speaker is 8 blocks to the left. `naive` returns `null` when nothing has arrived.
The 1.21.1 jar was renamed with Mojang's mappings (AutoRenamingTool 2.0.4). `check.py` measures the recording.

```text
$ JAVA_HOME=/opt/jdk25 ./run.sh client-26.3.jar libs-26.3 ru24.pcm 24000
speech: speech 12.4 s in 125 messages (largest 6439 characters), playing after 351 ms, stopped at 14283 ms,
        received 125/125, never played 0 ms, 29 silent 50 ms fillers
source 12.4 s, active speech 8.5 s; heard 14.7 s, active speech 8.5 s   (right channel silent)
naive:  ... stopped at 6154 ms, received 58/125 ...
source 12.4 s, active speech 8.5 s; heard 6.4 s, active speech 4.0 s

$ JAVA_HOME=/opt/jdk25 ./run.sh client-1.21.1-named.jar libs-1.21.1 ru24.pcm 24000
speech: ... playing after 304 ms, stopped at 14302 ms, received 125/125, never played 0 ms, 30 silent fillers
source 12.4 s, active speech 8.5 s; heard 14.5 s, active speech 8.5 s   (right channel silent)
naive:  ... stopped at 6151 ms, received 58/125 ...   heard 6.3 s, active speech 4.0 s
```

26.1.2 gave the same: speech received 125/125, never played 0 ms, active 8.6 s heard; naive stopped at 6165 ms.

So arriving speech plays whole, placed, and survives a stall on all three game versions. The input is Piper
speech resampled to 24 kHz mono (`ffmpeg -ar 24000 -f s16le`); the sample is not in the repository.

**Not run:** a real ElevenLabs call (voice quality, true latency, key permissions), a real client with a window and
speakers, a real network connection, the `SoundInstance` hooks inside a running game.

## Rules of behaviour

- **Who may be the speaker (`at`):** a position, a creature, or a bot the caller may direct (the owner rule of #577).
  Never a real player: 403, who is who. The same rule lets `as` carry the caller's own bot's name.
- **Hearing:** among the delivery's recipients; with `at`, only those in that dimension within 32 blocks (linear
  fade; 32 is a taste value, assumed). A muted player hears no line meant for many, as with text.
- **Order:** one speaker's lines follow each other; different speakers may overlap. Kept lines for offline players
  are not spoken when they join.
- **Right:** a new row `speak.aloud`, member by default. Lacking it never blocks the text.
- **Caps:** `speak.characters` as an hourly quota per person through the existing `Gate.chargeCounters` (10,000, about
  $0.40), and `[voice] speech_characters_per_day` for the whole server, owner included (50,000, at most $2 a day on
  Turbo). Characters, because that is what is billed. The full text is charged before the call; a stopped line is not
  refunded (assumed the provider bills it whole).
- **Stop, pause, undo:** a running line is a `Scopes.Kind.SPEECH` artifact, so `/gm stop`, `scope.stop` and pause end
  it like a job: HTTP closed, `speech.stop` sent. `undoable: none`, like every `say`.
- **Failure:** no key, no right, cap reached, provider down or refusing: the text is already out. The answer to `say`
  carries `voice: {heard_by: [...]}` or `voice: {off: "no_key" | "rights" | "quota" | "disabled"}`; `say` does not wait
  for the provider, so its later error goes to the log and the `system` stream, once per cause. Nothing in chat.
- **Abuse:** spam is bounded by the two caps and by the game master deciding to speak. Voices are only those in the
  owner's account, so nobody can clone a voice through the game.
- **Privacy:** the text of spoken lines goes to ElevenLabs, private ones included. Audio is never stored.

## What changes where

| Part | Change | Lines (assumed) |
|---|---|---|
| `voice/Speech` (new) | running lines, pacing, hearers, scope holder | 220 |
| `voice/ElevenLabs`, `VoiceConfig` | speech stream, voices list; three settings below | 100 |
| `act/Deliveries` | parse and check `voice`, own bot in `as`, answer | 70 |
| `policy/Node`, `Policy`, `RightsCompiler`, `methods.json`, `Scopes` | right, quota, kind | 40 |
| `ui/UiProtocol`, `UiChannel` | four messages, the `speech` feature | 50 |
| `client/voice/SpeechStream`, `SpeechPlayer` (new) | buffer, queue per speaker, barge-in | 220 |
| `neoforge/`, `fabric/` client | the sound instance with each loader's stream method | 50 |
| Tool text, notes, docs in English and Russian | voice, costs, privacy, configuration, permissions | 120 |

Settings in `[voice]`: `speech_model` ("eleven_v4_turbo"), `speech_voice` (the default voice; empty: the account's
first), `speech_characters_per_day` (50000; 0 turns speech off). No client setting: the volume slider is it.
Jar size: our classes only, about 15 to 20 KB (assumed); no library.

**Tests.** Unit: `SpeechStream` never returns empty before the end and loses no byte (the spike's trap), pacing,
message size under 8192, character caps. GameTest with a local stand-in provider (as `GmVoiceGameTests` has): only a
client with `speech` gets audio; bots and vanilla players none; the text arrives on 401, 429 and a dead provider;
nothing is bought when nobody hears; stop ends the stream; a real player as `at` is refused. By hand: real sound in a
real client on one NeoForge and one Fabric node, since CI has no sound device and no key.

## Rejected

- **Client fetches the speech itself** (ElevenLabs has a `tts_websocket` single-use token,
  [read](https://elevenlabs.io/docs/api-reference/tokens/create)). It mirrors speech to text and saves server traffic,
  but every hearer pays again, and a modified client could spend the token on any text.
- **Simple Voice Chat or Plasmo Voice as the way.** Simple Voice Chat is current on every node and 26.4.1 (2.6.28), and
  its server API plays 48 kHz audio from an entity (`createEntityAudioChannel`, `createAudioPlayer`; read in
  voicechat-api 2.6.27). It would spare the client code, but it needs another mod on server and clients, and the mod
  is all rights reserved. As an optional `compat/voicechat` (about 100 lines, S) it would let players who have that mod
  but not our jar hear bots. Leave it out of this update; `Speech` already separates "audio" from "how it reaches a
  hearer", so it can follow. Whether Artem's modpack has it: not checked (no access to that repository).
- **OpenAI:** a second key; its `gpt-4o-mini-tts` is marked deprecated
  ([read](https://developers.openai.com/api/docs/models/gpt-4o-mini-tts)).
- **Piper on the server (free, local):** works (run: Russian voice, 12.4 s of speech in 3.5 to 3.8 s, first sentence
  after 0.6 to 0.7 s on this shared 4-core machine), but it brings Python or native binaries, a 63 MB model per voice,
  GPL-3.0 code, and the tested voice's data licence is "Unknown" on its own card. Breaks "one jar".
- **Computer's own voice from our client part** (Mojang's `text2speech`, shipped on every node): one voice, no
  placement, language as the player's system has it. Vanilla's Narrator already does it; code of ours adds nothing.
- **Sounds in a resource pack for vanilla clients:** every new line would need a pack push and reload.
- **A character-to-voice table, a `speak` tool, speaking every line automatically:** policy, not mechanism.
- **Speaking a bot's ordinary chat (`bot.act` chat):** a second door; `say` with `as` and `at` does it.

## Order and size

1. **PR 1, server (M, about 480 lines + tests):** field, provider, caps, right, messages, docs. No jar offers `speech`
   yet, so nothing is bought and nothing audible changes.
2. **PR 2, client (S to M, about 270 lines + tests):** the player on five nodes, then the manual sound check.

PR 1 needs the bot-owner rule of #577 first; without it, `at` and `as` would accept any bot. Ship both in one release.

**Risks:** voice quality and delay are unproven until one paid trial; a client freeze past the buffer makes a gap; the
sound hooks differ per loader and only a real client proves them; other sound mods may touch the engine (not checked).

## Needs Artem's word

1. **Paid trial before release:** about 2,000 characters on his key ($0.08 to $0.16) to hear Russian and English and
   measure the delay. Recommend yes; it settles the only real unknown.
2. **On by default where a key is already set?** Recommend yes: the agent speaks only when it chooses to and the cap is
   $2 a day. The other way is `speech_characters_per_day = 0` by default.
3. **Default model:** recommend v4 Turbo; v4 costs twice as much and may sound better, which the trial will show.
4. **Simple Voice Chat module:** recommend not now; reconsider if his friends already have that mod.
