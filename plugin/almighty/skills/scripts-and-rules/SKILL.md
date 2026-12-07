---
name: scripts-and-rules
description: "Groovy scripts and event rules in Almighty - what the script variables are, the rules that keep the server alive (no closures handed to the game, no chunk loads, no sleeping), budgets, and when a rule turns itself off."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/scripts_and_rules.md by scripts/export_skills.py; edit the note, not this file. -->

# Scripts and rules

`script {code, args?, timeout_ms?}` runs Groovy on the server thread; everything in the game and in any mod is
reachable (owner only). `script {name, args?}` runs a script the owner approved (`config/almighty/scripts/<name>.groovy`,
builder and up). `rule {action: "add", on, when?, then? | script?}` reacts to a stream, a game event, a time or
ticks, without you.

## Variables
`server` (MinecraftServer); `gm`: `gm.command('...')`, `gm.commandAs(entity, '...')`, `gm.emit(data)` (an `emit`
event on `game/emit`), `gm.fields(event)`, `gm.player(name)`, `gm.level('minecraft:the_nether')`, `gm.bot(name).act(steps)`
(a mod's own levers, where it has any, are in that mod's note); `state`, a map shared by scripts and rules until the server stops (lasting game state belongs in files); `args` in a
script; `event` and `rule` in a rule. Common classes are imported (BlockPos, Blocks, Items, ServerPlayer, Vec3, AABB,
Component, BuiltInRegistries...). The returned value comes back as JSON; `println` goes to `output`.

## Rules that keep the server alive
- Never hand a closure or script object to the game: no ticket types with comparators, no listeners on the event
  bus, no deferred tasks, no threads. The game would call them later without a time limit, and their errors crash
  the world tick. React to events with `rule`.
- Never load chunks from a script (`level.getChunk`, own tickets): use `getChunkNow` and `area prepare` for a
  distant place.
- Never sleep or wait on the server thread; never exit the JVM or start processes.
- Never read or write files from a script (`Files`, `File`, `NbtIo`, region files): the time limit cannot stop a
  Java call, so the whole server freezes while it runs. Read the world with `view` or `blocks`, files with `file`, and
  split long work into a job or a rule.
- `timeout_ms` (up to 10000; 50 below owner, and a rule below owner has budget_ms at most 2.5) interrupts loops, never a Java call the script made (a run past it says `over_budget`); what was done stays. Its block writes are recorded in
  the change journal (`build {undo_change}` reverts them), as are container edits, items it gives online players or
  takes from them, and the entities it spawns. Not recorded: entities it kills, moves or rewrites and players' effects,
  experience, game mode and place (they stay as they are after an undo), the
  ender chest and global settings its commands set (time, weather, game rules, the border); a mod's container edit
  makes the undo partial. Large block changes belong in `build`.

## Rules
- `on`: a stream or pattern - `player/<p>` or `player/{p}` (a person's lines to the game master; `{p}` binds the
  name for `when` and `then`), `chat`, `game/<type>`, `out/<name>`, `file/<path>` (a file's change; `*` globs a
  part), `system/<kind>` (`system/rule.off`), `server/restart` (the server's start, with `down_since`); a loader event
  (NeoForge: an event class by short name, `BlockEvent.BreakEvent`, `CommandEvent`; Fabric: a callback field,
  `PlayerBlockBreakEvents.BEFORE`; or `tick`), found with `rule {action: "types", query}`; a time - `clock:at +5m`,
  `clock:at 2026-12-12T20:00 Europe/Warsaw`, `clock:every 180s`, `clock:cron 0 20 * * SAT Europe/Warsaw` - with
  `missed: skip|once|all` for times that fell while the server was down (default: once for `at`, skip otherwise); or
  `tick:<n>` (every n ticks). A rule on a stream fires in the tick after the event.
- `when`: conditions on the event's fields, `{"path": value}` or `{"path": {"ne"|"lt"|"gt"|"in"|"contains"|"exists": x}}`,
  dotted paths (`entity.name`, `pos.1`); on a person's line also `from` and `text`.
- `then`, in order: `"cancel"` (a loader event only), `{"command": "..."}`, `{"script": "groovy"}`,
  `{"say": [deliveries as in say]}` (to several audiences at once: `to/{p}`, `chat`, `out/log`; styling renders, a
  field's value shows exactly as typed, action and coords buttons stay text),
  `{"deliver": "mind/<m>", "note"?: "..."}` (a note with the event's fields wakes that mind),
  `{"file": {"path": "world/...", "set" | "append": "text"}}` (never the owner's tables, the manual or people's
  grants). `{path}` fills text with any value, but addresses and commands only with plain names, ids and numbers.
- `claim: true` with `priority` (on `player/...`): the rule is the one taker of a person's line - it goes only where
  this rule delivers it, as the person's own line (the turn it wakes acts as them). Among claiming rules the highest priority whose
  `when` holds takes it (ties: the newest); a claim that fails passes it on. When no rule claims a line, the owner's
  default route (`default-route`, priority -1000) gives it to the person's companion mind; if nothing takes it the
  person is told nobody is listening and why. A person sees the claims on their lines with `/gm who` and takes their
  lines back from one; `/gm leave <game>` ends that game's claims on them. Without `claim` a rule gets a copy.
- The rule acts with its creator's rights as they are at each fire (a refusal turns it off); below owner it cancels
  only where its creator may build and expires after `ttl_hours` (at most 7 days). Every rule joins your current
  scope: `scope stop` removes it.
- `every` (ticks between fires), `limit` (fires, then removed), `name` (replaces the rule with that name), `persist`
  (survives restarts; default true), `budget_ms`. `rule {action: "list"}` shows your rules and every claiming rule.
- A rule turns itself off (`rule.off` on `system`, with the reason) when its average time per tick goes over
  `budget_ms` (default 5, at most 2.5 below owner), one run takes over 20 x budget, 10 errors in a row, it writes over
  200 events in a second, or its event fires off the server thread. Bots it drove stop. Fix it and add it again.
  The owner's rule files without a script (the default route) only say `rule.slow` past their budget and stay on.
