---
paths:
  - "versions/**"
  - "stonecutter.gradle"
  - "settings.gradle"
  - "build.*.gradle"
  - "gradle.properties"
  - "gradle/**"
  - "src/main/java/ua/zentix/almighty/platform/**"
  - "src/main/java/ua/zentix/almighty/neoforge/**"
  - "src/main/java/ua/zentix/almighty/fabric/**"
  - "src/main/java/ua/zentix/almighty/mixin/**"
  - "src/fabric/**"
  - "src/main/java/ua/zentix/almighty/bot/**"
  - "src/devtest/**"
---

# Versions and loaders

One source in `src/` builds every node (`versions/<version>-<loader>/`). Before changing build files, platform code,
mixins or per-version code, read [contributing/architecture/versions-and-loaders.md](../../contributing/architecture/versions-and-loaders.md)
and, for the seam, [core.md](../../contributing/architecture/core.md) ("Common core and loaders").

- Version differences go in `platform/Mc`, in plain renames in `stonecutter.gradle` (only names that never appear in the
  1.21.1 source) or in a few Stonecutter conditions (`//? if >=26.1 {` … `//?} else {` … `//?}`, `//? if neoforge`).
- The committed source is written for `vcsVersion` (`1.21.1-neoforge`): switch back ("Reset active project") before
  committing.
- Only `neoforge/`, `fabric/` and `compat/` import a loader or another mod (`LoaderBoundaryTest`).
- A mixin only for a gap no loader event covers, its reason in the class comment.

## Pitfalls

- 26.x (found by the GameTests): a player's own command source is not the player (`ServerPlayer.commandSource()`):
  "typed by the player" checks use `Mc.typedBy`. The server ignores a player's input, attacks and use and keeps them
  invulnerable until the client reports its level loaded: bots send `ServerboundPlayerLoadedPacket` once their chunks
  are ready (`Bot.reportLoaded`; until then its programs wait, walks aside: `Steps.Walking`), mock players pass the same packet to
  `connection.handleAcceptPlayerLoad`. Player data is loaded in the configuration
  phase, which bots skip: `BotLogin.place` loads it itself (`Platform.playerLoaded` fires the loader's event). Ticket
  types are registry entries: ours (`Areas.TICKET`, loading only, not saved, no timeout) is registered by the
  loader. Boats are per-wood entities (`driven_by_rider` lists ids as optional entries). Unit tests of 26.x NeoForge
  nodes run under moddev's `unitTest` (game classes need FML at class init); Fabric nodes run them under Loom's
  `test`, bootstrapping the game first through `fabric/GameBootstrap`.
- 26.3: a teleport confirmation carries the client's position and the server applies it as a movement packet,
  checked against the position at the listener's last tick start; a bot's listener never ticks, so the bot resets
  it before confirming (`Bot.acceptTeleport`; otherwise "moved too quickly", a teleport back and a new
  confirmation, endlessly within one tick). Chat signatures are optional (bots acknowledge only signed messages,
  send an empty one). Saved block states name their fields `id`/`properties` (`Mc.blockStateName`, which also
  renames journal entries written before). Entity type constants moved to `EntityTypes`. Inline loot functions (`item modify … {…}`) name their
  function with `type`, not `function` (a 1.21.1-style one does not parse there, so a check on it never runs); text
  components on 26.x are SNBT with `click_event {action, command}`, not 1.21.1's `clickEvent {action, value}`: tests
  that feed a forged component write it per version (`GmLimitsGameTests.clicked`).
- 26.4: vanilla parses commands without the source (`ParseContext`: permissions and registries). Use
  `CommandTree.level`/`asks`/`register`/`of`/`run`, never `Commands` or a dispatcher directly. A parsed argument's class
  may differ from 26.3's with no compile error, so an `instanceof` on `getResult()` in the policy code goes silent:
  `effect`'s value is a `ResourceOrTagArgument.Result` (one effect or a tag), a dimension is a `ResourceKey`, a loot
  table, predicate or item modifier a `ValidationWrapper`; read them through `Mc.mobEffects`, `dimensionId`,
  `inlineValue`, and compare the argument classes again at the next game version. A function with an owner subcommand
  loads now (its lines are refused when they run). Loom below 1.20 cannot set 26.4.1 up.
  NeoForge's `CommandEvent` gives the source and the text (`getExecutionContext`, `ParseBox.Result.commandString`), and
  HUD layers register through `RegisterHudLayersEvent`. NeoForge has only betas for 26.4.1: raise `neo_version` to the
  release build once it is out and drop the beta notes in README, install, FAQ and the store text. Its permission API
  changed in 26.4.1.4-beta: a plugin built for the old one throws `AbstractMethodError` (`NeoForgePlatform.broken`).
- Fabric: Fabric API's GameTest server reports itself dedicated; the bridge checks for `GameTestServer` itself.
  Player join and leave come from `ServerPlayerEvents.JOIN`/`LEAVE` (`PlayerList.placeNewPlayer` end, `remove`
  start, as NeoForge's logged-in/out events; login connection events never fire for test players, and for bots only
  `INIT`, `QUERY_START` and, when the login fails, `DISCONNECT`, from `fabric/BotLogin`). A rule's `FabricEvent` has `server`/`player`/`level`/`pos`/`entity`, the callback's arguments as fields and script
  properties, `event.canceled = true`, and resolves fully qualified names (`<owner class>.<FIELD>`).
