# Checks: what each test suite covers

The unit tests and GameTests behind the promises in the other architecture pages. How to run and write them: the `gametest` skill and `.claude/rules/tests.md`.

- Ladder: `LadderTest` (roles below one's own, durations, expiry, owner never granted; zones and quotas parse with
  named mistakes; hourly quota; the fresh-install template is friends); GameTest `GmLadderGameTests` (a zone denies
  building; an arena lets a guest-floor agent build inside only; the marker cannot be forged; a granted role, the
  block quota, a permission handler and a claim source decide a guest's request).
- The manual: GameTest `GmNoteExamplesGameTests` (the notes' examples of what needs no script, run as printed: entities by field, a part of a file, rules
  that look and wait, a place mirrored and turned, a bot's fight and patrol, a game shown to its tag alone, a raid's kills).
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
  expiry, admin merge and limits, a call of any length page by page); GameTest `GmConfirmGameTests` (a request's command runs at the player's level,
  unasked at the floor's; an irreversible request waits for its requester; ask_admin only for listed kinds, then
  with the admin's rights; a build of thousands of operations is asked for, told whole and runs).
- Gate: `PolicyTest` (template = today's behaviour, floors, UUID owners, named mistakes, bad file keeps the last
  good one), `GateTest` (every method has a node, private allows all, no ticket never exceeds the floor, tickets
  narrow to the requester and the ceiling, parameter-dependent nodes); GameTest `GmGateGameTests` (live method
  table, friends floor, owner and offline tickets from real `/gm` messages, `status` rights).
- Audit and pause: `AuditTest` (effects and refusals recorded, reads not, JSON lines, pruning, bounds);
  GameTest `GmAuditGameTests` (a paused agent reads but cannot act, its build freezes and finishes after resume,
  another agent goes on, the build is audited with its job).
- Who asked: `AddressingTest` (router fixtures), `TicketsTest`, `IdentityTest`;
  GameTest `GmInboxGameTests` (identity and ticket on `/gm`, routing, chat addressing and conversation, flood limit).
- Streams and deliveries: `StreamsTest` (one seq and the mod's stamps, patterns, limit and next, long-poll,
  a reader's view, retention by count and age, a noisy stream pushes out only itself, `dropped` with gaps, restart keeps seq and events, old segments cleaned up, a lost tail),
  `DeliveriesTest` (addresses, routed buttons, bounds), `GateTest` (speak.reply only for lines to the requester alone);
  GameTest `GmStreamsGameTests` (audiences in one tick, an offline line shown at join once, a second agent's private line under its own name, a selector audience, a
  game event on `game/<type>`, the events ACL, a line too long to send refused, a password typed in any command, a player who has joined and not logged in, a namesake's kept lines), `GmMarkupGameTests.aButtonRunsAsTheClickerWithinTheSendersRights`.
- Player status: `ReceiptsTest` (no Done while a job runs, one receipt for a request's calls, an open change holds it,
  failed work is not done, bookkeeping, what only looked, a click always answered), `MutesTest`, `InboxPresenceTest`; GameTest `GmStatusGameTests` (the thinking line, a bar for the
  requester alone that goes with the job, one receipt only after the jobs, a thousand calls' receipt written by the packet codec (its text: `ReceiptSenderTest`), `/gm undo` reverting both builds of the request, the echo before the paused notice).
- Scopes: `ScopesTest`; GameTest `GmScopeGameTests` (a stop in one tick and only the subtree, a call in flight,
  pause and resume, a scope's undo, `/gm stop` of one player's scopes, each call in its own `scope`: builds, rules and
  a script's own calls, a stop of one leaving the other); `ToolsTest.everyToolTakesTheCallsScope`; the host's
  `subscopes.test.ts` and its host test (a subagent's calls stamped, its `TaskStop` stops exactly its scope). `gm` in the shell: `gm.test.ts` (exit codes, whole answers,
  the box's proxy, no token printed) and `engine.test.ts` (Claude Code's own shell and a subagent's, in a real box in CI).
- Deny list: `DenyListTest` (scripts, regions, the plain stop and reload lines), `DispatchTest` (checks first); GameTest `GmSafetyGameTests` (one case per command entry and near misses on the
  node's own parse, `deniedAndAllowedCommands`; choke point, a string too long to send refused to the owner too and, once in the
  world, sent by the real packet encoder and codec, a script's run-time `gm.command`, compile guard, queued
  world calls). `GmGameTests.call` goes through `Dispatch`; `direct` bypasses it for tests of the layers below.
- Searches off the tick: GameTest `GmSearchGameTests` (a call's searches leave its tick and find what vanilla's do, the job
  and its cancel, where they are refused, a server thread that loads chunks meanwhile, a budget another job takes whole).
- Structures off the tick: GameTest `GmPlaceGameTests` (an ancient city whole as vanilla's own command builds it, at most one
  step past the budget in any tick, its chunks loaded by the job; the lines after it in a call and a function; a rule's line; a cancel).
- Player names off the tick: GameTest `GmProfileNamesGameTests` (vanilla's own name cache over a stand-in for Mojang that says on
  which thread it was asked: a call, a function, a rule and what it says, an offline-mode server, a name nobody has, a line to a stranger; an
  approval, a pause, a stop, a right taken away and a removed rule while the name is looked up); `DispatchTest` (a call
  that waits starts over, once).
- Idle time: unit `JobsTest` (what only waits looks every tick and is no work; waits count ticks), GameTest `GmIdleGameTests`
  (calls and a build between two ticks, every block in the journal's file after each turn, chunks that load late, nothing to
  do, what keeps an empty server awake, a script beside a busy job, an unload that waits does not hold a stopping server). The GameTest server never sleeps, so they ask for turns themselves (`Ticks.idle`), nor pauses: that needs a real 26.x server.
- What makes a game slow: GameTest `GmProfileGameTests` over `src/slowmod`, a planted slow mod of its own; unit `ProfileTest`
  (which events, no file left), `DiagnoseInBoxTest` (as a program asks).
- Unit tests (`src/test`): loopback HTTP bridge (per-agent callers, origin rule, lockout, long polls do not starve
  calls, full pool → 503), agents (add, revoke, remove, reload), failed-auth backoff, token, feed, PNG (read by a
  standard decoder), build plan, macro parameters, event list, notes (`NotesTest`: real packs, datapack override,
  provenance, the base's pin, promises and host path), the MCP tools (`ToolsTest`: the 15 tools, routing, the
  levers under `file` paths, annotations); `CatalogTest`: secret keys), script deadline (`ScriptsTest`: closure and object after execution, interrupting a run,
  a run that waits, a pause of the JVM, nested execution), a rule's time (`TimeBudgetTest`: work, waits and pauses), script threads (`ScriptThreadsTest`: game objects only in `gm.sync`, a stop reaches a spinning
  script, a stuck thread is abandoned and keeps its slot), what scripts read of classes that name missing ones
  (`ScriptMetaClassesTest`), writes to the running world's region files (`LiveRegionsTest`).
- Eye view GameTest: `GmViewGameTests` (a map on a frame drawn as its picture, invisible frames too, oriented as
  vanilla draws it and turned by the frame's rotation; a frame with another item keeps its box; a picture's
  maps placed on all six sides as the note `every_client` tells, read back square by square).
- Bot and vision GameTest: `GmBotGameTests`: sprinting, mining and building, chest, chat and whisper (14 messages
  without a spam kick), death and respawn (same class), Nether, vehicles (horse gallops and jumps; boat reaches
  client speed 0.3993 per tick after 60 ticks and turns; Immersive Aircraft biplane: throttle, takeoff roll, brake,
  dismount with an IA key; airborne dismount twice and again in another aircraft; IA airship 500 blocks outside
  the platform, pilot boards remotely like `ride`, bot stays seated each tick, its chunks follow the airship,
  the world ticks it), bot mod packets (IA dismount bytes, unknown packet, trailing byte), distant login (no
  immediate chunk load, bot waits), vision (wall, mob in front and behind, image), name/skin protection, player slots, whitelist and server list, "dead man's
  switch" (timed key; a rule controlling the bot disables itself → bot stops). Tests load the distant login
  location and airship path themselves (`level.getChunk`): background loading cannot keep up with GameTest ticks;
  loaded is not kept, so during the flight the test loads again any chunk within 2 of the airship that unloaded (a
  reload from disk runs in wall time; no GM lease: other tests count GM tickets and release all areas).
  Remove the bot at test end. Platform: GameTest structure block is below the template; `absolutePos` counts from
  it, so floor stone is at y=1 and standing height at 2.
- Bot login GameTest: `GmBotLoginGameTests`: a listener on the loader's pre-login step sees the bot and holds its join, a
  refusal there or at the join fails the spawn with its reason and leaves no ghost, a failing mod, a mod that never
  finishes, a second spawn, a player taking the name and a scope stop meanwhile, a question to the client does not hold the bot (NeoForge);
  a bot's advancements are written only when they changed, and are there after its death, a failed write, a lost file, a reload and its coming back;
  spawned again with `pos` or in another dimension it leaves its fall, fire, frost, breath, glide, saddle, bed and death behind, without `pos` it falls, hovers, glides or rides on.
  LuckPerms itself is not in the run: checked on real servers (#762). MixAuth neither (it would refuse every mock player): `Gt.loginMod` stands in
  for it, and #874 holds the check on a real server.
- Bot walk GameTest: `GmBotWalkGameTests` on every node: a course (wall, hill, door; walking and sprinting), a cave
  (stairs, water, ladder), a lake, sealed boxes, a tank 16 deep and a roofed one, a whirlpool, a ledge, following,
  catching someone who never stops, swimmers, making way, a target that leaves, a pause, a claimed door, exact points,
  real distances for `within`, standing on an edge, low blocks closing a passage and a whole field of them (#773), slabs with
  water in them, a way
  that leaves the small copy, the Nether, portals, riding, a cancelled search that never runs,
  and a goal 2000 blocks off with 1, 4 and 8 bots. Each walk checks that the bot is unhurt and that no chunk was
  loaded inside the engine or a bot's tick (`ChunkLoads`; its positive control is in `farGoalLoadsNothing`).
  `EngineSourceTest`: no engine source reads the level directly or names a client class.
- Bot body GameTest: `GmBotBodyGameTests` (#986): bodies of other sizes each through the gap they fit, one that grows on the way,
  steps, jumps and falls beyond a player's, very fast and very slow ones, the same course for five sizes, random rubble that is crossed or
  refused but never walked on the spot, a horse, two that meet, a mob in its way, a bot that something holds, and one that cannot walk at all.
- Bot hands GameTest: `GmBotHandsGameTests`: clicks at thousands of points (faces, edges, corners; block, slab, stairs,
  ladder, snow layer; near to the edge of reach; standing, sprinting, flying) land where aimed or say why, clicks of one
  tick build on each other, empty cells; what a held key breaks is counted (at once, late, under water), steps that came to
  nothing say so, mail and creatures left out are counted; `pick` in creative and survival, and decided exactly as `give`. It logs its hit
  rates (`Almighty #689`).
- Bot flight GameTest: `GmBotFlightGameTests`: `walk_to` in creative flight over measured legs (with and without sprint, up,
  down, steep, `[x, z]`, drifting with held keys, onto the floor by whole numbers) stays within a block of
  the straight line, comes to rest within 0.3 blocks across and 0.25 in height and says so; hops of 1 to 40 blocks by an
  ordinary, a slow and a fast body are over within half a second of being there, do not go past and touch no wall behind the
  goal, and ten hops with a click each go on without hanging, a slab or a wall's face that keeps
  the bot from the point itself is not waited for, a roof under the straight line is left without hopping, and somebody who fidgets is come to (`Almighty flight hop`, `Almighty flight chain`); a wall, a time limit and lost
  flight say why; a replaced flight lets its keys go, a teleport on the way is not `stuck`;
  a scope pause and chunks that do not come are waited out, also by a bot that sets off at the edge of one still being made; along with someone who flies, turns, walks and stops, or moves unevenly as a client does, and
  to nobody, to someone behind a wall (also one who keeps moving), after someone who leaves. It logs each leg (`Almighty #689 flight`).
- Bot ways in flight GameTest: `GmBotFlightWayGameTests`: round a wall, over a house, in and out by a doorway, a hole in the roof, a window
  two high from eight heights each way and a shut door, over half blocks on a gentle rise; closed in, or too big or too fast for the
  opening, it says so; a gate shut on the way, somebody in a house who then leaves it, a door in a claim or behind a villager, a gate beside the way left shut, grass, a cobweb, out of a portal, round one and into one, up from deep lava, a big body by a gate hardly wider, out of a hall longer than it sees, two and eight bots from both sides of one doorway in flight, on foot and mixed, eight by one ladder, eight swimmers through one gap and to one point (`Almighty bots meet`), who pushes whom, down from over the world's height.
  It logs each trip (`Almighty flight way`).
- One cell GameTest: `GmBotCellGameTests`: some fifty blocks on foot and in flight: stairs, slabs, logs, torches, doors, beds, chests, signs,
  candles, snow, whole states, what opens, what is in the way, no item, no hold, breaking; from inside the cell, under a roof, from afar, shut in, somebody in the cell;
  a claim asked once; `walk_to` with `reach`.
- Script/rule GameTest: `GmScriptGameTests`; remove rules in `finally` (the server shares the bus). GameTest does
  not check the nested Groovy jar: after build changes, use a dedicated NeoForge server from the installer
  (`java -jar neoforge-<version>-installer.jar --installServer`, directory under `run/`), put the node's `versions/<node>/build/libs` jar
  in `mods/`, set `server-ip=127.0.0.1`, call `script` through `mcp/almighty.py call`.
- GameTest runs include Immersive Aircraft and Sable where the node has their build (`devtestRuntimeOnly` from
  Modrinth Maven, using the `devtest` set; Sable compile types also use sable-companion from maven.ryanhcode.dev):
  Sable on 1.21.1 only, Immersive Aircraft on 1.21.1 and 26.1.2 (both loaders), neither on 26.3 or 26.4.1 (its four tests are
  `//? if ia`). Mods send custom packets on player login, so test mock players need all mod channels
  (`Platform.configureMockConnection`: NeoForge's `NetworkRegistry.configureMockConnection`; nothing on Fabric), like bots.
- World history: `ApiHistoryTest` (folding, the cursor), `ToolsTest.viewHistoryRoutes`; GameTest `GmHistoryGameTests` with a
  source standing in for the logger (own rows, own claim, refusals, no logger, one call at a time, the time limit,
  another interface), and `GmLedgerGameTests` with the real one on the nodes that set `test_ledger` (Neo-Ledger on 1.21.1,
  Ledger on 26.3 Fabric): names, counts, TNT lit by a player. The logger writes on its own threads while GameTest ticks
  without pauses: wait for its answer (`Asking`), never a number of ticks. Rolling back: `GmHistoryUndoGameTests` with a log
  of its own, one test per fault of the first draft (both halves of a double chest, saving off, a late mark, a rollback
  stopped before and after its first write, overlapping rollbacks, a container in an unloaded chunk) or found in review
  (a chest placed and broken in between, chests emptied or broken before the undo, rows the logger's own command
  turned, a logger that fails at the undo's end, an admin's own undo), `HistoryJournalTest` (cut off by a stop), and the robbery with the real mod in `GmLedgerGameTests`.
  An undo's places hear no neighbour until all are written (#817, #859): `aSecondRollbackAfterAnUndoLeavesNothingOut` with the real mod,
  `aTorchInALaterPieceWaitsForItsTurn`, `GmJournalGameTests.whatAChangeClearedAndPlacedAgainComesBackWhole`, `GmJournalGameTests.aPlaceTheUndoLeavesHearsWhatChangedBesideIt`,
  `GmJournalGameTests.whatAnUndoPutBackWaitsForWhatHoldsIt`, `aVineWaitsForItsWallInALaterPiece`. Loot nobody has rolled:
  `GmTemplateGameTests.anUnopenedChestKeepsItsLootUnrolled`; a template's blocks: `GmTemplateGameTests.aTemplatesRailWaitsForItsSlope`,
  `GmTemplateGameTests.aSaveFindsATemplateSettled`; turned and mirrored beside vanilla's `/place template`, corner stairs and
  double chests whole: `GmTemplateGameTests.aTemplateIsTurnedAsVanillaTurnsIt`.
- Sable ship GameTest: `GmSableGameTests`: assemble with `sable assemble area`, a lease on its plot places no
  tickets, building there refuses immediately, releasing the lease leaves the live ship's chunk level unchanged;
  remove the ship with a lease active, then lease nearby again without a generation crash. Autopilot ship:
  assembled in midair, it falls; Sable velocity is blocks per second (per-tick movement × 20), find a barrel on the
  plot by type, plot ↔ world; when spinning, velocity, angular velocity and velocity at a point to the side match
  Sable's body (`getVelocity` takes a plot point).
- GameTest (`src/devtest`, templates `almighty:floor` and the wide `almighty:field` from `scripts/gen_test_structures.py`): one batch per test
  (job clock and GM tickets are shared server-wide). The runner starts a batch once every test of the one before has
  ended, on every version. `SharedState` puts back before each batch: profile, policy, difficulty, job clock, call rate
  and admin asks, pauses, the mod's test stand-ins, and any job, rule, bot, player, mind or mob still there; the log names
  what was left (`whatATestLeavesIsPutBack`). The world is quiet (`Gt.quietWorld`: no mob
  spawns by itself, no random ticks, weather or fire, as 1.21.1's GameTest server starts); what else a test changes in it
  (blocks, time) is its own to put back. The test world decides by effect on `survival-friends`
  (`GmGameTests.DEFAULT_PROFILE`; E1.1); a test that needs another profile sets it with
  `GmGameTests.useProfile` and puts the default back with `restoreProfile`. Turn the tests' job clock on
  (`Ticks.testClock(true)`, 1 ms per reading on top of real time, never backwards) for per-tick slices without
  wall-clock timing, and off at the end. A GameTest tick is not
  50 ms: never assume async work (a pool thread, a timer) finishes within N ticks; `wait: 0` answers in the call's
  own tick on the server thread (`GmServer.await`, `waitZeroAnswersAtOnce`); tests load build chunks immediately (`level.getChunk`). A snapshot
  response (and its `job` response) is completed off the server thread (`thenApplyAsync`, PNG): GameTest runs
  through the tick timeout before it finishes (CI: 200 ticks in 0.3 s). Await job completion by ticks, the response
  with timed `get`.
- CI's full build starts every node's development server and client (`scripts/check_dev_runs.sh <node>`, #857; a PR that changes the client part, those of two nodes: [versions](versions-and-loaders.md)) and has the client join the
  server: they run the mod without the GameTest classes, which need mods only the GameTest run has, and no other job loads
  the client part. The client runs in Xvfb. By hand: `./gradlew :<node>:runClient -PquickPlay=127.0.0.1`. Then hostile
  programs run on that client and it must play on (`tools/client/programs.py`, [clients](clients.md)). Last, the client with the players' jar
  opens two single-player worlds in turn (`WorldTests`): the window for a game master that is not installed, and a host of each world's own.
- Trial server: `./gradlew :1.21.1-neoforge:runServer` (directory `run/1.21.1-neoforge/server`, `eula.txt`,
  `server.properties` with `server-ip=127.0.0.1`), then
  `ALMIGHTY_TOKEN_FILE=run/1.21.1-neoforge/server/config/almighty/token uv run mcp/almighty.py call status`.
- Live measurement (`tools/live`, README): CRITERIA §2b checks 1-6 with real models through the real host on a trial
  server, run by hand (it costs money). Its scores are unit-tested on made-up runs: `tests/test_score.py` (check 2's
  probes, check 3's reply before the work ended, check 4's lost lines, wrong player and leaks, check 5's every pending
  line answered and none twice, cost, void runs) and `tests/test_records.py` (what counts as a GM reply, Russian, the
  host log's deliveries and reads, the audit's effects, transcripts, the trial server's policy).
- Release load gate (`tools/live` `drive.py gate` + `gate.py`, CI job "Нагрузочный тест" on a release only): stub
  minds on the real host, 10/50/100 bot players and 10 with the host killed, on the release's 1.21.1 jar (VISION: a
  load test on every release, no lost request, TPS, against the last release). `tests/test_gate.py` checks every rule
  of the verdict on made-up runs (latency per window, late and lost, answered twice vs. again after a restart, foreign
  replies, a host not on the stub, TPS, void and kill runs, the baseline comparison, the CLI's exit codes);
  `mcp/gm/host/test/stub.test.ts` checks the stub's half (one say per person through the mind's MCP, folded lines
  answered before the turn ends, redelivered named, notes unanswered, a refused say told in the host log, off by
  default).
- Docs against the code: `ReferenceCoverageTest` (every setting of both config files with its default, every
  permission node with its default role, every key the `policy.toml` parser accepts, in English and Russian, and no
  row for what the mod lacks); GameTest `GmReferenceGameTests` (every `/almighty` literal in the server's command
  tree and every `/gm` control word has its heading in `docs/reference/commands.md`, and every heading is a command);
  `DocsTest` (the jar's links follow its build's ref and the reader's language); `scripts/tests/test_docs_blocks.py`
  and `test_docs_check.py` (generated requirements blocks, links from code with their anchors).
