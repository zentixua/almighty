# Hard-wired limits: full inventory, evidence and design notes

A design proposal for Artem's decision (task `hard-limits`, 20.12.2026). No code changes; the short Russian version is
[PROPOSAL.ru.md](PROPOSAL.ru.md). Read at `aad09ab` (main after #723). Paths are relative to
`src/main/java/ua/zentix/almighty/` unless they start with `src/`, `docs/` or `contributing/`.

How it was made (Artem's rule of 08.12, an independent team): two designers (A, B) worked separately from the same
brief and the repository; a critic attacked both; the lead checked the vanilla facts in Mojang's server bytecode and
merged. Section 10 records where they disagreed and which side was taken.

## 1. Vanilla facts (checked in bytecode, not recalled)

Checked with `javap` on Mojang's server jars 1.21.1 (with the official mappings), 26.1.2 and 26.3.

| # | Fact | Evidence |
|---|---|---|
| V1 | `forceload add` loads synchronously **only a chunk that becomes newly forced**: `setChunkForced(x, z, true)` updates the forced set / ticket and, if it changed, calls `Level.getChunk(x, z)` (full status, on the server thread). A chunk that is already loaded returns at once; an already forced one does nothing. | 26.1.2 and 26.3: `ServerLevel.setChunkForced` → `ServerChunkCache.updateChunkForced` → `getChunk(II)`. 1.21.1: `aqu.a(IIZ)` → `LongSet.add` → `d(II)` (= `Level.getChunk(int,int)`, mappings) → ticket. |
| V2 | At most 256 chunks per `forceload` command. Forced chunks are saved and load again at every start (through tickets). | 26.3 `ForceLoadCommand.changeForceLoad`: `sipush 256`, `ERROR_TOO_MANY_CHUNKS`. |
| V3 | `save-off` only sets the runtime `noSave` flag (not saved). `stopServer` clears `noSave` on every level before the final save: a normal stop saves everything. Risk: what changed since the last save is lost on a crash or kill while saving is off. It does not stop or break the server (issue #724 is right). | 26.3 `SaveOffCommand` → `MinecraftServer.setAutoSave(false)` → `ServerLevel.noSave`; `stopServer` `putfield noSave = 0` then `saveAllChunks`. |
| V4 | `save-all flush` writes every chunk and waits for the disk on the server thread: one long tick on a big world (what `stop` does anyway), not a break. | 26.3 `SaveAllCommand` → `saveEverything(…, flush=true, …)`. |
| V5 | `/tick rate` accepts 1–10000 in vanilla. The rate is **not saved** (`ServerTickRateManager` has no codec or save): a restart resets it. A rate the machine cannot keep means ticks run back to back (lag); no single tick gets longer, so the watchdog does not fire. | 26.3 `TickCommand`: `FloatArgumentType.floatArg(1.0, 10000.0)`; `ServerTickRateManager` members. |
| V6 | `randomTickSpeed` is a game rule, saved in `level.dat`; each tick every randomly ticking section gets that many random block ticks (4096 = on average one per block per tick). An extreme value makes every tick long at every start; past the watchdog's `max-tick-time` (60 s default) that is a crash at every start. | 26.3 `ServerLevel.tickChunk` (`LevelChunkSection.isRandomlyTicking`). Crash point not measured. |
| V7 | A datapack that fails to load stops the start with vanilla's own message: "Failed to load datapacks, can't proceed with server load. You can either fix your datapacks or reset to vanilla with --safeMode". | `net.minecraft.server.Main` strings, 1.21.1 and 26.3. |

The Minecraft Wiki line "since 1.17 chunks selected by /forceload are loaded asynchronously" is wrong for the command
path (V1): the ticket is asynchronous, but `setChunkForced` itself calls `getChunk`.

## 2. What went wrong in the trigger

The sculk case was three failures stacked, and only one of them is "a ban":

1. **No path to the result.** `forceload add` is refused for every caller (`policy/DenyList.java:58`). `area prepare`
   holds chunks at ticket level 33, loaded but not ticking (`world/Areas.java:39-41, 73-74`), for at most 3600 s
   (`Api.java:280`). The script guard refuses every ticket call (`script/ScriptGuard.java:40, 72-73`). The owner held
   `world.rules` (forceload's kind, `vanilla.json:60`), and still no call could make distant chunks tick.
2. **The refusal named a path to a different result.** "for a distant place use area.prepare" (`DenyList.java:58`)
   and the `area` tool ("Hold chunks loaded for you, without ticking them") gave no ticking.
3. **An invented consequence.** Forced chunks are a fixed set (at most 256 per command, V2). They never spread, and
   sculk spreading loads no new chunks. Nothing in `gm/base.md` forbids forecasting, and its line "`denied` (a call that
   could stop or corrupt the server)" (`base.md:118`), together with the false deny reasons ("stops or breaks the server"
   for `save-off`), models overstatement.

The fix needs both halves: no hard refusal without a way to the result, and no forecasts in the GM's words.

## 3. The rule set (decides future cases)

1. **Refuse a way, never a result.** Every hard refusal names a working way to the same result, or the server takes
   that way itself (as `act/Reloads`, the restart wrapper, prepare-then-run). A hard refusal with no way is a bug in
   Almighty, not a policy.
2. **Hard only for the process and for identity.** A way may be hard-wired only if an honest agent would plausibly use
   it and it (a) holds the tick past the watchdog, crashes the JVM or corrupts saved data, (b) leaves a saved state
   that does (a) at every start, or (c) breaks who-is-who (the caller, the rights table, the owner's stop and undo).
   Lag, cost, harm to players or builds, loss since the last save, admin acts, "too much": rights with defaults.
3. **A number stands only at the failure or saturation point**, with the code or measurement named beside it; below it
   the range is a right. Size bounds of one call are fine when the error says how to split.
4. **Unattended work gets brakes, not bans**: rules, scripts, bots, forced chunks are measured and switch themselves
   off with an event the owner sees (budget, errors, counts).
5. **The reason is the mechanism.** A refusal says what the game would do, the way, and who can allow it (or that
   nobody can). The GM repeats that and forecasts nothing it did not read or measure. A refusal with no way is
   reported as a gap in Almighty, not as a danger. A cost the owner accepts is stated in numbers, and the work is
   done.

Admission test (one line of process): a PR that adds a hard item names the failing vanilla or loader code path, a test
or measurement, why an honest agent would hit it, and the way the refusal names; missing one → it is a right. Lints for
common mistakes (the script guard) are allowed but never extended toward completeness. The deny list covers vanilla's
own ways; a mod's commands are the `mods` right, risk included.

Why these and not the brief's candidates as stated:

- "A hard ban refuses a way, never a result" is adopted (rule 1); it is exactly what the trigger lacked and it is
  mechanical to review.
- "Blacklist only for crash/hang/corruption that is common" is adopted with one correction: frequency alone is the
  wrong filter. A rare saved crash loop (`randomTickSpeed` 10^6, rule 2b) costs more than a common two-second stall,
  and a common stall is lag, which is a right. "An honest agent would plausibly use it" is the frequency test that
  keeps contrived attacks out (the script engine is not a security boundary, `ScriptGuard.java:35-36`).
- Rule 3's "saturation point" removes the contradiction both designers had: a cap where nothing a player wants lies
  above it refuses no result, so rule 1 holds without exceptions.
- Identity is in rule 2 explicitly, or the forgery guard and `/almighty` would look like candidates for deletion. They
  do not limit any result the owner wants: the owner is exempt or has a path.

## 4. Inventory and verdicts

Verdicts: **KEEP** (hard, passes rule 2, names a way) · **SAFE PATH** (the server runs it the safe way) · **RIGHT** (a
rights-table default the owner lifts) · **NARROW** (keep part, drop part) · **DELETE**. "Way today" = a working way to
the same result exists now.

### 4.1 Deny list (`policy/DenyList.java`, for every caller, the owner included)

Deleting a deny row does not open the command to anyone: each falls back to its kind in
`data/minecraft/almighty/effects/vanilla.json`, owner-only by default (`world.rules`, `server.admin`, `server.restart`
are `NEVER_GRANTED` by a click, `policy/effect/Kinds.java:61-72`).

| # | Item (line) | Real failure | Way today | Verdict |
|---|---|---|---|---|
| D1 | `save-off` (:53) | None to the server (V3); loss since the last save on a crash. Reason "stops or breaks the server" is false (#724). | console only | **RIGHT** `server.admin`; journal it as a setting, undo `save-on`; `status` shows autosave off. |
| D2 | `save-all flush` (:54) | One long tick (V4). | console only | **RIGHT** `server.admin`; reason "holds the tick while every chunk is written". With D1 the owner's GM gets a backup routine. |
| D3 | `stop` except as the only line of a command call (:57, :149, :203) | Vanilla `stop` in a function / `execute` halts at once, without the wrapper's countdown and exit code. | `commands: ["stop"]` | **SAFE PATH, widen**: `gm.command('stop')` and a rule's `stop` go through the restart wrapper (the seam exists: `act/CommandRunner.java:244-262` already routes reload for scripts and rules). Still refused inside a vanilla function / `execute`. A rule that stops at every start loops recoverably (the countdown can be called off, the console removes the rule); no automatic after-crash guard (#722). |
| D4 | `forceload add` (:58; also `FAR` :84) | Synchronous load/generation of newly forced chunks (V1), up to 256. | **none** (the trigger) | **SAFE PATH** (section 5) on the `Reloads` model (D7): a command line of its own runs the safe way; in a function, behind `execute … run function`, in a pack function or a bot's chat it stays refused, naming the command-line way. Right `world.rules`; undo removes only what the GM newly forced. |
| D5 | `/gm` from the GM (:59, :45) | Identity: a GM-typed `/gm` enters as a player's own line (their consent). | `say` | **KEEP**. |
| D6 | `/almighty` (:60) | Identity: agents, tokens, the policy and the ceilings would be changed by the agent itself. | `file` on `policy.toml`, `rights/` (owner's own request applies at once), console | **KEEP**; follow-up: check that every non-identity subcommand (export, import, undo, pause) has a tool path (rule 1). |
| D7 | `reload`, `datapack enable/disable` in a function / `execute` (:61-63, :153) | Holds the tick for the whole reload (0.45–9 s, `act/Reloads.java`). | own command line → `Reloads` | **KEEP** (the model for the rest). |
| D8 | bare `stop` spellings (:203-204) | none; clarity | `commands: ["stop"]` | **KEEP** (names the way). |
| N1 | `TICK_RATE_MAX = 100` (:33, :224-226) | None (V5): not saved, no long tick; `tick sprint` (allowed) already runs unbounded. Reason "freezes or crashes" is false. | — | **DELETE**; the rate is `world.rules` (owner). Follow-up: Almighty's own tick-based timers (`Api.java:294` `ttl * 20L`, rule `every`, hold windows) run faster at a higher rate; move them to wall time or document. |
| N2 | `randomTickSpeed` > 100 (:74-75) | Saved; an extreme value crashes every start (V6). 100 is far below that and far below what players want for farms. | lower values | **KEEP at the saturation point**: 4096 (one random tick per block per tick; nothing grows visibly faster above it). The implementation PR checks with a GameTest that 4096 keeps a tick under the watchdog on a realistic loaded area; if not, the cap is the measured value. Below it: `world.rules`. Reason says "saved in the world: above N the server would stop at every start". |
| N3 | `maxCommandChainLength` / fork count > 1 048 576 (:76-79) | Saved; a recursive function then never ends a tick → crash at every start. 16× vanilla's 65 536: saturation for any real function. | split the function, `schedule`, `build` | **KEEP** (the reason names the split). |
| N4 | `FAR`: a compat module's unsafe region (:84-85, :231-237, `world/UnsafeRegions`) | Sable ship plots: NPE in `ChunkMap.acquireGeneration` stops the server (`world/Areas.java:43-46`). | ship levers (`mods/sable/ships.md`) | **KEEP** (only while that mod is installed). |

### 4.2 Script guard (`script/ScriptGuard.java`)

The engine is owner-only by default and the guard is "an accident guard, not security" (:35-36). What matters is where
the code runs: a `script` call's body runs on its own thread; only rule scripts and `gm.sync` blocks run on the server
thread. Final shape: **one thread rule instead of four name lists**: blocking work (sleep, file IO, processes,
`getChunk`) is refused only where it holds the tick (rules, `gm.sync`); what the game calls later, or what races the
world, is refused everywhere.

| # | Item (line) | Real failure | Way today | Verdict |
|---|---|---|---|---|
| S1 | tickets: `TicketType`, `addRegionTicket`, `addTicket`, `forceChunk`, `setChunkForced` (:40, :64, :72-73) | A `TicketType.create(…, comparator)` closure called later without a deadline (crashes the tick); `setChunkForced`/`forceChunk` load synchronously; and script calls never pass the `FAR` check, so this ban is the only thing between a script and the Sable crash (N4). | none for ticking | **KEEP**; reason rewritten to the real mechanisms and naming the way: `gm.command('forceload add …')` (section 5) or `gm.call('area', …)`. |
| S2 | `getChunk`, `getChunkAt` (:41, :73) | Synchronous load on the server thread (AGENTS.md hard invariant). Lint only: `getBlockState` on an unloaded chunk loads too. | `getChunkNow`, `area prepare` | **KEEP** as a lint; mention `getChunk(…, false)` in the reason (a false positive today). |
| S3 | `Executors`, `CompletableFuture`, `Thread`/`Timer`, `.execute/.submit/.schedule` (:42, :64, :81-82) | Real only for tasks handed to the game (run outside every deadline, scope, pause, undo) and threads that outlive the script. | `rule add` | **NARROW**: keep game-handed tasks and outliving threads; allow a script call's private futures. Fix: Groovy's `"cmd".execute()` is refused today with the THREADS reason (wrong reason). |
| S4 | event-bus `addListener`/`register` (:43) | Lives until restart outside budget, auto-off, scopes; errors crash the tick. | `rule add` on the loader event | **KEEP**. |
| S5 | `sleep`, `wait()` (:44, :258-259, :287) | Freezes the game on the server thread; harmless off it. | `gm.sleep`, `every` | **NARROW**: refused in rules and `gm.sync` only. |
| S6a | `System.exit`, `Runtime.exit/halt` (:45, :260-263) | Stop without save: loss and torn region writes. | restart wrapper | **KEEP**. |
| S6b | `ProcessBuilder`, `Runtime.exec` (:45, :65) | No server failure: host access, which the `code` right already is (`vision.md` Limits: code inside the server equals access to the host). | none | **NARROW**: allowed off the server thread under `code`; refused in rules and `gm.sync` (a `waitFor` blocks the tick). |
| S7 | file APIs (`Files`, `File`, `NbtIo`, region files, Groovy `readLines`…) (:47-51, :66-79) | Server thread: measured 13–27 s freezes (06.12 B2, :46-48). Off-thread: no stall. Writing live region files from anywhere corrupts them (the server's IO worker owns them). | `file`, `view`, `blocks` | **NARROW**: refused on the server thread; `RegionFile`/`RegionFileStorage` refused everywhere; other files allowed off-thread under `code`. |
| S8 | game classes outside `gm.sync` (:53-59, :201-211) | Off-thread world access: corruption (Paper's `AsyncCatcher` throws on the same). Very common in model-written code. | `gm.sync`, `gm.call`, `gm.command` | **KEEP**. |

### 4.3 Other hard refusals and fixed numbers

| # | Item | Verdict |
|---|---|---|
| H1 | Forgery guard below owner: `[Almighty]` marker, the GM's name, `nbt`/`keybind`/selector parts in shown text (`policy/ComponentCheck.java:48-109`, `policy/Forgery.java`) | **KEEP** (identity; owner exempt). |
| H2 | An agent raising any agent to an owner ceiling; removing the last owner (`policy/PolicyEdits.java:176-183`, `ConfigFiles.java:769-774`) | **KEEP** (identity; path: console). |
| H3 | A rule writing grants, rights tables, notes (`rules/RuleActions.java:152-157`, `Declarative.java:265`); a rule made through an admin's approval (`Api.java:366-369`) | **KEEP** (identity of unattended writes). |
| H4 | `web/Fetch.java:21-30` private-address guard | **KEEP**: the one real security item (attacker-supplied URL); the rule set's "identity" class covers it. |
| G99 | GM datapacks hold only what reloads live; worldgen, dimensions, enchantments… refused for every writer, the owner too, "the owner's own datapack" being the only way (`packs/DataPacks.java:139-145`) | **RIGHT** (owner, `code`), applied at the next start through the restart wrapper. Missed by both designers; it is a result with no agent way. A bad start-up pack stops the start with vanilla's own message and `--safeMode` (V7); removing the pack folder recovers. Needs Artem's word. |
| G125 | A pack function's lines meet the deny list at every start (`DataPacks.java:147-158`) | **KEEP**; it follows every deny-list change. A `#load` function with `forceload add` stays refused (vanilla's way at every start); the reason says so. |
| F1 | `CommandVolume.MAX_PER_CALL` 131 072 positions (`act/CommandVolume.java:19-20`) | **KEEP** (one tick's writes; names `build`). |
| F2 | `CommandRunner.MAX_COMMANDS` 100, `MAX_LINES` 10 000; `BuildPlan.MAX_OPS`; `Claims.MAX_CHUNKS` 4096; `CommandWalk` 65 536 forks below owner; text depth 64; `Rules.MAX_SCRIPT` | **KEEP** (size of one call; each error must say how to split: rule 3). |
| F3 | `area` `ttl_seconds` ≤ 3600 (`Api.java:280`) | **RIGHT**: `0` = until released (`Areas` already supports it, `world/Areas.java:84, 273`), bounded by `max_chunks` and `maxAreasPerAgent`. |
| F4 | `work.max_chunks` ceiling 4000 (`GmConfig.java:90`) | **NARROW**: the ceiling follows the heap (`Runtime.maxMemory()`), not 4000 and not 10^6 (an OutOfMemoryError is rule 2a). |
| F5 | `bots.max` ceiling 100 (`GmConfig.java:158`) | **RIGHT**: raise to a typo guard; CPU is already bounded by `bots.ms_per_tick` (`vision.md` Scalability: "no ceiling on players from our side"). |
| F6 | `gm.sync` ≤ 1000 ms (`Api.java:51, 516`), rule `budget_ms` ≤ 1000, rule auto-off (`rules/Rules.java:43-48`) | **KEEP** (rule 4 brakes; several blocks or a job are the way). |
| F7 | Content limits (`policy/ContentLimits.java`) and `NEVER_GRANTED` kinds | already **RIGHT** (good state); refusals should say where the owner lifts them. |

## 5. The forceload safe path, specified

`forceload add` as a command line (bridge `command`, `gm.command`, a rule's command) runs like `Reloads`: inside
`CommandRunner.run`, after the gate's decision, so `Dispatch.invoke` stays the one choke point and scripts and rules act
with their creator's rights. Every other way in keeps the deny row (a `function` call's lines, `execute … run
function`, a pack function, a bot's typed `/forceload`): `DenyList`'s function and `bot.act` paths do not consult
`Reloads.asked`, so dropping the row outright would let them run vanilla's synchronous way. The row stays and those
paths name the command-line way, exactly as `RELOAD_WHY` does.

1. **Box.** The chunks are the ones vanilla's parse resolves (both corners, `~`, `execute in` / `positioned`, the
   dimension) from `CommandWalk.read`. A box that cannot be resolved before it runs (macros) is refused with the way.
2. **Prepare.** Lease the box through `world/Areas` (background load, the existing budget, ring and unsafe-region
   checks).
3. **Run.** When the lease is ready, in **one** server-thread task: re-check that every chunk is FULL (`getChunkNow`),
   run vanilla's `forceload add` (instant, V1), then release the lease. If a chunk is not ready, wait or refuse;
   **never fall back to vanilla's way** (AGENTS.md: mod code never loads a chunk synchronously).
4. **Amount.** Counted through the rights table's existing `live` amount (the level's forced-chunk count), not a new
   hard number. Vanilla's 256 per command stays; more = several commands (the reason says so).
5. **Undo.** Vanilla's forced set is not reference-counted: the journal records only the chunks this call newly forced
   (read the set before) and undo removes only those; "partial" if someone forced one of them again since. The kind
   becomes `journal` with its GameTest (`GmUndoKindGameTests`).
6. **Restart.** Forced chunks load at every start through tickets (asynchronously, already generated): steady ticking
   cost, which is lag the console fixes (`forceload remove all`), not a crash loop. So it is a right, not rule 2b.
7. **Scope.** The box joins the request's scope; a scope stop unforces it (stop is the hard off). Needs Artem's word.
8. **Tests.** A GameTest that the safe path never loads a chunk synchronously; one for undo of only newly forced chunks;
   one that `forceload add` in a `function` call and a bot's chat is still refused with the command-line way.

Alternative weighed: an `area` lease with `ticking: true` (Almighty's own ticket at a ticking level). Budgeted, scoped,
undoable, not saved. Vanilla `forceload` wins on "prior art first": owners know it, `forceload query` shows it, and it
survives restarts, which the sculk case wants. Nothing stops adding `ticking` to `area` later if a temporary ticking
hold is wanted.

## 6. Wording that pushes the GM to refuse, overstate or invent

| # | Where | Change |
|---|---|---|
| W1 | `gm/base.md:117-119` "`denied` (a call that could stop or corrupt the server) means another way" | "`denied` refuses that way; its reason says what the game would do and names the way that works: take it. If it names none, tell the owner the server's reason as given: a gap in Almighty, not a danger you judged." |
| W2 | `gm/base.md:97-99` (Honesty) | Add: "State a consequence only if you read or measured it now (`status` mspt, chunk counts) or the server's reason says it; never forecast harm." |
| W3 | `gm/base.md:123-125` "Keep the server running … cut your load" | Keep for the GM's own choices; add: "load the owner asked for stays: do it and tell them the measured mspt." |
| W4 | `notes/scripts_and_rules.md:38-45` "Never … Never … Never" | Each line = the mechanism, where it applies (server thread), the way; "own tickets" → "to keep chunks ticking: `forceload add` as a command". |
| W5 | `notes/setup.md:44-45` "never lifted this way" | "…lifted only by the owner in their profile copy: tell the owner where." |
| W6 | `area` description in `src/main/resources/assets/almighty/mcp/tools.json` | Add: "to keep a place running (farms, sculk, redstone) far from players: `forceload add`." |
| W7 | Deny and guard reasons (`DenyList.java:53-58`, :225, :229; `ScriptGuard.java:40`) | The mechanism in one clause + the way, e.g. "forceload add here would load N unloaded chunks on the server thread: send it as its own command line and the server loads them first". |
| W8 | `docs/admin/safety.md:84-89` and its Russian twin | "Crash-prone calls are refused for every agent … save-off …": rewrite to the verdicts in the implementation PR. |

## 7. Prior art: what experienced teams hard-wire

- **Claude Code** ([permissions](https://code.claude.com/docs/en/permissions),
  [auto mode config](https://code.claude.com/docs/en/auto-mode-config),
  [permission modes](https://code.claude.com/docs/en/permission-modes)). Rules evaluate deny, then ask, then allow.
  Auto mode's classifier has `hard_deny` ("actions to block even when the user asks for them"), `soft_deny`
  ("destructive actions that user intent can clear") and `allow`, each with built-in defaults (`$defaults`) the user
  extends; "general requests don't count as explicit intent". Lesson: almost everything is soft (the user's specific
  word clears it); the hard tier is small; deny rules are documented as "not a security boundary", the same honesty as
  our "accident guard".
- **MCP specification, tools**
  ([2025-06-18](https://modelcontextprotocol.io/specification/2025-06-18/server/tools)). Servers MUST validate inputs,
  implement access controls and rate limits; clients SHOULD keep "a human in the loop with the ability to deny tool
  invocations"; annotations are untrusted hints. Safety lives in access control and bounds, not in lists of forbidden
  operations.
- **Vanilla / Spigot / Paper watchdog**
  ([server.properties](https://docs.papermc.io/paper/reference/server-properties),
  [Spigot configuration](https://docs.papermc.io/paper/reference/spigot-configuration)). The platform's stability guard
  is a runtime detector (`max-tick-time` 60 s, `timeout-time`), itself an owner setting. Paper's `AsyncCatcher` throws
  on world access off the main thread
  ([SPIGOT-7286](https://hub.spigotmc.org/jira/si/jira.issueviews:issue-html/SPIGOT-7286/SPIGOT-7286.html)): a hard ban
  on a way (our S8). No server refuses an operator `forceload`, `tick rate` or `save-off`. Bukkit's `/reload` got a
  warning and a confirmation, never removal
  ([SPIGOT-469](https://hub.spigotmc.org/jira/si/jira.issueviews:issue-html/SPIGOT-469/SPIGOT-469.html)); our
  `Reloads` goes further: a safe way instead of a warning.
- **NeoForge** `TicketController.forceChunk(…, ticking)`: ticking far chunks is a supported primitive for mods (it loads
  synchronously, `world/Areas.java:51`: the same fix, load first). Chunk-loader mods brake the running cost (a forced
  chunk over a tick budget goes dormant, [Load My Chunks](https://modrinth.com/mod/load-my-chunks)) rather than ban it.
- **LuckPerms** ([Advanced Setup](https://luckperms.netlify.app/wiki/Advanced-Setup)). A negated node (`node=false`)
  overrides grants by specificity and context: denial is data the admin edits, as in our rights table ("refusal beats
  grant").
- **WorldEdit** ([configuration](https://worldedit.enginehub.org/en/latest/config/),
  [permissions](https://worldedit.enginehub.org/en/latest/permissions/)). Change limits and even the list of blocks
  that "can lag or crash the server" are config; `worldedit.limit.unrestricted` lifts the maximum.

Pattern: teams hard-wire the integrity of the process (a hang detector, thread checks) and of identity (who may), a
small set; sizes, operation classes and even crash-adjacent lists are permissions with defaults the operator changes,
plus safe forms (async APIs, confirmations, reload alternatives) instead of refusals.

## 8. Critique of Artem's position

Right: today's hard set protects nothing in several places (`save-off`, `tick rate`), blocks a normal result with no
way (forceload + tickets + `area`), bans harmless contexts (sleep and IO off-thread), and its wording teaches the GM to
overstate. "5000 bans" is not today's state (about 9 deny rows, 5 caps, 13 guard families); the real risk is drift,
one scary row per incident, which the admission test stops.

Where pure freedom would hurt, and how rights (not bans) cover it:

1. **"A modern AI is not a child" is about competence, not about whose words it follows.** On a public server every
   chat line, sign, book and relayed Discord message reaches the GM. A capable model obeying injected text acts for the
   attacker. Residual risk, stated honestly: while an owner's ticket (`for`) is live, text read in the same turn can
   steer a call made with the owner's rights, and every item moved from the deny list to an owner right becomes
   reachable that way. The lever is not a ban: owner-only (`NEVER_GRANTED`) kinds act for the owner only on the
   owner's own specific line, not on the GM's own initiative under a live owner ticket (the setup note already says
   this for rights lifts: "on your own initiative it waits for the owner's click"; the implementation PR checks
   `EffectDecisions` does the same for these kinds).
2. **Unattended code has no common sense at fire time.** A rule written at 20:00 fires at 03:00 into a world that
   changed, with no model to judge. Rule 4's brakes (budget, errors, counts, auto-off) and `confirm_first` cover it.
3. **The owner may configure a weaker model** (local, cheap tier). Defaults matter more than ceilings then: profiles
   and per-agent ceilings (`[agents.<name>] deny`) let the owner give a weak agent less.
4. **"Developers are not forbidden methods" is half true.** Java removed `Thread.stop`, Paper throws on async world
   access, the watchdog kills a hung server, Claude Code has `hard_deny`. Mature platforms do hard-wire, but only a few
   mechanical integrity checks: that supports rule 2, not zero bans.
5. **"Not rare" is the wrong filter for saved failures.** A rare crash at every start (a saved game rule) needs offline
   NBT editing to recover; rule 2b keeps those, at the saturation point, not at a cautious 100.
6. **Removing bans alone does not fix the trigger.** With an empty deny list the GM would still have said "the server
   dies in an hour": the wording (section 6) is half the fix.

## 9. Follow-ups for the implementation PR

- Build section 5 with its GameTests; the `randomTickSpeed` GameTest at 4096.
- Move Almighty's tick-based timers to wall time or document them (N1).
- Check every `/almighty` subcommand that is not identity has a tool path (D6).
- Check `EffectDecisions` for the owner's-own-line rule on `NEVER_GRANTED` kinds (section 8.1).
- Docs in English and Russian (`docs/admin/safety.md`, rights reference) and the changelog line, per AGENTS.md.
- Put the rule set into `contributing/vision.md` (detail of principle 2) and `contributing/architecture/policy-effects.md`.

## 10. Team notes: designers A and B, the critic

Both designers found the same core: hard refusals with no way, overstated reasons, and a base instruction that turns
`denied` into a server-killer. Their full texts were working files; the points where they differed and what was taken:

| Point | A | B | Taken | Why |
|---|---|---|---|---|
| Rule set | 4 rules (way not result; game's own failure or identity; measured numbers; reason is the mechanism) | 7 rules (adds saved crash loops, brakes for unattended work, admission test) | merged, 5 + admission test | A's shape is short; B's saved-state clause, brakes and admission test are what stop growth. |
| Caps vs "never a result" | kept caps hard, contradicting its rule 2 | same, contradicting its rule 1 | saturation point (rule 3) | critic: a cap where nothing wanted lies above refuses no result. |
| `tick rate` cap | measure first | delete | delete | V5 settles it. |
| `stop` from scripts and rules | widen through the wrapper | keep | widen | the seam exists; a stop loop is recoverable. |
| Script tickets | narrow (vanilla tickets on the server thread) | keep, name the way | keep | critic: scripts never pass the `FAR` check; A's narrowing reopens the Sable crash. |
| Sleep, futures, IO off-thread | keep | narrow | narrow (one thread rule) | no failure named off-thread. |
| Processes | new owner right | delete (under `code`) | under `code`, off the server thread only | no new kind for what `code` covers; `waitFor` still blocks the tick. |
| `max_chunks`, `bots.max` | keep | typo guards (10^6) | heap-based / raise | 10^6 chunks is an OutOfMemoryError. |
| `area` until released | yes | not addressed | yes | cheap, already supported. |
| Claude Code prior art | vendor floor tiny | `hard_deny` / `soft_deny` / explicit intent | B, corrected | critic checked the docs: built-in defaults exist in every list. |

Critic's additions taken: the datapack items G99 and G125, the forceload path's holes (box, race, `live` amount,
non-refcounted undo, restart, scope), the wrong THREADS reason for `"cmd".execute()`, the `getChunk(…, false)` false
positive, the injection residual under a live owner ticket, the tick-based timers.
