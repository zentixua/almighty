# Zones, quotas and limits

English · [Русский](../ru/admin/limits.md)

What holds below the owner whatever a player's rights: protected areas, hourly quotas, the profile's limits, land
claims, content limits, and the rules players make. Each is set in `config/almighty/policy.toml` or the world's
profile.

## Zones

```toml
[zones.spawn]
dim = "overworld"
from = [-64, -64, -64]
to = [64, 320, 64]
deny = ["build", "area", "world.explosive"]

[zones.arena]
from = [5000, -64, 5000]
to = [5400, 320, 5400]
agent_may = ["build", "bots"]
```

- `deny` (any of `build`, `area`, `bots`, `bots.admin`, `command`, or an effect kind such as `world.explosive`,
  `blocks`, `spawn`) refuses those capabilities inside the box for everyone below the owner. A command is checked where
  it runs and at every coordinate it names; one with a denied kind there is refused ("no explosives at spawn"). Commands
  that move where they run (`execute as`, `at`, `positioned`, `in`) and those whose lines cannot be read first
  (`function`, `schedule`, `execute if function`) are refused while any zone denies `build`, `command` or a kind. Entity
  selectors are not checked.
- `agent_may` (any of `build`, `area`, `bots`, `bots.admin`, or an effect kind) lets the agent use those capabilities
  on its own inside the box even when its floor would not: its own arena.
- `dim` defaults to the Overworld.

A bot spawned below the owner stops its programs while it stands in a zone that denies `bots` or `build`.

## Quotas

```toml
[quotas]
build_blocks = 50000
give_items = 128
summons = 300
```

How many blocks one player's requests may build, how many items they may be given and how many entities they may
summon, per hour, by any path (methods, commands, function lines, rules). Owners have no
quota; each agent's own unasked builds share one budget per agent. LuckPerms meta can set one player's own limits
([LuckPerms](luckperms.md)).

Any effect kind can have an amount too, written in quotes, as how many times an hour one player's requests may do it:

```toml
[quotas]
"others.move" = 20
"world.shared" = 10
"chat.all" = 30
```

It counts commands (each time `execute` runs one, or each player it acts on), builds that place explosives, what bots
do, rules' commands and what the game master, its bots and rules say to others; answers to whoever asked are never
counted. `"code"` also counts scripts. One message counts once, however many people hear it. What a summoned mob or a
datapack does by itself is not counted. The kinds are those of the profile's roles, all but `blocks` (that is
`build_blocks`) and those that only look or answer. Without a line a kind has no limit.

More keys in `[quotas]` limit each agent: `calls_per_minute` (1200; 0 for no limit; more calls get 429) counts each
scope it acts in apart, so each GM mind and each of its helpers has its own count (calls that name no scope share
one); `agent_calls_per_minute` (unset: 20 times `calls_per_minute`, 24000; 0 for no limit) caps all its scopes
together; a standing `events` poll (`events` with `wait` and the newest `after`, so it waits) is not counted, and
cleaning up (`cancel`, releasing an area, removing a rule or a bot) counts only toward `agent_calls_per_minute`, never
its own count, so a looping helper can always be stopped. The GM host's own calls (`host.*`), which carry the lines of
all players, count the same way. `bot_minutes` (240): how many minutes per hour the bots it spawned below the owner
may be online; then a running bot is removed and new ones are refused.

### Limits on profile worlds

A world on a profile adds the profile's `[limits]`, per player over the last 10 minutes, summed over every request
below the owner:

```toml
[limits]
explosives = 20         # explosions: TNT, crystals, fireballs, a mod's strikes its effect table marks explosive
explosive_size = 100    # the summed size of a mod's strikes, where its effect table names the size argument
blocks = 100000
summons = 100
live_mobs = 300         # mobs with AI the game master summoned for one player, alive now
live_mobs_area = 150    # the same, within any 4×4 chunks
live_scripts = 1        # scripts running at once below the owner: for one player's requests, or the agent's own work
```

Any effect kind in quotes, such as `"others.move" = 5`, works here too, counted as in `[quotas]`.

Over a limit the request is refused with the number, the window and who can raise it ("20 explosives in 10 minutes
is this server's limit … Artem can raise it"). Nobody is asked "are you sure?". Mobs summoned with `{NoAI:1b}`
do not count toward the live caps; the refusal says so.

## Claims

With Open Parties and Claims, FTB Chunks or, on Fabric 26.x, a claim mod that registers with Common Protection API
installed, a build below the owner runs only on chunks the requesting
player may build in; an unasked build only on unclaimed chunks. The same holds for commands, rules and bots. This is a
default you can lift: name `others.claims` in a role's `kinds` in your copy of the world's profile, and that role and
the roles above it may build in others' claims. Players are told of it when they join.

## Content limits

Below the owner, unless your own profile lifts a limit by name (see the end of this section):

- builds place plain block states only (no block entity data), and never a block in the tag `#almighty:never_build`:
  command blocks, structure and jigsaw blocks, spawners, barrier, light, bedrock, portals, end portal frames and
  reinforced deepslate;
- chat text and commands may not carry click actions that run or suggest commands, nor the `[Almighty]` prefix the
  server uses for its own prompts;
- text in messages, signs and books may not show what the world holds: no selector that can match mobs or items
  (player selectors are fine), no stored data (`nbt`), no key bindings;
- a `fill`, `clone` or `fillbiome` repeated per entity (`execute as @e …` without `limit=1`) is refused;
- the same limits hold for commands, function lines and rules' commands, read from vanilla's own parse of the
  command: `setblock` and `fill` never place a `never_build` block or block data, `give` and `item replace` never hand
  out a `never_give` item (command blocks, structure blocks, barrier, light, debug stick, spawners, bedrock and the
  like), a spawn egg or an item with components (enchantments, attributes, bundles or shulker boxes
  with contents), `summon` never brings an entity in `#almighty:never_summon` (wither, ender dragon, command-block
  and spawner minecarts) nor NBT with such items, block-entity or spawner data; `data merge|modify block` and
  `loot … loot|fish` need the owner, and so does `item` with a slot source in place of a slot or range
  (`hotbar.0`, `hotbar.*`), since it can reach another player's slots;
- a command whose inline value makes the game roll a number more than 1,000,000 times (`minecraft:binomial`, random
  dyes) needs the owner: the server stands still while it rolls. Every entity and slot it runs for counts, and a
  number known only when it runs, such as a score, counts as the largest there is. The same holds for a data pack's
  file that a command could name;
- an item function that makes an explorer map (`minecraft:exploration_map`) needs the owner, in a command and in a data
  pack: the server stands still while it searches, for minutes if the structure is not there. `locate structure` in a
  command finds the place without that;
- the hourly quotas (`[quotas]`: `build_blocks`, `give_items`, `summons`) are charged whichever way the work is
  done: the `build` method, `setblock`/`fill`/`clone`, `give`/`item replace`, `summon`, each counted
  once per entity an `execute as|at` runs it for. An item a creative bot picks or clones in a menu is checked and counted
  as `give`.

Datapacks may add entries to all three tags.

Each limit has a name, and a refusal names it (`content_kind`): `blocks.data`, `blocks.never_build`, `items.custom`,
`items.never_give`, `items.spawn_egg`, `summon.never_summon`, `world.place`, `loot.table`, `entities.items`,
`execute.passengers`, `content.unchecked`, `speak.clicks` (chat buttons that run or suggest a command, dialogs, in
commands and in the game master's own lines) and `others.claims` (building in others' claims). Nothing lifts them by
default. To lift one for a role and the roles above it, name it in that role's `kinds` in your own copy of the world's
profile (`config/almighty/profiles/`). For example, `kinds = ["items.custom", …]` under `[roles.builder]` lets builders
receive enchanted or named items beyond survival. `"*"` never lifts a limit: only its name does. Undoing an undo (a
redo) replays block data, so it needs both `blocks.data` and `blocks.never_build`.

## Rules made for players

A rule without a script (conditions on an event and steps: cancel, say, deliver to a mind, write a file, run a
command, call any tool, wait, repeat) belongs to whoever asked for it. Its creator's rights are checked again at every
event: it cancels only where they may build, runs commands as them, is held while they lack `almighty.rules` (for a
timer that only wakes its own mind, `almighty.rules.timer`) and runs again when they get it back, and expires after at
most 7 days. Rules made by owners have no time limit. What a rule calls is decided as a call of its creator's, and
nobody is asked: what would need a yes is refused. No rule changes the owner's tables, a role or a player's consent,
nor puts an earlier state of them back. A rule that passes an event's fields on (in what it says, writes or runs)
needs `almighty.observe.players`, because they carry players' names and places. Blocks a rule's commands write are
recorded like any other change, so they can be undone.

Scripts in `config/almighty/scripts/<name>.groovy` run by name for anyone with `almighty.scripts.run` once you approve
them with `/almighty script approve <name>`, and only until the file changes. An approved script runs with full
rights: it is your code.

## World history

Where the server has a [logging mod](../features/compatibility.md#world-history), who did what is players' own data:
reading everyone's needs `almighty.observe.players` (admin by default). Without it a player gets their own history, and
in a box wholly inside a claim they belong to, what anyone did to blocks and containers. A mind (or an agent without
minds) reads one history call at a time and waits at most 10 seconds for the logging mod.

See also: [`policy.toml`](../reference/policy.md) · [How permissions work](permissions.md)
