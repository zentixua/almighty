# TARGET ARCHITECTURE: bringing Almighty to the vision

Phase 3 of the Vision plan, 01.12.2026. Working notes, not a repo document. Yardstick: `docs/VISION.md` from
`claude/project-thread-h6zxdj` (PR #181). Inputs: `AUDIT.md` (+ details), `QUESTIONS.md`, `SPIKE-rights.md`,
`SPIKE-scale.md`, `SPIKE-levers.md`, `SPIKE-words.md`. Code: `main` at 0a74086.
`J/` = `src/main/java/ua/zentix/almighty/`. "(guess)" = not measured. The Russian draft for Artem is
`ARCHITECTURE-DRAFT.ru.md`; it says the same thing in fewer words.
**Revised after the independent review** (`REVIEW.md`): every finding is answered in the "Review response" section
at the end of §4; the new decisions are ADR-14 (owned zones) and ADR-15 (two decision points).

**Design rule (Artem, 01.12):** few abstract levers that a strong model combines into anything; code only for what the
model cannot guarantee (rights, undo, server stability) or cannot reach; every limit is an owner-liftable default in the
rights table; only "the server never crashes or corrupts the world" and "the owner can always stop and undo" are
hard-wired.

---

## 1. The core: seven concepts and one pipeline

Everything in the mod is one of these seven things. A feature that does not fit one of them is either a new lever (rare,
justified by "nothing else reaches it or it prevents errors") or a mistake.

| # | Concept | What it is | Contract (what code guarantees) |
|---|---|---|---|
| C1 | **Subject** | Who speaks: a verified player with a role, an unverified guest, an agent acting unasked, a rule's creator, the owner, the console. Always paired with the **GM** (agent) that acts. | Identity is verified by code (UUID, `identity` mode, proxy, Floodgate); what cannot be verified is a guest; a ticket or lease only *narrows* to that player; nobody grants more than they hold; the GM never widens rights. Identity is computed **upstream** of the table, never authored as rows. |
| C2 | **Effect** | What an action does, read from the real parser (or, for a GM-driven actor, from the world event it causes): kind, target (self / others / entities / world), places, amounts, content facts, **undoable** (journal / partial / none). | Every action of every lever is classified before it takes effect. Kinds are **data** (`data/<ns>/almighty/effects/*.json`, owner overrides); mods and datapacks add kinds without code. `undoable` is **effect-table data per kind**, each value backed by a CI GameTest that performs the kind and reverts it; every revert result also reports what it actually restored (runtime truth: unloaded chunks, mod containers, picked-up drops). |
| C3 | **Rights table** | One table of rows `who × agent × kind × where × how_much × grant × ask × source × until`, one pure traced evaluator. | Every decision on every path is this evaluator. Outcomes: run, refuse (with what is missing and who can allow), ask whom (owner / admin, only as an authored or default row; with no decider online the ask becomes a refusal that says so), over limit (429, never a question). `where` sources: policy zones, **owned zones** (a player's or the owner's declared place, a document), claim mods. |
| C4 | **Change** | A journal unit: everything one action (a call, a rule fire, a bot program minute, a GM pack's function minute, a file write) did, as typed records. | Every action with effects runs inside a change. Revert is conflict-aware, newest first, all or nothing; a change that cannot be fully recorded says so. The owner can always revert any change and everything an agent did since T. |
| C5 | **Request** | The unit of conversation: a player's addressed words, or a system wake from a rule, waiting for an answer, held by one worker (one harness process serving requests) at a time under a lease. | Lives in the mod until answered or told; never lost silently; never answered twice; whoever holds the lease may always reply to its subject; rights are evaluated live at each call. |
| C6 | **Document** | Any file that holds words or settings: policy, profiles, world settings, owned zones, GM roles, norms, notes, scripts, grants, GM pack files, memory projects. | Written only through one store: validate → compare-and-swap → atomic write → reload, with **its own history per document** (kept by count, in the document's own root: config or world) and a record in the current change pointing at that history (so `undo {change}` restores it). Journal retention never erases document history. Who may write which document is a row in the table. |
| C7 | **Lever** | A way to act: body (bot), command/function, code (script), reaction (rule), plus stability helpers (build, area, job, views) and bookkeeping (say, notes, memory, file, requests). Datapacks are files written through `file` and enabled through the wrapped vanilla `/datapack`; resource packs are the one added mechanism (vanilla has no command to push a pack). | A lever only opens a path; it never encodes a scenario. Every lever enters the pipeline at one of its two decision points. Mod-specific code only opens a lever onto that mod's content (`compat/`). Rules are lever state (in memory, persisted when asked), exported with the documents, undone by action inverse, not documents. |

**The GM (agent)** is a composite, not an eighth concept: a token (C1), a rights frame = ceiling, floor and its own rows
(C3), a role document plus names and display name (C6), routing (by name, `/gm @gm`, or default). Several GMs share
memory, agreements and the journal: one being, several faces.

**The one pipeline, two decision points.** One table, one change, two places where the table is asked:

- **(a) At the call** (today's `Dispatch` choke point, completed): bridge calls, MCP, chat-button clicks, rule
  actions, wakes, setup clicks, owner console actions that change the world. Steps 1–7 below.
- **(b) At the world event**, for **GM-driven actors** whose actions are not calls: bots (inputs are packets) and, once
  lifted for non-owners, functions of GM packs. Their world interactions are decided at the loader's existing
  interaction events (block break/place, entity attack/interact, use item: the events `NeoForgeEvents`/`FabricEvents`
  already map to places) as effects with the **driving subject's** rights (the bot's or pack's creator, capped by the GM's
  frame), inside that actor's per-minute change. This replaces today's bot zone check at `Role.ADMIN`
  (`J/bot/Bots.java:450-455`), which ignores the requester's role, claims and others' things. Command writes inside a
  pack function fire no interaction event, so point (b) does not cover packs yet: **GM packs are owner-only, as `code`
  is** (a datapack is level-2 code run every tick by vanilla), until a run-time hook in function execution is designed
  and measured. Packs' functions run inside a per-minute change for undo either way.

Steps at point (a):

1. **Authenticate** the transport (token, origin, address range) → caller.
2. **Subject**: identity and role (C1), the request's player if a lease or ticket is bound, the GM's frame.
3. **Classify** the action into effects (C2) with the source it will run as.
4. **Decide** with the table (C3): run / refuse / ask / limit, charging `how_much` all or nothing.
5. **Order**: holds for places, the global lane for world-wide kinds (derived from C2, not lists).
6. **Run inside a change** (C4) on the server thread within the tick budget or as a job.
7. **Answer**: result with honest facts (what ran, what undo can restore, conflicts), receipt to the player, the
   action log in memory, the audit line.

**Hard-wired, outside the table (a closed list).** Anything not in this list is a row or a named default.
- Stability: radius-0 tickets and chunk caps, tick budget and the lag guard's crash part, script deadline and
  `MAX_SCRIPT_MS`, rule self-disable, the crash deny list (`forceload add`, `save-off`, `save-all flush`, extreme
  `tick rate`, compat-declared unsafe regions such as Sable plots, JVM exit/threads/processes in scripts), the serialised
  off-thread reload, bounded bridge queues, command and line caps, never swapping a running jar.
- Owner control: `/almighty stop` and undo always work; the owner ceiling is raised only from the console; the last
  owner cannot be removed; `/almighty …` commands are refused to agents through the command lever (policy and agents
  are the owner's; the GM changes them only through documents with origin friction, so it never widens its own rights).
- Code-equivalent levers are owner-only by default (liftable rows, but listed here because lifting them equals host or
  server-wide access): `code` (scripts), GM datapacks (vanilla runs their functions at level 2 every tick, outside any
  call; recipes and loot tables can output never-give items).
- Trust plumbing: identity verification; tickets only narrow; internal markers are stripped from incoming parameters;
  the `[Almighty]` consent channel cannot be forged; the base cannot be overridden by data.

---

## 2. Every vision item mapped onto the core

### Idea and layers

| Vision item | Maps to | Target state |
|---|---|---|
| Idea: an AI GM for any world; people decide in words who it is and what it does | C6 (roles, norms, policy as documents), C3 (rights in words → rows via owner origin) | A world starts on a profile template; the owner changes GM role, norms and rights in words; the table and documents carry it. |
| L1 Core: a player's body at packet level | C7 body lever | Kept (bots, `payload`, compat drivers). New: bot world interactions decided at decision point (b) with the driving subject's rights (claims, owned zones, others' things); bot programs run inside a per-bot-minute change (C4). Disguise is a row `bots.disguise` (default: refused, visible when lifted). |
| L1: commands | C7 command/function, C2 effect reader | Kept; decided only by effect (legacy path deleted). `give` becomes an alias of `command give @s` and is retired. |
| L1: code inside the server | C7 script, C3 row `code` (owner default) | Kept; approved-by-SHA scripts become a document with history plus a row (`scripts.run`, pinned hash). Script guard by Groovy AST customizer instead of regex. |
| L1: reactions "when X, do Y or wake me to think" | C7 one rule lever + C5 system requests | `rule {event, when?, then: [cancel | say | command | script | emit | wake]}`; each action checked as the creator's right at every fire; every fire inside the rule's change; `wake` opens/joins a system request. |
| L1: datapacks and resource packs | `file` paths + wrapped vanilla `/datapack` and `/reload` (stability wrappers, ADR-8), C6 documents | GM packs under `<world>/datapacks/almighty-*` as documents; **owner-only by default** (code-equivalent, B1); fenced paths; everything a pack defines (recipe and loot outputs, function bodies, tags it joins) classified at write time so lifting the row later has kinds to decide; reload through the serialised off-thread wrapper. Resource packs: the one added mechanism (vanilla has no push command), served on the game port if the E6 spike confirms it, re-pushed on join. |
| L1: mod code only opens a lever | `compat/` modules declare levers and unsafe regions; mod hints are notes served only when the mod loads | Sable's plot refusal and IA/Sable hints leave core. |
| L2 Boundaries: one rights table | C3 | One evaluator replaces Gate, Effects.allowance, Decide, Confirmations, ContentLimits refusals, Quotas/limits, zones, ask_admin, ownerAsk, teleport partner, level pre-check. |
| L2: journal and undo | C4 | One undo (job undo deleted); coverage extended to globals, block entities, kills, rule fires, bot programs, files, packs; bounded by age and bytes, not count. |
| L2: code-enforced, no text gets around it | Pipeline + C1 contract | All sources of action pass the pipeline (chat buttons and rule commands included; today's bypasses closed). |
| L3 Base: one instruction for every GM and world | Base text in the jar, hash-pinned, not a note | A **core** that fits the MCP instructions verbatim (they are capped under 3,000 characters and are the only text every MCP harness loads), hash-pinned; the rest as the first note and in the plugin's skill; the runner puts it in the system prompt. Datapacks cannot replace it. |
| L3: act at once, do not nag, re-ask or invent bans | Base content + C3 (questions only from rows) | Base lines fixed (owner asking is permission, stop means stop, tell a victim, norms beat role, another GM's promise is a fact to check); replay labels count a needless question as failure. |
| L3: do not deceive about real things; fiction in a role is fine | Base + server facts | Undo, rights, costs come from the server (result facts, `status`, receipts), not prose; base lines on costs and own nature. |
| L3: base outranks everything below | Prompt stack order + C6 fence | Order: base → GM role → norms → notes → request context. The role travels as the first block of the request context (not in the system prompt), so one warm pool serves every GM. Words cannot edit the base; datapacks cannot shadow it. |
| L4 People's words: role per GM from templates, edited in words | C6 role documents | Templates `data/<ns>/almighty/roles/*.md` (Companion, Chaos, Server helper, Story master, Game host); the GM's copy `config/almighty/roles/<gm>.md` with history; edited by owner origin. |
| L4: agreements, memory | Memory in the mod (kept) | `keep_private` becomes a parameter of the mod's contract (on `say`/`requests.done` with a lease; absent = the documented server default) so every harness supplies it; the flag only rises, rule 0 stays in code; the agreement gate is an optional runner feature, not a mod guarantee; word lists deleted after E7 measures the runner path. Memory is exported with documents; it gets history and undo through `memory.*` (forget, drop), not per-write file history (cost). |
| L4: server norms; notes from mods | C6 (norms document kept as the model), notes | Kept; mod notes served only when the mod is loaded. |
| L4: several GMs, each with its own role and rights | GM composite | `[agents.<gm>]`: names, display name, role, ceiling/floor, own rows (`agent` column); shared memory; routing by name or default. Base line: another GM's promise is a fact to check. |
| L4: words never grant rights | C3 + C6 origin friction | Only rows grant. Owner words can *propose* a time-bound row: from another origin it applies after a server-rendered summary and the owner's own click; from the owner's own request or the console it applies at once, and the owner **always** gets a server-rendered receipt of the row with [Undo] (the row is the GM's reading of the words, which others' text in the context could steer). |

### Principles

| Principle | Maps to | Target state |
|---|---|---|
| P1 Mechanism, not policy | C7 + C2 data kinds | Every scenario- or mode-bound mechanism in §3 is absorbed into a lever, a kind or a row. A new lever only when no composition expresses the need, or as a guarded form naming the error it prevents. |
| P2 No hard-wired bans; only two hard rules | C3 defaults + the closed hard list (§1) | ~30 product constants become named defaults in the profile/policy (`[defaults]` / `how_much` rows); stability caps stay in one named list. "Others' property" closed by default through owned zones and claims (ADR-14). |
| P3 Rights come from who speaks | C1 | Kept; click teleport bypass closed; system wakes act with the creator's rights. |
| P4 Within rights at once; above: one line who can allow | C3 outcomes | Refusals keep `missing`, `who_can_allow`, `plain`; ask_admin and ownerAsk merge into the `ask on_refuse → whom` column. |
| P5 Undo is the net; what undo cannot restore goes to the owner | C2 `undoable` + default row | Default row: `undoable = none` and target others/world → `ask on_allow owner` (not for the owner's own request); no decider online → refusal naming who can allow and that they are not online, the ask kept in the inbox, the request closed with that line. Lifted per profile (minigames, PvP) by rows. Requester questions deleted; `confirm_first` stays as the owner's own opt-in. |
| P6 Everything is files and words with history, undo, portability; who may change what = the table | C6 + C4 file records + C3 file kinds | One store for every document; `undo {change}` covers files; history per document by count, independent of journal retention; export/import manifest without secrets with an identity-mode marker (a mode change refuses the import; name mapping deferred); memory exported, undone through `memory.*`; writes as kinds `file.<area>` in the table. |
| P7 Rules visible to those they concern | C3 view | A player view generated from the table: what may the GM do to me, which defaults were lifted and by whom, which places are owned and closed; join line when a lifted row concerns players (disguise, pranks, zones); `notify_victim` wired or deleted. |
| P8 One being at any scale | C5 + shared state in mod | See Scalability. |
| P9 Depends on no one: one jar, any harness with all its tools | MCP both eras, OAuth, notes→plugin (kept) + harness boundary | Runner guidance moves into mod notes; harness tools isolated by environment (hardened unit + per-session sandbox), outputs enter the world only through levers. |

### Scalability

| Item | Maps to | Target state |
|---|---|---|
| Goal: same being, equally good at 1/5/100 | C5 + mod-held state + measured radar | "Handles N" is a measured README figure from the per-release load test. |
| S1 One being: shared state in the mod | Base, roles, memory, agreements, action log, journal in the mod | Runner prompts, budget window and limits move into the mod or are rebuilt from the ledger; base and role re-read on change. |
| S2 Many hands: count by budget and hardware only | Runner: stateless warm pool | Pool sized from free RAM (~220 MB per process) and budget; every lane (front, master, consolidator) inside one pool bound; bridge lane sizes become config defaults. Kept sessions stay the default until the long-conversation recall gate passes (I7). |
| S3 One world: the mod settles conflicts | Pipeline step 5 derived from C2 | Holds for any effect with places; global lane for any kind with target `world`/none (mods and datapacks join via tables); 409s per request type counted as a load-test gate; entity holds deferred until a real conflict shows. |
| S4 Nothing lost, never two answers | C5 contract | Ticket lives as long as its request; every drop is told; `answered up to k` persisted; leases as today. |
| No ceiling from our side; player sees which limit and place | C5 status + named defaults | Open reason set (`workers`, `budget`, `model_limit`, `tps`, `capacity`) per worker; shown when every live worker is limited; every number is a default or a named crash guard. |
| Load test with bot players every release | Proof epic | Release step: stub 10/50/100 + one real run; figures into release notes and README. |

### Limits

| Item | Target state |
|---|---|
| Minecraft's limits (types at startup; client code only via the client part) | Respected: no registry entries; resource packs and the optional `almighty:ui` channel are the client paths. |
| Rights guaranteed for the bridge only; harness tools isolated by environment; code-in-server = host access, owner by default | Shipped runner: own OS identity, hardened unit, sandbox per session in `dontAsk`; docs section "your app's own tools"; `code` row owner-only by default; the approve line says "including code on this machine". |
| Outside-world actions not journaled | One sentence in the same docs section; results never claim otherwise. |

### How we prove it

| Item | Target state |
|---|---|
| What code holds is tested in CI | GameTests re-baselined on a by-effect profile; invariant tests per contract (C1–C7), including the rights differential harness and the stop/undo guarantees. |
| AI quality radar, repeated runs, judge checked against people, gate vs last release | Radar over scale, role, kind (from effect kinds), who asks, mods, time span; more cells × 2 repeats; Cohen's κ of the judge against ~50 human-labelled runs; `--compare <tag>` gate. |
| Main signal is live games | Friction metric and audit kept; shadow lines of decisions kept in audit for review. |
| Not promised (secrets, pranks, counts beyond measured, noticing moments) | Base and docs say so; no code pretends otherwise. |

---

## 3. What each current mechanism becomes

**K** = kept, **A** = absorbed (by what), **D** = deleted.

### Rights and safety

| Mechanism | Fate |
|---|---|
| `EffectReader` over `CommandWalk`, data effect tables, owner override tables | **K** (C2 core). Gains `undoable`, content kinds, prank/harm thresholds as table properties, size/reach arguments. |
| `Decide` (pure, ordered, traced; `/almighty check`) | **A** by the table's evaluator, which keeps its shape and trace. |
| `Gate` node map, `Node` enum defaults | **A**: methods become kinds of their own (`observe.players`, `bots.admin`, `speak.all` …) with default rows from data; not folded into effect kinds (spike: 61/364 cells move, 9 nodes homeless). |
| `Effects.allowance`, profiles' role kinds and `max_level` | **A**: compiled into rows (C3). |
| Role ladder (`Role`, `Roles`/`roles.json`, plugin `almighty.role`, ops, owners, presets) | **K** as the identity layer upstream of the table (C1). |
| `kind-grants.json`, `/almighty grant`, ownerAsk's [Members, tonight] | **A**: time-bound rows (`until`, `source`) in the grants document. |
| `Confirmations.SAFE`/`SELF_ONLY`, `needsRequester`, `onlySelf`, requester questions, level pre-check, `ADMIN_ONLY`, `askAdmin` | **D** with the legacy path. |
| Teleport partner (P10) | **D** with legacy. An `ask → target` kind is deferred until a second use exists. |
| `confirm_first`, `ask_admin` | **A**: the `ask` column; keyed by effect kinds (migrated from command roots/method names). |
| `OwnerAsks.ownerAsk`, `Decisions`, `Prompts` (one-line owner ask, digest, inbox) | **K** as the delivery of `ask` outcomes. Fixed flows generalise: `[Members, tonight\|always]` become duration buttons whose values are a row's `until`; `[Deny]` until 06:00, the 10-minute digest and 6 asks per hour become named defaults. No decider online → refusal + inbox (B3). |
| Map reset question | **A**: the `undoable = none → owner` default row. |
| `ContentLimits` (never_* tags, NBT, components, `data … block`, place, loot) | **A**: the classifier stays (parser-based), it emits kinds (`blocks.data`, `items.custom`, `summon.boss`, `world.place` …) instead of refusals; the table decides. Tags stay as classifier data, fenced from GM packs. |
| `[quotas]` + profile `[limits]` + live caps | **A**: one `how_much` column: `rate(counter, n, window)`, `max`, `live(counter, n)`. |
| Zones (deny nodes, `agent_may`) | **A**: the `where` column keyed by any kind ("no explosives at spawn" becomes writable). |
| Claims (OPAC, FTB Chunks, Common Protection) | **K** as one `where` source beside **owned zones** (ADR-14), the mod's own source that needs no other mod. |
| `DenyList` | **Split**: crash entries stay hard (closed list in §1); `stop` → the stability wrapper (countdown, halt, exit code); `reload`/`datapack` → the off-thread reload wrapper; `tick rate` → owner default with a stability cap; script guard → Groovy AST; Sable region → compat; `almighty …` stays refused to agents (in the closed list). |
| `Forgery` (regex) | **A**: `ComponentSerialization` parse; click-run/dialog/clicks-acting-as-clicker become a kind; `[Almighty]` stays hard. |
| `CommandVolume` regex | **A**: `CommandWalk` fork counts; 131 072 positions per call as a named default under a stability cap. |
| `PolicyEdits.grants` friction, setup's owner click, console-only owner ceiling | **K** (they are how words propose rows). |
| Pause | **K**, extended to `/almighty stop` (persisted pause + cancel jobs + stop bots + all agent rules off + GM pack functions disabled, owner/console jobs never freeze). |
| Call rates (per worker/agent), bridge lockout | **K** as infrastructure defaults. |
| Click teleport at level 2 (`ChatActions` tp) | **A**: generic `<action:run …>` decided as the clicker's own request through the table. |
| policy v1 meaning | **A**: compiled into a `legacy` rows template (by effect, no requester questions), so v1 files keep running on the one path. |
| `Migration` offer | **K**, pointing v1 worlds at the better template. |
| `Effects.shadow` | **D** after Open Skies moves. |
| Profile `notify_victim`, `floor`, `reach` (parsed, unused) | **A** into the P7 view, or **D**. |
| Bot disguise in `almighty-common.toml` | **A**: row `bots.disguise`, visible to players when lifted. |
| Bot zone check at `Role.ADMIN` (`Bots.zoneDenies`) | **A** by decision point (b) at the world event with the driving subject's rights. |
| `SCRIPT_MS_BELOW_OWNER`, rule TTL, `MAX_RULES`, `MAX_AREAS_PER_AGENT`, `/gm` cooldown, conversation window, ask limits, `[Deny]` until 06:00, redo = owner | **A**: named defaults (the `/gm` refusal cooldown is deleted: it punishes asking). Redo is decided by the content kinds it replays. |

### Undo and documents

| Mechanism | Fate |
|---|---|
| Journal (write hook, crash-safe files, conflict-aware revert, player deltas, summon tags, victim restore, afterwards, strike shots) | **K** (C4 core). Revert rule becomes "same block any state + container contents left". New record types: globals, block entities, kills (restored only if their tagged drops are still there, else `kept`), file pointers, rule/bot/pack-function minutes. Bounded by age and bytes. Truncation is recorded and said. |
| Job undo (`BuildJob.Snapshot` retention, `Jobs.RETAINED`, 50-job bound) | **D**: `undo {job}` resolves to the job's change (spike: 200/200 pass). |
| `StrikeShots` (only `world.explosive`) | **A**: general "area snapshot" recording mode for any kind with `reach` in its table entry. |
| `Afterwards` (explosions, fire) | **K**; general consequence attribution is open (risk). |
| Policy history, norms history, `ConfigFiles.write` (no history) | **A** by the one document store: history per document by count (today's 50 versions as the default), change records point at it. |
| `GlobalLane`, `Consistency`, `Holds` | **K**, with kinds derived from effect tables (no 5-command list); weather lerp bug fixed; entity holds deferred. |

### Levers, words and scale

| Mechanism | Fate |
|---|---|
| Groovy rules and declarative rules | **A** into one rule lever; script is an action. |
| `emit` | **K** as an action; `wake` added. |
| `give` method | **D** after an alias period. |
| `web.read` | **K**, marked as a lever for tool-less harnesses only. |
| `character.md`, `game_master` note, MCP `CORE/MORE`, runner `prompts.py` | **A**: base (jar, pinned) + role documents + guidance notes; the runner's prompts move into notes. |
| Persona and norm examples in profiles | **A** into role templates; profiles become rights frames only. |
| Mod hints in core notes | **A** into notes served only when the mod loads. |
| `Privacy.classify`, `Privacy.language`, `SharedCheck` stems, consolidator `AGREE` regex | **D** once `keep_private` is a mod contract parameter every harness supplies (I3); the agreement gate is optional in the runner's consolidator; language from the client locale and the raw text; urgency from the `share` call. Rule 0 (nothing shared from a secret turn) **K** in code. Docs say what harnesses without the gate get. |
| Requests, leases, lease-bound rights, persistence, memory, consolidation off the reply path | **K**; plus system subjects, ticket lifetime = request, told drops, persisted `answered up to k`. |
| Status lines, `requests.limit` | **K**, per worker, open reason set. |
| Runner kept sessions (`max_live`, process per conversation) | **K** as default until the long-conversation recall gate passes; then **A** by the stateless warm pool (kept mode stays for small servers if the gate shows a gap). |
| `crash_guard.py`, `recipes.py`, `almighty-chat` router and permission relay | **D** (chat channel slims to wake-up only). |
| Runner failure texts in Python | **A** into server status lines (lang files). |
| Bridge lane sizes "for 50/100" | **A**: config defaults; queues stay bounded. |

---

## 4. Key decisions (ADRs)

### ADR-1. One rights table; identity upstream; two-column outcome; methods are their own kinds
- **Decision.** Rows `who × agent × kind × where × how_much × grant(allow|refuse) × ask(on_allow|on_refuse → whom) ×
  source × until`. Precedence: identity → owner short-circuit on the ceiling-capped role → most specific `where` →
  refusal beats grant → no grant = refused → ceiling cap; amounts: most specific `who` per counter. Grants under the
  ceiling count (the effect path's behaviour). `over` is derived (entities and players from the effect reader's targets,
  blocks from `where` sources: zones, owned zones, claims; ADR-14); `undoable` is tested effect-table data (ADR-2). Rows live in the existing
  documents (profile template, `policy.toml`, grants, permission plugin), compiled into one table with `source` per row;
  one view shows it (`/almighty rights`, `status.rights`).
- **Evidence.** Q1: 64 rows reproduce Gate, zones, quotas, grants, plugin values, allowance and Decide with 0 diffs in
  1,293,696 cases; the only diff (576) is today's inconsistency, which the table resolves.
- **Rejected.** Folding methods into the 21 effect kinds (61/364 cells change, 9 nodes have no kind); a single outcome
  column with ask values (it grants what it should only ask); most-specific-`who`-first (a plugin's zone grant would beat
  a zone deny); identity as rows; one new monolithic rights file (LuckPerms must stay a source, templates must stay data).

### ADR-2. Effects carry `undoable` as tested data; questions come only from rows; the P5 default is one row
- **Decision.** `undoable` (`journal | partial | none`) is a property of each effect-table entry, and every value is
  backed by one CI GameTest per kind that performs the kind and reverts it. Adding a journal record type updates the
  data and its test together. Every revert result reports what it actually restored, because coverage also depends on
  the runtime (unloaded chunks, mod containers, a player who died, picked-up drops). Default row: `undoable = none` and
  target others/world → ask the owner; never for the owner's own request (the owner asking is the permission).
  **With no decider online** (owners, and admins holding the right and `approve`), the outcome is a refusal that names who
  can allow it and says they are not online now; the ask is kept in the inbox for later, and the request is closed with
  that line. It never stays pending. Profiles where this is normal play (minigames, PvP) lift the row; code does not.
  Requester questions are deleted; `confirm_first` stays as the owner's own opt-in.
- **Evidence.** Q5: globals, block entities, living kills and rule writes journal for µs; the default then fires mainly
  on harm to players, datapack effects and entity moves, not on `kill a cow`, `time set` or a chest edit. Q7: "owner asks
  to wipe, GM asks back" fails the vision in every arm. `OwnerAsks.ownerAsk` reaches online deciders only (AGENTS).
- **Rejected.** A hand-kept list of irreversible commands (today's `Confirmations.undo` regex); asking the requester;
  "derived, never authored" (cannot hold: coverage depends on kind and runtime); an ask that waits for an absent owner.
- **Test.** GameTest: a member's `none`-undoable act on another player with no owner online → 403 with
  `who_can_allow` and "not online", inbox entry, request closed; the same with an owner online → one ask line.

### ADR-3. The journal is the only undo, and it covers what the GM can do
- **Decision.** Delete job undo. Add record types: globals before/after, block-entity edits (hooks before the edit;
  restore by replacing the entity, not merging), living kills (full NBT; the drops are tagged, and the entity comes back
  **only if its tagged drops are still there**, else it is reported `kept`, the summon rule of `Fingerprints.held`), file
  pointers (ADR-7), rule fires, bot programs and GM pack functions (per minute changes). Bound by age and bytes (the
  number is an owner default, set after measuring), never silently: a truncated or failed change is marked and the
  result says "not fully undoable". Hooks are built on all 5 nodes: Stonecutter-conditioned mixins or `platform/` seams
  (26.x block entities load through `ValueInput`; Fabric targets differ).
- **Evidence.** Q5b: 200/200 with `undo {job}` routed to the change; Q5e: 73 MB for 4 M positions, the 1000-change cap
  is what drops undo first (one busy rule: about 17 h). Q5d: drops stay after a kill undo (duplication). Q5's hooks
  were built on 1.21.1 only.
- **Rejected.** Keeping two undo stores; a count-based bound; removing drops "if possible" and restoring the entity
  anyway (duplicates items once someone picks them up).

### ADR-4. Leave the legacy decision path by compiling its meaning, not deleting it
- **Decision.** First fix the by-effect quota bug, then move Open Skies to `preset = "friends"` + `world.toml profile =
  "survival-friends"`. Policy v1 is not deleted as a meaning: it compiles into a `legacy` rows template decided by
  effect, without requester questions. So one decision path remains, every v1 install keeps running, and the release
  notes name the one intended change (no more requester questions and their anti-nag 429s). The `Migration` offer stays
  and points v1 worlds at the better template. GameTests are re-baselined on profiles; then the legacy code branches
  (SAFE/SELF_ONLY, teleport partner, level pre-check, askAdmin, shadow) are deleted.
- **Evidence.** Q1b: 16/21 friend calls identical; the 5 others lose questions or 429s (intended) or are the quota bug;
  owner calls identical in 8 configurations; `private` would silence every friend.
- **Rejected.** Moving Open Skies to `private`; rebuilding the table while two decision paths still run; deleting v1
  meaning for every other install.

### ADR-5. One reaction lever with `wake`
- **Decision.** `rule {event, when?, then: [cancel | emit | say | command | script | wake]}`; every action as the
  creator through one per-fire rights check, inside the rule's journal change. `wake` opens or joins a **system request**
  (subject `rule:<name>`, acting as the creator); merged events keep each event's key fields (player, UUID, place); a
  per-rule wake budget (owner default) turns the rule off with a reason when exceeded; wakes count in the owner's budget.
  Rules are lever state, not documents: undo of `rule.add` is the action inverse ("remove the rule this change added"),
  and rules are exported with the documents.
- **Evidence.** Q3b: script as an action, journaled, all nodes green, recording cost noise-level; Q3: 10 logins → 2
  requests, but merged fields were lost (4/10 greeted), and a wake cost about $0.045 per new-session turn. Q8: rules
  not persisted live only in memory, so a file-level undo cannot cover them.
- **Rejected.** Two rule languages; wakes without a budget; a separate event-subscription channel to harnesses; rules
  as documents.

### ADR-6. The request is the authority for a reply; nothing is dropped silently
- **Decision.** A ticket lives as long as its request is open (rights are evaluated live at each call, so an old ticket
  never widens anything); a lease may always reply to its subject. Every drop (cap, idle, failure) is told to the player
  in their language. Persist `answered up to k` so a new holder never repeats. The away notice clears on `requests.take`.
  Limits are reported per worker with an open reason set.
- **Evidence.** Q0: a request taken after 10 minutes cannot even say sorry (403); Q4.3: two runners overwrite one
  agent's limit (78 reports).
- **Rejected.** "Reply-only after 10 minutes" (the spike's direction): it keeps the request but cannot do what was asked,
  which breaks "a request lives until it is answered".

### ADR-7. Every document goes through one store with its own history; changes point at it
- **Decision.** One store: validate → compare-and-swap → atomic write → reloader per path. Each document keeps its own
  history **by count** (default 50, today's policy figure) in its own root: `config/almighty/` documents server-wide,
  `<world>/almighty/` documents with the world. The journal change records a pointer (path, before and after hash), so
  `undo {change}` restores the file while journal retention never erases rights history. Console and owner writes open a
  change too. `policy.history/` and `norms.history/` collapse into it. Export/import carries config and world state
  without secrets or the journal, agents' names and an identity-mode marker; rules of an unknown agent import as
  `unloaded`; a mode change refuses the import (name→UUID mapping deferred). Memory is exported; its history and undo are
  `memory.*` (forget, drop), not per-write file history.
- **Evidence.** Q8: undo of notes and `rules.json`, conflicts kept, reloaders worked on all 5 nodes; export/import kept
  owners, roles and creators by UUID, with the two gaps named.
- **Rejected.** Per-document history implementations; files outside undo; history stored only in the journal (an
  8-day-old grant would lose its history; server config history would live in one world).

### ADR-8. Stability wrappers on vanilla commands, not new levers; packs owner-only for now
- **Decision.** One general mechanism: **stability wrappers on vanilla commands.** `stop` → countdown, vanilla stop,
  exit code from a joiner thread, owner setting `restart.supervised` (without it the result says the server stays down
  until someone starts it). `reload` and `datapack enable|disable` → `reloadResources` from a worker thread, serialised,
  coalesced, deferred under the lag guard, "applied in N ms". Their rights are kinds in the table. Datapack files are
  `file` paths under `<world>/datapacks/almighty-*` (documents), fenced from `data/*/almighty/**`, `data/almighty/**` and
  every classifier tag. **GM packs are owner-only by default** (closed list, §1): vanilla runs their functions at level 2
  every tick outside any call, and recipes and loot tables can output never-give items. Everything a pack defines (recipe
  and loot outputs, function bodies, function tags it joins) is classified at write time, so the kinds exist before
  anyone lifts the row; packs' functions run inside a per-minute change. Resource packs are the **one added mechanism**,
  because vanilla has no command to push a pack to players: a document "active for whom", re-pushed on join, popped on
  undo; a required pack is an owner-default row. Hosting: default the game port through a Netty handler (GET
  `/pack/<sha1>.zip` only, the approach Polymer's AutoHost takes, to verify) if the E6 spike confirms it on both
  loaders; options a separate read-only port or an owner URL.
- **Evidence.** Q2: on-thread reload stalls 0.45–2.5 s bare and 9 s once on Open Skies under load; off-thread 67–426 ms
  (the 9 s case was not repeated off-thread); an unfenced pack emptied `never_build`, replaced the base note and cut the
  effect table to 1 entry. Q2b: plain http works; nothing is re-sent on reconnect; a Groovy script cannot send the push
  packet on a dedicated server. Q10: clean stop in 634 ms, exit 75 restarted by a shell loop; supervisors undetectable.
- **Rejected.** New `pack` and `restart` methods beside the wrapped vanilla commands (two entry points for one job);
  lifting `reload` off the deny list as is; "functions run as the creator" (no hook designed or measured; a write-time
  check cannot resolve selectors, macros or storage-driven calls); serving packs on the authenticated bridge port;
  restarting from inside the JVM.

### ADR-9. Base, role and words are separate texts with a fixed order; only the base is in the system prompt
- **Decision.** The base is a jar resource, byte-stable and hash-pinned, not a note, not overridable by data. It has a
  **core** that fits the MCP instructions verbatim (the only text every MCP harness loads; capped under 3,000 characters,
  today's character is 4,480 bytes), and the rest as the first note and in the plugin's skill; the hash pins the core and
  the whole. The runner's system prompt holds **only the base**, identical for every GM, so it is the shared cache prefix
  and one pool serves every GM. Each GM's role document (from a template) is the first block of the request's
  `context`. Order: base → role → norms → notes → request context. Base content adds the Q7 fixes and "another GM's
  promise is a fact to check". Preset or plain system prompt is decided by a Q7 arm run **with tools on**; plain stays for
  the tool-less mode. Several GMs share memory (no per-GM partition).
- **Evidence.** Q7 (tools off): base + role behaves the same as today's character; plain prompt about 10 % fewer prefix
  tokens, about 9 % cheaper, about 1 s faster. Q6: two GMs on one memory: claim 0.94, recall 1.00, no role bleed, no
  leaks (one repeat). The system prompt is fixed at process start and `/clear` does not change it
  (`mcp/gm/runner/sessions.py`).
- **Rejected.** Persona in the base; the base as an overridable note; per-GM roles in the system prompt (K pools or a
  cold start per GM switch); the plain prompt with tools before it is measured; per-GM memory partitions.

### ADR-10. Pool of warm processes once long conversations prove it; tools behind an OS boundary
- **Decision.** Target: one dispatcher holds `requests.take`; N warm processes (`pool = auto` from free RAM at about
  220 MB each and the budget), `/clear` between requests, the mod's `context` as the only memory; masters and
  consolidators inside the same bound; per-worker limits. **Kept sessions stay the default** until a long-conversation
  recall gate passes (more than 10 exchanges, a follow-up after `done`, the next day) and the `/clear` prefix-cache probe
  is re-run with saved output. Tools: hardened service with its own OS user, egress allow list, process and memory caps,
  plus Claude Code's sandbox per session in `dontAsk`; workshop output enters the world only via levers.
- **Evidence.** Q4.2: half the RAM of kept sessions at equal cost ($0.021 vs $0.022) and recall 1.00 on a 5-request
  scenario with one recall question per player; latency is the pool's queue. Q9: neither layer alone stopped every
  escape; both did.
- **Rejected.** Process per conversation as the long-term scaling mode; an own API backend (#176); tool removal as
  isolation; `bypassPermissions` with tools. **Deferred:** several runner hosts per agent (until one host is measured
  saturated); soft affinity (only if the recall gate shows a gap).

### ADR-11. Privacy: the flag is a mod contract; code guarantees what code can
- **Decision.** `keep_private` (none | secret | prank) becomes a parameter of the mod's contract (on `say` and
  `requests.done` with a lease; absent = the documented server default), so every harness supplies it, not only ours.
  Code keeps the guarantees: a flag only rises, ownership checked in code, nothing shared from a secret turn (rule 0).
  The agreement gate is an **optional runner feature** (its consolidator), not a mod guarantee; the docs say what other
  harnesses get. The RU/EN stem lists are deleted once the contract parameter and the runner path are measured (E7).
- **Evidence.** Q11: model flags match today's leaks (5/143) with 3 over-hides vs the proposed default's 48; without any
  flag 24 leaks; the Haiku gate 10 leaks vs 11, 53 held back vs 58 (a model reviewer, not people). The mod has no model
  key, so a model gate cannot be a mod guarantee (P9: any harness). The vision does not promise secrets.
- **Rejected.** "Author always hidden" default; keeping E4's "server-wide but not a rule" list; a model gate inside the
  mod.

### ADR-12. Conflicts are settled from effect kinds
- **Decision.** Holds for any effect with places; the global lane for any kind whose target is the world (data, so
  mods' and datapacks' globals join); bots per worker. False 409s per request type are a load-test gate. Entity holds by
  UUID are deferred until a real conflict shows in live games or the load test.
- **Evidence.** AUDIT S3 (the 5 hard-coded commands); Q1 shows kinds are exact enough to decide rights, so they are
  enough to order.
- **Rejected.** Growing the command list.

### ADR-13. Proof gates every step
- **Decision.** The rights differential (`RightsTableDiffTest`) and the template replay (`GmReplayRightsGameTests`) are
  the migration gates: zero diffs, or an explicit list of intended diffs in the PR. Per release: stub load 10/50/100 and
  one real run; radar with more cells × 2 repeats and a judge with measured κ against people.
- **Evidence.** Q12: per-cell variance about 0 on the cells graded twice, so cells beat repeats; judge validity unmeasured.
- **Rejected.** 26 repeats of 20 cells; a model judge without a human sample as a release claim.

### ADR-14. [DEFERRED by Artem 01.12.2026: no player-owned zones for now; 'others' things' source = claim mods + role rights + undo/restore; revisit via issue if live games show a need]
### ADR-14 (original). Owned zones: the mod's own source for "others' things are closed"
- **Decision.** Ownership of places is a `where` source the mod owns: an **owned zone** is a zone document with an owner
  (a player or the server owner). A player says in their own words "this is my base" → a zone owned by that player,
  written through the document store from that player's own request (the size limit and overlap refusal are named
  defaults; overlapping another's zone needs that owner); the owner can make any. Default row: below owner, acts with
  target blocks or entities inside a zone owned by someone else are refused unless that owner asked or allowed. Claim
  mods remain one more source of the same `where`. An owned zone grants its holder no rights; it only closes the place to others' requests (claiming someone's hand-built place therefore cannot widen what the claimer may do there). `over` for blocks is derived from these sources; for entities and
  players from the effect reader's resolved targets.
- **Evidence.** Vision P2/P7 name "others' things are closed" as an honest default; P9 says no other mod. Journal
  authorship covers only blocks the GM wrote, so on a vanilla server a hand-built house would never be "others'". Q1:
  kind-keyed `where` rows work (`kindZoneAndCost`).
- **Rejected.** Journal authorship as the source (misses everything players built by hand); claims-only (silent on the
  default server); a new concept (zones already exist).

### ADR-15. Two decision points: at the call and at the world event
- **Decision.** The table is asked at the call (`Dispatch`) and, for GM-driven actors whose actions are not calls (bots
  now; GM pack functions if their row is ever lifted below owner), at the loader's interaction events (block break and
  place, entity attack and interact, use item), with the driving subject's rights capped by the GM's frame, inside the
  actor's per-minute change. Today's bot zone check at `Role.ADMIN` goes. Until a run-time hook in function execution
  exists, GM packs stay owner-only (ADR-8).
- **Evidence.** Bot inputs are packets that nothing classifies (`J/bot/Steps.java`); the only check runs at admin
  whatever the requester (`J/bot/Bots.java:450-455`); the loaders' interaction events already carry places
  (`NeoForgeEvents`, `FabricEvents`). Vanilla runs pack functions at `function-permission-level` outside any call.
- **Rejected.** Classifying bot packets one by one (a packet is not an effect; the world event is); a write-time check
  as the only guard for pack functions.
- **Unproven.** The per-event cost on the server thread with many bots (measure with the table's kind index in E2).

## Review response

The independent review (`REVIEW.md`) was taken in full except where noted.

| Finding | Response |
|---|---|
| B1 pipeline bypassed by pack functions and bots | Accepted. ADR-15 (two decision points), ADR-8 (GM packs owner-only, in the closed list), §1 pipeline rewritten; "functions run as the creator" withdrawn. |
| B2 no vanilla source for "others' things" | Accepted. ADR-14 owned zones; `over` for blocks derived from `where` sources. |
| B3 owner ask with no owner online | Accepted. ADR-2: refusal naming who can allow and "not online now", inbox entry, request closed; GameTest named. |
| B4 per-GM system prompt breaks the pool; plain prompt unmeasured with tools | Accepted. ADR-9: only the base in the system prompt; role first in `context`; preset vs plain decided by a Q7 arm with tools on. |
| I1 packs bypass content limits through recipes and loot | Accepted. Everything a pack defines is classified at write time; packs owner-only meanwhile (ADR-8). |
| I2 document history tied to journal retention and the world | Accepted. ADR-7: history per document by count, in its own root; changes point at it. |
| I3 privacy gate needs a model the mod lacks | Accepted. ADR-11: `keep_private` is a contract parameter; the gate is an optional runner feature; docs say so. |
| I4 base does not fit the MCP instructions | Accepted. ADR-9: a core that fits the instructions verbatim, the rest as first note and skill. I do not fix a character count for the core here (the cap is under 3,000 characters; the core's size is set when it is written). |
| I5 deleting legacy breaks v1 installs | Accepted. ADR-4: v1 compiles into a `legacy` rows template; `Migration` offer kept. |
| I6 undo hooks proven on 1.21.1 only | Accepted. ADR-3 and E3: hooks on all 5 nodes; E3 resized. |
| I7 pool recall evidence thin | Accepted. ADR-10: kept sessions stay default until the long-conversation gate and the `/clear` probe pass. |
| I8 wrapped vanilla commands instead of new levers | Accepted for `stop`, `reload`, `datapack` (ADR-8). **Partly rejected for resource packs:** vanilla has no command that pushes a resource pack to a player (Q2b had to send `ClientboundResourcePackPushPacket` from Java; a Groovy script could not even load the packet class on a dedicated server), so a small stateful mechanism remains, the only added one. |
| I9 pack hosting on the game port (prior art) | Accepted as the default to spike in E6 (Polymer AutoHost to verify); separate port and owner URL as options. |
| I10 `undoable` is data plus a test | Accepted. C2 and ADR-2 rewritten. |
| I11 kill undo duplicates picked-up drops | Accepted. ADR-3: restore only if the tagged drops are still there, else `kept`. |
| Minor: E2 critical path | Accepted. E3's record types and E4's store start beside E2; only the P5 row waits for E2. |
| Minor: rules as documents vs action inverse | Accepted. Rules are lever state (C7, ADR-5). |
| Minor: memory outside the document contract | Accepted. ADR-7: exported; history and undo through `memory.*`. |
| Minor: owner words applied at once | Accepted. Always a server-rendered receipt of the row with [Undo] (§2 L4). |
| Minor: `almighty …` missing from the closed list | Accepted (§1). |
| Minor: false 409s at scale | Accepted. Load-test gate (ADR-12, E8). |
| Minor: fixed ask flows (`tonight`, 06:00) | Accepted. Durations are row values; quiet times named defaults (§3). |
| Over-engineering list | Accepted: `ask → target` deferred (teleport partner deleted), UUID mapping deferred (import refuses on a mode change), several runner hosts deferred (per-worker limits kept), soft affinity dropped unless the recall gate shows a gap, entity holds deferred, Haiku gate optional in the runner, Bedrock packs documented as a limit. |

---

## 5. Migration: epics, order, what each proves

Rules for every epic: small PRs, `main` releasable after each; new mechanisms land unwired, then behind a switch with a
differential test, then become the only path; no file format breaks and no meaning breaks (old files keep parsing and
compile into the new model, v1 included); Open Skies changes only through an open-skies-friends PR after the server side
is proven.

```
E0 fixes ──┬─► E1 leave legacy ──► E2 rights table ──┬─► (P5 row) ─┐
           │                                          ├─► E10 visibility, owned zones view
           │   E3 undo records ───────────────────────┼─────────────┴─► E3 done
           │   E4 document store ──────────────────────┴─► E6 wrappers + resource packs (rows from E2)
           │                     └─► E5 one rule + wake (needs E3 rule minutes, E0 ADR-6)
           ├─► E7 words (base core, roles, keep_private contract) ◄── E9a replay relabel
           └─► E8 scale (pool after recall gate; conflicts by kind ◄── E2) ◄── E9b
E9 proof (radar, κ, load test per release) starts now and gates E7, E8 and every release.
```

E3's record types and E4's store do not wait for E2: they start beside it; only E3's P5 default row and E6's rows wait
for the table.

| Epic | Content | Depends on | Proves (test or measurement) |
|---|---|---|---|
| **E0 Fixes now** | Ticket = request lifetime and lease may reply (ADR-6); away clears on take; told drops; `answered up to k`; by-effect quota bug; click teleport through the table; `/almighty stop` (persisted pause, cancel, bots, all agent rules off; owner jobs never freeze); undo since T; truncated changes said; weather lerp bug; hardened runner service and "your app's own tools" docs; runner `max_live` accounting; commit the vision (#181, the branch is not on origin yet). | — | `DispatchTest` (old request can reply), Inbox away test, `RequestsTest` (no silent drop, no repeat), GameTest "member's second give over quota → 429", click-teleport GameTest on `public`, stop/undo GameTests (owner can always stop and revert), `systemd-analyze security` score. |
| **E1 Leave legacy** | Open Skies → friends + survival-friends; v1 compiled into a `legacy` rows template (by effect, no requester questions); GameTests on profiles; delete SAFE/SELF_ONLY, teleport partner, level pre-check, askAdmin, shadow; rule commands judged by effect; `Migration` offer kept. | E0 quota fix | `GmReplayRightsGameTests` (16/21 identical, the 5 intended); a v1 fixture install runs on the `legacy` template with only the named change; full suite green; Open Skies live for a week without new refusals in audit. |
| **E2 Rights table** | Land `RightsTable` + compiler (index by kind, lazy trace); switch Gate/allowance/Decide to it at zero diffs; then by design: node defaults to data rows, zones by kind, owned zones as a `where` source, one `how_much`, content limits as kinds, `ask` column keyed by kinds with the no-decider outcome, constants to named defaults, `agent` column; decision point (b) for bots at world events; `/almighty rights` view. | E1 (or in parallel up to the switch) | `RightsTableDiffTest` 0 diffs at the switch; each later PR lists its intended diffs; `evaluate` cost per fork and per world event measured with the kind index; "no explosives at spawn" GameTest; a member's bot cannot break blocks in another player's owned zone; no decider online → refusal + inbox GameTest. |
| **E3 Undo coverage** | Delete job undo; record types (globals, block entities, kills restored only with drops present, rule/bot/pack-function minutes); `undoable` as effect-table data with one GameTest per kind; P5 default row (after E2); age/bytes bounds. Hooks on **all 5 nodes** (Stonecutter conditions or `platform/` seams). | E0; E2 only for the P5 row | Per-kind GameTests on all 5 nodes (globals revert, chest + name, cow and wolf back, a picked-up drop leaves the entity `kept`); one undo suite green; hook tick cost measured on a hopper farm; "owner asked only for none-undoable on others" GameTest. |
| **E4 Documents** | One store with per-document history by count in its own root; change records point at it; console/owner writes open changes; policy/norms histories collapsed; owned zones as documents; export/import with identity marker (refuses on a mode change); memory exported. | E3's change records (can start beside E3) | Undo of policy, norms, notes, grants restores and reloads; conflict on hand edit; a grant's history survives journal retention; import on a fresh server: owners, roles, creators by UUID, unknown agent's rules `unloaded`, mode change refused. |
| **E5 One rule lever + wake** | `then` with script action; journaled fires; rule undo by action inverse; system requests; merged events keep fields; wake budget; runner renders system requests and skips them in consolidation. | E3, E0 (ADR-6) | `GmScriptGameTests` and declarative tests unchanged; script-rule writes undoable; burst of 10 joins → all 10 names reach the model; budget turns the rule off with a reason. |
| **E6 Wrappers and resource packs** | Stability wrappers on `stop` (with `restart.supervised`), `reload`, `datapack`; datapack files as fenced `file` paths, owner-only, everything they define classified at write time; resource packs: push state, re-push on join, hosting spike (game port via Netty, else own port or owner URL). | E4, E2 rows | Pack GameTest on all nodes (refresh, revert, fence refuses a `never_build` override, a recipe outputting a command block is classified); reload gap off-thread on Open Skies quiet and loaded (measure); a real client gets a pack after reconnect, served on the game port on both loaders; restart under a shell loop and systemd. |
| **E7 Words** | Base in jar with an MCP-sized core, pinned; role templates and per-GM role documents sent first in `context`; `[agents.<gm>]` names, display name, role; routing; system prompt = base only; Q7 arm with tools on decides preset vs plain; guidance notes; mod notes only when loaded; `keep_private` as a contract parameter; optional agreement gate in the runner. | E9a (replay relabelled first), E4 for role history | Replay: base + role ≥ today on vision labels; Q7's five shared failures fixed; Q6 cross-GM scenarios with 2 repeats; base core hash pinned; privacy replay with the contract parameter (leaks ≤ today's 5/143). |
| **E8 Scale** | Long-conversation recall cells and the saved `/clear` probe first; then the warm pool (auto size, one bound for all lanes) as default; per-worker limits and reasons; bridge lane sizes as config; conflicts from kinds (holds, global lane); workshop (tools in sandbox + OS boundary). | E0, E2 (for kinds), E9b | Recall gate (more than 10 exchanges, follow-up after `done`, the next day) ≥ kept sessions; load test 10/50/100 stub + real 50 and 100: no lost request, no double answer, first-reply p50/p90, TPS and 409s per request type against the last release; Q9 escape checklist passes. |
| **E9 Proof** | (a) relabel the replay to vision labels; (b) load test in the release workflow; (c) radar axes, more cells × 2 repeats, κ from ~50 human-labelled runs. | — | The release gate exists and is green on the current release; κ figure published in the notes. |
| **E10 Visibility (P7)** | Player view from the table ("what may the GM do to me, who lifted what, which places are owned"); join line when a lifted row concerns players; disguise row; `notify_victim` wired or deleted. | E2 | GameTest: lifting `bots.disguise` shows the line to joining players; the view matches `/almighty check`. |

Sizes (from the audit, guess): E0 M, E1 L, E2 XL, E3 L (5 nodes), E4 M–L, E5 M–L, E6 L, E7 L, E8 XL, E9 L, E10 M. E0,
E3's records, E4's store, E7's base text, E9a and the workshop service can start in parallel today.

---

## 6. Open risks and what is unproven

| Risk / unknown | Why it matters | How we close it |
|---|---|---|
| The `/clear` cache probe was not saved (Q4.1) | The pool's cost model assumes the cached prefix survives `/clear` | Re-run with saved output before E8 switches the default; kept sessions stay default until then. |
| Pool recall on long conversations untested (only a 5-request scenario) | Scalability 2 asks for the conversation's full context | E8's recall gate before the pool becomes default. |
| Plain system prompt with tools on unmeasured | The preset carries tool instructions | Q7 arm with tools on in E7. |
| Judge validity (Q12 unanswered) | Every model-graded claim (Q6, Q7, Q11) is a model's call | E9c: ~50 human-labelled runs, κ per field, before any quality claim becomes a release gate. |
| Real 100 players unmeasured; host contention made latencies upper bounds | "Handles N" must be measured | E8: dedicated host, stub-100 then real-100. |
| Table cost per `execute` fork and per world event on the server thread (46.6 µs unoptimised) | Thousands of forks or many bots could cost the tick | Index by kind, lazy trace; benchmark before the switch in E2. |
| No run-time hook for pack functions | GM packs stay owner-only | Design and measure a hook in function execution before lifting the row below owner. |
| Owned zones: player-declared size and overlap defaults, griefing by claiming | P7's honest default | Named defaults; owner can edit or remove any zone; validate in a live game. |
| Undo hooks on 26.x and Fabric not yet built | E3's claims must hold on every node | E3 builds and tests on all 5 nodes. |
| Block-entity and kill hooks on modded containers and capabilities | Undo of mod containers is only `partial` | Marked partial in data; revert results report what came back. |
| Players changed by rules and bots stay `partial` (per-tick player snapshots too costly, guess) | Honesty of "undoable" for rule effects on players | Marked partial; measure a cheaper delta later. |
| Consequence attribution beyond explosions and fire (fluids, falling blocks, entity grief) | Undo holes after a GM act | Spike later; until then results say what is not covered. |
| Reload stalls even off-thread (Open Skies 104–233 ms); the 9 s first-reload case was not repeated off-thread | Server stability | Wrapper defers under lag; measure on Open Skies quiet and loaded in E6. |
| Resource-pack hosting on the game port unverified; Bedrock (Geyser) untested | Shared hosts expose only the game port; Bedrock players miss the lever | E6 spike; Bedrock documented as a limit. |
| Wake cost (about $0.045 per new-session turn) | Budget burn from chatty rules | Wake budget per rule; declarative actions first. |
| Harnesses other than our runner may not supply `keep_private` well; the gate judged by a model; languages beyond RU/EN | Leaks | Documented server default; human sample (E9c) and a non-Russian probe set before claiming quality. |
| Opus master lane and roles with contradicting instructions on one request untested | Role quality at the edges | Radar cells (role axis) in E9c. |
| Owner words → time-bound row read wrongly by the GM | A wrong grant | Always a server-rendered receipt with [Undo]; validate in a live game. |
