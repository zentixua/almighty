# Scripts and rules

How to write Almighty's Groovy scripts and event rules by hand: what a script can reach, what is refused, the budgets
that keep the server running, and the rule format. Agents write the same things through the `script` and `rule`
tools ([Tools](../reference/tools.md#script)); you call them on `/rpc` ([Methods](methods.md#acting)) or with the
[command line](cli.md).

## Who may

| What | Node | Default |
|---|---|---|
| A script with code (`script {code}`, `script {path}`), a rule with a script | `almighty.engine` | owner |
| A script the owner approved (`script {name}`) | `almighty.scripts.run` | builder |
| A rule without a script (`when` and `then`) | `almighty.rules` | builder |
| A mind's own timer: `on: "clock:at …"`, `then` one `deliver` to itself | `almighty.rules.timer` | guest |

`scripts.enabled = false` in `config/almighty-common.toml` turns off every script and every rule with a script
([Configuration](../reference/configuration.md#configalmighty-commontoml)).

## Scripts

A `script` call runs Groovy on a thread of its own, never the server's, so the world keeps ticking however long it
runs. It is a job and joins the caller's scope. It waits to start while `scripts.threads` (default 2) others compute; a
script that sleeps, waits for a call's answer or is paused does not count, and a started one never waits for a slot.

```json
{"method": "script", "params": {"code": "(1..5).each { i -> gm.command(\"summon minecraft:firework_rocket ${i * 2} 80 0\"); gm.sleep(500) }"}}
```

| Parameter | Default | Meaning |
|---|---|---|
| `code` | | Groovy source, up to 64 KB; the last expression is the result |
| `path` | | Instead of `code`: a file of the [file tree](../reference/files.md) with the Groovy, read as the caller. The audit names its path and version, not its text |
| `version` | | With `path`, required: the version a `file` write or read answered, whole. A file changed since is not run (409 `conflict`) |
| `name` | | Instead of `code`: an approved script ([Approved scripts](#approved-scripts)) |
| `args` | `{}` | Values the script reads as `args` |
| `wait` | 30 | Seconds to wait for the result (at most 50); past it the call answers with the running job |
| `timeout_s` | none | Stop the script after this many seconds (up to 86400) |
| `sync_ms` | 50 | How long each `gm.sync` block may compute on the server thread (at most 1000); one that waits ends after at most twice that |

The answer is `{ok, value, output, ms, calls, change}`, or `{ok: false, error, line, …}` when the script failed. A
script that does not compile answers `ok: false` with the compiler's message. Past `wait`, follow the job with
`job {id, wait}` (its `calls` and `output` so far) and stop it with `cancel {id}`; a scope stop ends it too.

### A script's API

| Name | What it does |
|---|---|
| `gm.call(tool, [arguments])` | Calls one of the agent's tools with the tool's own arguments, as the caller: `gm.call('area', [action: 'prepare', from: [0, 0], to: [64, 64]])`. Returns the result as plain data. For a script run `for` a person every call is theirs, with the rights they hold at that moment, also when an admin or the console allowed the script; leave `for` out |
| `gm.call(method, [params])` | A name that is no tool is a bridge method: `gm.call('players')`, `gm.call('changes', [limit: 5])` |
| `gm.command('…', …)` | Runs commands, as `gm.call('command', [commands: […]])` |
| `gm.emit(data)` | Writes an `emit` event on the `game/emit` stream |
| `gm.sleep(ms)` | Waits on the script's own thread; a stop ends the wait |
| `gm.sync { server -> … }` | Runs a block on the server thread with the game's objects; the owner's code only ([Game objects](#game-objects)) |
| `args` | The call's `args` |
| `println` | Writes to the answer's `output` |
| `evaluate(text)` | Compiles and runs more Groovy as part of the script: the same checks, imports, variables and stop. Another file's code: `evaluate(gm.call('file', [action: 'read', path: 'skills/x/lib.groovy']).text)`; compare the answer's `version` first, since others may write that file |
| `requester` | In an approved script only: the UUID of the player whose request ran it, or null |

Values in and out are maps, lists, strings, numbers and booleans. A refused call (rights, a wrong argument) throws an
error with `status`, `code` and the message, which the script may catch.

Every call goes through the same checks as the agent's own: the gate, the deny list, pause and the audit log. Calls
touch the world on the server thread in the time it would sleep between ticks, and in a tick only within the tick
budget (`work.ms_per_tick`), so a long script never raises a tick above it.

### Game objects

Players, levels and a mod's state are touched only inside `gm.sync`:

```groovy
gm.sync { server, g -> g.player('Alex')?.health }
```

The block runs on the server thread and is interrupted past `sync_ms` of computing, and its value comes back as plain
data: a game object never leaves the server thread. `g` is the rule API below (`player`, `level`, `bot`, `ship`,
`commandAs`, `fields`). Only the owner's code may use it: a call from the owner, the console, or an approved script.
Below the owner a script that calls `gm.sync` is refused before it runs (403 `owner_only`), and a game class named
anywhere else is refused at compile time.

Common classes are imported: `BlockPos`, `Direction`, `BuiltInRegistries`, `CompoundTag`, `Component`,
`ResourceLocation`, `ServerLevel`, `ServerPlayer`, `Entity`, `EntityType`, `LivingEntity`, `ItemStack`, `Items`,
`Block`, `Blocks`, `BlockState`, `AABB`, `Vec3`.

Groovy's JSON classes are there for every script and rule, imported too: `JsonSlurper` reads a text into maps and lists,
`JsonOutput` writes them, `JsonGenerator` writes with options:

```groovy
def state = new JsonSlurper().parseText(gm.call('file', [action: 'read', path: 'games/war/state.json']).text)
state.round++
gm.call('file', [action: 'write', path: 'games/war/state.json', text: JsonOutput.toJson(state)])
```

### Undo

Everything a script's calls did is one journal change: `undo {change}` reverts it. What a `gm.sync`
block changes directly is not recorded, so the change says its undo is partial.

### Approved scripts

The owner puts a script in `config/almighty/scripts/<name>.groovy` (name: lowercase letters, digits, `-` and `_`) and
approves it with `/almighty script approve <name>` ([Commands](../reference/commands.md#almighty-script)). Then
`script {name, args}` runs it for anyone with `almighty.scripts.run`, as the owner's code: its calls carry the owner's
rights and it may use `gm.sync`. Below the owner its `gm.sync` blocks hold the tick for at most
`[defaults] script_ms_below_owner` (50 ms; [`policy.toml`](../reference/policy.md#defaults)). Any edit to the file
needs a new approval.

## What is refused

Scripts and rule scripts are checked on their parse, before they run. These calls crash or freeze servers and are
refused (a comment or a string that names them is not):

| What | Why | Instead |
|---|---|---|
| Chunk tickets (`TicketType`, `addTicket`, `addRegionTicket`, `forceChunk`, `setChunkForced`) | They crash the server | `area prepare` |
| Synchronous chunk loads (`getChunk`, `getChunkAt`) | The server freezes | `getChunkNow`, and `area prepare` for a distant place |
| Threads and deferred tasks (`new Thread`, `Timer`, `Executors`, `CompletableFuture`, `execute`, `submit`, `schedule` on a receiver) | The game would call them later with no time limit | A rule |
| Event bus listeners (`EVENT_BUS`, `addListener`, `register` on a receiver) | As above | A rule |
| Sleeping on the server thread (`sleep`, `wait()`) | The game freezes | `gm.sleep` in a script, `every` in a rule |
| File reads and writes (`File`, `Files`, `Paths`, `NbtIo`, region files, streams, readers, `getWorldPath`) | They hold the server thread past any deadline | A script call without a `gm.sync` block, `view`, `blocks`, the `file` tool |
| Writing the running world's region files (`region`, `entities`, `poi`), refused when the script gets there | The server writes them by a table it holds in memory: the save is corrupted | `build`, `undo`; reading them, and any use of a copy of a world elsewhere, is allowed. The arguments of a process a script starts are not checked |
| Compiling text past the check (`GroovyShell`, `GroovyClassLoader`, `GroovyScriptEngine`, `Eval`) | It would run with no check, no stop and no imports | `evaluate(text)` |
| JVM exit and processes (`System.exit`, `Runtime` `exec`/`exit`/`halt`, `ProcessBuilder`) | They stop or escape the server | None |

A mod's class may name a client-only class in a method, and Java then lists none of that class's own methods on a
server. Its inherited and interface methods, their properties and its public fields still work in a script; for one of
its own methods the error names the class and shows the call by exact types (`MethodHandles.findVirtual`). In a string
write `"${e.toString()}"` for such an object: Groovy's `"$e"` lists its methods and fails.

The check is an accident guard, not a sandbox: Groovy is dynamic, which is why code in the server's Java process is
the owner's right (`almighty.engine`).

## Rules

A rule makes the server react without an agent: to a stream, a game or mod event, a time or a tick count. It acts in
the tick, with its creator's rights as they are when it fires.

```json
{"method": "rule.add", "params": {"name": "greet-rin", "on": "game/join", "when": {"source.name": "Rin"},
 "then": [{"say": [{"to": "to/Rin", "text": "Welcome back, Rin!"}]}], "limit": 1}}
```

### `on`

| Form | Fires on |
|---|---|
| `player/<p>`, `player/{p}`, `player/*` | A person's lines to the game master; `{p}` binds the name for `when` and `then` |
| `chat`, `game/<type>`, `out/<name>`, `file/<path>`, `client/<program>`, `system/<kind>`, `to/<p>`, `seen/<p>`, `mind/<m>` | That stream's events; `*` globs a part. `file/<path>` is every change of a file by the game master, a command, an import or an undo, also of the owner's tables (`file/norms.md`), but not an edit by hand on the disk; type `end` on the path of a role, a right given to a role or a consent when it runs out |
| `server/restart` | The server's start, with `down_since`. A rule whose creator the permission plugin has not answered for yet, or whose commands wait for them, acts on it once they can, for up to an hour |
| An event class (`BlockEvent.BreakEvent`, `CommandEvent` on NeoForge; `PlayerBlockBreakEvents.BEFORE` on Fabric) | A loader or mod event; `event.types {query}` finds the names |
| `clock:at +5m`, `clock:at 2026-12-12T20:00 Europe/Warsaw` | Once at that time |
| `clock:every 180s` (`s`, `m`, `h`, `d`) | Repeatedly |
| `clock:cron 0 20 * * SAT Europe/Warsaw` | A 5-field cron schedule; the zone defaults to the server's |
| `tick:<n>` | Every n ticks |
| `becomes:if entity @s[scores={wins=3..}]` | The world comes to be as the question says ([What becomes so](#what-becomes-so)) |
| `time:13000`, `time:day`, `noon`, `night`, `midnight` | The world's time of day passes that tick, by itself, by sleep or by a command that moves it on; the event has `day` |

Beside a [login mod](../admin/permissions.md#login-mods), an event with a player who has not logged in reaches no
rule, a script's neither; only a plain `cancel` still holds. A rule on `PlayerLoggedInEvent` runs once they have
logged in, after `game/join`. Other events of the join itself (`EntityJoinLevelEvent` for that player) are not
repeated then.

A command event has one field, `command`, the same text as on `game/command`: only a command the server understood
whole, with the name of each free-text argument in place of its text (`login <password>`). `/msg`, `/teammsg`, `/gm`
and `/almighty` fire no rule but a script's, which reads the event itself.

Events on `client/<program>` come from a [program on players' clients](../features/client-programs.md): `running`,
`event` (what it sent with `emit`, in `event`), `log` (`console.log`, in `text`) and `ended` (`reason`), each with
`player`. They are that player's word: check prices and scores on the server. To answer, a rule writes the program's
data: `{"file": {"path": "client/<program>", "text": {"data": {…}}}}`.

Events on `seen/<p>` tell once a minute how a player's game ran (`fps`, `fps_low`, `longest_ms`, and `rows` of five
seconds) and what in it hid something the server sent (`hidden`): `{"on": "seen/*", "when": {"fps_low": {"lt": 20}}}`.
The rule's maker needs `almighty.observe.players`. The note `diagnose` explains them.

Three events serve menus for players without the client part: a click in an open window (`ContainerClickEvent` on
NeoForge, `ContainerClickCallback` on Fabric; `cancel` keeps the item in place), a dialog's button on 26.x
(`CustomClickActionEvent`, on Fabric `CustomClickCallback`, with what was filled in under `payload`) and `game/pack`, a
player's answer to a resource pack (`state`: `loaded`, `declined` or `failed`).

A rule on a stream fires in the tick after the event; it never hears its own output. For clocks, `missed` says what to
do with times that fell while the server was down or the rule paused or held: `skip`, `once` or `all` (up to 100); the
default is `once` for `at` and `skip` otherwise.

### What becomes so

`becomes:` followed by conditions of the game's `execute` ([Asking the world](#asking-the-world)) fires each time they
turn true: a score, health (an objective of the criterion `health`), a tag, a team, an item in hand, a place, a block.

```json
{"method": "rule.add", "params": {"name": "goal", "on": "becomes:if entity @s[x=10,y=64,z=10,dx=5,dy=3,dz=5]",
  "then": [{"say": [{"to": "to/@all", "text": "{player} is in the goal"}]}]}}
```

- With `@s` it is asked of every player online, and the event is about the one for whom it turned true: `player`,
  `uuid`, `x`, `y`, `z`, `dimension`. Without, it is asked once, at the world's spawn.
- It is asked every tick (about 0.5 ms a tick for 100 players, below the owner; less for the owner), which counts toward
  `budget_ms`. Between two ticks it may turn true and false again unseen.
- A new rule fires at once for what is so already, and for a player it meets for the first time. It remembers for whom it
  was so: coming back to the server or a restart is no news, only turning false and true again is.
- With `every`, or while a player's earlier program still runs, the next one waits its turn as long as it is so.
- What nobody can tell now, such as a place that is not loaded, is a `rule.error` once a minute and leaves it as it was.
  Where the creator may not run commands it counts as not so.
- It takes the rights a question before a `cancel` takes; below the owner, `@s` needs `others.observe`.

### `when`

Conditions on the event's fields, all of which must hold (up to 64 comparisons; `all`, `any` and `not` at most 8 deep):

| Entry | Holds when |
|---|---|
| `"path": value` | the field equals the value |
| `"path": {"gte": 0, "lt": 60}` | every operator holds: `ne`, `lt`, `lte`, `gt`, `gte`, `in` (a list), `contains`, `exists` (`true` or `false`) |
| `"all": [conditions]` | each of them holds |
| `"any": [conditions]` | at least one of them holds |
| `"not": condition` | it does not hold |

Paths are dotted (`source.name`, `pos.1`); `all`, `any` and `not` are no field names. A field that is not there equals
only `null` and is neither less nor more; `ne` a value and `exists: false` hold for it. An operator given the wrong kind
of value, such as `lt` with a text, is refused. On a person's line the fields also include `from` and `text`.
Read a few events of the stream with `events` first to see their fields.

A condition that can never hold is refused as the rule is made, because it needs a field that a loader event, a clock or
`tick:<n>` does not have (the refusal lists those it has), or a file that `files` does not name. If it can hold without
that field, as in an `any`, the rule is made and the answer carries a `note`. What a stream's events hold is not fixed:
there a `note` says when the condition needs a field that none of the events so far has. A rule file of the owner is
not checked this way.

```json
{"any": [{"pos.1": {"gte": 0, "lt": 60}}, {"not": {"entity.name": {"in": ["Alex", "Rin"]}}}]}
```

### `then`

A program of up to 64 steps, run in order. These steps decide and wait:

| Step | What it does |
|---|---|
| `{"if": condition, "then": [steps], "else": [steps]}` | Runs one of the two lists; conditions as in `when`, `else` may be left out |
| `{"if": {"command": "if … unless …"}, …}` | The same, asked of the world as the event happens ([Asking the world](#asking-the-world)) |
| `{"repeat": [steps], "until": condition, "times": n}` | Runs the steps, then asks `until`; at least one of the two. At most one round a tick |
| `{"wait": ticks, "until": condition}` | Goes on after that many ticks (1 to 72,000), or as soon as the condition holds |

These act:

| Step | What it does |
|---|---|
| `{"call": {"tool": "…", "args": {…}}, "as": "r"}` | Calls any tool with the arguments the game master would give it, as the creator. `as` keeps the answer as the field `r` for the steps after it |
| `"cancel"` | The loader event does not happen (event rules only, before the first `wait`, `call` or `repeat`; below the owner, only where the creator may build) |
| `{"alter": {"amount": 2, "affectedBlocks": {"remove": condition}}}` | Changes the loader event while it happens ([Altering an event](#altering-an-event)); where and when a `cancel` may stand |
| `{"command": "…"}` | Runs a command as the creator |
| `{"script": "…"}` | Runs Groovy on the server thread ([A rule's script](#a-rules-script)) |
| `{"say": [deliveries]}` | Deliveries as in the `say` method; one it would refuse is refused as the rule is made |
| `{"deliver": "mind/<m>", "note": "…"}` | Wakes that mind with a note carrying the event. A companion opens for it, if it is the creator's own or, in an owner's rule, that of the event's player (a stream event with `player` and `uuid`, as `game/join`); any other mind must be open |
| `{"file": {"path": "…", "text" \| "append": "…"}}`, `{"file": {"path": "…", "edit": {"teams.red": 5}}}` | Writes a file whole, adds to its end or changes fields of a JSON file as `file {action: "edit"}` does (at most 1,000,000 bytes a file; past it a line is refused, an error of the rule), as the creator (never the owner's tables, the manual, people's grants or `media/`: a rule changes a client program's `data` through `client/<name>`) |

`{path}` in an action fills in the event's field of that path. In `say` text any value is filled; in addresses and
commands only plain names, ids and numbers, so chat text never becomes a command. An `edit`'s
value that is a single `{path}` is the field as it is, a number or a list.

A call is decided when it runs, by the same rights, limits and deny list as any call of the creator's, and its writes
belong to the rule's change. The steps after it wait for its answer (up to 65,536 characters with `as`). A refusal ends
the program and is an error of the rule. A rule asks nobody: a call that needs a yes is refused. No call of a rule
writes the owner's tables or a player's consent or puts them back by an undo, changes roles or moves to another scope. A
rule made below the owner makes no rules, opens and changes no minds, and speaks only by its own `say` step. An entity
list that left players out, because the creator may not see where they are, is an error: it does not say that nobody is
there. Fields fill a call's arguments only with plain names, ids and numbers, inside lists and objects too.

What waits for nothing happens within the event. The rest goes on after it, one program at a time for each player the
rule's events are about (who acts in it or is behind the damage, or the event's `uuid`; events that name nobody share
one), 16 together: while it does, further events about them run only the rule's cancels (a claimed line is still handed
on, by the way to its `deliver` alone; one that does not reach it goes to the next claimer) and are counted as `busy`
in the list, and so is an event about another player while 16 go on. The list's `running` is how many do. A program
stands still while the rule is paused, and ends with the rule, with a stop of its scope, after 72,000 ticks (an hour),
at a server restart or when the owner's rule files are read again. A rule that is over, by its `limit` or its time,
finishes what it began: until then the list shows it as `ending`, and it can be removed. A job that a call started (a
build) goes on after the program ends; its scope's stop reaches it.

```json
{"method": "rule.add", "params": {"name": "raid", "on": "game/raid", "then": [
  {"repeat": [
    {"call": {"tool": "command", "args": {"commands": ["execute positioned 100 70 200 run function raid:wave"]}}},
    {"wait": 1200, "until": {"files.raid.cleared": true}},
    {"say": [{"to": "to/@all", "text": "The next wave is coming"}]}
  ], "times": 3}], "files": {"raid": "games/raid.json"}}}
```

### Asking the world

A `cancel` or `alter` has to be decided while the event happens, before any call could answer. An `if` can ask the world
at that moment in the words of the game's own `execute`: score, entity, block, blocks, items, data, biome, dimension,
loaded.

```json
{"if": {"command": "if score duel state matches 1 unless entity @s[tag=referee]"}, "then": ["cancel"]}
```

`@s` is the event's player and `~ ~ ~` its place; fields such as `{player.name}` are filled with plain names and
numbers. All of its conditions have to hold; it answers yes or no and hands on no data.

- It stands only where a `cancel` may: on a loader event, before the first `wait`, `call` or `repeat`. After them, a
  `call` and an `if` on its answer say the same, with the data.
- Where there is nothing to look at (a block without contents, nobody near), `if` is no and `unless` is yes
  (in a chain the game itself drops both).
- An answer nobody has (a place that is not loaded, an objective that does not exist, a field that is missing or fits no
  command) is
  not "no": it is an error of the rule, and a rule that has a `cancel` then cancels. Such errors never turn a rule off.
- A search of entities needs an end, such as `distance=..32`, and all of that box has to be loaded. Players and names
  are found wherever they are; ask for a player by name, not by UUID. `function` and `predicate`, also in a selector,
  are refused: the first has no bound on its time, and the second may look at a place that is not loaded. The time
  counts toward `budget_ms`.
- Below the owner it is decided as a command of the creator's (`almighty.command`), whether they are online or not.
  Whatever looks for entities, `@s` and names among them, takes the right to look at other players (`others.observe`),
  whoever is there. A rule whose creator lost a right is held and stops nobody.

### Altering an event

`alter` changes what an event is about to do, by the names its fields have. A property the event has a setter for takes
a number, `true` or `false`, a name of a fixed choice, or a position `[x, y, z]`. A list is shortened: `remove` takes
out every element its condition holds for, where an element is seen as the fields show it (a place is a list, so `"0"`
is its x). A refusal names what the event takes. Text, such as a chat line, is never changed.

This blast on NeoForge leaves everything between x 100 and 140 standing:

```json
{"on": "ExplosionEvent.Detonate", "name": "spare-the-house", "then": [
  {"alter": {"affectedBlocks": {"remove": {"0": {"gte": 100, "lte": 140}}}}}]}
```

A rule needs the same rights and places for it as for `cancel`. Below the owner only `remove` works; giving a property a
value is the owner's. All changes of a step are checked before the first is made, and the steps after it see the event
as it is then. Fabric's events mostly have nothing to change: their fields are the arguments of a callback, and only a
list among them that can be shortened is.

### Other keys

| Key | Default | Meaning |
|---|---|---|
| `name` | one the server makes, in the answer | 1 to 64 letters, digits, `_ . : -`; adding a rule with the same name replaces it |
| `every` | 0 | At most once per this many ticks |
| `limit` | 0 (none) | Remove the rule after this many fires, counted over restarts (for a rule file, since the files were last read); one skipped within its event because its creator is away, before it did anything, is none |
| `priority` | 0 | Higher runs first; among claiming rules the highest wins |
| `claim` | `false` | On `player/…`: the rule is the one taker of the person's line, instead of a copy |
| `budget_ms` | 5 | Average computing time per tick the rule may take (0.1 to 1000; below the owner at most 2.5) |
| `persist` | `true` | How long the rule is kept: `true` with this world, `"server"` on every map (needs a `name` and `almighty.rules.server`), `false` until the server restarts. The answer's `kept` says it in words |
| `files` | none | `{name: path}`, up to 8 files the rule reads at each fire ([Files a rule reads](#files-a-rule-reads)) |
| `paused` | `false` | The rule rests until `rule.set` says `paused: false` ([Changing a rule](#changing-a-rule)) |
| `ttl_hours` | none for the owner | Lifetime; below the owner at most 7 days, and that by default |

The two limits below the owner are `rule_budget_ms_below_owner` and `rule_ttl_days_below_owner` under `[defaults]` in
`policy.toml`. Every rule joins the creator's current scope, so `scope stop` removes it. A rule kept for the server
belongs to no mind and no scope of a world: it acts for the player through the agent, in the agent's root scope. It is
changed by adding it again with `persist: "server"`; the same name without it is refused (409).

A `{"command"}` action runs as the player the rule was made for, an owner too, online or away: `~` is where they stand
or left, in the dimension they are in. To act where the event happened, put its dimension and place, from its fields,
before the command:

```mcfunction
execute in {level} positioned {pos.0} {pos.1} {pos.2} run setblock ~ ~ ~ minecraft:glass
```

That is a block event. An event about an entity has `{entity.dimension}` and `{entity.pos.0}`, `{entity.pos.1}`,
`{entity.pos.2}`; a player's line has `{dimension}` and `{x} {y} {z}`. Keep `positioned`: an entity's place has
decimals, which `setblock` itself does not take. Field names differ between loaders and events: read one event first.
A rule made below the owner may not move its command with `execute in` or `positioned` (zones and claims are read from
the command itself): on a block event it writes `setblock {pos.0} {pos.1} {pos.2} minecraft:glass`, in the dimension
its player is in, so limit it to that one: `"when": {"level": "minecraft:overworld"}`. The commands of a rule file, or
of a rule nobody asked for, run at the event's place.

### Files a rule reads

`files` names files of the game masters' tree, never the owner's tables or the catalog. At each fire the rule reads them
as its creator, once the conditions on the event itself hold. A `.json` file gives its fields, any other its text:

```json
{"method": "rule.add", "params": {"name": "score-join", "on": "game/join", "persist": "server",
 "files": {"war": "notes/war.json"}, "when": {"files.war.on": true},
 "then": [{"say": [{"to": "to/{player}", "text": "Red {files.war.red}, blue {files.war.blue}"}]}]}}
```

A path takes the event's fields as an address does. A file that is missing or not the creator's to read is an absent
field; one that is not valid JSON is an error of the rule. In a program each step and condition sees the files as they
are then, an earlier step's own write too, so a loop can run until a file changes. A change made with the `file` tool
holds at once; one made on the disk by hand, or by the undo of a change or an import, within a second. Reading counts toward
`budget_ms`; waiting for a slow disk counts as the rule keeping the server waiting ([When a rule turns itself
off](#when-a-rule-turns-itself-off)). A note to a mind may not carry a file's text: the mind reads the file itself and
sees for whom it was written.

### A rule's script

A rule's script runs on the server thread, inside its per-fire budget. Its variables:

| Name | What it is |
|---|---|
| `event` | The event: a loader event object, or a stream event's fields as a map (a whole number stays whole: `5`, not `5.0`) |
| `rule` | The rule's id |
| `files` | What the files in the rule's `files` hold, by name (numbers as in `event`) |
| `state` | A map shared by all rules until the server stops (lasting state belongs in files) |
| `server` | The `MinecraftServer` |
| `gm.command('…')`, `gm.commandAs(entity, '…')` | Commands at the Overworld spawn, or as an entity |
| `gm.emit(data)` | An `emit` event on `game/emit` (`data` is marked `untrusted` when it holds text: a mind that a rule hands it to acts as for an unknown author) |
| `gm.fields(object)` | An object's properties as the streams show them |
| `gm.player(name)`, `gm.level('minecraft:the_nether')` | An online player, a dimension; null if absent |
| `gm.bot(name)`, `gm.bots()` | Bots; `bot.act(steps[, replace])` runs a step program, `bot.send(packet)` sends a packet |
| `gm.ship(name)`, `gm.ships()` | Ships, with a ship mod installed |

Its return value is ignored.

```json
{"method": "rule.add", "params": {"name": "count-ticks", "on": "tick:20",
  "then": [{"script": "state.n = (state.n ?: 0) + 1"}]}}
```

### Changing a rule

```json
{"method": "rule.set", "params": {"name": "raid", "limit": 5, "when": null}}
```

`rule.set` changes the fields given and leaves the rest; `null` takes a field away. How often it has fired, its
lifetime and, unless `on` changes, its next time and for whom a `becomes:` was so stay as they were. `limit` counts
the fires so far, so give more than those. A program under way ends, and a rule that had turned itself off is on. It
is checked as a new rule is. `persist` between this world and `"server"` is the one thing it does not change: add the
rule anew.

The changed rule acts with the rights of whom it was made for, so only the same call changes it: the same player
through the same agent and mind. A mind that made it for one player and now serves another cannot. Anybody else who
may, makes a rule of their own.

`paused: true` alone lets the rule rest, with its programs where they are; `paused: false` lets it go on. It is kept
over a restart, and `rule.add` takes it too. Times that come meanwhile count as missed (`missed`), and a rule whose
lifetime ends at rest is over. Whoever may remove a rule may pause it.

An `undo` of either brings back what the rule was, counting on, unless it was changed again or is gone.

### When a rule turns itself off

A rule turns off (a `rule.off` event on `system`, with the reason) when:

- it computes above `budget_ms` per tick on average over the last 20 ticks for the third time (work that
  goes on counts again with each further budget it takes; the count is never reset);
- three runs of its script compute over 20 × `budget_ms` (at least 50 ms, at most 10 s) and are interrupted; each counts
  as one of those three times;
- 10 times it holds the thread for over 20 × `budget_ms` within 20 ticks without computing (it waits for something), and
  never runs normally for 10 seconds in between;
- it fails 10 times in a row;
- it writes over 200 events in a second;
- its event fires off the server thread.

Code costs far more when it runs for the first time: Groovy links each call and Java loads its classes. So the first run
of the script is not timed, and the first two overruns, which another way through the script may cause, only count.
Computing is the thread's CPU time, so a garbage collection or a busy moment of the machine does not count. A run that
waits in a loop is interrupted after at most twice the limit of one run, which counts as a failure.

The same holds for the limit of a single run and of a `gm.sync` block: time counts only on ways through the script it
has gone before, so a first run is never cut for the loading of classes, and a loop counts from its second pass.

A run that fails is a `rule.error` event on `system` (at most one a second). The mind whose rule it is gets a note
when the rule begins to fail or fails in another way, the next one after a minute at the earliest, then ten, up to a
day; it also gets one when the rule turns off. For a script the note names the exception and the line; its text, which
may quote a player, is in the event.

Bots its script drove stop. A turned-off rule stays listed with its text (`rules {detail: true}`): fix it and add it
again under the same name. It stays off after a restart too, until somebody adds it again or, for a script in a
rule file of the owner, the rule in the file changes; `rule remove` of such a rule also lets it start anew at the next
start. The owner's rule files without a script are on again after a restart.
A person's line or a note to their companion that nobody could take, because no host is connected or the companion
could not open, is a `rule.error`, but never one of the ten that turn a rule off. A rule whose
creator no longer holds a right it needs is held instead, and goes on when the right comes back.

Two kinds of rules stay on:

- the owner's rule files without a script: from the third time past their budget they only say `rule.slow`, at most
  once a minute;
- a rule whose only action is `"cancel"`: it protects something, so neither its budget nor failures turn it off. From
  the third time past its budget it says `rule.slow` in the same way, and its mind gets a note the first time. It
  turns off only if, past its budget, it alone computes for whole ticks (50 ms each on average over 20 ticks), or if
  its event fires off the server thread.

### Rule files

Rules can also be files: `data/<namespace>/almighty/rules/<name>.json` in a mod or datapack, and
`config/almighty/rules/<name>.json` on the server. A file is one rule object (the same keys as `rule.add`) or
`{"rules": [...]}`; a rule without a name takes the file's. A later file of the same name replaces an earlier one,
the server's folder last. They are the owner's rules: no lifetime, never saved with the world, read again when the
files change. The mod ships one, the default route of people's lines to their companion mind:

```json
{"name": "default-route", "on": "player/{p}", "claim": true, "priority": -1000,
 "then": [{"deliver": "mind/companion-{p}"}]}
```

`config/almighty/rules/default-route.json` with `{"rules": []}` turns it off.

## See also

- [Methods](methods.md)
- [Tools: script](../reference/tools.md#script) and [rule](../reference/tools.md#rule)
- [For mod and datapack authors](mod-authors.md)
- [Permission nodes](../reference/permission-nodes.md)
- [Rules made for players](../admin/limits.md#rules-made-for-players)
