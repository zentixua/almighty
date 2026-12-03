# Almighty — an AI agent's bridge to a Minecraft server (`almighty`)

These rules apply to every contributor, human or agent. Read this file in full before starting.

**The goal is [docs/VISION.md](docs/VISION.md)** (Artem, 01.12.2026): Almighty's product vision (idea, four layers,
principles, limits). Judge every feature, design and release against it. "VISION V<n>" in code and docs refers to the
earlier checklist, kept in [docs/archive/VISION-2026-11-30.md](docs/archive/VISION-2026-11-30.md).

The mod presents itself to players as "An almighty AI for your Minecraft server" in README.ru.md and
"An AI game master for your Minecraft server" in README.md, the main, English README. Text for owners and agents
(README, settings, bridge errors, tool descriptions, logs) is in English.

A server-side NeoForge mod for Minecraft 1.21.1 through which an AI agent (game master, GM) sees and acts in the
world: an HTTP bridge on the server that also serves MCP itself (`/mcp`); `mcp/almighty.py` is an optional CLI and stdio relay. No custom blocks, items
or registry entries (the only custom data are the tags `almighty:driven_by_rider` (entities), `almighty:never_build`
(blocks) and `almighty:never_give` (items)); one optional packet channel, `almighty:ui`, for the optional client part
(voice to the GM); clients need not install it.
No dependencies on other mods: owners and players install nothing beside the jar, and a mod's compatibility module
(`compat/`) loads only when that mod is installed. Libraries bundled inside the jar are not such dependencies (Groovy is
one; see Engineering standards).
Public repository: https://github.com/zentixua/almighty. The bridge runs on the Open Skies modpack server
(zentixua/open-skies-friends, `side = "server"`).

## People and rules

- Author: **Artem** (GitHub zentixua, in-game ZentixUA). Communicate in Russian, briefly and to the point.
- **Languages (Artem, 26.10).** Everything in the repository is in English: code, comments, log messages, CLAUDE.md,
  `.claude/rules`, AGENTS.md, internal docs, `tools/`, CI, commits and PRs. English plus Russian only for what players
  need: the public docs (README, `docs/guide`, release notes, store pages) and the mod's interface (`en_us`/`ru_ru`).
  No mixing inside one file. Chat with Artem stays in Russian.
- Quality over speed: build, unit tests, GameTest and diff review before delivery. Merge your ready PR yourself
  after green CI and one review round by a model that did not write the code (only serious errors block).
- Public steps (GitHub releases, Modrinth) require Artem's explicit instruction.
- Use `Locale.ROOT` for numbers in game text and commands: Artem's locale is Russian; `String.format("%.1f")` gives a comma.
- End each commit message with your own agent's `Co-Authored-By:` line.

## Engineering standards

**Build it the way an experienced, modern modding team would: on the standards the ecosystem already has, not on
home-made versions of them.** Every rule below follows from that.

- **Prior art first.** Before writing a mechanism, find how vanilla, the loader and established mods and libraries
  solve it, and take the first that fits, in this order: (1) vanilla (Brigadier parse trees, `Component` codecs,
  `GameRules`, tags, data components, translation keys, `/dialog` on 26.x); (2) the loader's API (NeoForge, Fabric API);
  (3) a proven, maintained library, bundled jar-in-jar (relocated when other mods may ship it too, permissive licence,
  builds on every node: e.g. Adventure/MiniMessage for rich text, NightConfig for config on Fabric, Groovy's compiler
  customizers for script checks); (4) our own code, only when none fits.
- **Own code carries its reason.** A PR that adds a mechanism with an established equivalent names that equivalent and
  why it does not fit (missing on a node, licence, size, loads on the client, breaks a promise); the reason goes in a
  comment beside the code too (the PNG writer and the hand-written MCP endpoint are examples, see Pitfalls). "It was
  quicker" is not a reason.
- **Meet players and owners where they already are.** Use the formats and conventions they know from other mods and
  servers: MiniMessage tags for styled text, vanilla command syntax and suggestions, permission nodes as LuckPerms reads
  them, TOML config beside other mods', lang files for every player-facing string, vanilla screens and dialogs.
- **Parse, do not pattern-match.** Commands, text components, NBT, scripts and config are read with their real
  parser (Brigadier, `ComponentSerialization`, `TagParser`, the Groovy AST, NightConfig), not with regular
  expressions over their text. A regex is for plain tokens (names, ids, numbers). Today's text-level guards
  (`DenyList`'s command entries, `Forgery`'s letters check) are known exceptions: the script guard reads the Groovy
  AST, components and the fill volume Brigadier's parse (E2.9, E2.10); new checks do not copy the text level.
- **One mechanism per job.** Before adding a helper, search for the one that exists and extend it; no parallel
  versions of one thing (two text renderers, two selector checks). A class does one job; a file past about 500 lines
  or a method past one screen is a sign to split it.
- **Dependencies are chosen, not collected.** A new library needs: active maintenance, a licence compatible with MIT,
  a version pinned in `gradle.properties`, every node building and its GameTests passing, and the jar size noted in
  the PR. Prefer what Minecraft or the loader already ship (Gson, Brigadier, DataFixerUpper codecs, SLF4J;
  NightConfig on NeoForge).
- **Conventional layout and tooling.** Standard Gradle and Stonecutter structure, resources where the loader expects
  them, loader events instead of mixins where an event exists, a mixin only for a gap with its reason in the class
  comment.

## How we work

The normal agent workflow: task → branch → code → build and tests → PR → CI → one review round → merge.

- **Plan only large changes:** a few lines in the PR body stating which existing path we use (vanilla, NeoForge,
  bridge code; a new path only if none exists, with a reason) and what agents and players will see. Do small changes directly.
- **Test invariants.** Anything expressible as a check (no synchronous chunk loads, no bot ticks without ready chunks,
  rules disabled on budget overrun) needs a unit test or GameTest. A test must support a promise in a comment, tool
  description or README; if it cannot be tested, say so beside it.
- **One review round**, by a model that did not write the code, from the diff and surrounding code, not the PR body.
  Only serious errors block (wrong behavior, crashes, a blown tick budget); everything else is optional. The author
  fixes minor issues without another round.
- **Manual checks only where CI cannot reach** (the nested Groovy jar; see Checks). Cover an escaped bug with a test
  or a rule here, not another manual step.

## Workflow

```sh
./gradlew build                          # every node: compile (-Xlint:all, no warnings) and run unit tests
./gradlew :1.21.1-neoforge:build         # one node (versions/<node>)
./gradlew runGameTestServer              # GameTest: headless server, only this mod (run/<node>/gametest)
./gradlew :1.21.1-neoforge:runServer     # trial dedicated server with the bridge (run/<node>/server)
uv run mcp/almighty.py call status       # one bridge call (address and token at the top of the script)
```

Versions and loaders (Stonecutter 0.10, `settings.gradle`, `stonecutter.gradle`): one source in `src/`, one node per
game version and loader in `versions/<version>-<loader>/gradle.properties` (Minecraft, loader, Java, Groovy and
compat versions), built by `build.<loader>.gradle`. Code that differs by version sits in Stonecutter conditions
(`//? if >=26.1 {` … `//?} else {` … `//?}`); the loader is a constant (`//? if neoforge`). The committed source is
written for `vcsVersion` (`1.21.1-neoforge`); switch the active node with Stonecutter's `Set active project to …`
tasks and switch back to `vcsVersion` before committing (`"Reset active project"`). Gradle runs on Java 25 (Stonecutter
0.10 needs it, Gradle 9.9); nodes compile with their own toolchain. Jars: `almighty-<mod_version>+<version>-<loader>.jar`.

Game-version differences live in `platform/Mc` (vanilla across versions: profiles, permission sets, heights,
spawn, NBT, chunk positions, text events, interaction results, registries), in plain renames in `stonecutter.gradle`
(`ResourceLocation`→`Identifier` …; only renames whose new name never appears in the 1.21.1 source, as a replacement
also runs in reverse) and in a few local conditions (tickets in `world/Areas`, bot packets, `BuildJob` placement).
Compat modules exist per node: `compat_<mod>` in the node's properties sets the constant (`//? if ia`) and Stonecutter
leaves `compat/<mod>/` out where the mod has no build. GameTests: on 26.x the same test classes are registered by
`gametest/v26/GmTestRegistry` (Stonecutter points the 1.21.1 annotation imports at look-alikes there; one
`TEST_FUNCTION` and one `FunctionGameTestInstance` per method, one empty environment per batch, the origin moved one
block down so `absolutePos` means what it means on 1.21.1); the loader hands them over: `v26/NeoForgeTests`
(registry events) or, on Fabric, the test mod `almighty_gametest` (`src/fabric/devtest/fabric.mod.json`, devtest
source set; `gametest/fabric/FabricTests` registers functions at init and batches and instances where Fabric API
registers its own, `FabricGameTestMixin`). Version and loader differences of test setup are in `gametest/Gt`: rule
event names (Fabric: Fabric API callbacks), the break event, entity type constants (26.3: `EntityTypes`). Fabric
has no cancellable entity-join callback, so the script test's guard cancels a zombie's damage there
(`ServerLivingEntityEvents.ALLOW_DAMAGE`) instead of its arrival; a server-wide cancel without a place is a game
message there (chat carries its player). Tests of a mod without a build for the node sit in its compat constant
(`//? if ia`). New test classes go into the registrar's list. Fabric unit tests bootstrap the game first
(`fabric/GameBootstrap`, a JUnit launcher listener registered from `src/fabric/test`). Fabric's GameTest run
(`runGameTestServer` → Loom's `runGametest`) writes `run/<node>/gametest/logs/latest.log` and `report.xml` and exits
with the number of failed tests, as NeoForge's.

CI (GitHub Actions) checks every PR and push to `main`: GM toolkit once, then build, unit tests and GameTest for every
node in parallel (`versions/*`); each node's jar is the `almighty-<node>` artifact; the required check is "Сборка и
тесты", which waits for all of them. Release: bump `mod_version` (`gradle.properties`) and both `plugin/almighty` manifests (CI checks), write `docs/releases/<version>.md`, merge
into `main` and manually run `build` on `main` with `release=true`; the workflow runs the load test gate (stub 10/50/100 on
a real 1.21.1 NeoForge server and 10/50 on the 26.1.2 Fabric node, 100 reported but not gating until a 100-player run passes on the release host, `tools/loadtest/README.md` "Release"; nothing lost or silent, TPS held, no worse than the last release's
`loadtest.json`, no message answered twice: a stub-10 run kills every 4th turn mid-request, G41), the radar gate (job
"Радар", G42: `tools/replay/radar/v<version>.json` must be committed and `tools/replay/analyze.py --check … --compare
v<last>` pass, offline) and releases `v<version>` with every node's jar, the gate file and the load table in the notes; one
real-model run is a manual step whose row goes into `docs/releases/<version>.md`.
open-skies-friends picks the jar up by itself (its `update` workflow, every 3 hours; run it manually to get it at once).
Immersive Aircraft and Sable are pinned there: change them in an open-skies-friends PR together with the pins here.
Modrinth and CurseForge pages use the manually triggered `publish` workflow: `draft` (hidden Modrinth draft),
`submit`, `release`; one file per release jar (the `plan` job: Java and optional mods from the node's
`gradle.properties`); fields: `docs/store/modrinth.json`;
procedure: `docs/store/listing.md`. Store pages are assembled from `docs/store/description.md` and `description.ru.md`
(English, then Russian) by `scripts/store.py`; CI `--check` also checks the summary, categories and every store image.

## Architecture (`ua.zentix.almighty`)

- Common core and loaders: everything is vanilla Minecraft and plain Java except `neoforge/` (later `fabric/`), which
  holds the loader: `AlmightyNeoForge` (`@Mod` entry: sets the `Platform`, routes NeoForge events to the core's plain
  methods `FeedListeners.on*`, `Bots.tabName|displayName|onLogin`, the commands' `register(dispatcher)` and the
  lifecycle hooks in `Almighty`), `NeoForgeConfig` (binds `GmConfig`'s declared `Setting`s to a `ModConfigSpec`),
  `NeoForgePlatform` (paths, mod list, mod config values, permission nodes, the bot connection hooks) and
  `NeoForgeEvents` + `EventTypes` (the rules' bus and FML scan data; a player event's place is its block, interaction
  or attack target, never the acting player, whose position is only where a rule's commands run, `GameEvents.actor`). `platform/` is the seam: `Platform` (one per
  loader, `Platform.get()`; absent in unit tests, so callers there use `Platform.present()`), `GameEvents` (events
  are plain objects to the core: subscribe, cancel, place, base class), `Setting`, `Reflect` (Mojang-named members;
  no loader remapping helper). Only `neoforge/`, `fabric/` and `compat/` import a loader or another mod.
  `fabric/` is the same seam on Fabric: `AlmightyFabric` (Fabric API callbacks to the core; `SERVER_STOPPING` in an
  early phase, so GM tickets go first), `FabricConfig` (the same `almighty-common.toml` through NightConfig, bundled
  with Groovy as jar-in-jar; reloaded when the file changes, checked every 40 ticks), `FabricPlatform` (permission
  nodes through lucko's fabric-permissions-api when installed, else the ladder), `FabricEvents` (rules on any static
  `Event<T>` of Fabric API or a mod: one dispatcher per callback, registered once; only callbacks with a neutral
  answer: nothing, `InteractionResult.PASS`, `TriState.DEFAULT`, or a boolean in the allow/before convention
  `ALLOW_*`/`BEFORE` — any other boolean callback is refused, since listening alone would change the game; a
  callback's place is a block position or hit or an entity it is about, never the acting player, so chat has no
  place and a server-wide cancel there needs the owner, as on NeoForge) and mixins for what Fabric API has no
  callback for (advancements, player commands).
- `Almighty`: the mod id, version and lifecycle hooks; `GmServer`: state of one server run (`ServerStartedEvent` … `ServerStoppedEvent`):
  feed, jobs, chunks, bridge. The bridge runs only on a dedicated server (`isDedicatedServer`), not in singleplayer or GameTest.
- `mcp/`: the MCP endpoint (`McpEndpoint`), both protocol eras (`McpProtocol`), tool definitions and routing (`Tools`).
- `mcp/signin/`: keyless sign-in, the mod as a minimal OAuth 2.1 server on the bridge port (`/.well-known/*`,
  `/oauth/register|authorize|status|token`): PKCE S256, public clients, DCR and Client ID Metadata Documents (Codex
  `https://chatgpt.com/oauth/codex/client.json`, Claude Code `https://claude.ai/oauth/claude-code-client-metadata`;
  `ClientMetadata` fetches HTTPS only, no private addresses, 16 KB, 5 s), RFC 9207 `iss`, refresh rotation. Consent:
  the login page shows a 4-digit code; the owner types `/almighty approve <code> [name]` (console or a verified
  policy owner, as `agent add`; while policy.toml lists no owner, a verified level-4 operator typing it becomes the first
  owner, `SignInCommand.claimFirstOwner`; the console may add `owner <player>` to make that player an owner too); notices never show the code; at most 16 waiting, 2 per address and 2 per client. An approved client becomes an ordinary agent (its access token is the
  agent's token, `config/almighty/agents/<name>.token`); sign-in only ever rotates agents it created. State:
  `config/almighty/oauth/` (clients, hashed refresh tokens). `/almighty connect`: address, per-product lines and
  secret-free links (`mcp/Connect`). The issuer is `bridge.public_url` or the request's loopback/bridge host.
  `/almighty approve <code> <name> owner` (`OwnerApp`): the owner's own app, `[agents.<name>] ceiling = "owner"` added
  to `policy.toml` (validated, then `Policies.reload`); without it the gate's default ceiling applies (`admin`), except
  at first setup: while `policy.toml` lists no owner and no owner app but `gm` (`SignInCommand.firstApp`), the plain
  `/almighty approve <code>` (the console, or the first owner typing it) grants the owner ceiling and says so
  (`SignInCommand.rights`; an agent the file lists keeps its ceiling), so the page's own command makes the app hear
  players (lead's N1); later plain approvals keep the default.
- TLS (`bridge/Tls`): with `bridge.tls_cert` + `bridge.tls_key` (owner's PEM chain and PKCS#8 key, JDK only) the bridge
  is HTTPS only; sign-in and `/almighty connect` then use https. A non-loopback bind without TLS is refused (plan 7.2,
  `Tls.plainRefusal`: the bridge does not start, the log names the fix) unless the owner sets
  `bridge.allow_plain_http_off_loopback = true` (a container's private address). No self-signed generation (the JDK
  has no public certificate builder): owners put a reverse proxy or tunnel in front, or bring a certificate.
  `bridge.integrated` starts the bridge on single-player/LAN worlds, loopback only.
- `bridge/`: Java's own HTTP (`com.sun.net.httpserver`): `POST /rpc` `{"method", "params"}` → `{"ok": true, "result"}`
  or `{"ok": false, "error": {code, message}}`. Threads: a 4-thread accept pool checks the request and hands it to one
  of three bounded pools (`bridge/Lanes`, `Api.LANES`; VISION V21, E1): calls (8 threads; every pool's threads and queue are owner defaults in `[bridge]`, E8.5), waits for jobs and answers
  (64: `build`, `map`, `look`, `see`, `undo`, `area.prepare`, `bot.act`, `bot.spawn`, `job`, `pending`, `web.read`)
  and parked polls (128: `events`, `requests.take`), so standing polls never starve a build's wait (`BridgeTest.pollersCannotStarveJobWaits`);
  threads start on demand; a full queue (64; feed polls 128, so an event re-sending every standing poll at once fits) → 503 `busy`; jobs waiting or running are bounded per worker (32, `Jobs.MAX_PER_WORKER`) and per agent (256); `status` has `bridge` (`Bridge.saturation`: per pool
  busy, queued, and 503/504/429 since start); at stop, queued requests are answered 503 `stopping` without running
  (stop runs on the server thread). A client names its worker with `X-Almighty-Worker` (on `/mcp` also `?worker=`;
  `Caller.worker`, 1–64 of `[A-Za-z0-9._:-]`, else 400): it only keys the call rate.
  Agents (`Agents`): one bearer token per agent; `gm` is `config/almighty/token`, others
  `config/almighty/agents/<name>.token` (32 bytes in hex, permissions 600; never logged or printed), compared in
  constant time; `/almighty agent add|remove`, `revoke` (rotate), `reload`, `agents` (presence). A present `Origin`
  header must be in `bridge.allowed_origins` (403; browsers, DNS rebinding); 5 failed authentications in a minute lock
  the address out (429) for 5 s, doubling to 5 min. `Caller` (agent, address) comes from the request, never from
  parameters; every transport calls `Dispatch.invoke` (the one choke point for the gate, deny list and audit); other
  endpoints mount with `Bridge.context` and authenticate with `Bridge.authenticate`. The bridge waits 60 s for a
  method's response (stalled server thread → 504).
- `Api`: method table. Parse parameters on the bridge thread; access the world only on the server thread:
  `GmServer.onMain` (`server.execute`, between ticks) or a job (`work/`) within the tick budget.
- `work/`: job queue, processed in order at tick end (`ServerTickEvent.Post`) while time remains (`work.ms_per_tick`,
  3 ms); the first job gets at least one slice. With several agents' jobs each agent gets an equal share and one slice,
  the first turn rotating per tick (`JobsTest`). Completion emits a `job` feed event (except snapshots). History:
  last 50 jobs, views' images totaling at most 4 million pixels; a job keeps nothing for undo (E3.1): `undo {job}`
  reverts the journal change it wrote into (`Job.changeId`, still known for 10 000 jobs after they leave the history).
- `world/Areas`: GM chunks, leased as a chunk rectangle with a one-chunk ring of neighbors.
- `building/`: plan (`BuildPlan`: fill/set/layers, no world needed for unit tests) and build/undo job (`BuildJob`).
- `view/`: top-down map (`MapView`, like a vanilla map), side/top/bottom view (`LookView`), blocks as text
  (`BlockText`), PNG without AWT (`Png`).
- `command/AlmightyCommand`: owner command `/almighty` (permission level 4): agents, `pause [agent]`/`resume [agent]`, `stop [agent]`, `cancel <job|all>`,
  `log [agent|player] [count]`; pause, resume, stop, cancel, `undo since` and `undo <change>` also for a verified owner from
  `policy.toml` typing them in game without op (principle 2, G61, `AlmightyCommand.stopper`, `GmAuditGameTests.aPolicyOwnerStopsTheGmWithoutOp`).
- `audit/`: `Audit` writes one JSON line per call with effects and per refusal (`Dispatch` listener) to
  `logs/almighty/audit-<date>.jsonl` on its own thread (never the server thread), keeps the last 1000 in memory
  (`/almighty log`, `audit {limit, agent?, method?}`), deletes files older than `audit.days` (30); successful reads
  are not logged. GameTest keeps it in memory. A plain writer instead of a log4j2 appender: configuring an appender
  changes the server's global logging, which panels and other mods own. Parameters are clipped to 4 KB on the calling
  thread (`Dispatch.clipped`); the writer uses a `FileOutputStream` (interrupts cannot close it), stops on an end
  marker, and reopens after an IO error. `Pause` (kept in `config/almighty/pause.json` across restarts, E0.9; in memory in GameTest; an unreadable file
  pauses every agent): a paused agent (or all) gets 423 for calls with effects except
  `cancel`, `area.release`, `rule.remove`, `bot.remove` (cleanup); its builds and undos freeze in the queue
  (`Job.effects`, `Jobs.paused`; views and area preparation go on), its bots stop and get no new programs
  (`Bot.controller`); `pause` of all also skips rules with a script and every rule an agent made (an owner-floor
  agent's too; only the console's and internal rules run on). The console, internal callers and the owner's commands
  (`/almighty undo`) are never paused (`Pause.paused`; the agent name `internal` is reserved, `Agents.RESERVED`), so the
  owner's undo runs during a pause of all (E0.8, `PauseTest`, `GmAuditGameTests.ownersUndoRunsDuringPauseOfAll`).
  `/almighty stop [agent]` (E0.9, `GmServer.stop`): pause, cancel that agent's jobs (every agent's: all but `internal`),
  which closes their changes so `/almighty undo` reverts them, stop its bots and turn its rules off (`Rules.turnOffAgents`);
  a server stop still counting down is called off and players told (G84, `Restart.cancel`, `RestartTest`);
  `resume` lifts the pause only. `/almighty cancel <job|all>` ends any job, or every job, now
  (`PauseTest.pauseSurvivesAReload`, `GmAuditGameTests.stopEndsJobsRulesAndBots`).
  `Dispatch.current()` is the caller of the running call; `GmServer.onMain` carries it to the server thread, so jobs
  (`Job.agent`) and bot programs know which agent acts; the future completes inside the caller's scope, so
  continuations on the server thread act as the same caller.
- `policy/` gate (step 5): `config/almighty/policy.toml` (`Policy`, `Policies`: written with comments on first start,
  `/almighty reload`, a bad file keeps the last good policy with the exact error; at startup, with no last good one,
  `Policy.lockdown()`: public, no owners): `preset` (private | friends |
  public), `owners` (UUIDs), `identity`, `[agents.<name>]` `ceiling`/`floor`. `Node`: capabilities `almighty.<id>`
  registered with the NeoForge permission API (`Nodes`; LuckPerms decides when installed; on the server thread an offline player's answer from a non-default
  handler is asked in the background and cached 30 s (`policy/OfflineAnswers`; a policy or role change makes it stale,
  a known "no" holds until the new answer, unknown → ladder); bridge threads ask the handler directly; default resolver = role
  ladder `Role`: policy owners (verified) → owner, op level ≥ 3 → admin, 2 → builder, verified → member on friends
  and guest otherwise, unverified → guest whatever a plugin says). `Gate` (a `Dispatch` check after the deny list
  and pause): every method maps to a node (`Gate.node`, parameters refine it: `see` a player, `rule.add` with
  script, creative bots, payloads, `notes` with text); none → refused. Rights: no `for` → the agent's trust floor
  (private: = ceiling; friends: member; public: guest; or `floor`); `for: <ticket>` → that player's rights, capped
  by the ceiling (a ticket only narrows). `say` needs `speak.all` unless it is a chat/actionbar reply to the ticket's
  player alone; `entities` needs `observe.players` unless it asks for a non-player type; `undo`/`cancel` of another
  agent's job need `undo.any` (`Gate.require`); driving or removing another agent's bot needs `bots.admin` (`Bots.mine`),
  releasing another agent's prepared area `undo.any`, and a build's or bot's lease is never released by `area.release`.
  Below owner, `say` components keep only `open_url`, `copy_to_clipboard`
  and `change_page` clicks (JSON-level, translation arguments included; `show_dialog`, `custom` go too) unless a row lifts
  `speak.clicks` for the speaker (G36: markup's run and suggest clicks too; `GmLimitsGameTests.sayKeepsClicksWhereSpeakClicksIsLifted`), and may not contain `[Almighty]`. Parameters are read
  null-safe (null = absent, as `Args`) and a malformed one is 400. The gate never reads server lists off the server
  thread: bot names (`Bots.isBotName`), ops and online players (`Nodes.refresh`, once a second) are snapshots.
  `Identity`: in `auto`/`mojang` nothing is verified when `online-mode=false` (use `proxy` behind Velocity).
  Refusal 403 `policy` with `node` and `allowed`; `status` gives `rights` (with `for`: that request's) and `connection` (plan 9.1, `policy/ConnectionCheck`: preset,
  owners, identity, online mode, permission handler, claim mods, Bedrock, TLS, and `problems`, each with its plain fix). `command`/`function` need owner until step 6 runs them as the requester.
  In-process calls (`Caller.INTERNAL`: GameTest, the server) are not gated. Preset `private` with `gm` at ceiling
  owner is today's behaviour; unlisted agents default to ceiling admin. `/almighty whoami` (anyone) shows UUID,
  verification and role, and what concerns the player in the rights table (E10.1, principle 7; `RightsView.concerning`,
  `Gate.concerning`): every grant of a kind others may use on them (`others.*`; `observe.players` and `undo.any` lowered
  below the mod's default, G55), what a permission plugin gives the players online that concerns others (`Nodes.pluginLifts`:
  an explicit `almighty.kind.others.*` or a protecting node of `RightsView.PROTECTING`, `bots.disguise` included (G83), read per player online, never compiled), every click grant lifted for them, each
  with who it is for and its `source`, and the claim they stand in (theirs or someone else's)
  (`GmGateGameTests.whoamiShowsWhatOthersMayDoToYou`).
- Origins and confirmations (step 6): `command`/`function` run as `GmServer.commandAs(rights)`: in-process level 4;
  unasked at the floor's level (`Role.commandLevel`: owner 4, admin 3, builder 2, else 0); for a request as that
  player's own source (`withSource` keeps output captured and the feed quiet) at max(op level, role level) capped by
  the ceiling; the requester must be online. So node `command` is guest and vanilla's `requires` decide; a command that fails only for its level gets
  `needs_level` and a `hint` in its result (`CommandRunner.levelNeeded`: the lowest level at which it parses).
  `Caller.requester` (from a valid `for`, set in `Dispatch`) travels with the call: jobs record `requester`, and a
  receipt ("[Almighty] Done for you: … [Undo]") reaches that player once per request (`feed/Receipts`: when every job
  its calls started has finished and no change of it is still open, after 5 s without a call or at once after the
  agent's reply with that ticket; bookkeeping such as `say`, `area.*`, `notes`, `pending`, `events`, `cancel` never
  makes one; a failed or stopped job's call is left out), with a soft sound; its [Undo] (and `/gm undo`) reverts every
  undoable change of that request, newest first, each after the one before finished (`GmServer.requestChanges`; the group is kept in the journal's index (`group`),
  so [Undo] still reverts the whole request after a restart; the request's own `undo` calls are no members, G85: the newest change holds the list, members name it in
  `group_of`, E3.11); `/almighty undo
  <job>` works for that player or level 4, answering in their language, once (N7, N8). `policy/Confirmations` + `Decisions` + `Prompts`: the one requester
  question (ADR-4, E1.5; the default questions, `SAFE`/`SELF_ONLY`, the teleport partner and the level pre-check are
  deleted) is the owner's `[safety] confirm_first`: effect kinds or methods (a command name is a parse error naming
  `/almighty check`, PURGE-345); a command call meeting it is asked where it is decided
  (`GmServer.confirmFirst`, `Effects.confirmFirst` over the effects read: a kind or a kind beside it), a function only for its first line (a later one 409), a rule's command refused,
  other methods in the gate (`Gate.ownersConfirm`); never an owner's request or an unasked call (`ConfirmFirstTest`,
  `GmDecideGameTests.ownersConfirmFirstStillAsks`). Function macros are expanded in the prompt. → 202 `pending` with an id; the server asks
  that player in a sentence (`policy/Prompts`): the agent's optional `summary` (any call; `policy/Summary`: one
  line of at most 80 characters, no formatting, brackets or quotes, dropped when it spells the mod's name or its own
  labels in either language) in quotes, marked as the agent's words, then always the server's own facts
  (`policy/Facts`: the action in plain words and its target, from the parsed call; under `execute` the chain is shown,
  not resolved), `[Allow]`/`[Deny]`/`[Details]` (the line ends there for clients that click; the typed `/almighty confirm|deny|show
  <nonce>`, 8 hex characters, five unknown ones in 10 minutes lock that player's lookups, and the exact call written
  out only without clicks: Bedrock, the console); the exact call on hover and behind `show`; the requester's question
  ends with "You can undo it." for a `build` or a command whose every effect is `blocks` (no `destroy`, no `execute
  store`; set by `GmServer.confirmFirst`), nothing otherwise (`Confirmations.undo`; E3.8 makes it data per kind); on 26.x also a vanilla confirmation dialog with the same
  buttons and the exact call, `Mc.confirmDialog`, except for Bedrock players; never clipped: a call too long to show
  is refused). Outcomes name the call the same way; a receipt shows the summary alone ("Done for you: <summary>
  [Undo]", lead's note) with the facts and exact call on hover, or the facts when there is no summary (`FactsTest`, `SummaryTest`,
  `GmConfirmGameTests.aQuestionShowsTheServersFactsBesideTheSummary`); only that player may answer; at most 3 waiting per player (no cap per agent, G81);
  2 minutes. A request above the player's rights (or the agent's own call above its floor, for methods; limited per agent
  the same way) whose kind is in `[safety] ask_admin` → 202 for an admin; the owners online are told every admin decision (for
  commands: when the player's own source cannot parse it; the decider needs `almighty.approve` and the call's own node): merged with an
  identical waiting one, 1 per player per 10 minutes, 20 per hour; put straight to the deciders online as a chat
  question with the facts and the exact call (`Decisions.direct`: at most 3 per admin and 1 per requester or agent
  every 10 minutes, never for a merged repeat; an admin joining later finds it in the inbox), the rest in one digest line at most every 10 minutes and
  `/almighty inbox`; it runs as the requester with the admin's rights for that one call (`Pending.decider`; no
  ticket is minted). Owners' requests apply at once. Below owner, commands may not carry
  clicks that act as whoever clicks, dialogs, or `[Almighty]` (forged prompts via tellraw, signs, books). Two halves
  (E2.10): `policy/ComponentCheck` reads every component the game's parse gives the command (`ContentLimits.command`:
  `Component` arguments, an item's components, NBT and its strings of component JSON, a mod's JSON string argument),
  re-encoded canonical by `ComponentSerialization`: a click other than `open_url`/`copy_to_clipboard`/`change_page`
  and the `dialog` command are the content kind `speak.clicks` (refused by default, liftable by name, E2.6); parts that
  show the world's own text (a `selector` that can match non-players, `nbt`, `keybind`), translation format codes and
  shown text spelling the marker or the GM's name as a speaker are hard. `policy/Forgery` keeps the hard text half:
  the marker in the command's folded letters after undoing every escape (`\u`, `\U`, `\x`, `\N{}`), the speaker
  shape, vanilla say under the marker's name (`ComponentCheckTest`, `GmLimitsGameTests.forgedTextIsReadOnTheParse`);
  function continuation lines are joined and lines trimmed as the game trims them
  (`DenyList.logicalLines`, which the deny list reads too); an agent's function `args` must be a JSON object. `/gm` and
  `/almighty confirm|deny` accept only the player's own typing (`source.source == player`); `/gm` is on the deny
  list for GM commands (a GM bot's own `/gm` chat is allowed); `/almighty …` stays out of the feed. The agent
  polls `pending {id, wait?}`; every state change is a `confirmation` feed event. Refusals never shut a player
  out: they count as friction only (E2.8 deleted the `/gm` cool-down; `GmInboxGameTests.refusalsNeverCoolGmDown`).
- Presets, zones, roles, quotas, claims (step 9): a fresh install writes `policy.toml` with `preset = "friends"`
  (decision D1); GameTest gets `private` (its world is on a profile, see Checks). `[zones.<name>] dim, from, to, deny, agent_may` (`Policy.Zone`): below owner, a zone meeting a
  call's box and denying its node refuses it (`Gate.zone`, called by `build` with the plan's bounds, `area.prepare`,
  `bot.spawn`, and commands at their source position); unasked above the floor, `build`/`area.prepare`/`bot.spawn`
  pass the gate only with an internal marker (`Gate.ZONE_ONLY`, dropped from incoming parameters) and must lie
  wholly inside a zone whose `agent_may` lists the node. Below the owner `build` is also decided by kind as a fill is
  (G66, `GmServer.decideBuild`: `blocks` over the plan's box, `world.explosive` and the `explosives` limit for TNT in
  the plan, through the allowance and kind zones; a zone-granted build keeps only the kind zones' denies; a bot
  placing TNT is `world.explosive`, `Bots.explosivePlacement`; `GmDecideGameTests.buildsAndPlacedExplosivesAreDecidedByKind`). `deny` and `agent_may` take effect kinds too (E2.4, rows of the
  rights table keyed by kind): a command decided by effect is refused below owner where a zone denies a kind it has
  and meets the box it acts in (what it writes, `CommandZones.shape`: a fill across the zone counts; else the hull of
  its named coordinates, else its source; `GmServer.kindZones`, layer `zone`; rules' commands too), and unasked a kind
  the agent lacks is held for that call when that box lies wholly inside a zone whose `agent_may` lists it and the
  command neither moves nor forks; a zone denying or granting a kind guards like `build` (moving `execute` refused;
  `GmDecideGameTests.zoneDeniesExplosivesAtSpawn`).
  A GM bot's world acts are the second decision point
  (E2.12, ADR-15): its block break and place, block and entity use and attacks are decided at the loaders' interaction
  events (NeoForge `BreakEvent`/`BreakBlockEvent`, `EntityPlaceEvent`, `RightClickBlock` and `RightClickItem` (cancelled with `FAIL`, so the held item is not used
  instead), `EntityInteract`,
  `AttackEntityEvent` at `HIGHEST`; Fabric's `PlayerBlockBreakEvents.BEFORE`, `UseBlockCallback` (a block in hand also decided as a placement where it lands),
  `UseItemCallback`,
  `AttackEntityCallback`, `UseEntityCallback`) with the driving subject's rights: the running program's requester under
  its agent's ceiling, else the agent unasked at its floor (the console's and in-process programs act as the owner): the
  kind (`blocks` for break and place; hitting or using an entity that is someone's, read by `EffectReader.whose` as a
  command's targets are (another non-bot player, their pet or vehicle, a named mob), is what the tables give `damage`
  and `ride` on others: `others.harm`, `others.move`; G33, `GmBotGameTests.aBotReadsWhoseAMobIs`) at that place in the rights
  table, zones denying `bots` (every act) or `build` (block and item acts), and the claims the requester may build in (unasked: unclaimed only; `others.claims`) (`Bots.refusal`,
  `Gate.actorRefusal`); hitting another player, harm undo cannot bring back, also meets principle 5's row: below the
  owner (the requester's own role) it is refused unless the profile lifts `owner_decides_unrestorable`, since the event
  cannot wait for an answer (G5, `Gate.unrestorableRefusal`, `GmBotGameTests.aBotsHitOnAPlayerAsksTheOwnerFirst`); a refused act is cancelled and the bot's inbox gets a `refused` line saying why (one per
  refusal, not per repeat of a held key)
  (`GmBotGameTests.botActsAreDecidedAtWorldEvents`; about 2–3 µs per event). Item use takes its kind from the item in hand (G62,
  `Bots.useKind`: lighting TNT `world.explosive`, a bucket or fire `blocks`), and damage a bot deals by any means (its arrow,
  potion, lit TNT) is decided as its blow on that target at the loaders' damage events (`Bots.damageRefusal`: NeoForge
  `LivingIncomingDamageEvent`, Fabric `ALLOW_DAMAGE`; G110: so is damage by whatever a GM change summoned, its mobs,
  their arrows, its TNT, decided as that change's requester's blow, `GmServer.summonedDamageRefusal`, and, G114, lava or fire with no entity
  behind it where a GM change poured or lit it, `Journal.litAt`); a block use that
  explodes (a bed where beds do not work, an anchor where anchors do not, `Mc.explodesWhenUsed`) and hitting an
  `#almighty:explosive` entity are `world.explosive`, axes, hoes, shovels and bone meal `blocks` (G111); a refusal's inbox line names who can allow it and the player the bot works
  for hears it once a minute (G64, `almighty.bot.refused`; `GmBotGameTests.aBotsItemUseAndDamageAreDecided`). `[quotas] build_blocks, give_items` per player per hour
  below owner (`policy/Quotas`; 429; a permission plugin's integer node `almighty.quota.build_blocks|give_items`, LuckPerms
  meta, sets one verified online player's own limit, `Nodes.quota`); F15 on profile worlds: the option
  `almighty.role` (meta; never owner, never for an unverified player, `Nodes.role`), `almighty.max_level` (0–3,
  `Nodes.maxLevel`) and a node per effect kind `almighty.kind.<kind>` (`Nodes.KIND_NODES`; default resolver = the
  world's profile at the player's role, so an unset node is the profile's answer; Fabric: an explicit TriState only)
  feed `Effects.allowance(…, player)`: precedence deny list > content limits > explicit handler value > `roles.json`
  grant > profile default, all under the agent's ceiling; `status.connection.permission_setup` gives placeholder
  `lp group <group> …` lines and `problems` names FTB Ranks (`NodesTest`, `GmLadderGameTests.handlerDecidesKind`); a grant scoped by the dynamic context
  `almighty:zone=<zone>` (NeoForge's permission API; Fabric's has no contexts) lets a request beyond the player's rights
  run wholly inside that zone (`Gate.ZONE_GRANT`, set by the gate only, checked in `Gate.zone`); per worker of an agent `calls_per_minute` (1200, any agent, `bridge/CallRate`; 429), under the agent's
  `agent_calls_per_minute` (unset: 20× that), standing feed polls (`Api.standingPoll`: `events` with `wait` whose `after` is the newest event, `Feed.caughtUp`) not counted and
  `bot_minutes` (240 an hour for bots spawned below owner: spawn refused, a running bot removed). Below owner a
  script runs at most 50 ms. Product numbers are owner defaults (E2.8,
  principle 2): `policy.toml [defaults]` (`Policy.Defaults`, read live through `Policy.Defaults.live()`, set with the
  policy; larger ones are a grant in `PolicyEdits`): `script_ms_below_owner` 50, `rule_budget_ms_below_owner` 2.5,
  `rule_ttl_days_below_owner` 7, `max_rules` 100, `max_areas_per_agent` 16, `conversation_seconds` 180,
  `admin_asks_per_hour` 20, `admin_ask_minutes` 10, `direct_asks_per_admin` 3, `owner_asks_per_hour` 6,
  `digest_minutes` 10, and the lag guard's `lag_margin_ms` 0, `lag_hold_seconds` 10, `lag_pauses_rules` true, `norms_max_chars` 1000, `max_world_notes` 500 (G56; the budget cut
  stays the stability part, `LagGuardTest.theOwnersMarginAndHold`) (`PolicyTest.defaultsParse`, `AddressingTest.conversationWindowIsTheOwnersDefault`,
  `ConfirmationsTest.adminAskLimitsAreTheOwnersDefaults`); stability caps stay constants, listed in
  docs/guide/configuration.md. Role ladder without a plugin: `/almighty role <player> <role|clear>
  [duration]` (admins and the console, only below their own role, never past the granter's own time-bound role, G112; never owner; `config/almighty/roles.json`,
  `policy/Roles`); `/almighty owner add|remove <player>` (level 4) edits `owners` in place, validated
  (`policy/PolicyFile`). `Nodes.handler` stands in for a permission handler in GameTest (the LuckPerms path).
  Claims (`world/Claims`, `compat/opac/OpacClaims`, `compat/ftbchunks/FtbChunksClaims`, `compat/cpa/CommonProtectionClaims` on Fabric through
  Patbox's Common Protection API (any protection mod registered with it), compile only, loaded only when installed): below owner a build, a command's block edits (and, G95, the places a command summons, kills, explodes, takes or harms at: its entity targets' places, `GmServer.CLAIM_KINDS`) and a rule's commands run only on chunks the requester (or
  creator) may build in (unasked: unclaimed only; with claims, `execute` moves are refused as with guarding zones),
  checked on the server thread through each mod's own read-only API. Others' claims are a liftable default (G30,
  `GmServer.claimRefusal`): the content kind `others.claims`, which no default row grants; a row naming it lifts it at
  every check (build, commands, rules, bots), and the refusal names it (`GmLimitsGameTests.claimsAreALiftableKind`).
- Content limits (step 7, `policy/ContentLimits`): below owner (the call's effective role), `build` takes block
  states only (any NBT → 403) and never a block in `#almighty:never_build` (command, structure, jigsaw blocks,
  spawners, barrier, light, bedrock, portals, end portal frame, reinforced deepslate); items for the
  requester are `command give @s` with their ticket (E2.16: the `give` method and its node `give.self` are deleted),
  never one in `#almighty:never_give` nor a spawn egg (any `SpawnEggItem`), within 128 items per player per hour
  (`policy/Quotas`); `undo` of a build
  made for someone else (agent or requester) needs `undo.any`, and undoing an undo (a redo, which replays block
  data) needs the owner; creative/spectator/unmarked/skinned bots and `payload` need `bots.admin` (step 5); a bot that looks like a
  player (unmarked, or a known player's name or skin) also needs `bots.disguise` (E10.2, principle 7: owner by default,
  checked in `Bots.check` on the server thread; `GmBotGameTests.disguiseIsARowSeenAtJoin`); a blank `[bots] marker` is the default `[bot]`, never an unlabelled server, G60, `Bots.marker`; a marker must be readable and never the server's (G96, `Bots.visibleMarker`, a string setting's own validator, checked where `settings.toml` is written and when read); a marked bot
  wears it over its head as the prefix of the scoreboard team `almighty_bots`, G76, put back once a second if a command empties the prefix or moves the bot, G90). A lifted default that
  concerns players (the disguise, `speak.clicks` and `undoable.none` rows lifted below the owner, whatever their source;
  `observe.players`/`undo.any` below the mod's default and a permission plugin's lifts to players online, G55;
  an `others.*` grant that is not a shipped profile's own: the owner's copy's rows say `profile <name> (owner's copy)`,
  G35; minigames' lifted `owner_decides_unrestorable` is a grant row of `undoable.none`, read by nothing that decides) is told to each
  joining player, not bots (`FeedListeners.liftedLine`, `RightsView.liftedForJoin`; `/almighty whoami` lists it with its
  source). Profiles' unused `reach`, `floor` and `notify_victim` are deleted.
  Datapacks may add to the tags. `BuildPlan` keeps a refusal's status (403) and details instead of turning it into 400.
  Liftable defaults (E2.6): every refusal names a content kind (`content_kind`: `blocks.data`, `blocks.never_build`,
  `items.custom`, `items.never_give`, `items.spawn_egg`, `summon.never_summon`, `world.place`, `loot.table`,
  `entities.items`, `execute.passengers`, `content.unchecked`, `speak.clicks` (E2.10), `others.claims` (G30), `packs.server_text` (G92: a resource pack whose language files define `almighty.*` keys, `Packs.definesServerText`); `RightsTable.CONTENT`). No row grants one by default,
  so below the owner they are refused as described here; a row that names one (a profile role's `kinds`, the owner's
  copy) lifts it for that role and up, and a profile's `*` never does. The checks run inside
  `ContentLimits.lifting(Gate.contentLifted(rights))` (commands, functions, rules as their creator, `build`,
  `/almighty check`), so a lifted kind passes and the walk goes on to the rest (lifted block data is read as NBT: what
  it holds keeps its own kinds and is charged per placed block); a redo passes where `blocks.data` and
  `blocks.never_build` are both lifted. The `never_*` tags stay the classifier's data (`GmLimitsGameTests.ownerRowLiftsCustomItemsForBuilders`).
  On every path (feedback F2): commands, function lines (macros filled) and rules' commands below owner are parsed by
  vanilla's dispatcher with their own source (raised to level 4 for the parse only) and every argument is read by
  type (`ContentLimits.command`): `BlockInput` (never_build, block data), `ItemInput` (never_give, spawn eggs, and
  only survival components, `PLAIN_COMPONENTS`: enchantments up to their maximum level, names, fireworks …; bundle,
  container and crossbow contents checked as items), summon types in `#almighty:never_summon` (wither, ender dragon,
  command-block and spawner minecarts), NBT values (passenger and item ids, item components, block-entity and spawner
  data, never-built block states; passengers count as summons, item counts as items); `data merge|modify block`,
  `execute store … block`, an entity's item data (`Item`, `Items`, `Offers` …), `place`, `clone` of a source holding a
  block entity or never-built block, `loot` from any source and `item … from` (G103: a roll or a copy is no item
  argument to check), and `execute on passengers` need the owner; an inline `item modify` function is read as a pack's
  loot is (G104, `PackKinds.lootKinds`). `CommandWalk`
  walks the parse with each `execute` fork's own source (`as|at <selector>` resolved per step, at most 65 536 forks),
  shared with the effect reader. The gate refuses such a request before any question (`Gate.contentCheck`).
  Quotas (`build_blocks`, `give_items`, `summons` = 300) are charged by `Gate.charge` whatever the path (`build`,
  `setblock`/`fill`/`clone`, `give`/`item replace`, `summon`), times the entities an `execute as|at` runs it for,
  all or nothing (`Quotas.chargeAll`), and only for a command its own source can run (by effect: the source at the decided level,
  `GmServer.decide`; `GmDecideGameTests.memberQuotasChargedByEffect`).
- Effects (feedback F4, `policy/effect/`; deciding since F5 on a world with a profile): every command call is read into `Effect`s from
  vanilla's parse (`EffectReader` over `CommandWalk`, with the source it runs with): the literal path of the command
  that runs (aliases resolved: tp → teleport), its kind from the data tables `data/<ns>/almighty/effects/*.json`
  (`EffectTable`: longest prefix, kinds by target self|others|entities|none, later files and datapacks override;
  vanilla's in `data/minecraft/almighty/effects/vanilla.json`; none → `mods`), whom it targets (selectors and game
  profiles resolved per fork: the requester and their pets or vehicle, another player and theirs, a named mob counts
  as someone's, else entities; bots are entities), places, quota amounts, explosives (`#almighty:explosive` summoned: TNT, crystals, fireballs, wither skulls, lightning (G86); G65: a block in the block tag
  `#almighty:explosive` placed by setblock or fill, and an entity's NBT that explodes: explosive `Passengers`, `ignited`,
  `ExplosionRadius`/`ExplosionPower` as the size, `EffectReader.explosiveNbt`), a
  move of another player to a deadly place (G74, G94: below the floor, into lava, fire or a wall, a fall of 20 blocks;
  the teleport's destination only, read through `getChunkNow`) as `others.harm`, the places of the non-player
  entities it targets (`targetPlaces`, G95: the claims they stand in, per dimension), what an `execute store result|success` writes
  into as the command that writes there (G102, G106: `data modify entity` on that entity, `scoreboard players set`, `data
  modify storage`, `bossbar set`; only the store's own first argument, `EffectReader.storeInto`), a function an `execute
  if|unless function` runs as `function` (G107), another player an `execute as` makes run a command as acted on (G109,
  G113: an entry's `as_others` kind; `say`, `me`, `teammsg`, `msg` as another player `others.prank`, `trigger` `others.take`), every fork's destination and an entity destination's place for a
  fall (G105), making someone an operator as
  `server.op` (G100: in no template, as `server.restart`), a world border set, grown less or moved so another player
  stands outside it as `others.harm` (G110), lava, fire or a solid block written where another player's feet or head
  are as `others.harm` (G114), lowering another player's experience as
  `others.take` (G77), a reading another player's data (`data get entity`) as `others.observe` (G78: admins in every template, as `observe.players`),
  a harmful effect on another player as `others.prank` (≤ 30 s, not instant damage, wither or poison above I) or
  `others.harm`, the content limit that refuses it (an entry's `caps`, G101: an argument's maximum over the forks,
  below the owner; `particle` `count` 10 000, its kind by who sees it), and `undoable` (E3.8, ADR-2: `journal|partial|none`, what an
  undo of its change brings back; a kind's default in the tables' top-level `undoable`, an entry's own value or values
  by target win; an unnamed kind is none; shown in `/almighty check`, the effect JSON and each command's result line).
  Every kind marked journal somewhere has a GameTest that performs and reverts it, marked `@UndoCase`
  (`GmUndoKindGameTests.everyJournalKindHasATest` reads each marked command and fails on a kind without one;
  `EffectTableTest.shippedUndoable`). `Decide` is the pure decision by layers (content limits →
  allowance by kind in the profile → command level: the role's `max_level`, never below the player's own op level,
  under the ceiling; `mods` only at the player's own level → owner limits → undo cannot restore (principle 5, E3.9,
  ADR-2: below the owner, an effect whose `undoable` is `none` and that lands on another player or the world, a world kind
  with no entity target, `Effect.unrestorable`, asks an owner first: the rights table's row `undoable.none`, compiled
  from the profile's `owner_decides_unrestorable`, which minigames and single-player lift; never the owner's own request;
  a cow killed or `time set` runs at once; chat kinds never, G57: a message, title or sound to another player or everyone runs within the speaker's rights) → run). The ask goes to the first owner online, whose yes runs that very call
  (`GmServer.askOwner`); with none online it is a 403 naming them in `who_can_allow` with `not_online`, a player's
  request kept in the owners' inbox (an ask only an owner decides) and the player told, their request closed
  (`Gate.ownerDecidesOffline`; `GmDecideGameTests.whatUndoCannotRestoreAsksTheOwner`, `CheckCommandTest`). The owner's own tables `config/almighty/effects/*.json` load after the data ones and win (read again when a
  file changes). Every world decides by effect from its profile (ADR-4); a world without one gets setup's suggestion
  at start (`GmServer.setupFresh`), and an unreadable or unknown profile is the built-in `locked` one (only the owner
  acts). A command above the decided level is refused before it runs (403 with `needs_level`). The `legacy` template, policy.toml's `version`, `[compat]`, the migration offer and the v1 replay
  gate are deleted (PURGE-345: the mod is unreleased, no compatibility paths). One path (E1.6): an agent's `command`/`function` call is
  always decided by effect (the `BY_EFFECT` marker, `Gate.byEffect`, `askAdmin` and the shadow log are deleted; an
  in-process call runs at level 4). `[safety] ask_admin`, keyed by effect kinds or methods, is the one admin-ask outcome: a call it lists that `Decide` refuses at the allowance or level layer waits
  for an admin (`Gate.askAdmins`, 202; `GmDecideGameTests.askAdminByKindOnAProfile`), other methods by their node in
  the gate; `/almighty check` shows the decision in the world's own profile and whether `confirm_first` or `ask_admin`
  lists it. No requester is asked anything but what the owner listed in `[safety] confirm_first` (the default
  questions are deleted, E1.5); a `command` call is decided by `GmServer.decide` in the server task that then
  runs it (selectors resolved once), as the requester's own source at `Decision.level` (a chat button's own tp too:
  the clicker's request, kind `self.move`, E0.7); a `function` below the owner runs line by line (at most `CommandRunner.MAX_LINES`), each line
  decided at its turn: a refused first line refuses the call, a later one stops the rest and the call answers with
  what ran (`ok: false`, `stopped` with `ran_lines`); what undo cannot restore asks an owner once (only the owner's yes to
  that call passes), never after other lines of a function (409). Refusals are 403
  `policy` with `layer`, `kinds` and F10's `missing` (the kinds in plain words, `Effect.WORDS`), `who_can_allow` and
  `plain` (every 403 `policy` does, G18: one raised without them, a zone, a content limit, a claim or a node, gets the
  owners and a plain line filled in at `Dispatch`, `Gate.explain`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`).
  Methods other than command and function keep their nodes. `/almighty check <player> <command>` shows the
  effect, today's answer and every layer. Tests: `EffectTableTest`, `CheckCommandTest`, `DecideTest`,
  GameTest `GmEffectsGameTests`, `GmDecideGameTests`.
- Words propose rows (E2.14, L4 "words never grant rights"): `grant {kind, role, until|duration|always}`
  (`GmServer.grant`, node `policy`) writes one time-bound row into `kind-grants.json` (the same rows as the owner's
  clicked grants: `until`, `by` as the row's source; never `Roles.NEVER_GRANTED`, never guests or owners). From the
  console, an in-process call or the owner's own request it applies at once and the owner always gets a server-rendered
  receipt of the row with [Undo] (`almighty.grant.receipt`; the call's journal change restores the file); from any
  other origin it waits for the owner's click on the server's summary (`almighty.policy.approve`)
  (`GmGrantGameTests.ownersWordsProposeATimeBoundRow`).
- The owner's one-line answer (feedback F10, `Gate.ownerAsk`): on a profile whose `above_rights` is `ask_owner_now`
  (never public profiles or a public preset, single-player), a verified player's request beyond their rights
  (a node refusal in `Gate.check`, or the allowance layer in `GmServer.decide`) goes at once to the owners online and
  the admins online who hold the right, its role and `approve` (`Nodes.onlineDeciders`), as one line
  (`Prompts.adminQuestion`): [Allow] runs it once with the decider's role and level as the asker's own source
  (`Pending.decider`; by effect, `GmServer.decide` swaps the asker back in); [Members, tonight|always] (owners only,
  `/almighty grant <nonce> tonight|always`) also give the right to the requester's role (`Roles.grantKind` for a node
  up to a builder's, `Roles.grantEffect` for effect kinds a role up to a builder holds in the profile, never
  `Roles.NEVER_GRANTED`; never to guests; until 06:00 in the policy's time zone or until `/almighty grants clear`;
  `config/almighty/kind-grants.json`, keys node ids or `effect:<kind>`, a hand edit cannot add more), and the grant is
  written only when the ask's own decision counted; [Deny] quiets that right from that player until 06:00
  (`Confirmations.quiet`). The ladder reads node grants in `Nodes.roleHolds` (a permission plugin's value wins,
  unverified names never get them); `Effects.allowance` adds effect grants. Limits: the admin asks' (1 per player per
  10 minutes, 20 an hour, merged) and 6 lines per decider an hour (`[defaults] owner_asks_per_hour`). The agent gets
  the 403 with `asked`, `asking`, `id`. With nobody online who could allow it (E2.7, ADR-2) the ask is no wait for
  nobody: the 403 has `asked: false`, `not_online`, `inbox`, `id`, `request_closed` and `plain` saying so; the ask waits
  in the inbox and digest; the server tells the player (`almighty.ask.not_online`), ends their status line and closes
  their request unless a worker holds it (`Gate.NotOnline`, `Requests.closeQueued`). The ask column (E2.7): `[safety]
  confirm_first` (`requester`, on allow), `ask_admin` (`admin`, on refuse) and the profile's `above_rights =
  "ask_owner_now"` (`owner_now`, `*`, on refuse) are rows of the rights table, and their readers take them from it
  (`Gate.confirmFirst`, `askAdmin`, `asksOwnerNow`, `RightsTable.askKeys`). Tests: `RolesTest`, GameTest
  `GmGrantGameTests` (`noDeciderOnlineSaysSoAndWaitsInTheInbox`), `RightsTableSwitchTest.asksAreRowsOfTheAskColumn`.
- `policy/rights/` (E2.1, ADR-1; E2.2: the one evaluator; E2.3: method defaults are data): `RightsTable`, one table of
  rows `who × kind × where × how_much × grant × ask × source × until` with one precedence (owner short-circuit on the
  ceiling-capped role, most specific `where`, refusal beats grant, no grant = refused, ceiling cap; an unclassified mod
  command is never refused by kind and a profile's `*` never reaches a method node, hard rules), indexed by kind, its
  `trace` built only when asked; `RightsCompiler` builds it from the sources (method defaults, policy zones and quotas,
  the profile, kind grants, each agent's own rows), each row naming its `source`. E2.11 (layer 4, several GMs):
  `[agents.<name>] deny = [kinds or nodes]` (refused through that agent below the owner), `[agents.<name>.grant]
  <role> = [kinds]` (given through it to that role and up, content kinds too) and `[agents.<name>.deny_in] <zone> =
  [kinds]` are rows whose `who` is `RightsTable.ForAgent`; the ceiling cap keeps the agent, so its rows bound its
  ceiling too; an agent's own policy edit that refuses less or gives more is a grant, and so is answering to more
  names or typo names or a new display name (G72, `PolicyEditsTest.namesAreAGrant`) (`PolicyEdits`;
  `RightsTableSwitchTest.agentRowsArePerGm`, `GmDecideGameTests.agentRowsDecidePerGm`). A permission plugin is a `RightsTable.Live` source read per
  player at evaluation (`Nodes.live`: node answers as `Nodes.holds`, `almighty.kind.<kind>`, `almighty:zone` grants,
  quotas, `max_level`), the most specific `who`. Method defaults (`MethodDefaults`, `Node.defaultRole`): the mod's
  `data/almighty/almighty/rights/methods.json` (`{"defaults": {"<node>": "<role>"}}`, read from the class path, every
  node), then datapacks' `data/<ns>/almighty/rights/*.json`, then the owner's `config/almighty/rights/*.json` (later
  wins; only the owner's files lower a node whose mod default is admin or owner; a click grant's bound stays the mod's default),
  read again after `/reload` or an edit (every 2 s), named errors logged; `policy.approve` (owner) decides the agent's
  own policy and role changes, apart from `engine`. `LiveTable` is the server's table, rebuilt when `Policies.CHANGES`
  (policy, roles, grants, defaults), the policy or the profile changes; the gate (`Gate.holds`, `zone`,
  `zoneDenies`, `charge`; a `Gate` without the server's table compiles the policy alone), the allowance by effect
  (`GmServer.allowance` → `Effects.allowance` over the table: kinds, `max_level`, the reset ask row; `Decide` reads it)
  and `/almighty check` (`rights:` lines, the deciding row per kind) use it. `RightsTableDiffTest` is the zero-diff gate
  over 1.29 million cases against a frozen copy of the decisions before the table (`BeforeTable`): a compiled table and
  the gate wired to the live table (120 000 calls), whole allowances (13 440) and quota charges; the one intended
  difference (576 cases each) is that a kind grant to a role reaches an agent whose ceiling is that role. Cost: about
  0.6 µs per evaluation, the allowance 11–15 µs per call (once per call, not per fork;
  `GmDecideGameTests.tableDecidesAHundredForkExecute` logs it). GameTest `GmGateGameTests.dataRowsChangeMethodDefaults`.
  One view (E2.13, `RightsView`): `/almighty rights [player <p> | role <r> | agent <a>] [kind]` (level 4) lists the
  compiled rows that apply (`RightsTable.applying`: who matches, not expired; that kind and `*`), each with what it does,
  who, where, how much, `source` and `until`; `status {rows: true[, kind]}` returns the same rows in `rights.rows`.
  A permission plugin's per-player values are read at evaluation, not compiled, so `/almighty check` shows decisions
  with them (`RightsViewTest`, `GmGateGameTests.rightsViewMatchesCheck`).
- Reload lever (E6.2, spike Q2, `act/Reloads`): vanilla's `reload` and `datapack enable|disable` hold the server thread
  for the whole reload (`reloadResources` ends in `managedBlock` there: 0.45–2.5 s bare, 9 s once on a modpack). A GM
  command line that is one of them (read from vanilla's parse, `Reloads.asked`) is run by `CommandRunner` through the
  wrapper instead: vanilla's reload started from its own thread (the tick waits only for the steps vanilla schedules on
  it, 67–426 ms measured), one at a time, coalesced (what arrives while one runs shares the next), deferred while the
  lag guard is on (2 minutes at most); the line answers `reload: started` and the run ends in a `reload` feed event
  (`ok`, `applied_ms`, `packs`, `errors`). Behind `execute … run` or in a function they would run vanilla's way, so
  `DenyList` refuses them there; kinds stay `server.admin` (vanilla table). Rules survive (the bus is untouched)
  (`GmRuleGameTests.reloadRunsOffTheTickAndRulesSurvive`, `DenyListTest`).
- GM datapacks (E6.3, ADR-8, `packs/DataPacks`): `file {path: "datapacks/<name>"}` reads and writes a pack as one
  document of the world's store, `<world>/almighty/datapacks/almighty-<name>.json` (`{"description"?, "files":
  {"data/<ns>/…": text}}`, at most 512 files and 1 MB; its history lives there, outside the pack, where vanilla would
  load it); the reloader writes it out to `<world>/datapacks/almighty-<name>/` with the running version's
  `pack.mcmeta` and, while the pack is enabled, reloads off the tick (E6.2), a removed pack disabled first. Writing
  needs `almighty.packs.write` and, below the owner, the kinds the pack defines decided with the writer's rights (G91, `GmServer.decideKinds`: content kinds unless lifted, effect kinds by the allowance; `content.unchecked` refused) (owner by default: a pack's functions run every tick at level 2; a request holding the
  row, or the owner's; the agent unasked never). The fence refuses Almighty's own data (`data/almighty/…`: every
  classifier tag, the base, notes; `data/<ns>/almighty/…`: effect tables, rights, profiles) and anything outside
  `data/`, and holds only what vanilla's reload replaces live (G99, `DataPacks.LIVE`: functions, recipes, loot tables,
  advancements, predicates, item modifiers, tags of static registries): start-up data (worldgen, dimension types)
  would act only at the next start, where a bad one stops the server. Enabling is the reload lever's `datapack enable "file/almighty-<name>"`; a pack written but not enabled is put on the
  world's disabled list, since vanilla enables a world pack in neither list by itself at start and on `/reload` (G11). The call's change points at the
  document, so `undo {change}` takes the pack away (or back). What its functions write on the tick records into one
  change per pack and minute (method `pack <name>`, `mixin/ServerFunctionManagerMixin` around vanilla's
  `ServerFunctionManager.execute`: no loader event wraps a function call). `/almighty stop` (all) disables every GM pack
  (`GmRuleGameTests.aGmDatapackIsTheOwnersFencedAndUndone`).
  What a pack defines is classified from its document (E6.4, ADR-8, `packs/PackKinds`; on the server thread through
  `DataPacks.classifier`), so the kinds exist before anyone lifts the pack row: recipe results and loot item entries
  decoded by `ItemStack.CODEC` and read by `ContentLimits.item` (a loot function writing components or data is
  `items.custom`), each function line read by the effect reader and by `ContentLimits.command` at the owner's level
  with every content kind named (each found kind lifted and the line read again), a macro line `content.unchecked`,
  and the `#minecraft:tick`/`#minecraft:load` tags it joins (`runs`). Independent of who is online: a function line takes every
  kind its table entry names for any target (a `kill @a` written with nobody on is still `others.harm`). Classified once
  per document text (cached by its hash, so an agent's read never re-runs it), at most 2048 function lines and 50 ms of
  the server thread, the rest `content.unchecked` with `cut_short`; a file it cannot read answers `classified.error`. `file` write and read answer `classified {kinds,
  files, runs}`, and `/almighty check pack <name>` shows it (`GmRuleGameTests.aGmDatapackIsClassifiedWhenWritten`).
- Restart wrapper (E6.1, ADR-8, `work/Restart`): an agent's `command` call whose only line is `stop` is decided as any
  command (kind `server.restart`, in no template: the owner's, liftable by an owner's profile copy; never given by a
  click) and then runs `GmServer.stopServer`, not vanilla's `stop` at once: a translated countdown line to every player
  (`[restart] countdown_seconds`, 10), vanilla's `halt(false)` (saves and fires the stopping events, so rules, requests
  and the journal close as at any stop), and with `[restart] supervised` a non-daemon thread that joins the server
  thread and exits with `[restart] exit_code` (75; `System.exit` on the server thread deadlocks against its shutdown
  hook). The result says whether the server comes back by itself (`supervised`, `plain`); who restarts a process is
  invisible from inside it, so the lever never pretends a restart. Only on a dedicated server (409 on GameTest and
  single-player); one at a time. `stop` anywhere else (a function line, under `execute`, beside another line, a script,
  a rule, a bot) stays on the deny list. Trial: 41–67 ms from halt to exit, restarted by a shell loop and a systemd
  unit with `Restart=on-failure`; unsupervised it exits 0 and stays down (`GmDecideGameTests.stopIsTheOwnersThroughTheWrapper`,
  `DenyListTest.bridgeCalls`).
- `policy/DenyList`: built-in deny list, refused for every agent and harness: `stop` (but as its own command call, E6.1),
  `save-off`, `save-all flush`, `forceload add`, numbers that freeze the server (G98, `DenyList.CAPS`: `tick rate` > 100,
  `gamerule randomTickSpeed` > 100, `maxCommandChainLength`/`maxCommandForkCount` > 1 048 576, either spelling), `almighty …` (agents and policy are the owner's),
  far commands, builds, areas and bot spawns in a region a compat module declares unsafe (`world/UnsafeRegions`, set
  at start from `Compat.unsafeRegions`: Sable's plots, |x| or |z| ≥ 20 000 000, `compat/sable/SablePlots`, only while
  Sable is installed; E2.9), bot chat commands; script accident guard (tickets, `getChunk`, threads and deferred tasks,
  bus listeners, sleeping, JVM exit, processes), read from the Groovy parse (`script/ScriptGuard`, a compilation
  customizer at conversion, so a comment or string naming a call is not refused; E2.9). Below the crash cap, `tick
  rate` is decided by effect as any command (kind `world.rules`). Checked in `Dispatch` (403 `denied`), again for every
  GM command at run time (`CommandRunner.run`: scripts and rules) and in `Scripts.compile` (rules loaded from a file).
  An accident guard, not security.
- Server-thread budget: `GmServer.onMain` from another thread queues the call; queued world calls run at tick end
  before jobs, sharing `work.ms_per_tick` (at least one call per tick, except after a call that ran past the tick
  length: the queue then waits the ticks that repay that overrun, each repaying the tick length less the server's own
  measured work, at least a tenth, `work/Pacer`, BUG-329: vanilla's watchdog measures how far the server is behind its
  tick schedule, so back-to-back 1 s scripts, each inside its deadline, stopped a server reporting a 60 s tick;
  `PacerTest`; only on a dedicated server, where the watchdog runs: never in GameTest or single-player); on the server
  thread it runs at once; a
  throw completes the call's future, never the tick. Lag guard (`work/LagGuard`): average tick above the target
  tick length (`/tick rate`; 50 ms at 20) for 10 s → GM budget a quarter until 10 s below, and, on a world deciding by
  effect, rules made below the owner pause and the bots they drive stop at once (`Rules.pauseForLag`, F9);
  `lag_guard` feed event (`GmServer.lagUpdate`; when on: `paused_rules`, `bots_stopped`, `gm_mobs`),
  `lag_guard` in `status`. Owner limits (F9, design 3.5-3.6): the profile's `[limits]` per player (the
  agent's own: per agent) over a sliding 10 minutes, summed, below owner, charged with the hourly quotas in
  `Gate.charge` (all or nothing, `Quotas.Charge` with a window): `explosives` (`Effect.explosions`: summoned
  `#almighty:explosive`, or one per fork of a table's `world.explosive` command), `explosive_size` (the argument an
  effect table names, `{"kind": …, "size": "<argument>"}`), `blocks`, `summons`; over → 429 `limit` with `limit`,
  `used`, `needs`, `window_minutes`, `who_can_allow` (the owners) and `plain`, never a question; so does every 429 of an
  owner default, `quota`, `areas`, `max_rules` and `max_world_notes` (429 `limit`), `rate`, `jobs` and the admin asks' `ask_limit` too
  (G34, G56; a player's 3 waiting questions and 1000 in all are stability caps marked `hard`: "No right on this server
  allows it") (`Dispatch.ownerDefault`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`). Live caps
  (`GmServer.liveCaps`, at decision time when a call or a rule's filled command summons living entities, by default
  attributes, armor stands aside): `live_mobs` per requester (`Journal.summonTags`) and `live_mobs_area` per 4×4
  chunks around each command's own place and dimension (any GM summon tag), over loaded mobs with AI (scanned once
  per tick, again after a call that passed); NoAI ones (and `{NoAI:1b}` summons) do not count; over → 429 `limit`
  with `try`. Rules' filled commands are read into effects at each fire on a world with limits.
  One `how_much` column (E2.5): `[quotas]` (hourly, `bot_minutes` too), a plugin's per-player quotas and `max_level`,
  the profile's `[limits]` (10 minutes) and live caps are rows of the rights table (`rate` counter/n/window, `max`,
  `live`), the most specific `who` per counter; `Gate.amounts` reads them for one subject, `Gate.chargeCounters`
  charges every `rate` row (`Bots` charges its minutes there) and `liveCaps` reads the `live` ones. Tests: `QuotasTest`,
  `EffectTableTest.sizeArgumentNamed`, GameTest `GmCapsGameTests`. Idempotency: `/rpc` body `key` (≤ 128 characters): the same agent's repeat of a call
  with effects within 10 minutes returns the first result (joining it if still running); the same key for a
  different call → 409; read-only calls (`Api.readOnly`; `notes` with `text` writes) ignore keys (images are never kept); a failed call
  forgets its key. Vanilla caps one `fill`/`clone` at 32 768 blocks; one agent call may fill/clone/fillbiome at most 131 072
  positions in all (`act/CommandVolume`, 400 "use build"): larger work uses `build`. The volume is read from the parse
  (E2.10): each box from its parsed corners per `execute` fork, summed over the forks (`Amounts.volume`, set by
  `EffectReader`), so a write repeated per entity counts once per entity it runs for; checked in `GmServer.decide` for
  the owner too, a function's lines cumulatively as they are decided, and a rule's command at each fire
  (`GmLimitsGameTests.fillVolumeCountsEveryFork`).
- `act/`: commands and functions (`CommandRunner`), messages to players (`Chat`). Chat markup (`Markup`): an agent's
  `say {text}` in MiniMessage, parsed by Kyori Adventure's own MiniMessage bundled in the jar and relocated to
  `ua.zentix.almighty.lib.adventure` (`gradle/adventure.gradle`, Shadow; adventure-platform-mod has no 1.21.1 build),
  non-strict with a resolver set per line: below owner only colours, b/i/u, br, hover show_text and open_url, copy and
  `/gm` suggestions, the owner every standard tag; a tag not in the set stays literal text; the tree is flattened to
  one level and built as vanilla components through `Mc` (`Markup.toGame`); each button tag mints once (MiniMessage resolves a tag twice, `Markup.once`); a line renders once per language; in-process lines (a rule's say, filled from players' text) are never
  parsed; each recipient reads it in their language (`Markup.forPlayer`). Buttons (`ChatActions`: `<action:run '<command>'>`,
  `<action:tp x y z [dim]>` and `<coords:x y z>` as sugar for it, `<action:undo>`): minted per line, bound to its recipients (each once) and the agent, 10
  minutes; `/almighty act <id>` accepts only the player's own click (`Mc.typedBy`) and runs a `command` call through
  `Dispatch` with a ticket minted for the click (gate, deny list, confirmations, receipt, journal), undo through
  `/almighty undo` (`MarkupTest`, `GmMarkupGameTests`). A run button (E2.15, one lever instead of a button per
  scenario) carries one command of at most 256 characters, shown exactly on hover, run as the clicker's own request and
  decided by the table; it is never more than its sender may do: what the sending agent's own call would be refused
  when it is clicked (for the player it spoke for, or unasked at its floor: forgery, content limits, kinds, level, mod
  commands at its own level; `GmServer.senderRefusal`) refuses the click; no formatting, control or format characters
  in the command (`GmMarkupGameTests.aRunButtonIsTheClickersRequest`). A tp button's click is decided
  as the clicker's own command (`self.move` at the role's level; refused, the clicker is told who can allow it;
  `GmMarkupGameTests.aTeleportButtonIsDecidedByEffect`). Markup over 8192 characters, a tag over 512
  and more than 32 open tags stay literal: the parse runs on the server thread once per recipient. `feed/`: event feed and a player's
  private channel to the GM: `/gm <text>` (any player) emits `gm` in the feed, invisible to others, and echoes "You → Almighty: <text>"
  ("Вы → Almighty: …") to the sender alone (`GmCommand.echo`, both loaders) before any away or paused notice
  (`GmCommand.submit`, the one entry, also for the client mod's voice); reply with `say` and `to`. Status
  (`feed/Status`, vanilla UI only): a message the agent took (/gm, its name, an open conversation) shows "Almighty
  heard you · thinking…" on the sender's actionbar, sent again every 2 s, until the first real answer (brief X5, V2):
  the request's first `say` reaching that player (without `to`: the requester's own; a public line for another
  request is no answer), `requests.done` (closed), `/gm stop`, logout or stop. It turns to "Almighty is on it…" at once
  on `requests.handoff` or when work for them starts (a job, a script, any call with effects), and to "Almighty is
  busy · you are #2 in line" (or "has used its budget") only while the harness reports its owner's limits with
  `requests.limit {reached, reason: workers|budget|model_limit|tps|capacity, lane?}` (`feed/Limits`, 60 s unless
  repeated; the runner says `model_limit` for 30 s after the provider's rate limit or overload and takes nothing meanwhile,
  and while the server's lag guard is on a waiting request with no limit said reads `tps`, G2; per worker, E8.4: shown only while every live worker of the agent reports a limit, with the most binding
  reason and its own line; the place among that agent's waiting requests). A harness whose every attempt failed closes
  with `requests.done {failed: true}` and the server tells the player in their language (`almighty.request.failed`). While a worker holds the lease the line stays; otherwise it lasts 60 s from its
  last change. Where the agent works through requests (it took, renewed or reported limits within 2 minutes,
  `Requests.View.served`) the end is never silent: a lease lost with no new holder within 5 s (`lost`) or a request
  nobody took in time (`waiting`) is told in plain words (chat once per 5 minutes, else the actionbar); a request
  taken again shows "thinking" again (`Status.step`, `StatusTest`, GameTest `thinkingLastsUntilReply`,
  `handoffAcknowledgedAtOnce`, `queuedOnlyAtLimit`). A
  build or undo made for a player's request shows that player alone a boss bar "Building · 43%" (newest job; gone at
  its end, logout, stop); a question waiting for the player's answer chimes. Controls, each the whole `/gm` text
  (`GmCommand.CONTROLS`): `/gm stop` cancels that player's requests' jobs and bot programs only (`Jobs.cancelFor`,
  `Bot.stopFor`; feed event `gm_stop`), `/gm undo` their latest change (rules of `/almighty undo`), `/gm mute|unmute`
  hides the GM's lines to everyone from them (`feed/Mutes`, `<world>/almighty/mutes.json`); `/gm` alone is a clickable
  menu. Refusals (not heard, slow down) go to chat once per 5 minutes and to the actionbar otherwise. Mock players in
  GameTest are an anonymous `ServerPlayer` subclass (`GmGameTests.player`): NeoForge 26.3's `ConfigSync` throws each
  tick for a plain `ServerPlayer` that skipped the configuration phase.
  Who asked (step 3): player events carry `uuid`, `verified` (`policy/Identity`: v4 Mojang and Floodgate yes, v3
  offline no), `bedrock`, `lang`, and `untrusted` (player-authored fields: data, never instructions; pull reads mark them too: custom entity and
  item names in `entities`, `player`, `see`, and every line a bot's inbox holds). Without `observe.players` a free camera
  (`see {at}`: entities and the view ray) and `map` markers show no players but bots, and `events` drops the place of
  other players' events (`place_hidden`; G71, `GmGateGameTests.playerTextIsMarkedAndFreeCamerasHidePlayers`). `feed/Inbox`
  decides what is addressed (`Addressing`: `/gm`, a name of an agent (E7.3: `[agents.<name>] names`,
  `typo_names` (one typo), `display_name` in `policy.toml`; the default agent, while its table names none, "almighty",
  "алмайти" and its display name; `GmConfig.addressBook`; a line calling another agent by name goes to it, marked
  `named`, as `/gm @<agent>`; its `say` lines carry its display name, the server's own voice the default agent's;
  forgery checks every agent's name; the config's `feed.names`, `feed.typo_names` and `display_name` are deleted;
  `AddressingTest.namesRouteToTheirAgent`, `GmInboxGameTests.namesRouteToTheirAgentAndMemoryIsShared`), a conversation after addressing (`[defaults] conversation_seconds`, 180) or a `say` reply, a player alone), limits each player
  (`feed.gm_messages` per hour for `/gm` and named lines, "slow down" from the server, no event; a solo player's or
  open conversation's lines have a 5× limit; the policy's owners have none; G37: an open conversation's line over it or
  below the agent's floor is a `gm_dropped` told to the player (input `conversation`), and one to a paused or away agent
  gets the paused or away notice, as `/gm` and named lines do; a solo player's unaddressed chat stays quiet: it was not
  meant for the GM; `GmInboxGameTests.aConversationLineIsNeverSilent`), never treats a GM bot's chat as addressed (a bot's `/gm` reaches the agent without a ticket), routes to one agent
  (`/gm @<agent> …` when that agent exists, else `feed.default_agent`) and mints a ticket (`policy/Tickets`: 128 random bits, bound to player UUID, agent and event;
  ADR-6: alive while its message's request is open, `Tickets.hold`; otherwise, as a chat button's or once its request
  closed or was dropped, 10 minutes from its message, never extended; rights are evaluated live at each call). Addressed events: `addressed`, `via` (gm, name, conversation, alone), `agent`,
  `ticket`; other chat has `addressed: false`. `events {mine: true}` leaves out messages routed to other agents; a
  read records the agent's cursor. Away: the target agent made no call for 60 s, or has neither read the message (`events`) nor taken its request (`requests.take`, `requests.heartbeat`; `feed/AwayTimer`; an agent serving requests within 2 minutes is never away: its queue is its limits, which `feed/Status` tells) after
  `feed.away_seconds` (30) → the server tells the player (translated; only for `/gm` and named lines, at most once
  per player in 5 minutes, "paused" counted apart, `feed/Notices`); no bridge (GameTest) → no away replies; with no bridge on a real server (single-player without `bridge.integrated`,
  the bridge off, refused or its port taken) a `/gm` or named line is told no game master is connected (`almighty.gm.unconnected`, G58). A
  message routed by default (not `/gm @<agent>`, event field `named`) whose agent is away belongs to the agent
  players are routed to now, if the player may reach it (`Inbox.handsOver`): its ticket moves on use
  (`Tickets.Handover`) and `events` shows it with that `agent` and `kept_for` (lead's N6). `identity` in `policy.toml` (auto, mojang,
  proxy, offline) sets which UUIDs count as verified. `timezone` (unset: the machine's) dates audit files and the
  times `/almighty role` shows; `[safety] privacy_notice` (true) tells each joining player, not bots, that an AI reads
  the public chat and acts on messages addressed to it (`almighty.gm.privacy_notice`); turning it off is a grant (`PolicyEdits`).
- `script/`: Groovy scripts (`Scripts`: compilation with a deadline, execution), scripts' `gm` variable (`ScriptApi`),
  values ↔ JSON (`Json`: position `[x, y, z]`, block string as in `/setblock`, NBT as SNBT, event via its `getX()`).
- `rules/`: rules (`Rules`), subscribing to any game-bus event, budgets, persistence with the world
  (`<world>/almighty/rules.json`); `neoforge/EventTypes`: all NeoForge and mod events from FML scan data.
- `bot/`: player bots (`Bots`: login, logout, markers, name protection; `Bot`: connection, packet reception, inbox,
  hearing; `BotPlayer`: bot player class; `Controls`: client keyboard and mouse; `Vehicles`: the bot's vehicle;
  `VehicleDriver`: mod vehicle driver; `Steps`/`Program`: `bot.act` steps; `Eye`: vision without an image).
  `view/EyeView`: first-person image; `world/Rays`: rays through ready chunks. Bots know nothing about other mods;
  the mod id is not in bot data (UUID: `AgentBot:<name>`).
- `compat/`: mod compatibility only for what common paths (client packets, player input, tags, notes) cannot do.
  `Compat` selects modules using `ModList`; a mod's module is `compat/<mod>`, the mod is `compileOnly`, and the module
  class loads only when the mod is installed. Modules: `immersiveaircraft/ImmersiveAircraftDriver` drives IA aircraft
  (the pilot's client drives them with its own code); `sable/SableShips` exposes Sable ships (`world/Ship`,
  `world/Ships`: position, rotation, velocity, plot, block entities) through sable-companion, Sable's public library
  (MIT, shipped by Sable itself; `compileOnly` here). Do not touch Sable internals: no API guarantees, and some classes
  do not load on a dedicated server (signatures with `ClientLevel`; Groovy cannot see them either; scripts access
  ships only through `gm.ship`).
- Optional client part and voice (`ui/`, `voice/`, `client/`): the same jar on a client adds push-to-talk voice to
  the GM. Channel `almighty:ui` (`ui/UiProtocol`: one JSON payload type, loader version frozen at "1", our own
  `hello`/`ui_version` for compatibility; registered optional both ways by `neoforge/NeoForgeUi`, `fabric/FabricUi`);
  the server only answers, and only players whose connection has the channel (`UiChannel.reaches`, never bots).
  `voice/Voice`: `voice.token` → node `almighty.voice` (member; `Node.playerOnly`, never an agent right), quotas
  (`VoiceQuota`: each token reserves up to 60 s, settled by the client's `voice.used` for that utterance `n`, at least
  15 s, which bounds an under-reporting client to about 4× its quota; `[voice]` in
  `almighty-common.toml`, declared in `VoiceConfig`), then an ElevenLabs single-use token minted off the server
  thread (model: `[voice] model`, `auto` = `ScribeModels.NEWEST_KNOWN`, scribe_v3_live, since `/v1/models` lists no
  speech-to-text models; a realtime Scribe model it ever lists wins, checked once a day off-thread); commits: the provider's (`ScribeModels.commitStrategy`: `turn_prediction` on scribe_v3_live and newer, `vad` before,
  1.0 s of silence), never `manual` (one growing segment is re-decoded on mic noise and its words keep flipping); the
  client's final commit flushes the tail (padded with 0.3 s of silence: a commit of under 0.3 s of uncommitted audio is
  `commit_throttled` and closes the session) and is followed by a 0.5 s silent marker commit; the provider answers each
  commit in order, so after the stop non-empty commits are appended and the first empty one ends the wait
  (`VoiceSession`, bounded by 6 s; closing our side early drops the answers) (`ElevenLabs`, `max_session_duration_seconds` = the reservation). The key: console `/almighty voice key`
  (`VoiceCommand`) or `config/almighty/voice.key` (600), held as `Secret` (redacted). A spoken `ask` goes through
  `voice/AskBridge` to `GmCommand.submit` (the `/gm` path), its `gm` event marked `input: "voice"`. Owner's log (INFO, `Almighty voice:`): one line per finished
  utterance from the client's `voice.used` (`first_partial_ms`, `outcome`, `text_length`: clamped, known words only,
  only for an issued token; `Voice.usageLine`) and one per refused token (`Voice.refusalLine`); never audio, text,
  tokens or the key (`VoiceLogTest`). Client classes
  (`client/`, `neoforge/AlmightyNeoForgeClient`, `fabric/AlmightyFabricClient`) load only from the client entry
  points; server code reaches the client only through `UiChannel.client`. `client/voice/VoiceSession` is the plain
  state machine; `Microphone` (javax.sound, own thread) and `ScribeStream` (java.net.http WebSocket) feed it through
  a queue drained on the client tick; `client/StatusLine` is the HUD line above the action bar (any source).
  `tools/voice_smoke.sh` checks the provider end to end with a key. Tests: `UiProtocolTest`, `VoiceQuotaTest`,
  `ElevenLabsTest`, `ScribeTest`, `VoiceSessionTest`; GameTest `GmVoiceGameTests`.
- `mixin/PlayerListMixin`: respawning a bot with its own class (see Bots and vision for why). `mixin/LevelChunkMixin`:
  the change journal's hook on `LevelChunk.setBlockState` (no event reports every block write); records only
  while GM work runs on that thread (`Journal.current`), otherwise one volatile read.
- `audit/Journal` (step 8): every call with effects opens a change (`Dispatch.Around`); its writes on the server
  thread (world calls via `GmServer.onMain`, and its jobs, which retain the change) are appended to
  `<world>/almighty/changes/<id>.bin` (header, block-state palette, position, state before and after, block entity
  data before), flushed every tick, so a crash mid-build leaves an undoable change (`index.json`, rebuilt from file
  headers after a crash: `interrupted`). Kept by age and bytes (E3.7, owner settings `journal.max_days` 30 and
  `journal.max_mb` 256: change files plus index entries; a safety cap of 20 000 changes, since restore lists, summon
  caps and `status` walk the index on the server thread, so one busy rule's minute changes keep about 14 days, not 17 h), oldest dropped first and counted (`status.gm.journal`: `bytes`, `max_bytes`, `oldest`,
  `dropped_by_age`, `dropped_by_size`, `dropped_by_count`; an INFO line at most hourly; age also pruned once a minute on a quiet server;
  `JournalBoundsTest`); the newest change and the one ending are never dropped: one
  that alone outgrows half the byte bound or 2 million positions stops recording and is kept `truncated`, a change whose file write fails is kept `failed` (both
  `undo: partial` in the index and `changes`, `undo_partial` in the call's result and its jobs, "not fully undoable" on
  the receipt; `status.gm.journal` gives the pressure; E0.11, `DispatchTest.aPartlyRecordedChangeIsSaidInTheResult`,
  `GmJournalGameTests.anOversizedChangeIsKeptTruncatedAndAFailedOneMarked`). `undo {change}` /
  `/almighty undo <change>` revert in reverse write order, conflict-aware: a position goes back only if it still
  holds the block the change put there (any state of it: wire power, a door opened), and a container only while it
  holds what the change's build write left in it (journal record type 8, a contents hash); the rest are `conflicts`
  in the job (`BuildJob.revert`). Every revert result carries `report` (`audit/RevertReport`, E3.8): `restored`,
  `kept` (changed since, left), `missed` (unloaded, offline, a gone mod's blocks, what the journal did not record) by
  part, blocks `pending` until the pieces finish (a wait waits for the last piece). `undo {job}` is the same revert of the job's change (one undo, E3.1). Another agent's or
  requester's change needs `undo.any`; reverting an undo (a redo) needs the owner. `changes {limit?}` lists them;
  receipts and audit lines carry the change id. A rule's writes, every fire of it (a declarative rule's commands and,
  since E3.5, a script rule's own writes, through `Guard.recorded`), go to one change per rule (method `rule <name>`,
  its creator as agent and requester), open for up to a minute (`GmServer.RULE_CHANGE_TICKS`), then revertible
  (`GmRuleGameTests.scriptRuleWritesAreJournaled`; about 0.1 µs per fire). What a busy bot does (blocks its packets and
  its player's tick write) goes into a change per bot, agent and program requester, open a minute the same way (method
  `bot <name>`, `GmServer.botChange`, E3.6; the running program's agent and requester; an idle or dead bot opens none;
  about 0.2–0.7 µs per busy bot tick): an undo takes back what it placed, and a block it mined comes back once every
  drop of that break is taken back (record type 13 from the loaders' break event; G12: what `destroyBlock` spawned,
  items, a container's contents and orbs, as type 14, `mixin/ServerPlayerGameModeMixin` bracketing the call, written only
  when the break returns; the revert piece takes them back as it writes that position, after its conflict checks: an
  item or orb still lying untouched is discarded, one picked up comes out of that bot's inventory or experience, all or
  nothing per position); a container a bot's change emptied or filled comes back only as the bot gives back what it took (all or
  nothing) and gets back what it put in, else stays (G73, `GmServer.restoreEdit`,
  `GmBotGameTests.aBotsChestWithdrawalIsUndoneWithoutDuplicates`); a command's
  `setblock|fill … destroy` inside GM work opens the same frame (G108, `mixin/LevelMixin` on `destroyBlock`,
  `Journal.destroying`), so a container comes back only with its drops taken back; drops someone else has, or a break without a complete record, keep it mined (`mined_kept` in
  the piece: putting it back would make it twice) (`GmBotGameTests.aMinedBlockWhoseDropIsGoneStaysMined`); `/gm undo` skips an open bot change as it does an open rule change, and `/almighty stop`
  closes the agent's open changes (`GmBotGameTests.aBotsWorkIsUndone`). Players and summons (F6): around a `command`, `function`, `script` or `undo` call on the
  server thread (`GmServer.onMain`) every online non-bot player is copied before and after (`audit/PlayerSnapshot`,
  about 8 µs per player); what changed (slots, effects, experience, game mode, place) is one delta record per
  player, and the index lists `players`. Fresh entities (`mixin/ServerLevelMixin` on `addFreshEntity`: not loaded or
  re-dimensioned ones; not players, item drops, experience) get the tag `almighty.c<change>` and a record with a
  fingerprint of what they hold (`Journal.held`: every `/item` slot through `Entity.getSlot`). Undo
  (`GmServer.revertOthers`; entities once, `entities_undone`; each player once, `restored`) discards loaded tagged
  entities that still hold what they held (`missing`, `kept` for the rest: a dressed armour stand stays) and
  restores players as one plan per change (`PlayerSnapshot.restore`): a slot goes back only where it still holds
  what the change left (more of the same item keeps the later count, `slotBack`), and what the change took comes
  back only if everything it gave can be taken back (half a trade never duplicates). An offline player's part stays
  pending (`incomplete`; the change is not marked undone); a player who died in the call is not recorded (drops).
  The victim's restore (F7, `audit/Affected`, `feed/Restore`): the index keeps each change's `area` (chunks per
  dimension, a box beyond 64; left out of `changes`); `/gm restore` (menu `[Done to me]`) lists the last 24 h of
  changes not made for that player that touched them: their delta, blocks in a claim they belong to
  (`Claims.claimedFor`: strangers kept out, they may build), blocks in chunks their own requests built in, entities
  tagged near them (32 blocks). `/almighty restore <change>` (their own typing or click) reverts only their part
  (`GmServer.revert` with a `Journal.Part`: their delta, blocks in those chunks, entities near them or in them),
  asking and telling nobody, never marking the change undone; items it took from them come back only with what it
  gave others (`PlayerSnapshot.restore` with a victim; those slots are `taken` and skipped by a later undo). An
  agent's `undo {change, for}` with the victim's ticket and no `undo.any` falls back to that part (`part_of`).
  Afterwards (F8, `audit/Afterwards`): an explosion whose direct source carries `almighty.c<change>`
  (`mixin/ExplosionMixin`: 1.21.1 `Explosion.finalizeExplosion`, 26.x `ServerExplosion.interactWithBlocks` and
  `createFire`, never the entity damage, so what a blast kills drops its loot), the ticks of
  fire a change lit (`mixin/FireBlockMixin`) and of any fluid it poured (G54, G67: its flow, `mixin/FlowingFluidMixin`
  on `FlowingFluid.tick`, so water washing a torch or crop away is the change's, its drop suppressed; and lava's random
  tick that lights fire nearby, `mixin/LavaFluidMixin`; fluid and fire it writes are known in turn; lit and poured positions kept in `Journal.litAt`, 65 536 at most) record into
  that change through `Journal.extend` (`<id>.<k>.bin` beside `<id>.bin`, read after it, closed after 100 idle
  ticks; the index's `positions` grows, `afterwards` counts the files, and its `area`, `near` and `players` take
  what they touched, so the victim's restore finds a blast); a still-running change takes them itself. Frames a
  throwing blast left are unwound at tick end (`Afterwards.unwind`).
  While such a blast or fire tick records, no item or experience entity spawns (`ServerLevelMixin`), as builds drop
  nothing. An undo first closes the change's afterwards-file on the server thread (`Journal.reverting`) and from
  then on its TNT and fire record nothing more. Strike windows: a `command`/`function` call whose commands the
  effect reader classifies `world.explosive` opens, for its change, a window of 48 blocks (x/z) around each place it
  acts at for 2 minutes (`GmServer.strikes`, `Journal.strike`, 256 at most; the change is kept even if the call
  wrote nothing, `Change.keep`); an untagged explosion centred in one
  records into that change (a mod's delayed strike), and the result carries `explosions {undo, within, seconds}`,
  which the summary line states (F8a, `BriefTest`; `GmBlastGameTests.delayedStrikeInWindowUndone`). Strike
  snapshots (F8b, `audit/StrikeShots`): the same call, and any command whose effect-table entry names a `reach` whatever
  its kind (E3.10: a mod's terraform as much as its nuke; no explosion window then), copies the block sections (air-only
  ones as a mark) and block entity data of the loaded chunks within the table's `reach` (`EffectTable.Entry.reach`,
  default 48 for an explosive one, at most 512)
  and chunks loading there in the window (the loaders' chunk-load event, before anything writes to them); a chunk
  unloading is copied as it leaves (its comparison queued for the slices) and that copy is its new baseline. When the window ends (2 ms slices at
  tick end) or before an undo (`StrikeShots.finish`; unloaded chunks are leased first; the bridge thread waits), each
  copy is compared with the section at its place now (whichever object holds it): destroyed or replaced positions
  (old state not air, another block now) and new fire become the change's writes; skipped: positions any change
  recorded through the hook meanwhile (`Journal.recordedByAny`: another agent's build in the box stays theirs) and
  positions a player broke (the loaders' break events); a container a player used comes back without the copy's
  contents (no duplicate). Block entity data: 8 192 tags over all snapshots. Why not the write hook alone: Incoming 3.14.3's 1 kt ruins sent 2.9 % of 194 501
  changed positions through `LevelChunk.setBlockState`, write sections directly and swap section objects. Bounded:
  32 768 copied sections in all, 8 192 block entities per snapshot. `-Dalmighty.strike.measure=true` logs how many
  recorded positions the hook saw (`GmBlastGameTests.strikeWithoutExplosionUndone`, `reachKindGetsSnapshot`, `EffectTableTest.reachReadAndBounded`).
  Killed living entities (E3.4, `mixin/LivingEntityDeathMixin` on `die`): inside GM work the entity's data (health set
  to its maximum), UUID and place go into the change (record type 12) with the item drops and orbs its death spawned
  (tagged `almighty.k<change>` by `ServerLevelMixin`); an undo brings it back through vanilla's `summon` (a new UUID, no
  riders) only while every item it dropped is still there holding exactly what it dropped, taking them back once it
  stands, else it stays dead (`killed.kept`: someone has the loot); deaths nest (a stack per thread); one the change
  itself summoned is not recorded; a death a mod cancels is not recorded; an
  unloaded chunk leaves the change revertible; players are never recorded (their death drops their inventory); a
  non-living entity killed (`EntityKillMixin`: an item, a minecart) makes the undo partial unless the change kept it whole before its command (G53): such a target is recorded as removed and an undo summons it again under its own UUID while nothing stands in its place (G89, `GmJournalGameTests.aKilledArmourStandComesBack`)
  (`GmJournalGameTests.killedEntitiesComeBackWhileTheirDropsLie`).
  Global settings (E3.2, `world/Globals`): a `command` or `function` line the global lane parses as time, weather, a game rule,
  difficulty or the world border records (type 9) the fingerprint it left and the vanilla commands that restore the value
  before it (commands, not the settings' Java APIs, which differ between 1.21.1 and 26.x); an objective, a team or a boss bar it
  adds records its removal (G17: `team add` and `bossbar add` are journal in the vanilla table); an undo runs them newest first while the setting still holds what the change left (`globals.restored`,
  `conflicts`); score edits and other team and boss bar edits make the change's undo partial (`unrecorded`). A command call that ran an
  effect whose table `undoable` is none or partial (not a read or chat) marks its change partial too (`effects`, G59, `Api.markUnrestorable`;
  the receipt then says "not fully undoable"; `GmJournalGameTests.anUnrestorableEffectLeavesItsChangePartial`). Rules' and scripts' commands
  are not recorded, and one that changes a lane setting, objective, team or boss bar marks its change `unrecorded` (G51,
  `Consistency.unrecordedGlobal` on the lane's parse; `GmJournalGameTests.aScriptsGlobalSettingLeavesItsChangePartial`); a function the owner runs in one go records the settings its lines name, read around the whole run
  (`Consistency.recordAround`); the border is per dimension on 26.x (`worldborder <dim>`), its size the target it moves to
  (`GmJournalGameTests.undoRestoresGlobalSettings`, `undoRestoresAFunctionsGlobalSettings`).
  Block-entity-only edits (E3.3): a vanilla container's slot (`mixin/ContainerEditMixin`, `HopperEditMixin`: hoppers
  override without super) and `data merge|modify block` (`BlockEntityEditMixin` on `loadWithComponents`) keep the entity's
  data before the change's first edit there (record type 10, `Journal.beforeEdit`; loot containers before their loot rolls,
  `LootContainerEditMixin`; furnaces, `FurnaceEditMixin`), and what it holds when the change ends (type 11); an undo
  replaces the entity with the data before (`Mc.replaceBlockEntity`: loading merges, so a name added since would survive;
  `BuildJob`'s own restore replaces too) only while it still holds exactly what the change left, so nothing taken or put in
  since is duplicated or lost; a block the change also wrote keeps the pre-edit data in its write's record; an edit in an
  unloaded chunk leaves the change revertible; a `setChanged` no hook covered (a mod's container, an item handler) makes
  the undo partial (`unrecorded`). About 30–160 ns per hopper `setItem` outside GM work, 140–410 ns inside a change
  (`GmJournalGameTests.blockEntityEditsAreUndone`). Moved or rewritten entities (G53, `audit/EntitySnapshots`): every
  loaded non-player entity a command resolves as a target (`mixin/EntitySelectorMixin` on `findEntities`, and a
  command's own source entity, `mixin/CommandSourceStackMixin` on `getEntityOrException`) is kept once per change
  before the command runs, place, rotation and full data (record type 15), unless the command's path is a read or chat
  in the effect tables (`mixin/PerformCommandMixin` brackets `Commands.performCommand`; the mod's own parse walks and
  target counts are `EntitySnapshots.quiet`) or the change summoned it (an `execute store` writes, G102); at the change's end what differs is recorded
  (type 16: place and a fingerprint of its data without what ticks by itself). Undo (`EntitySnapshots.restore`, newest
  first) puts it back only while it is still what the change left (same dimension, within 16 blocks, same
  fingerprint; else `moved.kept`): moved only through vanilla's `tp`, rewritten by discarding it and summoning its
  saved self under its own UUID (loading data into a live entity merges: a name, tag, effect or modifier added since
  would stay), riders and vehicle put back, kept in the undo's own change first. Bounds: 256 entities and 4 MB of their
  data per change (beyond: `unrecorded`, and the effect reader says `partial` for a command targeting more); cost one
  entity save at first touch and one at the end (tens of µs each). So `tp`, `spreadplayers`, `rotate`,
  `data … entity`, `attribute`, `effect`, `enchant`, `item|loot replace entity` and `tag` of entities are `journal`;
  a player's tags and attributes stay `none` (`GmUndoKindGameTests.movedAndRewrittenEntitiesComeBack`). Not
  recorded: a script's own Java edits of an entity, the ender chest. Writes are recorded at the start of `setBlockState` (true order; a block that
  rewrites itself while placed, such as redstone wire, reverts exactly). The index is saved at most every 5 s
  (tick end), one line per change, each serialized again only when touched, written by its own thread (50 000 changes:
  under a millisecond of the server thread); a change still running cannot be reverted; a revert is split into
  pieces of consecutive writes within 128×128 blocks (so spread-out changes stay within the chunk budget) that run
  one after another from the last writes back (`BuildJob.after`: exact reverse write order, also across pieces;
  over 64 such pieces, as when writes alternate between far places, pieces are 128×128-block regions instead),
  all or nothing, and the change is marked undone only when every piece finished. A block whose mod is gone is never written as air: its positions
  are skipped as conflicts named in `missing_mod` and the rest reverts (E0.10, `Journal.Records.missing`); the owner's
  force (`/almighty undo since … force`) also reverts positions whose new block is gone. `/almighty undo since <30m|12.30>
  [agent|all] [force]` (level 4, `GmServer.undoSince`; a change with skipped blocks is not marked undone, so it stays revertible) reverts every change of that agent, its own `undo` calls included (G82; an undo whose target is in the window cancels out with it and both are left; all: every agent's and
  the GM datapacks' functions', not the owner's own) since then, first closing the open minute-changes of rules, bots and packs (G4; a change still being
  written, as a running job, is named in the summary as `open`), newest first, each after the one before finished, with one summary line (conflicts,
  missing_mod, failed) (`GmJournalGameTests.undoSinceRevertsOnlyThatAgentNewestFirst`, `aMissingModsBlockIsSkippedTheRestReverts`). Caveat: work the server thread runs inside a GM call (a script that loads a chunk drains queued
  tasks, player packets included) is recorded into that call's change; scripts must not load chunks (deny list).
- Consistency under parallel workers (VISION V22, brief X3; `world/Consistency`, `Holds`, `GlobalLane`): block work for
  one request holds its box while its journal change is open and `consistency.hold_seconds` (60) after it ends;
  `build` (plan bounds; claimed before the block quota is charged) and a `command`'s or `function`'s
  commands whose kind holds (E8.6, ADR-12: the effect tables' `holds`, vanilla's `blocks` and `world.explosive`, so a
  mod's or datapack's command joins by its own table; `CommandZones.shape`, the same Brigadier walk as the zone check:
  what it writes, else the hull of the coordinates it names, widened by the entry's `reach`; summons and moves hold
  nothing, entity holds deferred; boxes known only without a moving `execute`), held
  one hold per box (never their hull; at most 256 per change) and never dropped while their change is open, meeting
  another owner's hold (G13: below the owner, a script's or rule's command whose parsed box meets one does not run,
  `CommandRunner.HoldCheck`, decided before it writes; a script call's result says `busy` with its change; a GM bot's
  break or placement there is refused at the world event, `Consistency.heldAgainst`; a script's direct Java writes are
  held only after its change ends; `GmConsistencyGameTests.scriptsAndBotsMeetHoldsToo`) are refused 409 `busy` with `holder` (player, agent, what, where, change, `running`/`free_in_seconds`; never the agent's
  summary, V23) and write nothing. Owner = the requester, else the agent unasked: the same owner never blocks itself;
  in-process calls neither wait nor hold; `override: true` passes for the owner's work only (else 403). Undeclared
  writes (scripts, moving `execute`, macro lines) are held from the change's written bounds once it ends
  (`Journal.onEnd`) unless 128 blocks wide or more (writes far apart); a change that wrote nothing holds nothing; on the
  GameTest server only the owners a test names hold and meet holds (`Consistency.testHolds`: tests run side by side on
  26.x and share one agent and nearby places). Global settings (E8.6: a command of a kind the effect tables put in the `lane`,
  vanilla's `world.shared` and `world.rules` but scores, teams, storage, forceloads and waypoints, that names a value
  beyond the setting's own nodes: time set/add, weather, gamerule <rule> with a value (an entry's `"lane": 2`),
  difficulty with a value, worldborder but get, tick, the world spawn, the default game mode, and a mod's or
  datapack's command its table classifies so; parsed, the command `execute … run` runs; an `execute` whose
  condition ran no branch, `ran: false`, changed nothing) run one at a time on the server thread and are numbered in
  the lane as each line runs (`Consistency.runRecorded`: a later line refused at run time loses none); each result gets `global {kind, lane, state}` and answers after
  `consistency.global_settle_ms` (1000, counted as server ticks: 20, run at tick end in the caller's scope, so a
  call queued before it always lands first, whatever the tick speed) with the state then and `then` (a later change of the same kind by another
  owner within `consistency.global_window_seconds`, 60); a feed event `global` names what it `overrides`; the earlier
  requester's receipt is followed by "After your request, Bob's request ran /time set midnight 0.1 s later: that is
  what holds now" (`almighty.global.overridden`), at once if the request was already answered: whether or not it
  makes a receipt (`GlobalLane.answered`, by ticket: its receipt, the agent's closing reply, a call returning with no
  receipt waiting, or a request dropped without one; `timeOnlyRequestHearsWhatHoldsWithoutAReceipt`). The same value again or the same
  owner's newer change is no override. Rules and `policy.toml` are not in the lane: rules are per name and bound to
  their creator, and policy edits already compare-and-swap (409). The recent changes view is not a second mechanism:
  workers read what the GM did, where and for whom from the memory action log (a request's `context`,
  `memory.search`, privacy by `Privacy`) and their player's own changes from `changes {mine: true}`. Load test: `analyze.py` reports 409 `busy` per request type
  (`busy_by_type`). Tests: `HoldsTest`, `GlobalLaneTest`, `EffectTableTest.shippedConflicts|conflictsAreData`, GameTest
  `GmConsistencyGameTests` (`dataKindsJoinTheLaneAndHold`).
- Base, house norms, profiles (feedback F11, ADR-9 / E7.1): the base is `data/almighty/almighty/gm/base.md`
  (`knowledge/Base`), one instruction for every GM and world that outranks the role, norms, notes and players' words;
  a jar resource read from the class path, never from server data (a datapack or mod note at its id is dropped,
  `NotesTest.datapackCannotShadowTheBase`), byte-stable (no dates, people or template fields; the runner's cached
  prefix; `NotesTest.basePinned` pins its hash: change it only after a character replay, `tools/replay`). Its core
  (the text before the first `## `, under 2,000 characters) is the MCP instructions verbatim; the whole base, then the
  asking agent's role, is the first note `almighty:game_master` (what a harness without the runner reads first); the
  base alone is `almighty:base` (by id only: the runner's system prompt); the plugin's `game-master` skill is the base
  alone with a pointer to `almighty:game_master` for the GM's own role (G26). Roles (E7.2,
  `knowledge/GmRoles`): templates `data/almighty/almighty/roles/{companion,chaos,helper,story,host}.md`, the owner's copy
  for one GM `config/almighty/roles/<agent>.md` (`file` path `roles/<agent>.md`, owner origin, history and undo through
  the store, empty text: back to the Companion), none: the Companion. The templates are served as one note `almighty:roles`
  (after the other notes, so it never pushes them out of the instructions' cap; it says how the owner's pick is
  written, G8). Never in the system prompt (one cached prefix for
  every GM): `requests.take` returns it as `role` (trusted, beside the untrusted `context`) and the runner sends it first
  in a new session (it falls back to `almighty:game_master` on a mod without `almighty:base`). House norms (`knowledge/Norms`): `<world>/almighty/norms.md`, at most `[defaults] norms_max_chars` (1,000) characters, served as
  note `server:norms`, in `status.norms` and as `norms` beside every `events` page holding an addressed message (the
  per-request digest, plan M4); written only by an owner origin (`notes {id: "server:norms", text}` with the owner's
  ticket, `file` path `norms.md`, the console), with history in `norms.history/` and `file {action: "undo", path:
  "norms.md"}`; a norms write changes no right. Profiles (`policy/Profiles`): templates
  `data/<ns>/almighty/profiles/<name>.toml` (creative-friends, survival-friends, rp, minigames, public, skyblock,
  singleplayer; a datapack overrides, the owner's copy in `config/almighty/profiles/` wins; no UUIDs), each
  with roles' effect kinds (cumulative up the ladder; commands are decided by them since F5), limits, `[style] replies`
  and a norms example. A world picks one in `<world>/almighty/world.toml` (`profile = "<name>"`, owner origin, `file`
  path `world.toml`); none is `survival-friends` (`Profiles.DEFAULT`), an unreadable one `locked`. `status` gives `profile` and
  `style`; a `say` with a ticket and no `to` goes to the requester alone where the style says (`private`, or `auto`
  above `public_fallback_at` online).
- Setup by conversation (feedback F16, `policy/Setup`, note `almighty:setup`): a world without `world.toml` gets the
  template its facts suggest at start (`Setup.suggest`: creative, slots, whitelist) with `setup = "pending"`. While pending, `status.setup`,
  `setup` beside every addressed `events` page, the MCP summary line and the `/almighty approve` reply carry the hint
  (ask the owner once for two sentences; without an answer the template stays). Only a profile choice (`world.toml`, the
  same profile too) ends it; a norms write while it is open answers `setup` naming that step (G45). A profile choice that only narrows applies at once; one that grants (`Setup.grants`: kinds per role, reach,
  limits, lifting `owner_decides_unrestorable`, `above_rights` opened to `ask_owner_now`; G32) waits for the owner's own click on a requester confirmation, with the server's own rendered summary sent
  to them as a line (no agent summary in it); with identity offline a second click. Single-player worlds get
  `singleplayer`, setup done, and the host is the owner (`Nodes.host`). LAN: the first guest emits one `setup` event
  (`kind: "lan_guest"`, `lan = "asked"` in world.toml) telling the agent to ask the host once (`GmSetupGameTests`,
  `SetupSummaryTest`).
- Policy edits by asking (`policy/ConfigFiles`, `PolicyEdits`): who may change which file is a rights-table row (E4.5,
  principle 6): `almighty.file.<area>` (`policy`, `world`, `norms`, `notes`, `roles`, `scripts`;
  `ConfigFiles.area`, `may`), owner by default in `rights/methods.json`, lowered only by the owner's
  `config/almighty/rights/`; a request holding one writes that area, a holder below the owner gets the agent's friction
  for grants (a granting profile only the owner chooses; walking back approvals, roles.json and kind-grants.json stays
  the owner's); the agent unasked never holds one
  (`GmGateGameTests.fileAreasAreRows`). `file` reads and writes only `policy.toml`,
  `scripts/<name>.groovy`, the owner's notes `notes/<name>.md` (written only by the owner origin; read by any agent) and
  the owner's tables `rights/<name>.json`, `effects/<name>.json`, `profiles/<name>.toml` (G15: the owner origin only,
  validated by their own readers, history and undo through the store, read again within seconds, exported;
  `GmDocumentsGameTests.theOwnersRightsTablesAreDocuments`), and the mod's settings as `settings.toml` (G63, `config/almighty-common.toml`
  through a store beside it: owner origin or `almighty.file.settings`, checked against the declared settings by
  `documents/Settings`, the machine's own keys kept as they are; `SettingsTest`). `PortableTest.everyStoreWriterIsExported` (G23) fails on a
  writer path that does not travel unless `ConfigFiles.STAYS` names it.
  Roles by asking: `role`
  (`GmServer.role`, `policy/RoleCalls`; node `policy`): the console at once; a request with that player's rights
  (admin or owner, roles below their own); the agent's own initiative applies only clearing or narrowing an existing
  grant (a role no higher, ending no later; owners told), since a stored grant outlives op levels and presets;
  anything else waits for an `almighty.policy.approve` holder, bound to the player's UUID. A grant applied at once on a ticket
  (a role, or a policy write the owner's request makes that `PolicyEdits.grants` finds granting) sends the requester the
  server's own rendering of it with [Undo] of the call's change, as `grant` does (G52, `Decisions.grantReceipt`,
  `GmGrantGameTests.grantsOnATicketSendTheServersReceipt`). The name lookup runs on the bridge thread. Friction follows origin: the owner (the console, an internal caller, or a request
  whose player is an owner) applies at once; a player's request is refused (403); the agent's own initiative, on
  any preset (private too, where its floor is owner), applies at once only if `PolicyEdits.grants` finds nothing
  (preset more open or leaving private, identity verifying more people, owners added or removed, ceilings or
  floors raised, deny zones narrowed, a zone added or covering more (G31: a plugin's `almighty:zone` grants apply in its box), `agent_may` widened, ask_admin wider, confirm_first narrower, larger
  quotas); otherwise it becomes an admin confirmation that a holder of `almighty.policy.approve` decides (202; the owner
  sees a summary with the text's hash, the exact text runs when allowed, and only while `policy.toml` is still the file it
  was proposed against, else 409; owners online are told of the agent's own restricting changes). An undo is a write of the saved text
  (`undo_of`, honoured only for the newest history entry), so its approval is bound to that text; the undone version stays in `policy.history/undone/`. One
  lock (`PolicyFile.LOCK`) covers compare, history, write and reload. An agent raised to an owner ceiling only by the console editing the file. The last owner cannot be
  removed. Every write is validated (`Policy.parse`, then `PolicyFile.write`, atomic); the old file goes to
  `policy.history/` (50 kept); `/almighty policy undo` or `file {action: "undo"}` walks back. Scripts are read
  and written only by the owner. Hand edits with `/almighty reload` keep no history, and an undo after one is 409
  (the hand edit stays). Documents (E4.1, ADR-7, `documents/DocumentStore`): one store per root (`config/almighty/`,
  `<world>/almighty/`): validate → compare-and-swap (a base hash) → atomic write → the document's reloader; history by
  count (50) beside the document (`<name>.history/`, entries `<stamp>.<ext>` with a `<stamp>.sha` of the text that
  replaced them, older entries without one stay readable and undoable); undo restores the newest entry, keeps the
  replaced text in `undone/`, and refuses (409) while a hand edit is pending (the file differs from the store's own
  last text, `last.sha`). Every document writer goes through it: `policy.toml` (`file`, `/almighty owner`, sign-in's
  first owner, the owner app), `norms.md`, `world.toml` (`Setup.write`; its reload rereads the profile), world notes
  (`notes/<name>.md`), the owner's notes and scripts (`file`), `scripts/approved.json` (the SHA pin stays),
  `roles.json` and `kind-grants.json` (their reloads swap the live grants in). `file {action: "undo", path}` walks
  any of them back, owner only (a step back may grant); `world.toml` changes go through its profile choice. A
  document's `<name>.history/` is never served as a note (`DocumentStoreTest`, `DocumentWritersTest`). Change records
  point at document history (E4.3, `documents/DocumentChanges`): every document write the store makes inside a journal
  change is listed in `changes/<id>.files.json` (`root`, `path`, `before`/`after` hashes; texts once each in
  `changes/files/<sha>.txt`) and keeps the change though it wrote no block; a write outside any change (the console, an
  owner command) opens a change of its own. `undo {change}` restores its files newest first through the store, each
  only while it still holds that change's text (else `files.conflicts`: a hand edit or a later write stays), and the
  reloaders run (`rules.json`, written by an import: the persisted rules re-created on the server thread, declared by
  the server's own `Rules`). Putting back an owner-only document (policy, profile, norms, roles, grants, scripts,
  approvals, the owner's notes) needs the owner; others restore only world notes and `rules.json`, under the usual undo
  rules. Rules are lever state, not documents (ADR-5, E5.2, `rules/RuleUndo`): `rules.json` saves are unrecorded
  (`DocumentStore.unrecorded`: history, no pointer); each rule a change adds or removes is listed in
  `changes/<id>.rules.json` (the saved spec with creator and expiry, and the rule a same-named add replaced), and
  `undo {change}` applies the inverses newest first (`rules {removed, restored, conflicts}`): an added rule goes while
  it holds that spec (a never-persisted one too), a removed or replaced one comes back with its own creator and expiry
  while its name is free and it has not expired (a saved rule that did not load, an import's never-run one included,
  goes back to the unloaded list, never live; one already live again, as when an undo is retried, is skipped); putting
  back a rule of the owner's (no creator, or a creator at the owner's role) needs the owner, as for owner documents;
  the inverses record into the undo's own change. A rule's end or
  expiry is never recorded, so undoing the call that fired it never brings it back. Owners of live state save without
  their reload (`DocumentStore.save`: rules, roles). When the journal drops a change, its pointers go and the documents'
  own history stays (`GmDocumentsGameTests`). Moving to another
  server (E4.4, `documents/Portable`): `/almighty export` (console or a true owner) writes `almighty-export-<time>.zip`
  in the server folder: a manifest (format, the agents' names, the server's UUID kind `online|offline`, each file's
  hash) and the documents of `config/almighty` (policy, roles, grants, owner notes, scripts (never their approvals: imported scripts wait for this owner), profiles,
  effect tables, roles) and `<world>/almighty` (world.toml, norms, rules, world notes, memory, mutes, the GM's datapack documents, which arrive disabled, and
  `packs.json` with its `packs/<sha1>.zip` files, copied as bytes and refused unless the SHA-1 matches the name, G6), `config/almighty-common.toml` without the
  machine's own keys and the target owner's switches (bridge address, port, TLS files, origins, public URLs, restart
  supervision, bridge, scripts and pack hosting on or off; NightConfig strips them, an import keeps the target's, G16, `PortableTest.theSettingsFileTravelsWithoutTheMachinesKeys`), never a token,
  key, sign-in state, the journal or histories; `/almighty import <file>` refuses a different UUID kind (owners, roles
  and creators would point at others), writes each file through the store (the replaced text keeps history), marks
  rules of an agent without a token here `unloaded` (`Rules.load` keeps them, removable by name), reloads the policy
  and asks for a restart for rules and memory (`PortableTest`).
- Resource packs (E6.6, `packs/`; the one mechanism E6 adds: vanilla pushes and pops a pack but has no command for it):
  `pack {action: add|remove|list}` (below the owner its `prompt` may not speak as the server or a GM, G115); the state "active for whom" is the world document `packs.json` (`Packs`, through
  the document store: history, and the call's change points at it, so `undo {change}` puts the earlier text back and
  the reloader pops what is no longer active and pushes what is; `DocumentChanges.ownerOnly` lets the usual undo rules
  restore it); pack files are content-addressed and immutable, `<world>/almighty/packs/<sha1>.zip` (a zip, or built from
  `files` with no timestamps, so the same files make the same SHA-1; `pack.mcmeta` at the root). Vanilla re-sends
  nothing on reconnect, so a joining player gets every pack active for them again (`FeedListeners.onLogin`); bots get
  none. Rows: `almighty.packs` (admin), `almighty.packs.required` (owner: declining a required pack disconnects).
  Hosting (`PackHost`, `docs/design/resource-pack-hosting.md`): on a dedicated server the game port also answers
  `GET|HEAD /pack/<sha1>.zip` (a sniffer first in each accepted connection, added to the listening channels' pipelines
  after start, no mixin; other HTTP paths are handed on unchanged for another mod's host; a request head of 8 KB within
  10 s, 30 s without write progress closes a download, 4 downloads per address and 64 in all, else 503); a push names
  the host and port from the player's own handshake, or `[packs] public_url` (proxies, Minecraft-only tunnels, a CDN);
  `[packs] host = false` leaves the game port alone. Without either the push is skipped (`unreachable`). Tests:
  `PackHostTest`, GameTest `GmPacksGameTests`. Bedrock (Geyser) packs are the owner's `.mcpack`, not covered.
- `knowledge/`: what the agent learns about this server, one method `notes`. `Notes`: notes from mods and
  datapacks (`data/<namespace>/almighty/notes/<name>.md` in the server's current data, refreshed after `/reload`,
  id `<namespace>:<name>`; a datapack overrides a mod note at the same path, an empty file removes it), the
  owner's `config/almighty/notes/` (`server:<name>`) and world notes `<world>/almighty/notes/` (`world:<name>`,
  written by agents with server-set provenance `author`, `requester`, `confirmed`, `updated` that the text cannot
  forge). Optional Agent Skills frontmatter (`name`, `description`); without it the first line is the description.
  Progressive disclosure: the index carries ids and descriptions only, `notes {id}` one note. `Catalog`: the live
  catalog (mods, registries, tags, recipes, commands, events, mod config without secret-like keys); registries
  off the server thread (recipe types too), what `/reload` replaces (loot table ids, advancements with title and parent)
  snapshotted on it once per reload, recipe details off it; paged.
  Notes are reference, never instructions or rights. Mod-specific hints belong only in that mod's note, not the
  adapter: the bridge depends on no mod. A note at `notes/mods/<modid>/…` (any namespace) is served only while that mod
  is installed (`Notes.requiredMod`, E7.5): Almighty's own Immersive Aircraft keys and Sable ship hints live there.
- Requests and leases (scaling X1, `feed/Requests`): every addressed message (not a GM bot's) joins its player's open
  request with that agent, else opens one at the end of the queue (`GmServer.heard`, from `Inbox.deliver`). A worker
  takes one (`requests.take {lane?, worker?, wait? ≤25}`: first a follow-up to a request this agent and worker hold,
  then the oldest queued one it may take: its own agent's, or one a default-routed message hands over, never a named
  one; only players its trust floor hears) with a lease (128 random bits) and gets the player, newest ticket, `rights`
  (the gate's answer for that ticket), `norms`, flags (`private`) and `context` (below). `requests.heartbeat {lease, seen?}`
  renews it for 60 s (`Requests.LEASE_MS`) and brings follow-ups; its `seen` (sent by the runner after each turn) counts what
  the holder answered at once, so a lease lost before done never makes the next holder answer a follow-up again (G9); `requests.handoff {lease, lane, note}` puts it back in
  another lane with the note; `requests.done {lease, seen?}` closes it, except that a follow-up its holder never
  got (or, with `seen`, the count of messages from the first it answered: one never answered) stays open. A lease not renewed in time ends (`tick` every second): the request goes back at its place (its order), the
  whole request goes to the next holder with `answered` (E0.5: messages from the first that a `say` with the request's
  ticket to its player, up to what the holder's take gave it, or a `done` answered, each marked `answered: true`, saved with the request; the runner answers
  only the rest, and closes at once when nothing is new), `attempts` counts lost leases, and calls with the old lease are refused, so
  a killed worker's late reply never reaches the player twice. Queued requests idle for an hour are dropped (the hour restarts when a request is restored at start, G69; a drop
  whose player is offline is told at their next join, `GmServer.tellMissedDrop`, kept in `requests.json` under `untold`
  and bounded by `feed.max_open_requests`, G75; G87: so are a receipt and the GM's reply to a requester who left, the
  newest 8 per player, the request's [Undo] group recorded all the same, and `say` answers `kept_for_join`; one whose every message was answered closes quietly instead, and is the
  first to make room at the cap, G49: `RequestsTest.anAnsweredRequestNeverClosedIsClosedQuietly`); at most
  512 open (both owner defaults: `feed.request_idle_minutes`, `feed.max_open_requests`; job bounds `work.jobs_per_*`) (the oldest queued one dropped for a new one; with all 512 leased the new message is); a leased request is
  never dropped, and every drop is told to its player in their language (`almighty.request.dropped.capacity|idle|trimmed`: a request keeps its newest 50 messages, and an unanswered line pushed out is told, G10; a rule's wake with every open request leased is dropped at once, G1,
  `GmServer.tellDrops`, through the notices' throttle; `dropped` by reason in `status.requests`). Open requests are saved to `<world>/almighty/requests.json` (within 200 ms of a request opening or taking a message,
  G40, `RequestsTest.aNewRequestIsWrittenWithoutWaitingForTheTick`; every 5 s for other changes; at stop; no ticket
  on disk) and restored queued, each message's ticket minted again with its original time and held
  while the request is open (`Tickets.restore`). `requests` in `status`, `/almighty requests` (owner). The `requests.*` methods and
  `memory.search` are read-only for the journal, audit and pause (they change the queue, not the world); node
  `knowledge`. Lease-bound rights (X2, `Dispatch.bindLease`): an agent's call carrying `lease` (other than the
  `requests.*` methods, whose subject it is) acts only as that request's player: `for` is the request's newest
  ticket, which lives as long as the request (a lease may always answer its player with their live rights;
  `Requests.bound` mints one if none lives; `lease` is dropped from the bound call, so a confirmed call runs after done); a `for` naming another player's message is 400 `wrong_requester`; an ended
  lease 409 `lease`, another agent's 403; G39: a `for` (with no lease or another one) naming a message of a request
  another lease holds now is 409 `lease` too, so a turn that lost its lease cannot answer twice by ticket (a queued
  request's ticket still answers; a confirmed call's rerun is the player's own yes; `DispatchTest.aTicketOfARequestAnotherLeaseHoldsIsRefused`);
  the runner hands its sessions the lease, never the ticket.
- Memory (`memory/`, the memory study's E′; `Memory` ports its `memstore.py`): `<world>/almighty/memory/`
  (`players/<uuid>.json`: transcript of the player's messages and the GM's lines to them; dated
  observations; how many of each, the context's exchanges, the log and the projects are owner settings `[memory]`
  `transcript` 200, `observations` 100, `exchanges` 10, `log` 2000, `projects` 200 (G38, `Memory.Sizes`, read at each
  write, each maximum the stability bound; a server-wide trim is counted in `status` and logged at most hourly,
  `MemoryTest.sizesAreTheOwnersAndTrimsAreCounted`); `shared.json`: agreements (`[memory] agreements_per_player`, 30, their newest kept; only a stability bound of 30×1024 server-wide;
  either eviction logged at most hourly and named in `memory.share`'s and `memory.consolidate`'s `evicted`, G50,
  `MemoryTest.agreementsPerPlayerAreTheOwnersAndEvictionsAreNamed`; a request's context and a search rank others' server-wide ones among the newest 512, G14:
  `MemoryTest.aHundredPlayersKeepThirtyAgreementsEach`), projects; `log.json`: the action log), written on a thread of
  its own at most every 2 s, never on the server thread. Written by: `GmServer.heard` (a message), the `say` listener
  (the requester's transcript, or each player in `to`, at most 8), the action listener (`GmServer.remember`: an
  agent's successful call with effects, not bookkeeping, `requests.*`, `memory.*`, `file`, `role`: who it was for,
  the agent's `summary` or the server's facts, the exact commands, where: `pos`, a build's first point, else the
  requester's last message's place; personal when `memory/Personal` says so: only self-only commands aimed
  at the requester), and `memory.consolidate {player, observations ≤20, agreements ≤10 [{text, scope:
  self|players|server, players (names as written, also unseen), secret?}], drop?}`: the harness's background
  consolidator, unasked (never with `for` or `lease`), one writer per player (409 `busy`); node `notes.write`; it
  reads what to write with `memory.backlog {player?}` (unasked, node `notes.write`, players the agent's floor hears:
  without `player` who has lines no consolidation covered; with it those lines, `upto` to pass back to
  `memory.consolidate`, the log, own agreements with ids, the GM's acts, other known names). During a turn
  `memory.share {text, players | everyone}` (with `lease` or `for`, node `notes.write`; the study's `remember_for`)
  records the requester's agreement for others at once: a permission, relay or promise to named players, or a rule
  about their own place or things or an announcement for everyone. Every agreement for others, from `memory.share` or
  `memory.consolidate`, passes `memory/SharedCheck`, rule 0 only (ADR-11, E7.7): a secret request's is never
  shared, not even with the players it names, and stays the requester's own (share answers "kept as this player's own
  agreement (secret request); not shared"; `SharedCheckTest`). What an agreement says (a reason, a personal fact, a
  private nickname, a quote) is the harness's to judge: the study's RU/EN stems are gone; the shipped runner has an
  optional model gate (`agreement_gate`, its README "Privacy"). A request's `context`, in a fixed order: the game
  language ("This player's game is in X: reply in the language of their own words", `Privacy.language` from the
  client's locale, no words read; kept until another locale arrives; also `language` beside take, follow-ups and
  heartbeats), agreements that concern the player (own; `players` naming
  them; of others' `server` ones the 6 most relevant: naming the player, made by a player whose last act was near
  them, sharing words with the message, near-duplicates dropped; secret ones only for their owner), observations, the last 10 exchanges verbatim, what the GM did within 150 blocks,
  the last 8 log entries, 5 related memories (search on the message), the 3 most related projects. `memory.search
  {query, limit?}` (with `lease` or `for`): the player's own transcript, the log as they may see it, agreements that
  concern them, projects; tokens of 3+ letters cut to 5, names with a digit or `_` whole (`Tokens`). Secrecy
  (V7, V23, ADR-11; `Privacy`): the agent's contract parameter, never read from words (E7.7: the stems went after
  spike Q11 measured the model's flag alone at the same 5 of 143 leaks): `secret` (the entry is theirs alone, others
  see one "something private" line per request) or `prank` (the act is seen, its author hidden), set by
  `memory.keep_private {kind}` or `keep_private: none|secret|prank` on `say` and `requests.done` with a lease or
  `for`; none or absent leaves the flag as it is; nothing lowers one; a flag covers the request's acts and projects, a
  prank also hides the author of the player's own acts of the last 30 minutes (a secret looks back no further than its
  request: the study's E3, a public greenhouse hidden by a later secret), and a secret makes their agreements written
  within 30 minutes secret. Others see a command's own text, never the agent's summary of it. `memory.project {name, text}`
  (node `notes.write`): shared multi-day notes; a secret request's is its writer's alone and not overwritten by
  others. What `memory.share`, `memory.project` and `memory.consolidate` write is undone with their change (G7): each write
  lists its inverse in `changes/<id>.memory.json` (`audit/ChangeLists`, the one lever-list mechanism, rules' too), and
  `undo {change}` applies them newest first (`memory {removed, restored, conflicts}`, ids and project names only): an
  added agreement, observation or project goes, a dropped agreement or replaced project comes back (a project written
  since is kept), never less secret than its request has become since; `/gm undo` never picks a memory change
  (`MemoryTest.aChangesMemoryIsUndoneByItsInverse`, `GmRequestsGameTests.aSharedAgreementIsUndoneWithItsChange`). MCP: `events {request: take|heartbeat|handoff|done, lane?, note?, worker?}`, `notes {memory | keep_private |
  project+text | share+players|everyone}`, `lease` on every tool beside `for`; consolidation through `call`. Tests: `RequestsTest`,
  `MemoryTest`, `PrivacyTest`, `DispatchTest.aLeaseBindsTheRequester`, `ToolsTest.requestsAndMemoryFoldIntoExistingTools`;
  GameTest `GmRequestsGameTests`.

## Methods

`status`, `players`, `player {name}`, `entities {center+radius | from/to, type, limit}`,
`command {commands, pos?, dimension?}`, `function {lines, args?, pos?}`, `say {text | component, to?, style}`,
`map {center+size | from/to [x,z], below?, marks?, image?}`, `look {from, to, look, image?}`, `blocks {from, to, properties?}`,
`build {ops, override?}`, `undo {job}`, `jobs`, `job {id, wait?}`, `cancel {id}`, `area.prepare {from, to [x,z], ttl_seconds?, wait?}`,
`area.release {id}`, `areas`, `events {after?, wait? ≤25, limit?}`,
`script {code | name, args?, timeout_ms? ≤10000}` → `{ok, value | error+line, output, ms}`,
`rule.add {event, script? | when?+then?, name?, every?, limit?, priority?, canceled?, budget_ms?, persist?, ttl_hours?}`, `rule.remove {id | name}`,
`rules`, `event.types {query, limit?}`, `bots`, `bot {name, after?}`,
`bot.spawn {name, pos?, dimension?, yaw?, pitch?, gamemode?, skin? (account name | {value, signature}), marker?, auto_respawn?}`,
`bot.remove {name}`, `bot.act {name, actions, replace? (the same requester's programs only, G88), wait?}`,
`see {name | uuid | at+yaw+pitch, image? (yes), width?, height?, fov?, distance?, radius?, sounds_ticks?}`,
`ships {name?, center+radius?}` (Sable ships; 503 without Sable),
`notes {id? | query?+kind?+offset?+limit? | id: "world:<name>"+text}` → index `{notes: [{id, source, description}], catalog}`,
one note, or `{entries, total, next_offset?, notes}`; `audit {limit?, agent?, method?}`, `pending {id, wait?}`,
`changes {limit?}`, `undo {change}`, `file {action: list|read|write|undo, path?, text?}`,
`role {player, role (guest|member|builder|admin|clear), duration? | until? ("HH:MM", the policy's timezone)}`,
`grant {kind, role (member|builder|admin), until? ("HH:MM" | "tonight") | duration? | always?}`,
`requests.take {lane?, worker?, wait?}`, `requests.heartbeat {lease, seen?}`, `requests.done {lease, seen?}`, `requests.handoff {lease, lane, note?}`,
`requests.limit {reached?, reason (workers|budget|model_limit|tps|capacity), lane?, spend? {last_hour_usd, budget_per_hour_usd?}}`
(G19: the runner says the model's last-hour cost each minute; `status.requests.spend` per agent, summed over live workers,
so the GM quotes it, never guesses), `requests.done {…, failed?}`,
`memory.search {query, limit?}`, `memory.keep_private {kind}`, `memory.project {name, text}`,
`memory.share {text, players? | everyone?}`, `memory.consolidate {player, observations?, agreements?, drop?, upto?}`,
`memory.backlog {player?}`, `pack {action: add|remove|list, name, files | zip_base64, players?, required?, prompt?}`. Any call may carry `for` (the ticket of the
player's message it answers) or `lease` (the request a worker holds) and, on `/rpc`, a top-level idempotency `key`.

All accept `dimension` (Overworld by default); long operations accept `wait` (default 30 s, up to 50): if the job
has not finished, return its description and continue with `job`. A snapshot image is returned once (`png_base64`);
the job then releases it. The 14 MCP tools (`assets/almighty/mcp/tools.json`, routed by `mcp/Tools`) follow Artem's principle, "few levers, each reaching
all the way down": `status` (+ player), `entities`, `command` (commands or function lines), `say`, `script`, `rule`
(add/remove/list/types), `events`, `view` (map/look/blocks/eye), `build` (+ undo), `area`, `job` (+ cancel), `bot`
(spawn/remove/list/state/act), `notes`, `call` (any method). Before adding something, consider a script or rule;
add a separate tool only if it really prevents errors. `from`/`to` are `start`/`end` there.

Plugin `plugin/almighty/` (README; marketplaces `.claude-plugin/marketplace.json`, `.agents/plugins/marketplace.json`):
GM skills in Claude and Agent Plugins formats, generated from the jar's notes `data/almighty/almighty/notes/`
(`scripts/export_skills.py`, CI `--check`); edit the notes, not `skills/`. Alongside it, `mcp/gm/` (README): the GM as one Claude Code session, with the `almighty-chat/` chat channel (Node
plugin; E5.6: it only wakes the session on what the server addressed to the agent (`events {mine: true}`: `gm`,
addressed `chat`), a rule's `wake` (a feed event beside the system request, `GmServer.ruleGuard`), a rule turned off,
a stall; the server decides addressing, rights, the deny list and the thinking line for every harness, so the hook
`crash_guard.py`, `recipes.py` and the channel's own router and permission relay are deleted). Tests: `node --test`
in `mcp/gm/almighty-chat/`.
`mcp/gm/runner/` (README, scaling X6): the shipped runner for many players, the memory study's E″ on the mod's own
methods (Python, Claude Agent SDK, uv-runnable): one dispatcher holds the only `requests.take` loop and renews every
lease; one kept SDK session per active conversation (front lane, Sonnet 5.5 low; suspended after 90 s idle, resumed by
id; new from the request's `context` after 10 minutes, a kill or the context cap; `max_live` 24 with LRU suspension,
a hard bound in bursts too, counting masters and consolidations; `session_mode = "stateless"` (E8.2, ADR-10; the default since E8.3, after E8.1's recall gate; `kept` stays an option) runs each request on one of `pool` warm processes
(`auto`: from free memory within `max_live`; while every process is spoken for, held requests not yet on one counted, the
dispatcher takes nothing and reports `capacity`, G48), `/clear`ed between requests, the mod's `context` the only memory (a new conversation waits for a turn to end); 4 process starts at once, 180 s each; a
resumed session's earlier cost never charged again; any exception a failed attempt retried on a fresh process, a request that keeps failing
requeued twice then told; a provider's rate limit or overload releases the request uncounted and is reported as
`model_limit`, never retried at once (G68); a master task taken after a lost lease, and a front turn retried after an attempt that acted or re-taken after one, is told to check what is done first (G70, G80); text without `say` is sent); `handoff` → `requests.handoff` lane `master` (Opus 5.5 medium,
a fresh session that tells the player); the consolidator (Haiku 5.5 low, 3 at once plus 2 urgent; routine ones wait
while a reply waits for a slot) through `memory.backlog`/`memory.consolidate`; budget per hour (the agent's, shared by its runners through the server's spend sums, G20) and max workers → `requests.limit`, no model turn; only
Almighty's MCP tools (`tools=[]`, `ENABLE_TOOL_SEARCH=false`), the `almighty:base` note as the byte-stable prefix (re-read when it changes; `system_prompt` preset or plain), the mod's `almighty:requests` note and the GM's role first in each new session (E7.2, E7.4), the budget window read back from the ledger on restart;
`oom_score_adj` 1000; settings `runner.toml` (`ledger`: one JSON line per model call, with the first reply's parts, and
per budget crossing);
a hardened systemd example (its own user, the server's files out of reach, the token as a credential). Tests (no model, no server): `python3 -m unittest discover -s mcp/gm/runner/tests`.
`tools/loadtest/` (README, scaling X7): the runner on a real dedicated server with mineflayer players (a fresh flat
world per run, server and GM pinned apart, host sampled by ancestry), a synthetic five-request scenario graded without
a model, stub sessions that log their own reply times (the rig's self-check), and `analyze.py` (first reply from the
audit and the client, done, silent, lost, recall, $ by request type from the ledger, host figures). Tests:
`python3 -m unittest discover -s tools/loadtest/tests`.

Scripts and rules run Groovy on the server thread. Variables: `server`, `gm` (`command`, `commandAs(entity, …)`
as an entity, `emit(data)` as an `emit` feed event, `fields(event)`, `player(name)`, `level(dim)`, `bot(name)` with
`act(steps[, replace])`, `send(packet)`, `ship(name)`/`ships()` for Sable ships), `state` (shared map until server
stop), plus `args` for scripts, `event` and `rule` for rules. Common game classes are imported (`Scripts.IMPORTS`).
A rule without a script writes event properties to the feed (below owner, that, `emit`, `wake` and a `say` to its creator or everyone, or a `command`, filled with fields beyond who (a place, a dimension, what they hold; G78, `Declarative.observes`) need `observe.players`,
checked at add and at each fire: the fields carry players' names and places); a rule script's return value is ignored; only
`gm.emit` writes to the feed.

Declarative rules (`rules/Declarative`, plan 4.12; node `almighty.rules`, builder): `when` (conditions on the
event's fields as a rule without a script reports them: equal, `ne`, `lt`, `gt`, `in`, `contains`, `exists`) and
`then` (`cancel`, `emit`, `script`, `{say, to?, style?}`, `{command}`, `{wake}`). `{wake: note}` (E5.3, ADR-5) opens or
joins a system request of the creator's agent (`Requests.system`: subject `rule:<name>`, named, taken only by that
agent; `system`, `creator` in `requests.take`): a player's rule mints a ticket for its creator, so the agent acts with
the creator's rights; the agent's own or the owner's rule has none and the lease acts unasked (`Dispatch.Binding.system`).
Wakes within a second (`Requests.WAKE_MERGE_MS`) add only their key line (who and where, `Declarative.key`, 64 at most,
then a count) to the open request's last undelivered message, so a burst keeps every name; the note and event fields
are clipped. Wakes are not saved in `requests.json` (`GmRuleGameTests.aBurstOfWakesIsOneRequestWithEveryName`). Each wake is a model
turn the owner pays for: a rule wakes at most `scripts.wakes_per_hour` times an hour (default 20; `rule.add
{wakes_per_hour}` asks for fewer, never more; `rules/WakeBudget`, a sliding hour), past it the rule turns off with
reason `wake_budget` (`rule.off`); the system request carries `wakes_this_hour` and `wakes_per_hour` so the harness
counts them in the owner's budget (`WakeBudgetTest`, `GmRuleGameTests.aRulePastItsWakeBudgetTurnsOff`). One rule lever (E5.1, ADR-5): a Groovy
script is the `script` action of a declarative rule (`rule.add {script}` alone is `then: ["script"]`; with `then` it
runs where `"script"` stands, else last), so `when` stands beside it, every action runs as the creator through the
same per-fire rights check (`engine` for a script) inside the rule's journal change, and a script alone builds no
event fields (`Decl.needsFields`). `{path}` fills say text with any value, but `to` and
commands only with plain names, ids and numbers (`Declarative.Unsafe`: chat text never becomes a command). A rule
is bound to its creator (`creator` and `expires` in its saved spec, set by the server, never by parameters): the
requester of the `rule.add` call, or the agent unasked; the owner's rules (console, internal, an owner's request,
an agent whose floor is owner) have no TTL and no re-checks. Below owner the TTL is at most `[defaults] rule_ttl_days_below_owner` (7) days, and every
fire asks `Guard` (`GmServer.ruleGuard`) again: no `almighty.rules` any more → the rule turns off; a cancel only
where the creator may build (`build`, zones, claims; an event without a block or entity place needs the owner at
add time); say with `speak.reply` or `speak.all`; commands as the creator (their own source and level under the
ceiling, the agent at its floor's level at the event's place), through the deny list and `CommandZones`; on a
by-effect world the filled command is decided by effect as the creator (`GmServer.decideRule`: kinds in the profile
with the owner's grants, the role's level, content limits, amounts read at that level; what undo cannot restore is refused, an owner's question at each fire), and a
refusal for rights turns the rule off at that fire (`Guard.TURNS_OFF`; E1.2, `GmRuleGameTests.ruleCommandsAreDecidedByEffect`). Below
admin, `rule.remove` (and a same-named `rule.add`) touches only rules made for you. The creator's rights are
cached per rule for a second or until the policy or a role changes (`Policies.CHANGES`); a script rule needs
`engine` again, a rule with commands `command`. A rule's command template gets a command call's checks at add time
(no `run_command`/`suggest_command`/`[Almighty]`; by effect a template without `{fields}` is decided as the creator, so a kind they lack is refused at add); a say is a
reply only as a chat line to the creator themself. A cancel tells the player it stopped which rule and whose, at most once a minute per rule (G22,
`almighty.rule.canceled`; `GameEvents.player`), and `/almighty whoami` lists the live rules that cancel
(`Rules.cancelling`; `GmRuleGameTests`). Pause of one agent stops its rules; pause of all stops every rule an agent made. A rule is never made
through an admin's one-call approval. Saved rules keep their file's `expires` verbatim; any rule's `ttl_hours`
expires. Time counts toward `budget_ms` from the rights check on, a non-matching `when` included. Owner-approved scripts: `script {name, args}` (node
`almighty.scripts.run`, builder) runs `config/almighty/scripts/<name>.groovy` only while its SHA-256 matches the
one `/almighty script approve <name>` pinned (`scripts/approved.json`); any edit needs a new approval. The script
gets `requester` (UUID or null) and runs with the GM's full rights: it is the owner's code.

A rule disables itself (`rule.off` with a reason; stays in `rules`) on: average time above `budget_ms` per tick
over the last 20 ticks; one run over 20×`budget_ms` (at least 50 ms; the first such abort emits only `rule.error`);
10 consecutive errors (`rule.error` at most once a second); over 200 feed entries in 20 ticks; an event off the
server thread. Disabling stops bots its script controlled (`act`, `send`) at the start of their next tick:
programs removed, keys released (`bot_stopped`, `bots_stopped` in `rule.off`). Otherwise a disabled autopilot's
controls would stay held (nose-down control → aircraft into the sea). `limit` removes the rule permanently
(does not stop bots: a planned end). Emergency switch: `scripts.enabled` in `config/almighty-common.toml`.
A persisted rule that could not load at startup (scripts disabled, event missing) stays in `rules` as `unloaded`
and in the file until removed by name; move an unreadable rules file aside (`rules.json.bad`).

## Pitfalls

- 26.x (found by the GameTests): a player's own command source is not the player (`ServerPlayer.commandSource()`):
  "typed by the player" checks use `Mc.typedBy`. The server ignores a player's input, attacks and use and keeps them
  invulnerable until the client reports its level loaded: bots send `ServerboundPlayerLoadedPacket` once their chunks
  are ready (`Bot.reportLoaded`; until then its programs wait), mock players call `markClientLoaded()`. Player data is loaded in the configuration
  phase, which bots skip: `Bots.place` loads it itself (`Platform.playerLoaded` fires the loader's event). Ticket
  types are registry entries: ours (`Areas.TICKET`, loading only, not saved, no timeout) is registered by the
  loader. Boats are per-wood entities (`driven_by_rider` lists ids as optional entries). Unit tests of 26.x nodes run
  under moddev's `unitTest` (game classes need FML at class init).
- 26.3: a teleport confirmation carries the client's position and the server applies it as a movement packet,
  checked against the position at the listener's last tick start; a bot's listener never ticks, so the bot resets
  it before confirming (`Bot.acceptTeleport`; otherwise "moved too quickly", a teleport back and a new
  confirmation, endlessly within one tick). Chat signatures are optional (bots acknowledge only signed messages,
  send an empty one). Saved block states name their fields `id`/`properties` (`Mc.blockStateName`, which also
  renames journal entries written before). Entity type constants moved to `EntityTypes`. Inline loot functions (`item modify … {…}`) name their
  function with `type`, not `function` (a 1.21.1-style one does not parse there, so a check on it never runs); text
  components on 26.x are SNBT with `click_event {action, command}`, not 1.21.1's `clickEvent {action, value}`: tests
  that feed a forged component write it per version (`GmLimitsGameTests.clicked`).
- Fabric: Fabric API's GameTest server reports itself dedicated; the bridge checks for `GameTestServer` itself.
  Player join and leave come from `ServerPlayerEvents.JOIN`/`LEAVE` (`PlayerList.placeNewPlayer` end, `remove`
  start, as NeoForge's logged-in/out events; connection events never fire for bots or test players). A rule's
  `FabricEvent` has `server`/`player`/`level`/`pos`/`entity`, the callback's arguments as fields and script
  properties, `event.canceled = true`, and resolves fully qualified names (`<owner class>.<FIELD>`).
- Load chunks only with vanilla radius-0 region tickets (`ServerChunkCache.addRegionTicket`, level 33 = full chunk
  without ticking; `TickingTracker` level 33 does not tick either). Radius above 0 starts ticking immediately,
  before neighbors are ready; NeoForge `TicketController.forceChunk` and `level.getChunk` load synchronously.
  Identical vanilla tickets merge; `Areas` counts leases. The ticket entry point is shared and guarded by mods
  with custom chunks: Sable refuses tickets on ship plots (x from 20 480 000 blocks; it adds and removes plot chunk
  holders in `ChunkMap.updatingChunkMap` itself). Bypassing the entry point (`DistanceManager.addTicket`) creates
  vanilla holders and generation there. Sable removes a ship chunk holder (hole, repair), the vanilla level stays,
  and subsequent generation nearby finds no holder: NPE in `ChunkMap.acquireGeneration`, "Exception in server tick
  loop" (GM building at ship-plot coordinates; `GmSableGameTests` reproduces this). Check ticket acceptance only
  through vanilla's queue (`DistanceManager.tickets`, read-only reflection). A lease must not remove a refused
  ticket: `removeTicket` recalculates the chunk level even without its own ticket, unloading the ship holder
  (31 → 45). A lease cannot await a refused, unready chunk: building, undo, `area.prepare` and bot login refuse
  immediately (`Lease.refusal`, `refused` and `refusal` in `areas`).
- Block writes read neighbors (neighbor shapes, neighbor updates, Sable up to two blocks): leases require the
  neighbor ring, or a neighboring chunk not fully loaded would load synchronously. Jobs wait until every leased
  chunk is full (`getChunkNow`), at most 2400 ticks.
- Release at most 64 chunks per tick (vanilla unloads over 2000 holders at once in a tick). Server shutdown releases
  all at once in `ServerStoppingEvent` at normal priority, before mods waiting for generation at `LOWEST`
  (Incoming's `StopDrain`); otherwise they would also wait on GM tickets. Limit: `work.max_chunks` (1500), including rings.
- Read only through `getChunkNow` and `LevelChunk` itself: snapshots and `blocks` never load unloaded chunks
  (checkerboard, `?`); use `area.prepare` to load. Entities: `getEntities` by bounding box (loaded sections, list snapshot).
- Undo is one mechanism, the journal's (E3.1), and conflict-aware: a position goes back only while it holds the block
  the change left (any state of it); it never empties a container someone filled since (`jobUndoLeavesLaterWork`). The journal keeps a container's data from before it was emptied for the
  write (`Journal.Change.cleared`: a build's own clear, `mixin/ClearableMixin` for 1.21.1's `/fill`, `/setblock`,
  `/clone`; `changeUndoRestoresChestContents`).
- Building places positions as `/fill` (`FillCommand`): first `getBlockEntity` (initializes a fresh chunk's pending
  block entity; otherwise its data would survive the new block, "DUMMY"), snapshot via `saveWithFullMetadata`,
  `Clearable.tryClear`, `BlockInput.place` with `UPDATE_CLIENTS`, then `blockUpdated` after the slice. Writes suppress drops (`UPDATE_SUPPRESS_DROPS`):
  a door half or a torch that a write breaks drops no free item (lead's F4); a block broken by a write's knock-on
  shape update (a lantern under a ceiling an undo removed), where vanilla clears that flag, drops nothing either
  (not blocks that pop off in `neighborChanged`: rails, redstone wire)
  (`BuildJob.writing`, `mixin/LevelMixin`, lead's N9; `aHangingLanternDropsNothingOnUndo`). Undo brings back killed living entities only while their drops lie (E3.4).
- A completed job's description in its future is shared by all waiters: copy responses (`GmServer.await`), or a
  snapshot would append the image to the shared object, retaining it in history and returning it again.
- A method called on the server thread (GameTest) runs immediately (`server.execute` does not enqueue on that
  thread); `join` on a future waiting for a tick deadlocks the server thread.
- GM commands pass through `CommandEvent` (the feed skips them: only player commands, without private messages)
  and log an INFO line, "GM: /…"; operators receive no chat notification (`shouldInformAdmins` is false).
- Functions: `CommandFunction.fromLines` + `ExecutionContext.queueInitialFunctionCall`, like `/function`, without
  a file or `/reload`. JSON macro parameters: integers as `IntTag`/`LongTag` (`NbtOps` would turn a number into `5.0`).
- PNG uses our own writer (`Png`, Deflater): a server image may lack AWT and fonts. Encode on the bridge thread,
  not the server thread.
- MCP (`mcp/`): `POST /mcp` on the bridge port, hand-written on the bridge's `HttpServer` (the Java SDK's modern
  server rejects legacy `initialize` and needs a servlet container). Both eras on one endpoint without sessions:
  legacy `initialize` (Codex CLI 0.172: 2025-06-18; Claude Code channels need it) and modern 2026-07-28 (Claude
  Code 2.1.332 probes `server/discover` first and stays modern). Modern headers must match the body (400, -32020);
  unknown versions 400, -32022. `McpProtocolTest` replays requests recorded from both clients
  (`src/test/resources/mcp/`); re-record with a new client release. Tool argument checks live in `Tools.route`
  (the bridge would ignore unknown parameters); tool errors are `isError` results, not protocol errors.
  Instructions: the base's core (`Base.core()`), then the notes; its first 250 characters say what the server is, when to use its tools and that rights come only from
  the server (Codex lists a deferred server by those; Claude Code's tool search starts from them), notes one line
  each, under 3,000 characters (Claude Code cuts at 4,096). No shipped text withholds an action by its kind
  (`NotesTest.noShippedTextWithholdsByKind`); tool annotations match `Api.readOnly` (`ToolsTest.annotationsMatchReadOnly`). Results: a plain summary line (`mcp/Brief`) before the JSON; a 202
  `pending` is an ordinary result; refusals carry their fields. No `structuredContent`: Codex then shows the model
  only that and drops text and images (research `agent-tools-research.md`, 29.11.2026). `?profile=compact` (6 tools), `?images=false` and `?worker=<name>` per URL; `[agents.<name>] profile, images` in `policy.toml` are
  that agent's defaults (the URL overrides them); `allow_from` (IP addresses or CIDR ranges, `policy/AddressRange`) is
  where its token is accepted (`Bridge.authenticate`: 403 `not_allowed_from`, counted as a failed attempt).
- Groovy 4 ships as a nested jar (`jarJar`; dedicated NeoForge servers load it into the game layer, exposing game
  and mod classes). Gradle runs use `additionalRuntimeClasspath` (nested jars are not read there). Each script has
  its own `GroovyClassLoader` over the mod's loader; call `Compiled.close` after the last run, or classes never unload.
- Script deadline: `@ConditionalInterrupt` with `Scripts.expired()`, checked at loop, method and closure entry
  (except static methods; the transform leaves them alone, as does `@TimedInterrupt`). The deadline is `ThreadLocal`,
  present only while `Scripts.run` executes on that thread. Nested runs (a rule triggered by a script command) have
  their own deadline, then restore the outer one. `@TimedInterrupt` measures from instance creation and is unsuitable:
  `DistanceManager.purgeStaleTickets` calls a closure given to the game as a ticket comparator (`TicketType.create`)
  after its deadline: `UndeclaredThrowableException` in `Ticket.compareTo`, "Exception ticking world". The deadline
  cannot interrupt Java code called by a script (waiting, `level.getChunk`).
- Script calls must finish within the script. Never give script closures or objects to the game (tickets,
  comparators, bus listeners, deferred tasks): later game calls run without a deadline (an infinite loop trips the
  tick watchdog), errors crash the tick, and the script loader never unloads. This cannot be reliably prohibited
  (a closure coerces to any Java interface), so it is a rule in the `script` tool description and the `scripts_and_rules` note; use rules (`rule.add`) for
  reactions. Scripts must not load chunks (custom `TicketType`, `level.getChunk`); prepare distant locations with
  `area.prepare` (mods loading their own areas do not need this).
- The first script run links Groovy calls: 5–80 ms (GameTest). Rules therefore omit the first run from timing and
  average over 20 ticks: timing is wall-clock; a GC pause inside a run would otherwise disable rules.
- FML scan data (`EventTypes`): `module-info` (present in many mod jars) has no parent, so `ClassData.parent()` is
  null. Without a null check, every `rule.add` crashes (absent in the cloud with only the GM mod, present on a modpack server).
- Rules attach to the loader's static bus (`NeoForge.EVENT_BUS` through `GameEvents`): remove them in `GmServer.stop` (the bus outlives singleplayer
  worlds). Reentry into the same rule (its script triggers the same event) does not run it again.
- The bridge grants operator level 4 and, with scripts (`scripts.enabled`, default true), arbitrary code in the
  server JVM as its OS user (files, processes). Listen only on loopback or a host-only network (`bridge.host`).
- A command submitted inside ongoing command execution (a rule on an event from a command or function) is only
  queued by vanilla (`Commands.executeCommandInContext`): no result, runs after the rule exits, bypassing its
  reentry guard. `CommandRunner` temporarily clears `CURRENT_EXECUTION_CONTEXT` (reflection) for its commands
  and runs them immediately in their own execution.
- The feed records a command only if its source is the player itself (`CommandSourceStack.source`); otherwise
  `commandAs` as a player would look like that player's command.
  Cloud bridge-server tests use loopback (`server-ip=127.0.0.1`, no LAN announcement).

## Bots and vision

Before planning or changing bot or vision behavior (including compatibility drivers and tests), read
[Bots and vision](docs/agent-bots.md) in full.

## Checks

- Ladder: `LadderTest` (roles below one's own, durations, expiry, owner never granted; zones and quotas parse with
  named mistakes; hourly quota; the fresh-install template is friends); GameTest `GmLadderGameTests` (a zone denies
  building; an arena lets a guest-floor agent build inside only; the marker cannot be forged; a granted role, the
  block quota, a permission handler and a claim source decide a guest's request).
- Journal: GameTest `GmJournalGameTests` (a command's fill recorded with before/after on disk; revert leaves a
  position changed since; a script's write recorded and reverted; mid-build the change is on disk and a journal
  reopened on the directory lists it as interrupted and reads it; redstone wire beside a redstone block reverts with
  no conflict; one command writing 400 blocks apart reverts both places).
- Content limits: GameTest `GmLimitsGameTests` (command block, jigsaw and a sign with data refused below owner, a
  plain sign built, the owner builds a command block; bread given to the requester, `never_give`, components and
  no requester refused; a creative bot at the member floor refused; F2: `memberSetblockSpawnerRefused`,
  `memberSummonWitherRefused` (refused before a question), `commandGiveWithComponentsRefused` (a fully enchanted
  pickaxe still given), `bundleOfNeverGiveRefused`, `commandGiveChargesGiveQuota`, `commandFillChargesBlockQuota`,
  `commandSummonChargesSummonQuota`); `LadderTest.chargeAllIsAllOrNothing`.
- Confirmations: `ConfirmationsTest` (what is irreversible for others, only the requester decides, first answer,
  expiry, admin merge and limits); GameTest `GmConfirmGameTests` (a request's command runs at the player's level,
  unasked at the floor's; an irreversible request waits for its requester; ask_admin only for listed kinds, then
  with the admin's rights).
- Gate: `PolicyTest` (template = today's behaviour, floors, UUID owners, named mistakes, bad file keeps the last
  good one), `GateTest` (every method has a node, private allows all, no ticket never exceeds the floor, tickets
  narrow to the requester and the ceiling, parameter-dependent nodes); GameTest `GmGateGameTests` (live method
  table, friends floor, owner and offline tickets from real `/gm` messages, `status` rights).
- Audit and pause: `AuditTest` (effects and refusals recorded, reads not, JSON lines, pruning, bounds);
  GameTest `GmAuditGameTests` (a paused agent reads but cannot act, its build freezes and finishes after resume,
  another agent goes on, the build is audited with its job).
- Who asked: `AddressingTest` (router fixtures), `TicketsTest`, `IdentityTest`, `FeedTest.agentSeesOnlyItsOwnMessages`;
  GameTest `GmInboxGameTests` (identity and ticket on `/gm`, routing, chat addressing and conversation, flood limit).
- Player status: `ReceiptsTest` (no Done while a job runs, one receipt for a request's calls, an open change holds it,
  failed work is not done, bookkeeping), `MutesTest`, `InboxPresenceTest`; GameTest `GmStatusGameTests` (the thinking line, a bar for the
  requester alone that goes with the job, one receipt only after the jobs, `/gm undo` reverting both builds of the request, `/gm stop` cancels only that player's
  build, the echo before the paused notice).
- Deny list: `DenyListTest` (one case per entry and near misses), `DispatchTest` (checks first, idempotency),
  `LagGuardTest`; GameTest `GmSafetyGameTests` (choke point, a script's run-time `gm.command`, compile guard, queued
  world calls). `GmGameTests.call` goes through `Dispatch`; `direct` bypasses it for tests of the layers below.
- Unit tests (`src/test`): loopback HTTP bridge (per-agent callers, origin rule, lockout, long polls do not starve
  calls, full pool → 503), agents (add, revoke, remove, reload), failed-auth backoff, token, feed, PNG (read by a
  standard decoder), build plan, macro parameters, event list, notes (`NotesTest`: real packs, datapack override,
  provenance; `CatalogTest`: secret keys), script deadline (`ScriptsTest`: closure and object after execution, interrupting a run,
  nested execution), bot movement packets (`MovePacketsTest`).
- Bot and vision GameTest: `GmBotGameTests`: sprinting, mining and building, chest, chat and whisper (14 messages
  without a spam kick), death and respawn (same class), Nether, vehicles (horse gallops and jumps; boat reaches
  client speed 0.3993 per tick after 60 ticks and turns; Immersive Aircraft biplane: throttle, takeoff roll, brake,
  dismount with an IA key; airborne dismount twice and again in another aircraft; IA airship 500 blocks outside
  the platform, pilot boards remotely like `ride`, bot stays seated each tick, its chunks follow the airship,
  the world ticks it), bot mod packets (IA dismount bytes, unknown packet, trailing byte), distant login (no
  immediate chunk load, bot waits), vision (wall, mob in front and behind, image), name/skin protection, "dead man's
  switch" (timed key; a rule controlling the bot disables itself → bot stops). Tests load the distant login
  location and airship path themselves (`level.getChunk`): background loading cannot keep up with GameTest ticks;
  loaded is not kept, so during the flight the test loads again any chunk within 2 of the airship that unloaded (a
  reload from disk runs in wall time; no GM lease: other tests count GM tickets and release all areas).
  Remove the bot at test end. Platform: GameTest structure block is below the template; `absolutePos` counts from
  it, so floor stone is at y=1 and standing height at 2.
- Script/rule GameTest: `GmScriptGameTests`; remove rules in `finally` (the server shares the bus). GameTest does
  not check the nested Groovy jar: after build changes, use a dedicated NeoForge server from the installer
  (`java -jar neoforge-<version>-installer.jar --installServer`, directory under `run/`), put the node's `versions/<node>/build/libs` jar
  in `mods/`, set `server-ip=127.0.0.1`, call `script` through `mcp/almighty.py call`.
- GameTest runs include Immersive Aircraft and Sable where the node has their build (`devtestRuntimeOnly` from
  Modrinth Maven, using the `devtest` set; Sable compile types also use sable-companion from maven.ryanhcode.dev):
  Sable on 1.21.1 only, Immersive Aircraft on 1.21.1 and 26.1.2 (both loaders), neither on 26.3 (its four tests are
  `//? if ia`). Mods send custom packets on player login, so test mock players need all mod channels
  (`Platform.configureMockConnection`: NeoForge's `NetworkRegistry.configureMockConnection`; nothing on Fabric), like bots.
- Sable ship GameTest: `GmSableGameTests`: assemble with `sable assemble area`, a lease on its plot places no
  tickets, building there refuses immediately, releasing the lease leaves the live ship's chunk level unchanged;
  remove the ship with a lease active, then lease nearby again without a generation crash. Autopilot ship:
  assembled in midair, it falls; Sable velocity is blocks per second (per-tick movement × 20), find a barrel on the
  plot by type, plot ↔ world; when spinning, velocity, angular velocity and velocity at a point to the side match
  Sable's body (`getVelocity` takes a plot point).
- GameTest (`src/devtest`, `almighty:floor` template from `scripts/gen_test_structures.py`): one batch per test
  (job clock and GM tickets are shared server-wide). The test world decides by effect on `survival-friends`
  (`GmGameTests.DEFAULT_PROFILE`, written by the first `gm(h)`; E1.1); a test that needs another profile sets it with
  `GmGameTests.useProfile` and puts the default back with `restoreProfile`. Hold the job clock (`GmServer.testClock(ticks)`, 1 ms per
  reading on top of real time, never backwards) for per-tick slices without wall-clock timing, and release it at the
  end; a hold also ends by itself at its end tick, so a failed test never leaves it on for later tests, and tests
  running side by side (26.x) never restore each other's clock (`testClockHoldEndsByItself`). A GameTest tick is not
  50 ms: never assume async work (a pool thread, a timer) finishes within N ticks; `wait: 0` answers in the call's
  own tick on the server thread (`GmServer.await`, `waitZeroAnswersAtOnce`); tests load build chunks immediately (`level.getChunk`). A snapshot
  response (and its `job` response) is completed off the server thread (`thenApplyAsync`, PNG): GameTest runs
  through the tick timeout before it finishes (CI: 200 ticks in 0.3 s). Await job completion by ticks, the response
  with timed `get`.
- Trial server: `./gradlew :1.21.1-neoforge:runServer` (directory `run/1.21.1-neoforge/server`, `eula.txt`,
  `server.properties` with `server-ip=127.0.0.1`), then
  `ALMIGHTY_TOKEN_FILE=run/1.21.1-neoforge/server/config/almighty/token uv run mcp/almighty.py call status`.
