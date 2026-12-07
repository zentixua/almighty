# Design: fixes for the OURS problems of the 2026-12-07 game

Against `origin/main` 1d65f791 (b18b0bd + #646 only; #646 touches none of the lines below, so every `file:line` is
the same on both trees). Paths are relative to `src/main/java/ua/zentix/almighty/` unless they start with `plugin/`,
`mcp/` or `src/main/resources/`. Analysis items O1..O9 refer to the field-test analysis (kept outside the repository).

The three binding criteria (Artem): (1) architectural, (2) universal for any server and any game mode, (3) abstract,
no special case. Principle: a minimal, complete, orthogonal set of primitives; modes are the agent's policy.
Revised after a blind review; its findings and what changed are in `review.en.md`.

## Summary

| # | Analysis item | Verdict | Primitive touched |
|---|---|---|---|
| A | O1 workers share one current scope + O4 stopping a worker leaves its work running | **Fix** (merged) | Scope: a per-call scope on the `Caller`; the host gives each subagent its own and stops it with the subagent |
| B | O2 a rule turned off by its budget is never told to its mind | **Fix** | Stream + Scope: events marked `unasked` reach the owning mind's inbox, one routing point |
| C | O3 the GM cannot find the voice-quota setting | **Fix** (general, not voice) | File: `search` covers every file `list` shows; the base names where settings live |
| D | O6 "as" doubles the owner after a confirmed run | **Fix** (bug) | Gate: an actor's identity is the person, not the display name |
| E | O7 script API friction | **Instructions + error text** | the manual (wrong note) points to the existing `gm.call('ships')` |
| F | O8 eye view draws map art black | **Fix, small** | World/view: the eye view draws maps on frames, invisible ones too |
| G | O9 3 s gathering on every voice line | **Default** | `quiet_s` 3 -> 0; the owner's lever stays |
| - | O5 no built-in progress | **Dropped: MODEL** | nothing to build; the facts are readable (and correct after A) |

---

## A. Each subagent's work in a scope of its own; stopping it stops its work (O1 + O4)

### Cause (verified)
- The current scope is one per principal: `scope/Scopes.java:72-73` (`Map<String, String> current`, principal ->
  path), `:119-123` `current(Caller)` keys on `caller.principal()`, `:130-135` `acting()` uses it, `:330` (`open`) and
  `:349` (`use`) `current.put(root, path)`.
- A mind's subagents (`worker`) call the bridge with the mind's own token (one MCP connection per Claude Code session;
  the box's relay adds the token, `mcp/gm/host/src/relay.ts:124`), so for the server all of them are one principal
  `mind:<name>`. Worker #1 and #2 each called `scope open`; the last one moved the current scope for both, and later
  the mind's own calls and worker #4's seven waves landed in `zentix-drone-island`.
- The worker's instruction promises what cannot hold with concurrency: `plugin/almighty/agents/worker.md:16-17`
  "What you make joins the mind's current scope; when the task names a scope, make sure your work lands there".
- O4: `TaskStop` ends only the Claude subagent; the host's `stopTasks` (`mcp/gm/host/src/mind.ts:504-509`) is for a
  whole mind, and nothing maps one stopped task to server work. Its script job 272 was a server artifact stamped
  with the shared scope; nothing stopped it, and with O1 no scope held exactly that worker's work. Note that a
  script job's own `gm.call`s act as the `Caller` captured in `ScriptCalls` (`script/ScriptCalls.java:73`), i.e. in
  the principal's current scope at each call, not the job's.

### Existing levers checked
- `scope open/use` (sticky per principal): the very thing that races.
- `Caller.worker` (`bridge/Caller.java:13`, header `X-Almighty-Worker`, `bridge/Bridge.java:64-65`): a per-client
  worker name that today only keys the call rate. It is the right *kind* of thing (a non-identity component of the
  call taken from the request), but it cannot carry a subagent: all subagents of a session share one MCP connection
  and its headers; the subagent's identity exists only in the host's SDK hooks, which can change a tool's input, not
  the request's headers. So the field travels as a tool argument and becomes a `Caller` component after validation.
- `Scopes.within(scope, work)` (`scope/Scopes.java:107-117`): a per-call thread-local scope; only a chat button's
  click uses it (`act/ChatActions.java:401`). It is lost when work hops threads (a script job's later calls), so it is
  not the carrier here.
- `for` (`mcp/Tools.java:92-102` `withFor`): the precedent for a per-call field that only narrows.
- The host's Agent SDK (pinned 0.3.337): hook input carries `agent_id` "present only when the hook fires from within
  a subagent" (`sdk.d.ts:203-205`); `PreToolUse` may return `updatedInput` (`sdk.d.ts:3038-3046`). In the game's
  transcript `TaskStop`'s `task_id` equals the subagent's `agentId` (`ac857e89ef75192c7`, `af70f3e7087a95750`).
- Model-only alternative (each worker passes a scope by hand): fails the way the boss bar did. Not taken.

### Fix
Widen Scope with one per-call field; the host fills it in for subagents. No new primitive.

1. **Server: a per-call `scope`.** Accepted on every tool and on `/rpc` (`Tools.route` strips it from every tool's
   arguments before the adapter's unknown-argument check, `mcp/Tools.java:154-175, 574`; the schema lists it where
   `for` is listed). `Dispatch.invoke` resolves it on the bridge thread (`ScopePaths.resolve`, own tree only) and puts
   it on the `Caller` as a new component `scope` (where the call acts, not who: rights still come from the token and
   the actors, `Gate.acting`). `Scopes.acting` uses `caller.scope()` instead of the principal's current scope as its
   base; the `for-<name>` child rule still applies. Because it is on the `Caller`, a script job started by that call
   keeps it for its own `gm.call`s (`ScriptCalls` captures the caller), and it stays in the stored params so a call
   re-run after a confirmation acts in the same scope. Rules:
   - missing: made on first use (parents too, `serves` inherited), marked `implicit`, and made nobody's current scope;
   - stopped: 409 `stopped` (only an explicit `scope open` starts it anew), so a stopped worker's later calls are
     refused, beside the fence's in-flight check (`Change.scopeSeq`);
   - another principal's tree: 400, as `scope use` (`:349` check);
   - `scope open`/`use` made by a call carrying `scope` do not move the principal's current scope;
   - `scopes` reports `current` as the caller's acting base (`scope/ScopeMethods.java:69` reads `scopes.current(caller)`
     today), so a worker's `scope list` shows its own scope;
   - prune (`Scopes.MAX`, today stopped leaves only): also drops `implicit` live leaves that hold no live artifact,
     are nobody's current scope and have no child, oldest first. A finished worker's empty scope then costs nothing,
     and a resumed worker (`SendMessage`) simply makes it again.
2. **Host: a scope per subagent** (`mcp/gm/host/src/mind.ts`, SDK hooks passed to `query()`):
   - `SubagentStart` (`agent_id`, `agent_type`): read the mind's current scope (`scopes`, `current`) and fix the
     subagent's path as its child `<slug>-<first 8 of agent_id>`, slug = `agent_type` after its last `:`, reduced to
     `[A-Za-z0-9_-]`, cut to 20 (`almighty:worker` -> `worker-ac857e89`). When the current scope is already at the
     depth limit (6), the subagent shares the current scope (today's behaviour) and the host logs it.
   - `PreToolUse` on `mcp__almighty__*` with `agent_id`: `updatedInput` sets `scope` to the subagent's path, always
     (a value the model gave is replaced: a subagent never acts outside its own scope). With the session's
     `permissionMode` (`bypassPermissions` or `dontAsk` with `mcp__almighty__*` allowed, `mind.ts:132-148`) the hook
     returns `permissionDecision: 'allow'` with it, so the altered input is what runs. The main thread (no
     `agent_id`) is untouched.
   - `PostToolUse` on `TaskStop` (the mind stopping one subagent): `scope stop` of that subagent's path, called with
     **the mind's own token** (as the mind; a stop by the host agent would read as reaching another mind and wait for
     `host.stopped`, `mind/Minds.java:741-750`). `Scopes.stop` cancels its jobs and removes its rules, bots, programs,
     areas and buttons in one tick and fences its in-flight calls. A whole-mind stop already stops the root and every
     child.
   - A subagent that finishes by itself: nothing is stopped; what it left running (rules, jobs) stays in its scope,
     as worker.md asks ("anything that must keep happening is a rule"); the mind stops it by name later.
3. **worker.md**: "Your calls act in a scope of your own that the host sets (`scope list` shows it): one stop of it
   ends all your work; the mind stops it when it stops you." The base (`gm/base.md:41`) keeps "open a scope for it
   when it is planned"; a worker started inside that scope gets its child, so one stop of the game covers its workers.

Known limit, stated beside the code: a subagent's raw `curl` to `/rpc` is not a tool call, so the hook cannot stamp
it; it acts in the mind's current scope unless it passes `scope`. In this game the four workers made 661 bridge calls
through the tools and none by curl (the mind's own 26 curl calls are its own and need no stamp).

### Criteria
1. Architectural: the scope a call acts in becomes a property of the call (like `for`), so concurrency inside one
   principal is correct by construction, not by model discipline; stop and fence need no change.
2. Universal: every mind, every kind of work (builds, rules, jobs, bots, areas, a script's own calls), any mode.
3. Abstract: one optional field with the scope methods' own resolution and fence rules; the host uses the harness's
   own subagent identity. No mode is named.

### Player / owner
- Player: "stop the screen" stops the screen's worker and everything it started, and nothing of the drone. `/gm stop`
  still stops everything serving them (worker scopes inherit `serves`).
- Owner: scope lists show one child per worker (`…/worker-ac857e89`) with its jobs, rules and spend; undo of one
  worker's scope reverts only its changes.

### Tests
- Unit `ScopesTest`: two calls of one principal with different per-call scopes act in two scopes; the principal's
  current is unchanged by them and by an `open` carrying one; a stopped per-call scope is 409; another principal's
  is 400; `for` a person still lands in the `for-` child; prune drops an empty implicit leaf and keeps one with a
  live rule or a child.
- GameTest `GmScopeGameTests`: one mind, two concurrent builds with per-call scopes A and B: each change and job
  carries its own scope; a script job started in A acts in A on its own `gm.call`s; `scope stop A` cancels A's job
  and removes A's rule in one tick, B's keep running; a call in flight for A after the stop places nothing; a
  confirmed call re-runs in its scope.
- Host `host.test.ts` (fake SDK): a subagent's almighty call gets its `scope` (a model-given one is replaced); the
  main thread's does not; `TaskStop` of that task issues `scope stop` for exactly its path with the mind's token; a
  finished subagent's scope is not stopped. The fake cannot prove Claude Code applies `updatedInput` to MCP tool
  calls: one real-CLI check (`trial-server` skill, a worker's `build` lands in its scope) goes with the PR.
- `ToolsTest`: `scope` is accepted on every tool and listed where `for` is.

---

## B. The owner of work hears when the server changes it on its own (O2)

### Cause (verified)
- `rules/Rule.java:485-496` `turnOff` (budget, errors, flood) posts `rule.off` to `system` only (`:495`); so do
  `end` (`:281-292`, a planned end), `rule.held` (`:447`), `rule.resumed` (`:458`), `rule.slow` (`:200`).
- The host delivers a mind its own inbox `mind/<name>` (`mind/Host.java`, `host.poll`), never `system`. The rule's
  event carries `scope` (`Rule.who()`), so its owning mind is known (`mind:<m>` root), but no code uses it.
- The mind then answered from memory: "Дрон и экран остаются как есть" (14:25:39). The base already asks it to check
  before stating a fact (`gm/base.md:28-31`), so the wrong sentence is also MODEL; but the mind had no way to *learn*
  in time, which is ours.

### Existing levers checked
A mind can compose this itself: a rule `on: system/rule.off` with `when` on `scope` and `then deliver mind/<self>`
(`docs/architecture/scripts-and-rules.md:72-74`, `RuleActions.deliver` `rules/RuleActions.java:76`). It works, but
every mind would have to create the watcher before its first piece of work, in every session, which is exactly the
"remember to keep it" discipline that failed with the boss bar; and the watcher rule itself can be turned off
silently. The ownership is already in the data (`scope`), so routing by it is completing the Scope primitive, not
adding policy.

### Fix
**One routing point**: `Minds` listens on the `system` stream (`Streams.listen`, as rules do) and appends an event
that carries `scope` and `unasked: true` as a note on `mind/<m>` when that scope is in the tree of live mind `m`
(`ScopePaths.within(scope, m.root())`). The note uses the existing note path of the confirmation outcome
(`policy/Decisions.java:68-75`: append on `mind/<m>`, then `noted` with its actors) and carries nobody
(`Gate.Actor.FLOOR`: no person's authority rides on it, as a timer's note). `unasked: true` is set where the server
changes the state of work by itself, not in reply to a call:
- `Rule.turnOff` (`rule.off`: budget, 10 errors, event flood, off-thread event; with `reason` and the numbers);
- `work.held` (`feed/GmCommand.java:350-364`; jobs and rules held for a lost right). `Rule.hold`'s own `rule.held`
  (`rules/Rule.java:447`) stays unmarked: the same hold already produces `work.held` (`:449`), so a mind gets one
  note per hold, not two; `rule.resumed` (`:458`) is marked (nothing else tells the resume);
- a job that ends `failed` with no call waiting on it (`work/Jobs.java:342-357`), and a bot or bot program the
  server removed by itself.
Not marked: replies to a call; planned ends (`Rule.end`: limit, expiry, a scope stop someone asked for); `rule.error`
(the `rule.off` that follows carries the last error); `rule.slow` (owner's files only); `stop` (the host already gets
control items). Budget holds (`limit`) hold the mind's deliveries, so a note could not reach it; they stay on
`system` and the status line. The criterion is one property marked at the source; the routing is one place, so a
new kind of unasked change only marks its event. The event's shape on `system` is unchanged except the field.

### Criteria
1. Architectural: ownership (Scope) decides who hears about work; one routing point on the existing stream.
2. Universal: any rule, job or held work of any mind, any mode.
3. Abstract: no event is special-cased by meaning; the criterion is "the server changed the state of work it was not
   asked to change", marked at the source and routed by ownership in one place.

### Player / owner
- Player: the GM can say "the screen stopped: it took 63 ms over 20 ticks against 2 ms; I can make it lighter or
  leave it off" instead of claiming it still runs.
- Owner: nothing new to read; `system` and the log stay as they are. Each such note costs one mind turn.

### Tests
- GameTest `GmMindGameTests`: a mind's rule over its budget turns off; `mind/<m>` gets exactly one `rule.off` note
  with `reason`; a rule ended by `limit` gives none; a rule in a non-mind tree (`agent:x`) gives none; a closed mind
  gets none.
- GameTest: a mind's rule held for a lost right gives exactly one note (`work.held`), and its resume one
  `rule.resumed`; a mind's script job that fails with nobody waiting gives one `job` note; a job that ends `done` or
  is cancelled by a call gives none.

---

## C. Where server settings live is findable (O3, and the general question)

### Cause (verified)
- `settings.toml` is the mod's config (`config/almighty-common.toml`) by `file`'s name for it
  (`policy/ConfigFiles.java:366`); any agent reads it, and writes it when the owner asks (`:369-400`; the write
  check at `:388-391`). `[voice] player_minutes_per_hour` is in it.
- `file search` covers the manual and the document tree only (`documents/FileTree.java:681-708`), not the owner's
  tables (`TABLE_FILES`, `:73`), though the root `list` shows them first (`:633-638`). So `search voice` returned
  only manual pages, and the mind concluded "the limit is in the host's settings, which I cannot reach".
- The base lists the settings files without the settings file: `gm/base.md:127-129` "Settings and tables are files
  (`policy.toml`, `profiles/`, `effects/`, `datapacks/`, `packs/`, `rights/roles/<player>`)". The root list hint
  (`FileTree.java:675-676`) says "rights/ and the owner's tables" without names.
- What the mind did (transcript 13:06:08-13:06:24): read `policy.toml` by curl, `file search voice`, `status`,
  `events`; never `file list` (the base says "`file search` …, else `file list`", and search had answered).

### Answer to the general question
Yes: this is general knowledge, not a voice hint. The mind needs one fact for every setting: "every setting of the
mod and every table the owner keeps is a file at the root of `file`; search finds words inside them; the result of a
write says who may make it". A voice-specific line would be policy text for one feature and would rot. The mechanism
half is that `search` must cover everything `list` shows to that reader, so that "search, else list" never returns a
false negative.

### Fix
1. `FileTree.search` also searches the owner's tables the reader may read (through `FileTables`, the same `Tables`
   hook `list` uses), each hit with its path and matching line (`settings.toml` / `[voice] player_minutes_per_hour =
   10`). One search over one tree; no second index.
   Bounded like the rest of search: at most `MAX_FOUND` hits, and files over a size bound (large datapack files)
   are skipped, so the bridge thread does not read without limit.
2. The root hint (`:675-676`) names the tables instead of "the owner's tables": `policy.toml`, `settings.toml`,
   `norms.md`, `world.toml`, `rights/`, `effects/`, `profiles/`, … (names only; what lives where is in the files and
   the manual, so the hint cannot go stale; e.g. `[quotas]` and `[defaults]` are in `policy.toml`, `Policy.java:158,
   354`, while `[voice]`, `[minds]`, `[work]` are in `settings.toml`).
3. `gm/base.md:127`: "Every setting and table is a file at the root of `file` (`file list` names them, among them
   `settings.toml`, the mod's settings file, and `policy.toml`); find a key with `file search`. A write the owner
   asked for applies; anything else says who can allow it." No feature named, no claim about which key is where.

### Criteria
1. Architectural: one search over everything a reader can list (completes the File primitive); the base states the
   File primitive's layout once.
2. Universal: every setting, every server, any future key.
3. Abstract: nothing about voice.

### Player / owner
- Owner/player: "raise my voice minutes" -> the GM finds `[voice]` in `settings.toml`, writes it on the owner's word,
  and says the new number. Asked by a non-owner, it says the owner can allow it.
- Owner: no new file; the settings stay where they are.

### Tests
- Unit `FileTreeTest`: `search voice` at the root returns `settings.toml` with the `[voice]` line; a reader denied a
  table (a `file:` drop, `FileTree.hide`) gets no hit from it; the root `list` hint names the tables.
- The base sentence has no unit test (text); it is covered by the base's existing checks (`export_skills.py --check`
  for the generated copy) and should be a radar scenario ("owner asks to change a mod setting").

---

## D. A person is one actor whatever their name string (O6)

### Cause (verified)
- `policy/Gate.java:351` `record Actor(UUID person, String name, String via, Set<String> drop)`: record equality
  includes `name`.
- `policy/ConfigFiles.java:292-294` asks the owner's confirmation with the requester name literal `"the owner"`;
  the re-run builds `new Actor(running.requester, running.requesterName)` (`Gate.java:519`), and `acting()` adds it
  when `!all.contains(asked)` (`:537`): ZentixUA and "the owner" are the same UUID but unequal, so the call reads
  "ZentixUA (owner) with the owner (owner)" (`Gate.as`, `:590-595`). The confirmation's outcome note carries the same
  actor (minds.md "a confirmation's outcome: whom the asked call acted as"), which is why it stayed until ~13:21
  while the mind was busy.

### Fix
`Actor` equality and hash on `(person, via, drop)`; `name` is a label. And `ConfigFiles` passes the requester's real
name (`a.caller()`'s ticket name) instead of the literal. Not a mechanism change: a correctness bug in an existing one.

### Criteria
Correct identity in the gate, every call, every mode; no special case.

### Player / owner
Results and refusals read "as ZentixUA (owner)".

### Tests
Unit (`GateTest` or the minds test): two actors with one UUID and different names are equal; GameTest
`GmMindGameTests`: an owner-confirmed profile write re-run labels `as` without " with ". Equality also dedups actors
elsewhere (the actors a delivery carries into `Minds.handed`/`acting`): the minds tests that join actors run with two
names for one UUID and expect one actor; the real-name fix in `ConfigFiles` stands on its own either way.

---

## E. Scripts: the manual names the form every reader may use (O7)

### Cause (verified)
- A one-shot `script`'s `gm` is `ScriptCalls` (off the server thread, `gm.call(...)`, game objects only inside
  `gm.sync`, `script/ScriptCalls.java:25-30, 159-170`); `ships()` is on `ScriptApi` (`script/ScriptApi.java:104`), the
  rule's `gm` and the `g` of `gm.sync { s, g -> }`. That split is deliberate (thread safety).
- **Our note tells agents the wrong form**: `src/main/resources/data/almighty/almighty/notes/mods/sable/ships.md:12-13`
  "`gm.ship(name)` / `gm.ships()` in a `script` … e.g. `script {code: \"gm.ships().collect …\"}`". Worker #1 did
  exactly that: `MissingMethodException: … ScriptCalls.ships()` (12:32:31).
- `world/Ship.java:68` `JsonObject describe()` hands Gson elements to Groovy inside `gm.sync`; `GroovyCastException:
  Cannot cast object '3632.95' with class 'com.google.gson.JsonPrimitive' to class 'java.lang.Double'` (worker
  transcripts). `gm.call` and `gm.sync` *results* are already converted (`Json.toJava`, `ScriptCalls.java:94, 182`);
  only values used inside the block are not.

### Fix
- Fix the note to the form every reader may use: `gm.call('ships', [name: '…'])` in a script (the bridge method
  `ships`, `Api.java:351`, returns plain data through `Json.toJava`), and `gm.sync { s, g -> g.ships() }` only for the
  owner's code (`gm.sync` is refused 403 `owner_only` below the owner unless the script is approved,
  `Api.java:508-516`).
- A missing method on the script's `gm` answers with where game objects are (`methodMissing` on `ScriptCalls`:
  "`gm` in a script calls bridge methods: `gm.call('<method>', [...])` (here: `gm.call('ships')`); game objects
  directly only in the owner's `gm.sync`"), the allowed form an error should name.
- No change to `Ship.describe()`: it is an interface method the bridge also uses (`world/Ships.java:71`); with
  `gm.call('ships')` scripts get plain values already. The cast errors came from reading `describe()` inside
  `gm.sync` (the owner's code); the note says to read ship facts through `gm.call` and keep `sync` for changes.

### Criteria
Universal for every script and mod lever; no new API surface; it fixes our wrong text and makes one error name
the allowed form.

### Player / owner
Fewer failed script rounds (seconds to minutes of worker time each).

### Tests
Script test: `gm.ships()` in a one-shot script fails with a message naming `gm.call('ships')`; `gm.call('ships')`
returns plain maps (stub `Ship` where no ship mod is installed). `export_skills.py --check` keeps the plugin copy of
the note in step.

---

## F. The eye view shows map art (O8)

### Cause (verified)
`view/EyeView.java:30-31, 83-110`: entities are drawn as coloured boxes by kind; an item frame holding a filled map
is a small box, never the map's picture; and an invisible entity is not drawn at all (`:86` filters
`!e.isInvisible()`). The game's screen used `Invisible:1b,Fixed:1b` frames (worker #2's summons), so the eye view drew
only the wall behind them: black. `MapView` is a top-down terrain render from blocks
(`view/MapView.java:23`), it does not read `MapItemSavedData`; the analysis' "map colours are already read by
MapView" is not right.

### Fix
In `EyeView`, an item frame (and glow frame) whose item is a filled map is drawn as a textured quad from that map's
`MapItemSavedData.colors` (128x128 `MapColor` ids, through the same id-to-RGB the block path uses), oriented by the
frame's facing and rotation, **also when the frame is invisible** (a player still sees the map on an invisible frame).
Server-side data only; no client part. A frame with any other item keeps today's handling.

### Criteria
Completes "see what a player sees" (World primitive) for vanilla content used on every server (map art, screens,
signs-as-maps); no mode named.

### Player / owner
The GM can check map art and map screens by eye before saying it is done.

### Tests
GameTest `GmViewGameTests`: an **invisible, fixed** frame on a wall holding a map whose colors are set to one colour;
the eye view's pixel at the frame's centre has that colour; the same with a visible frame; a frame with a non-map item
keeps today's look.

---

## G. No fixed wait before a line reaches the mind (O9)

### Cause (verified)
`GmConfig.java:105` `[minds] quiet_s` default 3; `mind/Host.java:207-224` `gathering()` holds every person's `line`
while the newest is under 3 s old (at most `QUIET_MAX` = 4 windows, `:45`), whatever its input. Its purpose: lines
sent in quick succession reach the mind as one turn. Measured in this game: 55/55 lines held 3.00-3.21 s, **0
merges** (48 voice, 7 typed).

### Existing lever
- `quiet_s` is an owner setting in `settings.toml` (0: off).
- The host already streams lines into a running session (`mcp/gm/host/src/mind.ts:229` `push`: a line that arrives
  while a turn runs is queued into it), so a second line a few seconds after the first is not lost or delayed by a
  turn; it only does not share the first turn's start.

### Fix
Default `quiet_s` to 0; keep the setting for owners whose inputs split one thought into several fast lines (a relay
that cuts long messages). No new flag: a "whole line" marker set only by the voice input would be a voice check under
another name. If a later game shows typed or relayed fragments each starting their own turn, raise the default
again with that measurement.

### Criteria
Universal (every input), no mechanism added; the window stays as an owner's lever (principle 2: every number is an
owner's default).

### Player / owner
About 3 s faster first reply to every line (median 14.9 s -> ~12 s on this game's numbers).

### Tests
Existing `Host` gathering tests keep covering `quiet_s > 0`; one test that with the default a line goes out on the
next poll. The trade-off (merges lost) is a live measurement, not a CI check: the next game's analysis counts lines
that arrived within 3 s of another.

---

## Dropped: O5 "no built-in progress" -> MODEL

- There is a built-in progress bar for the work the server can measure: `feed/Status.java:271-303` shows each player
  a boss bar for the newest build or undo job made for them, with its percentage (`Job.progress`,
  `work/Job.java:188-193`), and removes it when the job ends.
- Everything else (stages of a worker's task, waves, a flight test) has no measurable progress the server could
  show; a bar for it is presentation the agent chooses (Artem's "boss bar per task" is his norm, i.e. policy).
  Building a per-scope bar would encode one way of showing work; the owner's criteria exclude it.
- The facts such a policy needs are readable today: `scopes {name}` (per scope: items by kind, `running`, spend,
  tick time, newest change), `job` (state, progress), `rule list`, the `job` event on `system` when a job ends
  (`work/Jobs.java:354-357`). After fix A they are also *correct per worker* (today they were mixed).
- What failed was the model: worker #4 was briefed "Boss bar gm:base «Удар по базе: волна N …»" (its first message)
  and made none for 2.5 min; worker #1 left "этап 2/6" for 23 min and said "готов!" while the island still climbed
  (and the mind caught it). Missing knowledge, if any: none in our notes; the brief carried the norm.
- What we do not add: a built-in bar, a "status text" API, or a host-side progress renderer.

## Not ours, not re-proposed
Worker model and voice quota defaults (PR 646); Incoming's stuck impact queue (INCOMING); STT errors.
