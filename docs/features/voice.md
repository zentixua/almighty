# Voice

English · [Русский](../ru/features/voice.md)

Players can talk to the game master instead of typing `/gm`. It needs the same Almighty jar on the player's client
as well; everyone else keeps joining with an unmodified client, and a client with the jar still joins servers
without it. Every node's jar has the client part. This page is for the server owner; players read
[Voice for players](../players/voice.md).

## Set it up

Voice uses ElevenLabs' newest realtime speech-to-text model (`[voice] model = "auto"`, today Scribe v3 Live; set an id
there to pin one) with your API key, which stays on the server: type `/almighty voice key elevenlabs <key>` in the
server console (or put `elevenlabs <key>` in `config/almighty/voice.key`, readable only by the server's user), and
`/almighty voice key clear` to remove it. For each message the server gives the player's client a single-use token
(15 minutes, one session) and the client streams the speech to ElevenLabs with it. ElevenLabs bills the key's account
by audio time, about $0.22 per hour of speech.

## Limits

Limits in `config/almighty-common.toml`, `[voice]`: `player_minutes_per_hour` (60) and `server_minutes_per_day` (600);
each message is at most `utterance_seconds` (60) and counts at least 15 seconds. A short line in an unexpected language
is [read twice](../players/voice.md#settings) and counts as two messages. `/almighty voice` shows whether voice
is on and the minutes used. Who may speak: the permission `almighty.voice` (default: member, as `/gm` on a friends
server).
