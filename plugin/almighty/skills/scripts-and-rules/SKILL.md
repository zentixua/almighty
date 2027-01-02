---
name: scripts-and-rules
description: "What needs no script (looking by any field, one field of a file, a rule that looks and decides), then Groovy scripts and event rules in Almighty - what the script variables are, the rules that keep the server alive, budgets, and when a rule turns itself off."
---

<!-- The same text as the file notes/almighty/scripts_and_rules.md on the server. Generated: scripts/export_skills.py. -->

# Scripts and rules

## Is there a form for it?
A script of your own needs the owner's rights, and what its `gm.sync` does is not undone. Most of what one is written for has a form
that needs neither:

- **Who or what is there**, by any field, also what a mod saves (`data.<path>`): `entities`. Blocks of a kind in a large place: `view` with `find`.
```
entities {"type": "tnt", "where": {"data.fuse": {"lt": 200}}, "fields": ["pos", "data.fuse"]}
entities {"type": "player", "where": {"team": "red", "not": {"equipment.mainhand.item": {"contains": "sword"}}}, "fields": ["name", "health"]}
```
- **One field or one passage of a file**, the rest as others wrote it:
```
file {"action": "edit", "path": "games/raid/state.json", "set": {"teams.red.score": 5, "log.-": "Rin took the gate"}}
file {"action": "edit", "path": "games/raid/plan.md", "old": "three waves", "text": "five waves"}
```
- **Look, then decide, wait, repeat**, with nobody awake: a rule's `then`. The first keeps four guards at the gate; the second opens a grille when
  someone says the word to the game master, and shuts it when nobody stands there any more:
```
rule {"action": "add", "name": "gate-guards", "on": "clock:every 30s", "then": [
  {"call": {"tool": "entities", "args": {"type": "iron_golem", "where": {"tags": {"contains": "gate-guard"}}, "limit": 1}}, "as": "guards"},
  {"if": {"guards.total": {"lt": 4}}, "then": [
    {"command": "execute in minecraft:overworld if loaded 40 64 40 run summon iron_golem 40 64 40 {Tags:[\"gate-guard\"]}"}]}]}
rule {"action": "add", "name": "sesame", "on": "player/*", "when": {"text": {"contains": "sesame"}}, "then": [
  {"call": {"tool": "build", "args": {"ops": [{"op": "set", "pos": [10, 64, 4], "block": "air"}]}}},
  {"repeat": [{"wait": 40}, {"call": {"tool": "entities", "args": {"center": [10, 64, 4], "radius": 2, "type": "player", "limit": 1}}, "as": "near"}],
   "until": {"near.total": 0}},
  {"call": {"tool": "build", "args": {"ops": [{"op": "set", "pos": [10, 64, 4], "block": "iron_bars"}]}}}]}
```
  Where nothing is loaded `entities` finds nobody: without `if loaded` a guard more would come every half minute. A `{"command"}` runs in the
  dimension of whoever the rule is for: hence `execute in`, which only the owner's rule may (others: `execute if loaded ...`, there); the tools look and build in the overworld.
- Other players, and `data.<path>` of anything, need `observe.players`, others' lines `observe.lines` (both admins'): a rule refused half-way
  stops there, the grille open.
- **A fight, a guard, a patrol** of a bot: one `act` that repeats (note `bots`). **A place put back, turned or mirrored**: `build` (note `building`).

## Scripts
`script {code, args?, wait?, timeout_s?}` runs Groovy on its own thread, never the server's: the world keeps ticking
however long it runs (owner only by default). `script {path, version, args?}` runs the Groovy in a file of your
file tree, read as you, so that it is sent once and run again with other `args`. `version` is what `file write` or `file read` answered: a file
somebody changed since does not run (409): read it first. `script {name, args?}` runs a script the owner approved
(`config/almighty/scripts/<name>.groovy`, builder and up).

## A script's variables
`gm`: `gm.call('<tool>', [arguments])` calls one of your tools with the arguments you would give it, as you (checked
against your rights, run within the server's tick budget, journaled): `gm.call('status', [player: 'Alex'])`. It
returns the result as plain data; a refusal or a wrong argument throws an error with `status`, `code` and the tool's
text, which you may catch: one for a parameter names what you gave and what it takes. A tool's name always means the tool; a name
that is no tool is a server method by its own name (`gm.call('changes')`), its parameters called as the tools'. `gm.command('...')` runs commands, `gm.emit(data)` writes an `emit` event on `game/emit`,
`gm.sleep(ms)` waits. `args`; an approved script also `requester`. Values are maps, lists, strings and numbers; what
you give a call arrives whole. JSON: `new JsonSlurper().parseText(text)`
gives maps and lists, `JsonOutput.toJson(value)` and `JsonOutput.prettyPrint(json)` write it (letters past ASCII as `\u....`; as they are:
`new JsonGenerator.Options().disableUnicodeEscaping().build().toJson(value)`); in rules and `gm.sync` too. A state kept between
runs is such a file. The last value comes back as JSON, shortened for reading (texts past 4000 characters
and lists past 1000 items end with a count of the rest); `println` goes to `output`. Past `wait` seconds you get the running job.
Another file's code: `def f = gm.call('file', [action: 'read', path: 'skills/x/lib.groovy'])`, `assert f.version == '...'`
(the version you know), `def lib = evaluate(f.text)`; let that file end with what it offers, `[wall: { a, b -> ... }]`. `evaluate` text has the script's variables, imports and limits.

Game objects (players, levels, a mod's state) only inside `gm.sync { server -> ... }` or `gm.sync { server, g -> ... }`,
where `g` has `player(name)`, `level('minecraft:the_nether')`, `bot(name).act(steps)`, `ship(name)`, `commandAs(entity,
'...')`, `fields(event)`, and a mod's own levers (its note): the owner's code only, run on the server thread and
interrupted past `sync_ms` (default 50) of computing (what it does for the first time does not count), its value returned as data. A game class named outside it is refused before the script runs.
Common classes are imported (BlockPos, Blocks, Items, ServerPlayer, Vec3, AABB, Component, BuiltInRegistries...).

Undo: everything a script's calls did is one change (`build {undo_change}`); what a `gm.sync` block changes directly is not
recorded, so its undo is partial and says so.

## A rule's variables
`server` (MinecraftServer); `gm` as `g` above plus `gm.command('...')` and `gm.emit(data)`; `state`, a map shared by
rules until the server stops (lasting game state belongs in files); `event`, `rule`, and `files` (what the rule's
`files` name: a `.json` as a map, any other as its text, null when there is none).

## Rules that keep the server alive
- Never hand a closure or script object to the game: no ticket types with comparators, no listeners on the event
  bus, no deferred tasks, no threads. The game would call them later without a time limit, and their errors crash
  the world tick. React to events with `rule`.
- Never load chunks (`level.getChunk`, own tickets): use `getChunkNow`; to keep a distant place loaded,
  `gm.command('forceload add <x> <z>')` (the server loads it first) or `area prepare`.
- A command's result with `held_server_ms` held the whole server that long, for everyone on it; without it, less than a tick, but for work that goes on after
  the answer (`job`, `reload`), whose own end says how it went. Nobody cuts a
  command short, so for the next one like it look for a lighter way: smaller parts, `build`.
- Never sleep, start processes or read and write files on the server thread (a rule, a `gm.sync` block): the world
  waits for them. A rule gets its files from `files`, below. A script call's own code runs on its own thread and may, as long as the script has no `gm.sync`
  block. Read the world with `view` or `blocks`. A copy of a world elsewhere is plain files: read it in a script call
  and put its blocks back with `build`; never write the running world's region files, by a process either (it corrupts
  the save; what the server sees of it is refused).
- "Java cannot list the methods of X": X names a client-only class. What it inherits, its interfaces' methods and its
  public fields work; the error shows how to call one of its own. In a string write `"${e.toString()}"`, not `"$e"`.
- To stop the server: `gm.command('stop')`, with its countdown.
- A rule's script and a `gm.sync` block are interrupted at their limit (`budget_ms`; `sync_ms`) only where they repeat
  something, never in a Java call they made (a block past it says `script_overrun`); what was done stays. So one call into the
  game's code holds the whole server until it returns: finding a village's pieces (`JigsawPlacement.addPieces`) takes seconds, at depth 20 up to a
  minute. The commands `place structure` and `place jigsaw` find them off the tick (`building`). Commands are recorded in the
  change journal (`build {undo_change}` reverts them): block writes, container edits, what they did to online
  players (items, place, game mode, effects, tags, experience, health, food), entities spawned, global settings (time, weather,
  game rules). Not recorded: entities killed, moved or rewritten; a mod's container edit makes the undo partial.

## Rules
- `on`: a stream or pattern - `player/<p>` or `player/{p}` (a person's lines to the game master; `{p}` binds the
  name for `when` and `then`), `chat`, `game/<type>`, `out/<name>`, `file/<path>` (a file's change, by an
  undo too, the owner's tables included; `*` globs a part), `system/<kind>` (`system/rule.off`), `server/restart` (the server's start, with `down_since`); a loader event
  (NeoForge: an event class by short name, `BlockEvent.BreakEvent`, `CommandEvent`; Fabric: a callback field,
  `PlayerBlockBreakEvents.BEFORE`; or `tick`), found with `rule {action: "types", query}`; a time (`clock:at 2026-12-12T20:00 Europe/Warsaw`), with
  `missed: skip|once|all` for times that fell while the server was down or the rule waited (default: once for `at`, skip otherwise); or
  `tick:<n>`, every n ticks; `becomes:if entity @s[scores={wins=3..}]`, conditions of `execute if` asked every tick, which fires
  when they turn true (with `@s` for each player, who is `{player}`: a score, a tag, a place by `x,y,z,dx,dy,dz`, health by an
  objective of that criterion; at once for what is so already, but not again when a player comes back or the server restarts); `time:night` or `time:13000` (the world's time of day passes it). A rule on a stream fires in the tick after the event.
- `when`: conditions on the event's fields, all of which must hold, several tests of a field together (`{"path": {"gte": 0, "lt": 60}}`),
  dotted paths (`entity.name`, `pos.1`), and `"all": [...]`, `"any": [...]`, `"not": {...}` of such conditions; on a person's line also `from` and `text`.
  A condition that needs a field the loader event, clock or tick does not have is refused; on a stream a `note` in the
  answer says that no event so far had it: check the spelling with `events`. A typed command (`game/command`, and
  the one field of `CommandEvent`) is `command`: only one the server understood, its free text by the argument's name
  (`login <password>`), since it may be a password. A script reads the event itself; pass on `gm.fields(event)`, not the line.
- `files`: `{name: path}`, at most 8 of your files (never the owner's tables or the catalog) the rule reads at each
  firing, as whoever it acts for: `{"war": "games/war/score.json"}` gives `when` and `then` `{files.war.red}` from a
  `.json`, `{files.plan}` the whole text of any other. A path takes the event's fields too (`games/{g}/score.json` on
  `file/games/{g}/score.json`). A file that is not there, or not theirs to read, is no field
  (`{"files.war": {"exists": true}}`). They are read only when the conditions on the event hold, and the time counts
  toward `budget_ms`. A note to a mind carries no file's text: name the file, the mind reads it.
- `then`: up to 64 steps in order, and what no script is needed for:
  - `{"call": {"tool": "...", "args": {...}}, "as": "r"}`: any of your tools with the arguments you would give it, as whoever the rule
    acts for, decided when it runs. `as` keeps the answer: `{r.0.ok}` in later steps, `r` in their conditions. The next step waits
    for the answer. A `wait` in its `args` is seconds, as in the tool; the step `wait` is ticks. A refused call ends the program and is an error of the rule; what would ask somebody for a yes is refused.
    Fields fill arguments only with plain names, ids and numbers. No `for`, no `scope`; never the owner's tables, people's grants or
    another scope, by an undo either; below the owner no new rules, no `mind open` or `set` (open it now, the rule wakes it), and `say` only as the step of that name.
  - `{"if": condition, "then": [steps], "else": [steps]}`, with conditions as in `when`.
  - `{"if": {"command": "if score duel state matches 1 unless entity @s[tag=referee]"}, "then": ["cancel"]}` asks the world while a
    loader event happens, in the words of `execute if` and `unless` (`@s` the event's player, `~ ~ ~` its place): only before the
    first `wait`, `call` or `repeat`; later use a `call` and an `if` on its answer. What nobody can answer (not loaded, no such
    objective) is an error, and a rule with a `cancel` then cancels. No `function` or `predicate`; `@e` needs an end
    (`distance=..32`); below the owner whatever looks for entities, `@s` too, needs `others.observe`.
  - `{"repeat": [steps], "until": condition, "times": n}`: `until` is asked after each round; at most one round a tick, so put a
    `wait` in it where a tick is too often. `{"wait": 100}` waits that many ticks, `{"wait": 1200, "until": condition}` at most
    that many. Every step and condition sees `files.*` as they are then, an earlier step's own write too: another rule or you can end a loop by writing it.
  - A program that waits goes on after its event, one at a time for each player the events are about (16 together): events about them meanwhile, or about anybody past 16, only run the rule's `cancel`s (a claimed line is still handed on, or goes to the next claimer when it does not reach the `deliver`) and count as `busy` in `rule list`. One that is over (its `limit`, its time) is listed as `ending` until its program ends; `rule remove` ends it. It pauses and stops with the rule and its scope, ends after an hour of ticks and at a server
    restart: what must last is a rule on `clock:every`.
  - `{"alter": {"amount": 2, "affectedBlocks": {"remove": condition}}}` changes a loader event while it happens, where and when a
    `cancel` may stand: a property takes a number, true or false, a choice's name or `[x, y, z]`; `remove` takes out of a list the
    elements a condition holds for (of a place, `"0"` is x). `ExplosionEvent.Detonate`: `affectedBlocks`, `affectedEntities`. A
    wrong name is refused with those the event takes. Text is never changed; below the owner only `remove` works.
  - The actions of its own: `"cancel"` (a loader event only, before the first wait, call or repeat), `{"command": "..."}` (short; a `call` of `command` where a later step needs its answer), `{"script": "groovy"}`,
  `{"say": [deliveries as in say]}` (to several audiences at once: `to/{p}`, `to/@all`, `out/log`; styling renders, a
  field's value shows exactly as typed, action and coords buttons stay text),
  `{"deliver": "mind/<m>", "note"?: "..."}` (a note with the event's fields wakes that mind; the companion of whoever
  the rule acts for, or in the owner's rule of the player the event is about (a stream event with `player` and `uuid`,
  as `game/join`), opens for it as for their own line, once the game master's host is connected; any other mind must be open),
  `{"file": {"path": "world/...", "text" | "append": "..."}}` or `"edit": {"teams.red": 5}` for fields of a JSON file (never the owner's tables, the manual, people's
  grants or `media/`: change a client program's `data`, path `client/<name>`). `{path}` fills text with any value, but addresses and commands only with plain names, ids and numbers.
  A command that names a player the server does not know yet (`whitelist add`) runs once the server has asked who that is;
  the steps after it do not wait for it.
- `claim: true` with `priority` (on `player/...`): the rule is the one taker of a person's line; without it, it gets a copy (note `routing`).
- The rule acts with its creator's rights as they are at each fire (a refusal turns it off); below owner it cancels
  only where its creator may build and expires after `ttl_hours` (at most 7 days).
- A `{"command"}` runs as whoever the rule was made for, the owner too, online or away (from where they left): `~` and
  `@s` are them. To act at the event, put its dimension and place before the command, from its fields (read one event
  first): `execute in {level} positioned {pos.0} {pos.1} {pos.2} run setblock ~ ~ ~ ...` on a block event,
  `{entity.dimension}` and `{entity.pos.0}` ... on an entity's (decimals: only `positioned` takes them), `{dimension}`
  and `{x} {y} {z}` on a line. Below the owner a rule's `execute in|positioned|at|as` is refused: write
  `setblock {pos.0} {pos.1} {pos.2} ...`, in the dimension its player is in (limit `level` with `when`). Only a rule
  nobody asked for runs at the event's place.
- Without the right to rules you still set yourself a timer: `on: "clock:at +1m"` (one moment, never `every`), `then` only
  `{"deliver": "mind/<you>", "note"}`. A few may wait at once (`max_timers_per_mind`); when one wakes you, set the next.
- `rule {action: "set", name, limit: 5, when: null}` changes only these fields; the rest, its count and lifetime stay, a program
  under way ends. Only for the player and mind it was made for; else make a rule anew. `paused: true` alone lets it rest with its programs, `paused: false` lets it go on.
- `persist`: `true` (the default) keeps a rule across restarts of this world; a new map starts without it. `"server"`
  keeps it on every map; it needs a `name` and `almighty.rules.server`, the owner's by default. `false`: until the
  server restarts. The answer's `kept` says which it is: promise no more than that, and below the owner no more than
  `expires`. A rule kept for the server acts for the person it was made for, not for you: your scope's stop leaves it (remove it by
  name; the owner's `/almighty stop` ends it), `readers` that name only a mind keep a file from it, and it waits while that
  person lacks a right it needs. On a map they have never joined its commands start from the spawn;
  with a permission plugin its commands wait after every start until they join once. In single-player each world is
  another game: keep a rule for the server only when the player means all their worlds. A file `rules/<name>.json` of yours is no rule.
  To change a rule kept for the server, add it again with `persist: "server"`; without it the call is refused.
- A rule turns itself off (`rule.off` on `system`, with the reason) when its own computing goes over
  `budget_ms` per tick on average (default 5, at most 2.5 below owner) for the third time, a run stopped for computing
  over 20 x budget counted (code that runs for the first time is slow), it keeps the server waiting past that budget 10 times, 10 errors in a row, it writes over 200 events in a second, or its event fires off the
  server thread. A pause of the whole server now and then does not count. Bots it drove stop. A turned-off rule keeps its
  text: `rule {action: "list", query, detail: true}`; fix it with `rule {action: "set", name, then: [...]}`;
  until then it stays off, over restarts too.
  The owner's rule files without a script (the default route) only say `rule.slow` past their budget and stay on. So does a
  rule that only cancels, and errors do not turn it off either: if it says so, narrow its `on` or `when`
  (at 50 ms a tick of its own it does turn off).

## Displays that come back
A text a player should be able to read again and keep is no display but a written book: `give <player>
written_book[written_book_content={title: ..., author: ..., pages: [...]}]` (kind `others.give`, for the asker
themself `self.items`); a web link (`open_url`) works in a book and in chat.

A boss bar, a sidebar and a score live in the world: a new map has none. Keep what they show in a file that outlives
the map (not under `games/` or `world/`), and two rules with `persist: "server"` that draw them: one on `game/join`,
one on `file/<path>` for each change.

```
file {"action": "write", "path": "notes/season.json", "text": "{\"day\": 12, \"red\": 7}"}
rule {"action": "add", "name": "season-join", "on": "game/join", "persist": "server", "files": {"s": "notes/season.json"},
      "then": [{"command": "bossbar add season:{player} \"Season\""}, {"command": "bossbar set season:{player} value {files.s.day}"},
               {"command": "bossbar set season:{player} players {player}"}]}
```

- One player's own: a boss bar with an id of its own and `bossbar set <id> players <name>` (kind `chat.all`; an id takes
  only lowercase letters, digits and `_ . -`, so for other names use a number of yours).
- A team's own: a sidebar per team colour, `scoreboard objectives setdisplay sidebar.team.red <objective>`, needs
  `world.rules`; so does every score.
- The action bar shows the status line while you work: say there only what may vanish.
- A command takes only names, ids and numbers from a field, no spaces: a title from a file goes with `say` (`style:
  "title"`), or a script. `bossbar add` of an id that exists fails, which is no error.
