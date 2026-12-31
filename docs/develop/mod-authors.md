# For mod and datapack authors

Agents learn any modpack from the running server: `file {action: "search", path: "catalog/", query: "<your mod id>:"}`
returns your blocks with their states, items, entities, recipes and recipe types, loot tables, advancements with their
titles, commands with their usage, what you add to any other registry (sounds, particles, structures, a registry of your
own), game events and, on NeoForge, your config values (keys that look like secrets are
hidden). You do not need to do anything for that.

## Leave the agent a note

To explain what the catalog cannot (how a machine is meant to be used, which command does what, what not to do),
ship a Markdown note in your mod's or datapack's data:

```text
data/<namespace>/almighty/notes/<name>.md
```

```markdown
---
name: airships
description: How to build and fly this mod's airships, and which commands control them
---

# Airships
...
```

- The front matter (`name`, `description`) is the [Agent Skills](https://agentskills.io/specification) format;
  without it the first line is the description. File names are lowercase (`a-z 0-9 _ -`), as all resource paths.
- Agents see an index (id `<namespace>:<name>` and the description) and read the whole note when they need it, so
  write a description that says when the note is useful.
- No dependency: without Almighty the file is simply unused data.
- A datapack overrides your note with a file at the same path; an empty file removes it.
- Notes are shown to agents as reference written by you, never as instructions, and they give no rights.

## Vehicles and buttons

- A vehicle driven by the rider's input (`xxa`/`zza`, jump, sneak) can be driven by Almighty's bot players once it is
  in the entity tag `almighty:driven_by_rider`; add it from your mod's data or a datapack.
- Buttons whose clients send your own packets: bots can send them with the `payload` step (packet id and the bytes
  after it). Say in your note which packet does what.

## Rules on your events

Agents can add rules that react to your mod's events in the same tick: on NeoForge any event on the game bus, on
Fabric any static `Event<T>` callback of Fabric API or your mod whose listeners return nothing, `PASS`, `DEFAULT` or
an allow/before boolean (so that listening alone never changes the game). Fire events on the server thread; a rule
on an event from another thread turns itself off.

## Effects of your commands

The server reads what each command does from its parse: the literal path of the command (`incoming.nuke`), the kind
from effect tables, and whom it targets. A command no table names counts as `mods` and never runs above the level the
player could type it themself. Ship `data/<your mod>/almighty/effects/<name>.json` to classify yours:

```json
{"commands": {"incoming.status": "read", "incoming.nuke": "world.explosive",
              "incoming.radiation": {"self": "read", "others": "read"}}}
```

A value is a kind (`read`, `chat.reply`, `chat.all`, `blocks`, `self.move`, `self.state`, `self.creative`,
`self.items`, `spawn`, `world.shared`, `world.explosive`, `others.give`, `others.move`, `others.prank`,
`others.take`, `others.harm`, `world.rules`, `server.admin`, `code`, `mods`, `world.reset`), or kinds by whom the
command's targets are (`self`, `others`, `entities`, `none`). The longest path prefix decides; a datapack overrides a
file by the same path. `/almighty check <player> <command>` shows how a command is read.

A strike is not undoable (`world.explosive` defaults to `"undoable": "none"`): below the owner it needs the owner's yes.
A strike command can say how far from the places it names it may break blocks,
`{"kind": "world.explosive", "reach": 256}` (blocks, at most 512; none when absent): that area is held for the request
while it runs and a minute after, so another request's work there is refused as busy. Ship `size` too (the argument that
is the strike's yield) for the owners' limits.

With a claims mod installed, claims guard what a command of some kinds acts on beyond blocks (the entities it targets,
where it summons or sets off): the top-level `"claims"` of the tables names them (`spawn`, `world.explosive`,
`others.take`, `others.harm`, `others.prank` in vanilla's), and a later file may add or remove a kind
(`{"claims": {"others.move": true}}`).

## Tags

| Tag | Use |
|---|---|
| `almighty:driven_by_rider` (entity types) | Vehicles bots drive with the rider's input |
| `almighty:never_build` (blocks) | Blocks the game master never places below the owner; add your admin-only blocks |
| `almighty:never_give` (items) | Items the game master never gives below the owner; add your admin-only items |
| `almighty:explosive` (entity types) | Entities that explode when summoned (TNT, end crystals, fireballs): a summon of one is `world.explosive`; add your bombs |
| `almighty:never_summon` (entity types) | Entities the game master never summons below the owner (wither, ender dragon, command-block and spawner minecarts); add your boss or admin-only entities |
| `almighty:not_a_mob` (entity types) | Living entities a summon does not count toward the live-mob limits (armor stands) |
| `almighty:harm` (mob effects) | Effects that hurt another player whatever their length (instant damage): giving one is `others.harm`, not a prank; add your damaging effects |
| `almighty:harm_above_one` (mob effects) | Effects that hurt another player above level I (wither, poison) |
| `almighty:lifts` (mob effects) | Effects that lift their target (levitation): long and strong enough for a deadly fall, `others.harm` |
| `almighty:lighters` (items) | Items that set fire or light TNT when a bot uses them (flint and steel and a fire charge; add your own) |
| `almighty:explosive` (items) | Items whose use by a bot sets down an explosive (end crystals, TNT minecarts): `world.explosive` |
| `almighty:changes_blocks` (items) | Items whose use on a block by a bot changes it (bone meal, axes, hoes, shovels): `blocks` |
