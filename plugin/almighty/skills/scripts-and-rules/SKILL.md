---
name: scripts-and-rules
description: "Groovy scripts and event rules in Almighty - what the script variables are, the rules that keep the server alive (no closures handed to the game, no chunk loads, no sleeping on the server thread), budgets, and when a rule turns itself off."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/scripts_and_rules.md by scripts/export_skills.py; edit the note, not this file. -->

# Scripts and rules

`script {code, args?, wait?, timeout_s?}` runs Groovy on its own thread, never the server's: the world keeps ticking
however long it runs (owner only by default). `script {path, version, args?}` runs the Groovy in a file of your
file tree the same way, read as you: write a script once (`file write`, any path with an extension,
`games/war/fight.groovy`), then run it with other `args`. `version` is what `file write` or `file read` answered: a file
somebody changed since does not run (409); read it before you run it. `script {name, args?}` runs a script the owner approved
(`config/almighty/scripts/<name>.groovy`, builder and up). `rule {action: "add", on, when?, then? | script?}` reacts to
a stream, a game event, a time or ticks, without you.

## A script's variables
`gm`: `gm.call('<tool>', [arguments])` calls one of your tools with the arguments you would give it, as you (checked
against your rights, run within the server's tick budget, journaled): `gm.call('area', [action: 'prepare', start:
[0, 0], end: [64, 64]])`, `gm.call('rule', [action: 'list'])`, `gm.call('status', [player: 'Alex'])`. It
returns the result as plain data; a refusal or a wrong argument throws an error with `status`, `code` and the tool's
text, which you may catch. A tool's name always means the tool, with the tool's arguments; a name that is no tool is a
server method by its own name (`gm.call('ships')`). `gm.command('...')` runs commands, `gm.emit(data)` writes an `emit` event on `game/emit`,
`gm.sleep(ms)` waits. `args`; an approved script also `requester`. Values are maps, lists, strings and numbers; what
you give a call arrives whole. The last value comes back as JSON, shortened for reading (texts past 4000 characters
and lists past 1000 items end with a count of the rest); `println` goes to `output`. Past `wait` seconds (default 30) you get the running job:
a note tells you when it ends, `job {id}` shows its calls and output so far, `job {id, cancel: true}` stops it,
`timeout_s` stops it by itself.
Another file's code: `def f = gm.call('file', [action: 'read', path: 'skills/x/lib.groovy'])`, `assert f.version == '...'`
(the version you know), `def lib = evaluate(f.text)`; let that file end with what it offers, `[wall: { a, b -> ... }]`. `evaluate` text has the script's variables, imports and limits.

Game objects (players, levels, a mod's state) only inside `gm.sync { server -> ... }` or `gm.sync { server, g -> ... }`,
where `g` has `player(name)`, `level('minecraft:the_nether')`, `bot(name).act(steps)`, `ship(name)`, `commandAs(entity,
'...')`, `fields(event)`, and a mod's own levers (its note): the owner's code only, run on the server thread and
interrupted past `sync_ms` (default 50) of computing, its value returned as data. A game class named outside it is refused before the script runs.
Common classes are imported (BlockPos, Blocks, Items, ServerPlayer, Vec3, AABB, Component, BuiltInRegistries...).

Undo: everything a script's calls did is one change (`undo {change}`); what a `gm.sync` block changes directly is not
recorded, so its undo is partial and says so. Many blocks belong in one `build` call, not a loop of setblocks.

## A rule's variables
`server` (MinecraftServer); `gm` as `g` above plus `gm.command('...')` and `gm.emit(data)`; `state`, a map shared by
rules until the server stops (lasting game state belongs in files); `event` and `rule`.

## Rules that keep the server alive
- Never hand a closure or script object to the game: no ticket types with comparators, no listeners on the event
  bus, no deferred tasks, no threads. The game would call them later without a time limit, and their errors crash
  the world tick. React to events with `rule`.
- Never load chunks (`level.getChunk`, own tickets): use `getChunkNow`; to keep a distant place loaded,
  `gm.command('forceload add <x> <z>')` (the server loads it first) or `area prepare`.
- Never sleep, start processes or read and write files on the server thread (a rule, a `gm.sync` block): the world
  waits for them. A script call's own code runs on its own thread and may, as long as the script has no `gm.sync`
  block. Read the world with `view` or `blocks`. A copy of a world elsewhere is plain files: read it in a script call
  and put its blocks back with `build`; never write the running world's region files, by a process either (it corrupts
  the save; what the server sees of it is refused).
- "Java cannot list the methods of X": X names a client-only class. What it inherits, its interfaces' methods and its
  public fields work; the error shows how to call one of its own. In a string write `"${e.toString()}"`, not `"$e"`.
- Never exit the JVM: `gm.command('stop')` stops the server with its countdown.
- A rule's script and a `gm.sync` block are interrupted at their limit (`budget_ms`; `sync_ms`) only in loops, never
  in a Java call they made (a block past it says `script_overrun`); what was done stays. Commands are recorded in the
  change journal (`undo {change}` reverts them): block writes, container edits, items given or taken from online
  players, entities spawned. Not recorded: entities killed, moved or rewritten and players' effects, experience, game
  mode and place, the ender chest; a mod's container edit makes the undo partial.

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
  dotted paths (`entity.name`, `pos.1`); on a person's line also `from` and `text`. A typed command (`game/command`, and
  the one field of `CommandEvent`) is `command`: only one the server understood, its free text by the argument's name
  (`login <password>`), since it may be a password. A script reads the event itself; pass on `gm.fields(event)`, not the line.
- `then`, in order: `"cancel"` (a loader event only), `{"command": "..."}`, `{"script": "groovy"}`,
  `{"say": [deliveries as in say]}` (to several audiences at once: `to/{p}`, `chat`, `out/log`; styling renders, a
  field's value shows exactly as typed, action and coords buttons stay text),
  `{"deliver": "mind/<m>", "note"?: "..."}` (a note with the event's fields wakes that mind),
  `{"file": {"path": "world/...", "set" | "append": "text"}}` (never the owner's tables, the manual or people's
  grants). `{path}` fills text with any value, but addresses and commands only with plain names, ids and numbers.
  A command that names a player the server does not know yet (`whitelist add`) waits for the lookup, and what comes with
  it too; only a loader event's cancel and scripts run at once, within the event.
- `claim: true` with `priority` (on `player/...`): the rule is the one taker of a person's line - it goes only where
  this rule delivers it, as the person's own line (the turn it wakes acts as them). Among claiming rules the highest priority whose
  `when` holds takes it (ties: the newest); a claim that fails passes it on. When no rule claims a line, the owner's
  default route (`default-route`, priority -1000) gives it to the person's companion mind; if nothing takes it the
  person is told nobody is listening and why. A person sees the claims on their lines with `/gm who` and takes their
  lines back from one; `/gm leave <game>` ends that game's claims on them. Without `claim` a rule gets a copy.
- The rule acts with its creator's rights as they are at each fire (a refusal turns it off); below owner it cancels
  only where its creator may build and expires after `ttl_hours` (at most 7 days). Every rule joins your current
  scope: `scope stop` removes it.
- A `{"command"}` runs as whoever the rule was made for, the owner too, online or away (from where they left): `~` and
  `@s` are them. To act at the event, put its dimension and place before the command, from its fields (read one event
  first): `execute in {level} positioned {pos.0} {pos.1} {pos.2} run setblock ~ ~ ~ ...` on a block event,
  `{entity.dimension}` and `{entity.pos.0}` ... on an entity's (decimals: only `positioned` takes them), `{dimension}`
  and `{x} {y} {z}` on a line. Below the owner a rule's `execute in|positioned|at|as` is refused: write
  `setblock {pos.0} {pos.1} {pos.2} ...`, in the dimension its player is in (limit `level` with `when`). Only a rule
  nobody asked for runs at the event's place.
- `every` (ticks between fires), `limit` (fires, then removed), `name` (replaces the rule with that name), `persist`
  (survives restarts, stays with this world; default true), `budget_ms`. `rule {action: "list"}` shows your rules and every claiming rule.
- A rule turns itself off (`rule.off` on `system`, with the reason) when its own computing goes over
  `budget_ms` per tick on average (default 5, at most 2.5 below owner), one run computes over 20 x budget, it keeps the
  server waiting past that budget 10 times, 10 errors in a row, it writes over 200 events in a second, or its event fires off the
  server thread. A pause of the whole server now and then does not count. Bots it drove stop. A turned-off rule keeps its
  text: `rule {action: "list", query, detail: true}`; fix it and add it again under the same name.
  The owner's rule files without a script (the default route) only say `rule.slow` past their budget and stay on.
