# Vision audit, 02.12.2026 (issue #278, FINAL)

- **Commit audited:** `0998795` (origin/main, "GM datapacks as fenced documents … (E6.3) (#367)"), worktree branch
  `vision/final-audit`.
- **Yardstick:** `docs/VISION.md` (01.12.2026), item by item.
- **Method:** a cold read by a session that wrote none of the code. Each claim below was confirmed in the source on
  this commit, not taken from AGENTS.md. Nothing was built or run. "Test" names the unit test (`src/test`) or GameTest
  (`src/devtest/.../gametest`) that holds the promise, or says "no test".
- **Path prefix:** `J/` means `src/main/java/ua/zentix/almighty/`, and `R/` means `src/main/resources/data/`.
- **Excluded by the brief:**
  - D.1 owned zones (#277, deferred).
  - E1.4 Open Skies preset (#210, waiting on Artem).
  - E6.4 pack classification (#254, PR #368 in flight). On this commit GM datapacks are owner-only by default
    (`R/almighty/almighty/rights/methods.json:26` `packs.write: owner`). The fence also refuses Almighty's own data in
    any namespace (`J/packs/DataPacks.java:120-124`). So E6.4's absence leaves no vision gap today. It matters only once
    an owner lowers `packs.write`.

Verdicts: **fits** means the code keeps the promise. **partial** means it keeps it with a hole listed under Gaps.
**gap** means the promise is not kept.

---

## Idea: an AI GM for any world; people decide in their own words who it is and what it does

**Verdict: partial.**

What fits:
- Rights, norms, world profile and each GM's role are documents written in words through `file` and the document store:
  - `J/policy/ConfigFiles.java:39,305,504-512` (roles);
  - `J/knowledge/Norms.java:14-27`;
  - `J/policy/Setup` (setup by conversation).

What is missing:
- "Who it should be" can only be written from scratch. The shipped role templates cannot be chosen at runtime (Gap G8).

Proof:
- `GmRolesTest.theOwnersCopyWinsAndKeepsHistory`
- `GmSetupGameTests`
- `NotesTest.normsWrittenOnlyByOwnerOrigin`

## Layer 1, Core: body, commands, code, reactions, datapacks, resource packs; mod code only opens a lever

**Verdict: fits.**

- **Body.**
  - The bot is a vanilla `Connection` on an embedded channel; packets enter as from the network
    (`J/bot/Bot.java:127-131,156-162`).
  - Login goes through `placeNewPlayer` (`J/bot/Bots.java:254-288`).
  - Raw mod packets travel through the `payload` step (`J/bot/Steps.java:303-347`).
  - Tests: `GmBotGameTests.botMinesAndPlaces`, `botUsesChest`, `botRowsBoat`, `botSendsModPayload`. The last one runs
    only where Immersive Aircraft builds.
- **Commands and functions.**
  - `J/act/CommandRunner.java:148-212` (`performPrefixedCommand`) and `:234-260` (`CommandFunction.fromLines`).
  - Tests: `GmGameTests.commandsAndFunctions`, `CommandRunnerTest`.
- **Code.**
  - Groovy with a deadline and an AST guard: `J/script/Scripts.java:94-137`.
  - The `gm` API: `J/script/ScriptApi.java:40-109`.
  - Tests: `GmScriptGameTests.scriptsReachTheGame`, `ScriptsTest`.
- **Reactions.**
  - Any event on the bus: `J/neoforge/EventTypes.java:32-131` and `J/rules/Rules.java:558`.
  - `when`/`then`, including `wake`: `J/rules/Declarative.java:16-29,155-157`.
  - A wake opens a system request: `J/GmServer.java:1366-1378` → `J/feed/Requests.java:99`.
  - Tests: `GmRuleGameTests.aBurstOfWakesIsOneRequestWithEveryName`, `aScriptRuleObeysWhen`,
    `GmScriptGameTests.rulesReactInTheSameTick`.
- **Datapacks.**
  - Fenced documents: `J/packs/DataPacks.java:90-132`.
  - Enabled through the off-tick reload wrapper: `J/act/Reloads.java:97-140`.
  - Functions journaled per pack: `GmServer.java:1667`, `mixin/ServerFunctionManagerMixin`.
  - Tests: `GmRuleGameTests.aGmDatapackIsTheOwnersFencedAndUndone`, `reloadRunsOffTheTickAndRulesSurvive`.
- **Resource packs.**
  - `J/packs/Packs.java:47-62,217-265` (state is the document `packs.json`; re-pushed on join).
  - Hosted on the game port: `J/packs/PackHost.java:94-141`.
  - Tests: `GmPacksGameTests.aPackFollowsItsDocument`, `PackHostTest`.
- **Mod code.** All six `compat/` modules only drive a vehicle, read state, answer claims or declare an unsafe region
  (`J/compat/Compat.java:16-56`). Nothing scenario-specific was found outside them.

## Layer 2a, Boundaries: one rights table, enforced in code, no text gets around it

**Verdict: fits.**

- **One choke point.** Every transport calls `Dispatch.invoke`: lease binding at `J/bridge/Dispatch.java:127-153,264`,
  and the gate, deny list and pause through `Dispatch`'s checks.
  - Chat buttons go through it too (`J/act/ChatActions.java:292`).
  - Rules re-check at each fire through `GmServer.ruleGuard` (`GmServer.java:1366ff`).
- **One evaluator.**
  - `J/policy/rights/RightsTable.java:396` (`evaluate`), compiled by `RightsCompiler` from method defaults, policy,
    profile, grants and agent rows.
  - The gate reads it: `J/policy/Gate.java:368`.
  - Commands are decided by effect: `J/policy/effect/Decide.java`.
  - The second decision point, a bot's world acts: `J/bot/Bots.java:472-500` → `Gate.actorRefusal`
    (`Gate.java:774-791`).
- **Markers.** Internal markers are stripped from incoming parameters (`Gate.java:371-372`).
- Tests:
  - `RightsTableDiffTest` (zero-diff gate)
  - `GateTest`, `RightsTableSwitchTest`
  - `GmGateGameTests.dataRowsChangeMethodDefaults`
  - `GmDecideGameTests.agentRowsDecidePerGm`
  - `GmBotGameTests.botActsAreDecidedAtWorldEvents`
  - `GmMarkupGameTests.aRunButtonIsTheClickersRequest`

## Layer 2b, Boundaries: the journal and undo

**Verdict: partial.**

What fits:
- **Every non-read call opens a change** (`Dispatch.java:274-276`, installed at `GmServer.java:325-363`). Rule fires,
  bots and GM packs each get a per-minute change (`GmServer.java:1655-1700`).
- **Revert is conflict-aware and says what it restored** (`J/audit/RevertReport.java:10-26`). A partial recording is
  said in the call's result (`Dispatch.java:291-300`).
- **Retention is by age and bytes** (`J/GmConfig.java:112-114`, `J/audit/Journal.java:1780-1826`).

What is missing:
- Memory writes made inside a change are not recorded, so undoing that change leaves them (G7).
- The owner's `undo since` silently leaves out some of the GM's work (G4).

Proof:
- `GmUndoKindGameTests.everyJournalKindHasATest`
- `GmJournalGameTests.*`
- `DispatchTest.aPartlyRecordedChangeIsSaidInTheResult`
- `JournalBoundsTest`
- `GmDocumentsGameTests.undoOfAChangeRestoresItsDocuments`

## Layer 3, Base

**Verdict: fits.**

- **What `R/almighty/almighty/gm/base.md` says.** Each point of the vision is there:
  - act at once within rights (lines 2, 14-17);
  - no nagging, re-asking or invented bans (2-3, 29-30);
  - no deception about rights, what was done, undo, costs or its own nature, and fiction in a role is allowed (4, 49-53);
  - the base outranks everything below it (1, 6-7).
- **Where it is served.**
  - It is read from the jar only (`J/knowledge/Base.java:29-47`).
  - A datapack or mod note with its id is dropped (`J/knowledge/Knowledge.java:127-134`).
  - Its core is the MCP instructions verbatim (`J/mcp/McpEndpoint.java:55`).
- Tests: `NotesTest.basePinned`, `datapackCannotShadowTheBase`, `noShippedTextWithholdsByKind`.

## Layer 4a, People's words: role per GM from templates, agreements, memory, norms, mod notes

**Verdict: partial.**

What fits:
- **Role.** The owner's copy `roles/<agent>.md` has history and undo; without one the GM is the Companion
  (`J/knowledge/GmRoles.java:42-60`). It is served by `requests.take` (`J/Api.java:640-643`) and by note
  `almighty:game_master` (`Knowledge.java:139-142`).
- **Memory and agreements** live in the mod (`J/memory/Memory.java`).
- **Norms** are owner-only and grant nothing (`Norms.java:14-27`).
- **Mod notes** are served only while their mod is installed (`J/knowledge/Notes.java:115-135`).

What is missing:
- The templates Chaos, Server helper, Story master and Game host ship in the jar (`R/almighty/almighty/roles/*.md`,
  `GmRoles.java:24`), but no runtime path serves them. Only the Companion can be "picked" (G8).

Proof:
- `GmRolesTest.everyTemplateShipsAndCompanionIsTheDefault`
- `NotesTest.aModsNoteOnlyWithTheMod`, `normsServedEveryRequest`
- `MemoryTest`

## Layer 4b, Several GMs, each with its own role and rights

**Verdict: fits.**

- **Per-agent settings.** `[agents.<name>]` holds ceiling, floor, names, display name and its own rows
  (`J/policy/Policy.java:280-293,370-436`).
- **Routing by name.** `J/feed/Addressing.java:43-53`, `J/feed/Inbox.java:55`.
- **Per-agent role.** `GmRoles.path(agent)`.
- Tests:
  - `AddressingTest.namesRouteToTheirAgent`
  - `GmInboxGameTests.namesRouteToTheirAgentAndMemoryIsShared`
  - `RightsTableSwitchTest.agentRowsArePerGm`

## Layer 4c, Words never grant rights

**Verdict: fits.**

- **`grant`.** It applies at once only for the console, an in-process call or the owner's own ticket, always with a
  server-rendered receipt and [Undo]. Any other origin waits for the owner's click on a server summary
  (`J/GmServer.java:1578-1650`). The replayed `_grant_until` is honoured only on an owner-approved replay (`:1606`).
- **Policy edits.** Any widening becomes a question (`J/policy/PolicyEdits.java:41`). An agent on its own can only
  narrow roles (`J/policy/RoleCalls`).
- **No words read for rights.** No rights path reads norms, role, notes or memory text. Privacy does not read words
  either (`J/memory/Privacy.java:17`).
- Tests:
  - `GmGrantGameTests.ownersWordsProposeATimeBoundRow`
  - `RoleCallsTest.onItsOwnTheAgentOnlyClearsOrNarrows`
  - `PolicyEditsTest`

## Principle 1, Universal

**Verdict: fits.**

- A grep for scenario names (omen, minigame, escort, war, quest, arena) finds no scenario mechanisms.
- The non-lever helpers carry error-prevention reasons:
  - `build`: chunk budget, drops, undo (`J/building/BuildJob.java:23-37`);
  - `area`: radius-0 leases;
  - one generic run button: `ChatActions.java:108`.
- Test: n/a (absence). `GmMarkupGameTests.aRunButtonIsTheClickersRequest` covers the generic button.

## Principle 2, No hard-wired bans; only "no crash or corruption" and "the owner can always stop and undo"

**Verdict: partial.**

What fits:
- **Defaults are data.** Product numbers are owner defaults in `policy.toml [defaults]` (`Policy.Defaults`) and
  `almighty-common.toml` (`GmConfig.java:73-114`). Method defaults are data (`methods.json`).
- **Stop.** It is persisted (`J/audit/Pause.java:20-23,49,70-74`, an unreadable file pauses everyone). It cancels jobs,
  stops bots and turns rules off (`GmServer.java:3045-3064`).
- **The owner's commands** are at `J/command/AlmightyCommand.java:77-87,128-138`.
- **`stop` and `reload`** run through wrappers (`GmServer.java:1148`, `J/act/Reloads.java`).

What is missing:
- **Lag tolerance** is named in the vision as a liftable default, but it is hard-wired (G3).
- **`undo since`** skips the changes of GM datapack functions and every change still open, without saying so (G4).
- **A rule wake can spin forever** with the request lock held, against "the server does not crash" (G1).

Proof:
- `PauseTest.pauseSurvivesAReload`
- `GmAuditGameTests.stopEndsJobsRulesAndBots`, `ownersUndoRunsDuringPauseOfAll`
- `GmJournalGameTests.undoSinceRevertsOnlyThatAgentNewestFirst`
- `GmDecideGameTests.stopIsTheOwnersThroughTheWrapper`
- `LagGuardTest`, `PacerTest`

Note (not filed): every `/almighty` owner command also needs op level 4 (`AlmightyCommand.java:287-301`). A
policy owner who is not an operator stops and undoes from the console. That is documented and not a broken promise.

## Principle 3, Rights come from who speaks

**Verdict: fits.**

- **Role from identity.** An unverified player is a guest, and owners must be verified (`J/policy/Nodes.java:246-262`,
  `J/policy/Identity.java:55-61`).
- **Tickets and leases only narrow.** They bind to the request's player (`Dispatch.java:127-153`,
  `J/feed/Requests.java:525-532`).
- **The GM cannot widen rights.** See layer 4c. Raising an owner ceiling takes the console.
- Tests: `IdentityTest`, `TicketsTest`, `GateTest`, `DispatchTest.aLeaseBindsTheRequester`,
  `GmRequestsGameTests.aLeaseCannotActForAnotherPlayer`.

## Principle 4, Within rights at once; above them, one line on who can allow it

**Verdict: fits.**

- **No questions by default.** `confirm_first = []` and `ask_admin = []` (`Policy.java:707-709`).
- **Refusals** carry `who_can_allow` and `plain` (`J/policy/Gate.java:191,606`).
- **Owner one-line ask** (`Gate.java:504-514`), with "nobody online" handled.
- Tests: `GmGrantGameTests.noDeciderOnlineSaysSoAndWaitsInTheInbox`, `DecideTest`, `ConfirmFirstTest`.

## Principle 5, Undo is the net; what undo cannot restore is the owner's call

**Verdict: partial.**

What fits:
- **The default row** asks the owner below owner (`J/policy/rights/RightsCompiler.java:104-107`).
- **The decision layer** is `J/policy/effect/Decide.java:123-131`.
- **What counts as unrestorable** is `Effect.unrestorable` (`J/policy/effect/Effect.java:63-68`).
- **Undo is honest** about what it restored.

What is missing:
- A GM bot's attack on another player is checked only for the `others.harm` kind. The unrestorable row is never
  consulted, so an admin's bot can hurt a player without the owner (G5).

Proof:
- `GmDecideGameTests.whatUndoCannotRestoreAsksTheOwner`
- `CheckCommandTest.whatUndoCannotRestoreAsksTheOwner`

## Principle 6, Everything is files and words: history, undo, portability; who may change what is the table

**Verdict: partial.**

What fits:
- **One document store** with history, compare-and-swap and change pointers (`J/documents/DocumentStore`,
  `DocumentChanges.java:79-82`).
- **File areas are rows** (`methods.json` `file.*`).
- **Export and import** (`J/documents/Portable.java:43-50`).

What is missing:
- The export leaves out GM datapacks and resource packs (G6).
- Memory the GM writes has no undo through its change (G7).

Proof:
- `DocumentStoreTest`, `DocumentWritersTest`
- `PortableTest.anExportHoldsNoSecretAndAFreshServerGetsTheDocuments`
- `GmGateGameTests.fileAreasAreRows`
- `GmDocumentsGameTests`

## Principle 7, Rules are visible to those they concern

**Verdict: fits.**

- **Bots are labelled.** Disguise is an owner row (`methods.json:15`, `J/bot/Bots.java:182`).
- **Lifted defaults** are told on join (`J/feed/FeedListeners.java:47,84`).
- **`/almighty whoami`** lists what concerns the player (`Gate.concerning`, `Gate.java:794`).
- **The privacy notice** is on by default.
- Tests: `GmGateGameTests.whoamiShowsWhatOthersMayDoToYou`, `GmBotGameTests.disguiseIsARowSeenAtJoin`, `RightsViewTest`.

## Principle 8, One being at any scale

**Verdict: partial.** See S1-S4 and the no-ceiling paragraph below. The holes are G1, G2, G9 and G10.

## Principle 9, Depends on no one

**Verdict: fits.**

- **One jar.** `neoforge.mods.toml:26-37` requires only neoforge and minecraft. Groovy and Adventure are bundled.
  Mod integrations are compile-only.
- **Any MCP harness.** Both MCP eras (`J/mcp/McpProtocol.java:34-37,125-147`) and keyless OAuth sign-in
  (`J/mcp/signin/SignInEndpoints.java`).
- **Fabric** requires Fabric API (`src/fabric/resources/fabric.mod.json:24`). That is the loader's API under the
  project's standards, so it is not counted.
- Tests: `McpProtocolTest.*`, `McpEndpointTest.recordedClaudeCodeSessionOverHttp`,
  `SignInTest.fullLoginGivesAnAgentTokenAndRefreshRotates`.

## Scalability S1, One being: shared state in the mod

**Verdict: fits.**

- **In the mod:** base, role and memory context come with every take (`J/Api.java:639-643`), along with memory,
  agreements, the action log and the journal.
- **The runner reads the base from the mod** (`mcp/gm/runner/runner.py:35-38`). Its prompts are fallbacks for older
  mods and operational lines (`mcp/gm/runner/prompts.py:18-28`).
- **Stateless by default** (`mcp/gm/runner/config.py:65`).
- Tests: `MemoryTest`, `GmRequestsGameTests.aRestartKeepsAnOpenRequestAndTheMemory`,
  `GmInboxGameTests.namesRouteToTheirAgentAndMemoryIsShared`.

## Scalability S2, Many hands: count decided by budget and hardware

**Verdict: fits.**

- **Runner pool.** `pool = "auto"` is sized from free memory under the owner's `max_live`/`max_workers`
  (`mcp/gm/runner/config.py:27-34,80,158-174`).
- **Bridge.** Lanes and job bounds are owner settings (`J/GmConfig.java:73-79`).
- Tests: `BridgeTest.pollersCannotStarveJobWaits`, and the runner's unit tests (`mcp/gm/runner/tests`).

## Scalability S3, One world: the mod settles conflicts and tells each person

**Verdict: fits.**

- **Holds.** A conflict gets 409 `busy` naming the holder, and only the owner may override
  (`J/world/Consistency.java:104-137`).
- **Global lane.** It numbers changes and tells the earlier requester what holds now (`J/world/GlobalLane.java`,
  `Consistency.java:320,407-423`).
- Tests:
  - `GmConsistencyGameTests.overlappingBuildsOfTwoRequestersNeverOverwrite`, `dayAgainstNightEachLearnsTheTrueEndState`
  - `HoldsTest`, `GlobalLaneTest`

## Scalability S4, Nothing is lost; another worker picks it up; never two answers

**Verdict: partial.**

What fits:
- **Leases.** They expire and the request goes back to the queue (`J/feed/Requests.java:794-811`).
- **Ended leases are refused.** A call on one gets 409 (`Requests.java:525-532`).
- **`answered`** is kept across holders and restarts (`:164-167,640-660`).
- **Persistence and drops.** Requests are saved to `requests.json`, and capacity or idle drops are told.

What is missing:
- **Two answers.** A follow-up answered just before a lost lease is answered again, as the code itself says (G9).
- **Silent loss.** Messages past 50 per request are dropped without a word (G10).
- **Owner's ceiling and a hang.** The wake path ignores the owner's request ceiling and can spin forever (G1).

Proof:
- `RequestsTest.oldestFirstAndALapsedLeaseRequeuesAtItsPlace`, `aNewHolderNeverRepeatsAnAnswer`, `theCapDropIsTold`,
  `openRequestsSurviveARestart`
- `GmRequestsGameTests.aKilledWorkersRequestIsTakenAgainAndAnsweredOnce`

## Scalability: no ceiling from our side; the player sees which limit and their place in line

**Verdict: partial.**

What fits:
- **The mod side exists.** The reasons are `budget`, `model_limit`, `tps`, `capacity` and `workers`
  (`J/feed/Limits.java:28`), each with its own line and the player's place in line (`J/feed/Status.java:64-72`).
- **Most numbers are owner defaults.** Others are crash guards.

What is missing:
- `model_limit` and `tps` are never raised by anything, so a player held by those limits never sees which (G2).
- The wake path's fixed 512 is not the owner's ceiling (G1).
- Fixed product caps remain: `Packs.MAX_PACKS = 32` and `Notes.MAX_WORLD_NOTES = 500`. They read as storage and
  client protection, so they are not filed.

Proof:
- `RequestsTest.aPlaceInLineOnlyWhileALimitHolds`, `limitsArePerWorker`
- `GmStatusGameTests.queuedOnlyAtLimit` (workers and budget only)

## Scalability: a load test with bot players every release; "handles N" is measured

**Verdict: fits.**

- **Release gate.** Stub 10/50/100 on a real server against the last release's `loadtest.json`; 100 is reported, not
  gating (`.github/workflows/build.yml:128-174`).
- **README.** It states measured figures only (`README.md:117-122`).
- Tests: `tools/loadtest/tests` (CI `build.yml:39-40`).

## Limits: what Minecraft sets

**Verdict: fits.**

- **No registry entries.** The only custom data are tags.
- **The client is reached only through** resource packs and the optional `almighty:ui` channel (`J/ui/UiProtocol`).
- Test: `UiProtocolTest`.

## Limits: bridge-only guarantees; harness tools isolated; code in the server is the owner's

**Verdict: fits.**

- **Code in the server is the owner's.** `engine: owner` (`methods.json:34`); GM datapacks are owner-only (`:26`).
- **Approved scripts.** They run only while their SHA pin matches.
- **The runner.** `tools=[]` and a hardened unit (`mcp/gm/runner`).
- **The docs** say so in `docs/guide/security.md`.
- Test: `GateTest` (every method has a node), `GmGateGameTests.dataRowsChangeMethodDefaults`.

## Limits: outside-world actions are not journaled

**Verdict: fits.** `docs/guide/security.md:38` says so, and nothing in the results claims otherwise. Test: n/a.

## How we prove it: what code holds is tested in CI

**Verdict: fits.**

- **Every node in CI.** Build, unit tests and GameTest run for every node (`build.yml`), including the rights diff
  gate and the stop/undo GameTests named above.
- **Untested promises.** Each of the gaps below is a promise with no test today.

## How we prove it: the AI quality radar, repeated runs, a judge checked against people, "no worse than last"

**Verdict: partial (not filed).**

- **The radar.** It exists with a `--compare` gate (`tools/replay/analyze.py`, `tools/replay/radar/v1.0.0.md`).
- **Two weaknesses:**
  - The judge was checked against model judges, not people. That was Artem's decision of 02.12, recorded in
    `tools/replay/judge/kappa-v1.0.0.md`.
  - The 1.0.0 radar graded 25 of 56 runs; 31 were API errors.
- **Why it is not filed:** this is process and an owner decision, not code.

## How we prove it: live games; and what is not promised

**Verdict: fits.**

- **Live games.** The audit log, the friction metric and `/almighty log` exist.
- **Not promised.** Neither the base nor the code pretends to keep secrets told to an AI. `Privacy.java:19` says so,
  and the flags only rise (`PrivacyTest.flagsOnlyRise`, `SharedCheckTest.aSecretIsNeverShared`).

---

## Gaps

1. **G1 (#369): A rule wake can hang the server once every open request is leased.**
   - **Vision item:** P2 (the server does not crash) and S4, plus the no-ceiling paragraph.
   - **What is wrong:**
     - `J/feed/Requests.java:121` loops `while (open.size() >= MAX_OPEN) dropOldestQueued();` on the fixed 512. It
       ignores the owner's `feed.max_open_requests` (`GmConfig.java:97`, range 16-8192).
     - `dropOldestQueued()` returns false when every open request is leased (`:317-320`). The loop then never ends,
       with the request lock held, on the server thread that fired the rule (`GmServer.java:1378`).
     - With `max_open_requests = 16` and 16 busy workers, one wake freezes the tick.
   - **Done:** the wake path uses `maxOpen` and the same "all leased → drop this one and say so" branch as `message()`
     (`:280-288`), with a unit test in `RequestsTest` (all open requests leased, a wake arrives, it returns at once).

2. **G2 (#370): `model_limit` and `tps` are never reported, so a player held by them never learns which limit holds.**
   - **Vision item:** the no-ceiling paragraph ("the player sees which [limit] and their place in line").
   - **What is wrong:**
     - The mod shows those reasons (`J/feed/Status.java:70-71`), but nothing sends them.
     - The runner reports only `budget`, `workers` and `capacity` (`mcp/gm/runner/runtime.py:716-733`). It has no
       handling of the provider's rate-limit or overload errors.
     - The mod never raises `tps` from its own lag guard (`J/GmServer.java:818-836`).
   - **Done:**
     - The runner maps the provider's 429/overloaded answers to `requests.limit {reason: model_limit}` while they last.
     - The mod treats the lag guard being on as a `tps` limit for status lines.
     - Tests: a runner unit test, and a `GmStatusGameTests` case for `tps`.

3. **G3 (#371): Lag tolerance is hard-wired, not an owner default.**
   - **Vision item:** P2 (it names "lag tolerance" among the limits the owner lifts).
   - **What is wrong:**
     - `J/work/LagGuard.java:9,16-27` fixes the threshold at the target tick length and the hold at 10 s.
     - While it holds, every rule made below the owner pauses and the bots it drives stop (`J/rules/Rules.java:112-125`,
       `GmServer.java:818-836`).
     - There is no setting. A modpack server that runs at 55-60 mspt keeps every player's rule paused for good.
     - `docs/guide/configuration.md:69-75` does not list it among the stability caps.
   - **Done:**
     - Owner defaults: a threshold in mspt above the target, the hold seconds, and whether rules below the owner pause.
     - The budget cut stays as the crash part.
     - A `LagGuardTest` case for a raised threshold, and the guide lists the settings.

4. **G4 (#372): `/almighty undo since` silently leaves out GM datapack functions' changes and every change still open.**
   - **Vision item:** P2 (the owner can always undo the GM's work) and L2.
   - **What is wrong:**
     - `J/GmServer.java:2227-2231` filters out `open` changes and, without a name, every `internal` change.
     - GM datapack function changes are opened as `internal` (`GmServer.java:1670`).
     - Rule, bot and pack minute-changes stay open up to 60 s (`RULE_CHANGE_TICKS`, `:1657`), and so does a running job.
     - The summary names none of what it skipped.
   - **Done:**
     - Pack changes carry the writing agent, or `undo since … all` includes them.
     - `undo since` first closes the open minute-changes of the agents concerned, as `/almighty stop` does, or lists
       what it skipped as `open` in its summary.
     - A `GmJournalGameTests` case with a pack function and an open rule change.

5. **G5 (#373): A GM bot's attack on another player skips the "what undo cannot restore asks the owner" row.**
   - **Vision item:** P5.
   - **What is wrong:**
     - `J/bot/Bots.java:480-490` evaluates only `others.harm` through `Gate.actorRefusal` (`Gate.java:774-791`), which
       checks `allowed()` for that kind.
     - The `Effect.UNRESTORABLE` ask row (`RightsCompiler.java:104-107`) and `Decide`'s layer (`Decide.java:123-131`)
       are never consulted.
     - On `survival-friends` an admin's request makes a bot hit (or kill) another player with no owner asked. The same
       hit through `command` asks the owner (`GmDecideGameTests.whatUndoCannotRestoreAsksTheOwner`).
   - **Done:**
     - Decision point (b) adds the unrestorable check for kinds whose `undoable` is none on others.
     - Refused or asked, the bot's inbox says why.
     - A `GmBotGameTests` case (an admin requester's bot hits another player on a profile with
       `owner_decides_unrestorable = true` and is refused or asked).

6. **G6 (#374): Export/import leaves out GM datapacks and resource packs.**
   - **Vision item:** P6 ("everything the GM creates … can be moved to another server").
   - **What is wrong:**
     - `J/documents/Portable.java:43-49`'s world patterns list `world.toml`, `norms.md`, `rules.json`, `notes/`,
       `memory/` and `mutes.json` only.
     - So the GM datapack documents `<world>/almighty/datapacks/almighty-*.json` (`DataPacks.java:44,79-81`), the
       resource pack state `packs.json` (`Packs.java:62`) and the content-addressed `packs/<sha1>.zip` do not travel.
     - E6.3 and E6.6 landed after E4.4 and never joined the list.
   - **Done:**
     - The patterns include those documents and pack files.
     - On import, datapacks are written through their store (fence and reloader), left disabled until the owner
       enables them.
     - A `PortableTest` case for each.

7. **G7 (#375): Memory the GM writes cannot be undone with the change that wrote it.**
   - **Vision item:** P6 ("everything the GM creates … can be undone") and L2.
   - **What is wrong:**
     - `memory.share`, `memory.project` and `memory.consolidate` open a journal change (they are not read-only), but
       `J/memory/Memory.java:288-366,564-606,792-819` writes the files directly and records nothing.
     - `undo {change}` leaves them.
     - Agreements can be dropped only by the unasked consolidator for their owner (`Memory.java:304-306`). Observations
       and projects cannot be removed at all.
   - **Done (either way):**
     - Memory writes record an inverse into the current change, as `rules/RuleUndo` does, so `undo {change}` takes
       back an agreement, project or observation it added;
     - or a `memory.forget {id}` lever usable with the requester's lease.
   - Test: a `MemoryTest` case and one GameTest.

8. **G8 (#376): Role templates other than the Companion cannot be chosen, and the base never mentions the role file.**
   - **Vision item:** L4 (a role "from a template such as Companion, Chaos, Server helper, Story master, Game host") and
     the Idea.
   - **What is wrong:**
     - `GmRoles.template()` and `TEMPLATES` (`J/knowledge/GmRoles.java:24,38-40`) are used only by tests.
     - No note, `file` path or setting serves `R/almighty/almighty/roles/{chaos,helper,story,host}.md`, and
       `[agents.<name>]` has no `role` key (`Policy.java:370-371`).
     - The base's "Settings by asking" lists `policy.toml`, `notes/` and `scripts/` but not `roles/<agent>.md`
       (`base.md:121-130`). No guide page mentions roles either.
   - **Done:**
     - The templates are readable by the GM: notes `almighty:role/<name>`, or `file read roles/templates/<name>.md`.
     - The owner's "be Chaos" becomes a write of that text to `roles/<agent>.md`, or `[agents.<name>] role = "chaos"`.
     - `base.md` and `docs/guide/game-master.md` name the role file.
     - A `GmRolesTest` case.

9. **G9 (#377): A lost lease after answering a follow-up makes the next worker answer it again.**
   - **Vision item:** S4 ("the player never gets two answers").
   - **What is wrong:**
     - `J/feed/Requests.java:640-660` caps `answered` at `given` while leased. A follow-up delivered by heartbeat
       counts only through `requests.done {seen}` (`Api.java:699`).
     - The code says so: "a lost lease may then repeat an answer to a follow-up" (`:636-638`).
   - **Done:**
     - The lease holder may report `seen` on the replying call (`say` with a lease) or on heartbeat, so `answered`
       advances before `done`.
     - The runner sends it.
     - A `RequestsTest` case: a follow-up is answered, the lease is lost before done, and the next holder sees it
       answered.

10. **G10 (#378): Messages past 50 in one open request are dropped without telling the player.**
    - **Vision item:** S4 ("a request lives in the mod until it is answered"; "never silence").
    - **What is wrong:**
      - `J/feed/Requests.java:296-300` (player messages) and `:139-142` (wakes) remove the oldest message past
        `MAX_MESSAGES = 50` (`:56`). No `Drop` is recorded and nobody is told.
      - The wake path also does not shift `answered` and `given`, so a dropped unanswered line can count as answered.
      - Owners' and open conversations' lines are not rate-limited to below 50 (`J/feed/Inbox.java:153-157`).
    - **Done:**
      - Trimming records a told drop (reason `capacity`) or folds the trimmed lines into a summary message.
      - The wake path adjusts `answered` and `given` as `message()` does.
      - The 50 becomes an owner default or a named cap.
      - A `RequestsTest` case.
