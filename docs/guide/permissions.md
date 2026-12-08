# Permissions and policy

English · [Русский](../ru/guide/permissions.md)

The agent can do everything an operator can, and more. One file, `config/almighty/policy.toml`, decides how much of
that it uses, for whom and where. It is written with comments on first start. Edit it and run `/almighty reload`, or
ask the game master to change it ([below](#changing-the-policy-by-asking)). A file with a mistake is refused with the
exact error, and the previous policy stays in force.

## Roles

Every player and every agent has one of five roles. Each includes everything below it.

| Role | Who has it without a permission plugin | What it allows by default |
|---|---|---|
| owner | Players listed in `owners` (verified), the console | Everything: scripts, rules with scripts, any command |
| admin | Operators of level 3 or 4 | Look at other players, creative bots, undo anyone's changes and remove their rules, read the audit log, decide requests above a player's rights |
| builder | Operators of level 2 | Keep areas loaded, add rules without scripts, run scripts the owner approved |
| member | Every verified player on a friends' server, operators of level 1 | Build, give themselves items, bots in survival, speak to everyone, write the world's files (memory, games, skills, notes) |
| guest | Every other verified player on a public server, every unverified player | Look at the world, read notes, get private answers, run commands at their own operator level |

Commands always go through vanilla's own permission checks: a request runs its commands at the requester's own
operator level, or at the level of their role if that is higher (owner 4, admin 3, builder 2, member and guest 0),
never above the agent's ceiling. Unasked, the agent runs commands at the level of its floor.

Owners are listed by UUID, never by name. On a server with no owner yet, the first verified level-4 operator who
approves a sign-in in game becomes the owner ([Getting
started](getting-started.md#3-approve-the-sign-in-with-its-code)). Add more with `/almighty owner add <player>` in the
console or in game as an owner (the player must have joined once). `/almighty role <player> <role> [duration]` raises a
verified player to a role for a while, for example `/almighty role Alex builder 3h`; admins may give only roles below
their own, nobody can give owner this way, and it never lowers what the preset or operator level gives (to restrict
someone, use LuckPerms).

The game master gives roles by asking too ("make Bob a builder until 23:00"; `until` is in the policy's `timezone`). An
owner's or admin's request applies at once, for roles below the requester's own. On its own initiative the agent may
only clear or narrow an existing grant (a role no higher, ending no later; owners online are told); any other grant
waits for a holder of `almighty.policy.approve` to allow it in game.

### Verified players

`identity` in `policy.toml` sets which players count as verified:

| Value | Verified |
|---|---|
| `auto` (default) | Players with a Mojang account UUID on an online-mode server, and Bedrock players through Floodgate |
| `mojang` | The same, without Floodgate |
| `proxy` | As `auto`, for a server behind Velocity with modern forwarding (its own `online-mode` is off) |
| `offline` | Everyone: you vouch for every name, for example on an offline LAN among friends |

With `auto` or `mojang` on a server with `online-mode=false`, nobody is verified, because any client can claim any UUID
there. An unverified player is a guest for Almighty's capabilities whatever their role or a permission plugin says;
commands they ask for still run at their vanilla operator level.

## Presets

`preset` sets what an agent does when nobody asked: its own initiative, or text from players it reads in chat.

| Preset | Unasked, an agent acts as | For |
|---|---|---|
| `private` | Its ceiling (below) | A server where only owners talk to the agents |
| `friends` | A member | A server among people you know. A fresh install starts here |
| `public` | A guest | A server open to anyone |

A request from a player is different: the agent attaches the ticket of that player's message (`for`, which every tool
takes), and the call runs with that player's rights. A ticket only narrows: it never gives more than the agent's
ceiling.

### Who an agent hears

An agent hears a player only if that player holds every right the agent has unasked: each capability of its floor
and its command level. So acting on what it reads never gives anyone more than they may do themselves.

- On `private` an agent's floor is its ceiling, so only owners reach an owner-ceiling agent.
- On `friends` verified players (members and up) reach it; unverified players do not.
- On `public` everyone reaches it.

Below that, `/gm` is answered by the server: "The game master here takes requests only from players trusted with
what it can do." Their chat lines, typed commands and whispers to its bots stay out of what that agent reads. A GM
bot's own chat is always heard.

## Agents: ceiling and floor

```toml
[agents.gm]
ceiling = "owner"

[agents.codex]
ceiling = "admin"
floor = "builder"
```

- **ceiling** is the most an agent may ever do, whoever asks. Unlisted agents have `admin`; the default agent `gm`
  has `owner` in the template.
- **floor** is what it may do unasked. Without it the preset decides; it is never above the ceiling.
- **profile** (`full` or `compact`) and **images** (`true` or `false`) are that agent's MCP defaults: `compact` gives
  5 short tools for small models, `images = false` sends views as text only. `?profile=` and `?images=` in the
  connection address override them.
- **allow_from** lists the addresses or ranges its token works from, for example `["203.0.113.7", "10.0.0.0/8"]`.
  From anywhere else the token is refused and counts as a wrong token. Without it, any address.
- **deny**, **grant** and **deny_in** give one game master its own rights, beside the others':
  `deny = ["world.explosive"]` refuses explosives through this agent for everyone below you; `[agents.<name>.grant]`
  with `member = ["self.creative"]` lets members do that through this agent only; `[agents.<name>.deny_in]` with
  `spawn = ["blocks"]` refuses building through it in the zone `spawn`. If the agent edits its own policy to refuse less
  or give more, the change waits for your approval.
- **minds** give rights through one mind of this game master only, for example for an event: the minds a game master
  opens all run under its agent, so this is how you name one. `[agents.gm.minds.chaos-god]` with
  `until = 2026-12-07T23:00:00` (in your `timezone`) and `[agents.gm.minds.chaos-god.grant]` with
  `member = ["world.explosive"]` lets members ask that mind for explosions until 23:00, and nothing more through any
  other mind; `deny` and `deny_in` work as above. Players see what such a section gives or refuses them in `/gm who`
  while it lasts.
- **names**, **typo_names** and **display_name** say how players call this game master and what its lines are signed
  with: `names = ["chaos", "хаос"]` makes "Chaos, …" in public chat a line to the game master, `typo_names` are also
  heard with one typo (use only names no real word is one letter away from), and `display_name = "Chaos"` (2 to 24
  letters, digits, spaces, `_`, `'` or `-`) starts its lines. Without them the default agent is called "almighty" or
  "алмайти" and signs "Almighty". Which mind takes a line is decided by rules, not by the name ([Game master
  mode](game-master.md#minds-and-where-a-line-goes)). All game masters share the same files.

### Your own app

`/almighty approve <code> <name> owner` adds `ceiling = "owner"` for that app; on a new server the first app gets it
from the plain `/almighty approve <code>`. On a friends' or public server the app still acts unasked as a member or a
guest, because player text can reach it through the event streams. When you ask in game with `/gm`, your request carries
your owner rights. To give the app your rights for everything, add `floor = "owner"` under its `[agents.<name>]` and run
`/almighty reload`; the app then hears only owners (see [Who an agent hears](#who-an-agent-hears)).

## Capabilities

Each capability is a permission node `almighty.<name>`. Without a permission plugin each one answers from the role
ladder at its default role.

The default roles are data: the mod's `data/almighty/almighty/rights/methods.json`. A datapack's
`data/<namespace>/almighty/rights/*.json` or your own `config/almighty/rights/*.json` changes them, for example
`{"defaults": {"web": "guest", "bots.admin": "builder"}}` (a later file wins). Only your own files may lower
a node whose default is admin or owner. Changes apply within two seconds.

| Node | Default role | Allows |
|---|---|---|
| `almighty.knowledge` | guest | Read notes, the server catalog and the event streams |
| `almighty.observe.world` | guest | Look at the world: status, maps, views, blocks, entities, jobs |
| `almighty.speak.reply` | guest | Answer players privately |
| `almighty.command` | guest | Run commands and functions at the requester's own operator level |
| `almighty.policy` | guest | Read and propose changes to Almighty's own files |
| `almighty.files.write` | guest | Write, undo and purge the game masters' files (who may read or change each file is the file's own readers and writers) |
| `almighty.minds` | member | Open, change and close minds: separate game master sessions with the opener's rights minus what each drops (how many at once: `[minds] open_guest`, `open_member`, `open_builder` in `config/almighty-common.toml`, 0, 1 and 3; admins and owners have no bound) |
| `almighty.speak.all` | member | Speak to everyone, titles |
| `almighty.workspace` | member | A mind runs its full Claude Code toolset (shell, files, subagents) inside a box that holds only its own workspace. The game master's host enforces it; a mind lends its box to everyone it serves |
| `almighty.web` | member | A mind reaches the web (WebSearch, WebFetch, curl) from your server's IP address. Outside actions show in the audit but are not undone; a mind lends its web to everyone it serves |
| `almighty.build` | member | Build, and undo one's own builds |
| `almighty.bots` | member | Bots in survival or adventure |
| `almighty.area` | builder | Keep areas loaded |
| `almighty.rules` | builder | Rules without scripts |
| `almighty.scripts.run` | builder | Run scripts the owner approved |
| `almighty.observe.players` | admin | Look at other players: where they are and what they see |
| `almighty.observe.lines` | admin | Read what players said to another agent and what others were shown (`player/` and `to/` streams) |
| `almighty.bots.admin` | admin | Creative or spectator bots, client packets, skins |
| `almighty.bots.disguise` | owner | Bots that look like players: no `[bot]` marker, or a name or skin of a player your server knows. Lower it in your own `config/almighty/rights/` file; joining players are then told |
| `almighty.undo.any` | admin | Undo other agents' and players' changes; remove or replace rules made for others |
| `almighty.audit` | admin | Read the audit log |
| `almighty.approve` | admin | Decide players' commands above their rights (`ask_admin`) |
| `almighty.engine` | owner | Scripts and rules with scripts: code in the server's Java process |
| `almighty.rules.everywhere` | owner | Rules that cancel something with no place in the world (a chat message, a command) for everyone |
| `almighty.policy.approve` | owner | Allow the game master's own changes to the policy and roles |
| `almighty.packs` | admin | Put resource packs on players (a player may decline an optional one) |
| `almighty.packs.required` | owner | Put required resource packs on players (declining one disconnects them) |
| `almighty.file.policy` | owner | Ask for `policy.toml` changes (one that grants still waits for the owner) |
| `almighty.file.world` | owner | Choose the world's profile (one that grants still needs the owner's click) |
| `almighty.file.norms` | owner | Write the house norms |
| `almighty.file.roles` | owner | Write a game master's role (`roles/<agent>.md`) |
| `almighty.file.scripts` | owner | Read and write scripts (they run only once the owner approves them) |

The `almighty.file.*` rows decide who may change which of Almighty's files through the game master. Lower one in
`config/almighty/rights/<name>.json`, for example `{"defaults": {"file.roles": "builder"}}` lets builders write the game
masters' roles and nothing else; a datapack cannot lower them. Walking back script approvals, granted roles and grants
to roles stays the owner's whatever these rows say.

### LuckPerms

With LuckPerms installed it decides these nodes for players, for example
`/lp group default permission set almighty.build false`. On Fabric, LuckPerms is reached through
fabric-permissions-api, which LuckPerms provides. An unverified player stays a guest whatever a plugin grants.

- **Quotas per player:** the integer meta `almighty.quota.build_blocks`, `almighty.quota.give_items` and
  `almighty.quota.summons` set one
  verified online player's hourly limits in place of `[quotas]`, for example
  `/lp user Alex meta set almighty.quota.build_blocks 200000`.
- **Grants inside one zone (NeoForge):** a node granted in the context `almighty:zone=<zone>` holds only inside that
  zone of `policy.toml`, for example `/lp user Alex permission set almighty.build true almighty:zone=arena`: a
  request beyond Alex's rights then runs when it lies wholly inside the arena. Fabric's permission API has no
  contexts.
- **Roles, levels and effect kinds (worlds on a profile):** the meta `almighty.role` (guest, member, builder or
  admin; never owner) is a verified player's role in place of the preset and `/almighty role`, and `almighty.max_level`
  (0 to 3) the command level their requests run at. Each effect kind is a node `almighty.kind.<kind>`
  (`almighty.kind.others.harm`, `almighty.kind.world.explosive` …): a value set in the plugin wins over the profile,
  `false` too; unset, the profile decides. For example `/lp group builders meta set almighty.role builder` and
  `/lp group default permission set almighty.kind.others.give false`. Nothing here lifts the deny list or the
  content limits, and nothing passes the agent's ceiling. The agent's first `status` lists such lines under
  `connection.permission_setup`, and names FTB Ranks when it is installed (it decides which commands a player may
  type, and a request runs as the player's own command).

Without a permission plugin, roles come from the ladder above and `/almighty role`.

## Rights by effect (world profiles)

A world that runs on a profile (`profile = "survival-friends"` and the others in `<world>/almighty/world.toml`: a new
world gets one from its facts, and the owner can pick another) decides commands by what they do, not by their names. The
server reads each command with the game's own parser, names its effect (`self.move`, `others.give`, `spawn`,
`world.rules`, `others.harm` …) and checks it against the kinds the player's role holds in the profile:

- within the player's rights it runs at once, as the player's own command, at the role's `max_level` (never below
  their own operator level, never above the agent's ceiling). Nobody is asked: no `[Allow]` for `tp` to yourself,
  `data get`, `spreadplayers` on yourself or a gift to a friend where the profile allows gifts;
- beyond them it is refused with what is missing in plain words and who can allow it;
- a command of a mod no effect table names runs only at the level the player could type it themself;
- what undo cannot bring back and that lands on another player or the world (a kill, a spawn point set for someone,
  teleporting, pranking, giving effects to or changing the game mode of another player, a game rule, a biome, an
  explosion, fire or a fluid poured, a map reset) asks an owner first, never the owner's own request; a cow killed runs
  at once (the world's mobs are the game master's to play with), and the time set too, since undo restores it. With no
  owner online the request is refused, saying who can allow it, and waits in the owner's `/almighty inbox`. A profile
  where that is normal play lifts it with `owner_decides_unrestorable = false` (minigames and single-player do);
- content limits and quotas hold on every path, as below.

A function runs line by line below the owner, each line decided at its turn; a refused line stops the rest.
`[safety] confirm_first` still asks the requester for the kinds you list there. Other methods (`build`,
`script` …) keep their capabilities. `/almighty check <player> <command>` shows the effect and every step of the
decision. The owner can name a mod's commands in `config/almighty/effects/*.json` (the format of
`data/minecraft/almighty/effects/vanilla.json`; these files win over datapacks).

### Asking the owner

On a profile with `above_rights = "ask_owner_now"` (the friends, rp, minigames and skyblock templates), a verified
player's request beyond their rights is also put at once to the owners online, as one private line. Admins online who
hold the right are asked too. The player hears who was asked. The line offers:

- **[Allow]** runs this one request with the decider's rights, as the player's own command. Nothing is remembered.
- **[Members, tonight]** / **[Members, always]** (owners only) do the same and also give that right to the player's
  role, until 06:00 in the policy's time zone or until you take it back. Only rights up to a builder's are offered,
  never to guests. Harm to others, the world's rules, server administration, code, mod commands without an effect
  table and a map reset are never given to a role this way.
- **[Deny]** refuses it, and that player is not asked about that right again until 06:00.

`/almighty grants` lists the rights given to roles; `/almighty grants clear <right>` takes one back. They are kept in
`config/almighty/kind-grants.json`. An owner gets at most 6 such lines an hour; the rest wait in `/almighty inbox`.
Public servers and single-player worlds never ask this way.

A world gets its profile when Almighty first starts on it (the template setup picks, `<world>/almighty/world.toml`).
Another template is chosen by asking the game master (Rights by effect, above), or by writing `profile = "<name>"` in
that file; the world reads it within a few seconds.

## Confirmations

By default nothing a player asks for waits for their own yes: a request within their rights runs at once, and one beyond
them is refused or goes to the owner (above). You choose what still waits, in `[safety] confirm_first`: effect kinds
(`others.move`, `world.rules`, `blocks`; `/almighty check <player> <command>` shows a command's kind) or methods
(`build`, `script`); a command name there is a mistake the policy names. Owners are never asked. The server asks the
requester in one sentence: the game master's own short summary in quotes, marked as its words, then what really runs in
the server's own words (the action and its target, taken from the call itself), with `[Allow]`, `[Deny]` and
`[Details]`:

```text
[Almighty] Almighty asks to “clear the arena”. Will run: kill (2 other players or what is theirs). [Allow] [Deny] [Details] (answer within 2 min)
```

The summary is optional, at most 80 characters, and can never hide or change the server's part. The question ends
with "You can undo it." for a `build` or a command whose every effect is block writes the journal reverts (not in
`destroy` mode, no `execute store`); any other question claims nothing about undo. The exact call is on hover and
behind `[Details]` or `/almighty show <id>`. Where nobody can click (Bedrock players through Geyser, the console),
the typed commands and the exact call are written out too. On 26.x a confirmation dialog with the same buttons opens
too. Only that player can answer, within 2 minutes. At most 3 requests wait per player.

- A function asks only for its first line: a listed kind on a later line is refused (send it as a call of its own).
- A rule's command of a listed kind is refused: nobody is there to confirm when the rule fires.
- The outcome reaches the player as one line in their game language: done, failed, denied or expired.

`[safety]` adjusts this:

```toml
[safety]
ask_admin = ["server.admin"]    # these may go to an admin when the player lacks the right
confirm_first = ["others.move"] # these always need the requester's confirmation
```

`ask_admin` takes effect kinds and methods. A request it lists that is above the player's rights or level goes to admins
who hold what it needs (for a command, `almighty.approve`). Admins online are asked directly in chat, with the server's
facts and the exact call: at most 3 questions per admin and one per player or agent every 10 minutes, and a repeat of a
waiting request is never asked again. The rest wait in `/almighty inbox`, announced by one quiet line at most every 10
minutes. An approved request runs once with that admin's rights. Empty `ask_admin` (the default) means such requests are
simply refused.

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
  that move where they run (`execute as`, `at`, `positioned`, `in`) are refused while any zone denies `build`,
  `command` or a kind. Entity selectors are not checked.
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
([LuckPerms](#luckperms)).

More keys in `[quotas]` limit each agent: `calls_per_minute` (1200; 0 for no limit; more calls get 429) counts each of
its workers apart, so one token can serve many conversations at once (a client names its worker with the header
`X-Almighty-Worker`, or `?worker=<name>` on the MCP address; calls without a name share one count);
`agent_calls_per_minute` (unset: 20 times `calls_per_minute`, 24000; 0 for no limit) caps all its workers together; a
standing `events` poll (`events` with `wait` and the newest `after`, so it waits) is not counted. `bot_minutes` (240):
how many minutes per hour the bots it spawned below the owner may be online; then a running bot is removed and new ones
are refused.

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

Over a limit the request is refused with the number, the window and who can raise it ("20 explosives in 10 minutes
is this server's limit … Artem can raise it"). Nobody is asked "are you sure?". Mobs summoned with `{NoAI:1b}`
do not count toward the live caps; the refusal says so. While the server lags (the lag guard), rules made below the
owner pause, and the game master is told which.

## Claims

With Open Parties and Claims or FTB Chunks installed, a build below the owner runs only on chunks the requesting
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
  `loot … loot|fish` need the owner;
- the hourly quotas (`[quotas]`: `build_blocks`, `give_items`, `summons`) are charged whichever way the work is
  done: the `build` method, `setblock`/`fill`/`clone`, `give`/`item replace`, `summon`, each counted
  once per entity an `execute as|at` runs it for.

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

A rule without a script (conditions on an event and actions: cancel, say, deliver to a mind, write a file, run a
command) belongs to whoever asked for it. Its creator's rights are checked again at every event: it cancels only where
they may build, runs commands as them, stops when they lose `almighty.rules`, and expires after at most 7 days. Rules
made by owners have no time limit. A rule that passes an event's fields on (in what it says, writes or runs) needs
`almighty.observe.players`, because they carry players' names and places. Blocks a rule's commands write are recorded
like any other change, so they can be undone.

Scripts in `config/almighty/scripts/<name>.groovy` run by name for anyone with `almighty.scripts.run` once you approve
them with `/almighty script approve <name>`, and only until the file changes. An approved script runs with full
rights: it is your code.

## Other keys

- `version` is the file's format version (1). A file from a newer Almighty is refused with the reason, and the
  previous policy stays.
- `timezone` (for example `"Europe/Warsaw"`; unset: the machine's own zone) dates the audit files and sets the times
  the server shows: `/almighty log`, `/almighty role`, and role ends asked as a time of day.
- `[safety] privacy_notice` (`true`) tells each joining player, not bots, that an AI game master reads the public chat
  and acts on messages addressed to it. Turning it off counts as a grant when the agent proposes it.

## Changing the policy by asking

The game master can read and edit `policy.toml` and, for owners only, scripts in `config/almighty/scripts/` (notes for
every agent are files under `notes/`, [Game master mode](game-master.md#memory)):

- **Your request** (you are an owner and ask in game with `/gm`) applies at once.
- **The agent's own proposal** applies at once only if it restricts. Anything that grants more (a more open preset, a
  new or removed owner, a higher ceiling or floor, a narrower deny zone, a wider arena, larger quotas) waits for a
  holder of `almighty.policy.approve` to allow it in game; you see a summary of the change.
- **A player's request** to change the policy is refused.

Every write is checked first; the previous file goes to `config/almighty/policy.history/` (50 kept), and
`/almighty policy undo` puts it back. Owner commands and hand edits keep no history, and an undo discards them too.
Raising an agent to an owner ceiling is done only in the file or with `/almighty approve <code> <name> owner` (or the
first plain approval on a new server), which only the console and owners from `policy.toml` who are also level-4
operators can type (on a server without an owner, the verified level-4 operator who types it becomes the owner).
