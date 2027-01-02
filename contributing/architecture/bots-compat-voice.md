# Bots, mod compatibility, client part and voice

Player bots, compat modules, and the optional client part with push-to-talk voice. Bots in depth: [Bots and vision](../agent-bots.md).

- `bot/`: player bots (`Bots`: who is here, their ticks in turns, their end; `BotLogin`: the way in, name protection; `BotActs`: rights for what a bot does in the world; `BotLabels`: the marker; `Bot`: connection, packet reception, inbox,
  hearing; the agent and the requester it was made for, whose it is to remove, `Gate.requireOwn`, #577; `BotPlayer`: bot player class; `BotConnection`: its end and the reason; the login step mods expect: `Platform.preLogin`; `Controls`: client keyboard and mouse; `Vehicles`: the bot's vehicle;
  `VehicleDriver`: mod vehicle driver; `Steps`/`Program`: `bot.act` steps; `WalkTo`: `walk_to`, which picks the way as it starts and owns the movement keys: `Walk` on foot or on a mount that walks, driven by `engine/`, `FlyTo` in creative flight, to rest at the point, by the way `Airway` finds, `Ride` straight in a boat or another vehicle; `Aim`: turns a click so the crosshair is on what it names, or says why not; `Cell`: one block into one cell, by what the game answers to `Placing` and from a place `Approach` finds, which `walk_to` with `reach` (`Reach`) uses too; `Pick`: the pick-block key and the creative inventory; `Eye`: vision without an image).
  `view/EyeView`: first-person image (a map on an item frame drawn as its picture, as players see it); `world/Rays`: rays through ready chunks. Bots know nothing about other mods;
  the mod id is not in bot data (UUID: `AgentBot:<name>`).

- `compat/`: mod compatibility only for what common paths (client packets, player input, tags, notes) cannot do.
  `Compat` selects modules using `ModList`; a mod's module is `compat/<mod>`, the mod is `compileOnly`, and the module
  class loads only when the mod is installed. Modules: `immersiveaircraft/ImmersiveAircraftDriver` drives IA aircraft
  (the pilot's client drives them with its own code); `sable/SableShips` exposes Sable ships (`world/Ship`,
  `world/Ships`: position, rotation, velocity, plot, block entities) through sable-companion, Sable's public library
  (MIT, shipped by Sable itself; `compileOnly` here). Do not touch Sable internals: no API guarantees, and some classes
  do not load on a dedicated server (signatures with `ClientLevel`; Groovy cannot see them either; scripts access
  ships only through `gm.ship`).
  `mixauth/MixAuthLogin` is the `policy/Logins.Mod` of MixAuth ([policy-gate](policy-gate.md)): it vouches for a bot and says
  who has still to log in. MixAuth has no API and owners' rights rest on what its classes mean, so only versions checked on a
  server are taken (`VERSIONS`); any other is `Logins.UNSUPPORTED`.
  `iris/IrisShaders` (1.21.1) says whether a shader pack draws the world: pages in the world are drawn another way then ([clients](clients.md)).
  `ledger/LedgerHistory` reads who changed what in the world (#744) from Ledger (Fabric) or Neo-Ledger, its NeoForge port:
  one mod id and one interface, `LedgerApi` (beside it only the length of its queue, `ActionQueueService.size`, as
  `/ledger status` says it: the API has no word for rows not written yet). It is the only class naming them, a `WorldHistory.Source`; `world/WorldHistory`
  (field of `GmServer`) turns a source off with one log line when a `LinkageError` shows its interface has changed, also
  one from inside a future, which runs on the logger's threads. `ApiHistory` is the bridge method `history`: one running
  call per agent, 10 s for an answer (Ledger's queries wait while a level's `noSave` is set), `until` fixed in the page
  cursor, rows of one act folded into one entry. Rights: `observe.self` calls it; `Gate.lacking` names the call's people
  without `observe.players`, for whom the rows must be their own or the box their own claim (`Claims.claimedFor`; then
  block and container rows only). No filter on action kinds goes to the logger: it answers nothing at all when one of
  them was never logged yet. Rolling back what it recorded: [journal](journal.md).

- Optional client part and voice (`ui/`, `voice/`, `client/`): the same jar on a client adds push-to-talk voice to
  the GM. Channel `almighty:ui` (`ui/UiProtocol`: one JSON payload type, loader version frozen at "1", our own
  `hello`/`ui_version` for compatibility; registered optional both ways by `neoforge/NeoForgeUi`, `fabric/FabricUi`);
  the server only answers, and only players whose connection has the channel (`UiChannel.reaches`, never bots).
  `voice/Voice`: `voice.token` → node `almighty.voice` (member; `Node.playerOnly`, never an agent right), quotas
  (`VoiceQuota`: each token reserves up to `[voice] utterance_seconds` (default 60: ElevenLabs documents no maximum
  for a realtime session; the client's hard cap is the same number, `max_seconds`, and a session the provider ends by
  its own limit, `session_time_limit_exceeded`, ends like the cap and sends what was heard), settled by the client's
  `voice.used` for that utterance `n`, at least 15 s, which bounds an under-reporting client to about
  (cap + 5) / 15 times its quota, 4× at the default; `[voice]` in
  `almighty-common.toml`, declared in `VoiceConfig`), then an ElevenLabs single-use token minted off the server
  thread (model: `[voice] model`, `auto` = `ScribeModels.NEWEST_KNOWN`, scribe_v3_live, since `/v1/models` lists no
  speech-to-text models to ask for a newer one); commits: the provider's (`ScribeModels.commitStrategy`: `turn_prediction` on scribe_v3_live and newer, `vad` before,
  1.0 s of silence), never `manual` (one growing segment is re-decoded on mic noise and its words keep flipping); the
  client's final commit flushes the tail (padded with 0.3 s of silence: a commit of under 0.3 s of uncommitted audio is
  `commit_throttled` and closes the session) and is followed by a 0.5 s silent marker commit; the provider answers each
  commit in order, so after the stop non-empty commits are appended and the first empty one ends the wait
  (`VoiceSession`, bounded by 6 s; closing our side early drops the answers) (`ElevenLabs`,
  `max_session_duration_seconds` = the reservation). Languages (#988): the provider guesses from the sound alone and
  takes named ones only as a strict limit, so `voice.language` wins, and with `auto` `client/voice/SpokenLanguages`
  names the computer's, its keyboard layouts' (`KeyboardLayouts`, by JNA: Windows `GetKeyboardLayoutList`, macOS Text
  Input Sources, Linux the X keymap's groups looked up in xkeyboard-config's `evdev.xml`; without Xwayland, or where
  that file is elsewhere, as on NixOS, no layouts) and the game's. The game's default language alone says nothing and
  is left to the provider. A main language the provider does not take is refused before the token is looked at, so
  `ScribeStream` opens the same line's session anew without the list. Not `multilang_mode`: the provider warns of
  short phrases. CI looks at real layouts on Linux alone. The key: console `/almighty voice key`
  (`VoiceCommand`) or `config/almighty/voice.key` (600), held as `Secret` (redacted). A spoken `ask` goes through
  `voice/AskBridge` to `GmCommand.submit` (the `/gm` path), its `gm` event marked `input: "voice"`. The long-text box
  (1.21.1, where the game has no dialogs; 26.x uses a vanilla dialog, [feed-and-chat](feed-and-chat.md)): a client
  whose `hello` lists `compose` is sent `compose {max: 2000}` on `/gm` alone and opens `client/ComposeScreen` (vanilla
  `MultiLineEditBox`); it sends `ask {text, via: "box"}`, which `feed/LongText.submit` takes as a typed `/gm` message
  (line breaks kept, `input: "box"`), answered `ask.result {via: "box"}` on the status line; a refused text stays as the
  box's draft. Owner's log (INFO, `Almighty voice:`): one line per finished
  utterance from the client's `voice.used` (`first_partial_ms`, `outcome`, `text_length`: clamped, known words only,
  only for an issued token; `Voice.usageLine`) and one per refused token (`Voice.refusalLine`); never audio, text,
  tokens or the key (`VoiceLogTest`). Client classes
  (`client/`, `neoforge/AlmightyNeoForgeClient`, `fabric/AlmightyFabricClient`) load only from the client entry
  points; server code reaches the client only through `UiChannel.client`. `client/voice/VoiceSession` is the plain
  state machine; `Microphone` (javax.sound, own thread) and `ScribeStream` (java.net.http WebSocket) feed it through
  a queue drained on the client tick; `client/StatusLine` is the HUD line above the action bar (any source).
  `tools/voice_smoke.sh` checks the provider end to end with a key. Tests: `UiProtocolTest`, `VoiceQuotaTest`,
  `ElevenLabsTest`, `ScribeTest`, `ScribeStreamTest`, `VoiceSessionTest`; GameTest `GmVoiceGameTests`.
