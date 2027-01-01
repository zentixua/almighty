# Building and undo

English · [Русский](../ru/features/building.md)

The game master builds anything from one block to millions of them without stalling the server, records every block it
changes, and lets players and owners put it back.

## What it can do

### Build

A build changes blocks in portions, in the time the server would otherwise sleep until its next tick, so the world
keeps running however large the build is. On a server too busy to sleep it still gets the game master's share of each
tick (`work.ms_per_tick`, 3 ms by default). An empty Minecraft 26.x server that has paused itself wakes for it and
pauses again afterwards. It loads the chunks it needs by itself in the background: no player has to be there. A build
whose chunks are not ready within 2 minutes fails and says how many were ready. The game master can also prepare a
distant place before it starts, so the build begins at once.

Another request's block work holds its place while it runs and `consistency.hold_seconds` (60) after it ends. A build
there for another request is refused as busy and writes nothing; the game master tells its player whose work is there,
and picks another place or waits. A conversation of the game master never blocks itself, whomever it works for; two
conversations do hold each other off, also when both work for one player.

### Save a place and put it back

"Save the arena", then after the battle "put the arena back": the game master saves a place as a vanilla structure
template and lays it down again, writing only the blocks that differ, with chests as full as they were. It works
whatever changed the place in between: explosions, players or other mods. Like any build it runs in portions and is one
change, so it can be undone.

- It can be laid down elsewhere, mirrored and turned by quarter turns, as often as asked: "copy the red base to the
  other side, facing ours".
- Item frames, paintings, armor stands and mobs are saved and laid down when you ask for them ("with the pictures and
  stands"); players never are. One that still stands in its place gets no second one, and the undo takes away those
  laid. Laying them down is summoning them, with its limits and rights: below the owner each counts toward the hourly
  quota, one that stands there already too, and so do the items they wear or hold; a creature or an item that may not
  be summoned refuses the whole build. What only passes through (items on the ground, arrows) is never saved, nor is a
  lead. Without asking they are all left out, and the answer counts them.
- Below the owner, chests, signs and other blocks with data come back without it, or their items would exist twice.
  Those still standing are left as they are.
- A save never replaces an earlier one: each has its own name. The files are in the world folder
  under `generated/<namespace>/structures/` (Minecraft 26.x: `generated/<namespace>/structure/`), `minecraft` when the
  name gives no namespace. `/place template` reads them too. Undo does not remove them; delete those you no longer need.

### Hang a picture

"Hang our logo over the gate", "lay this map out on the floor", "give me this photo": the game master turns a PNG,
JPEG, GIF (its first frame) or BMP into the game's own maps and puts them where you ask: in frames on a wall, a floor
or a ceiling, in your hand, in a chest. Every player sees them, whatever they have installed, and nothing has to be
accepted or loaded. The maps belong to the world, so the picture stays across restarts. An undo takes down the frames
or takes the map back; the maps' small files stay in the world folder, and the same picture at the same size uses them
again. It has 128 pixels a block in the colours vanilla maps have, so large words read well and small ones do not. A
hand shows one map.

### Undo

Every call that changes something opens a change, and the change journal records each block it writes with what was
there before, on disk in the world folder, so a change can be undone even after a crash. After a request, the player who
asked gets a receipt in chat: "Done for you: \<what>" with `[Undo]`. A receipt for a change that is only partly recorded
adds "(not fully undoable: part of it was not recorded)".

Clicking `[Undo]` answers "Undoing it. Blocks changed since then stay as they are."; a second click answers "That is
already undone.". An undo runs within the same tick budget as a build.

Undo is conflict-aware: a block goes back only where it still holds what the change put there (in any state: an opened
door still counts). Anything someone built over, mined or filled since stays as it is, so later work survives. A
summoned creature stays too once a player changed it: tamed, named, dyed, sheared, fed or leashed it, or gave it
something to hold or wear. One that only lived since (it moved, grew, was hurt or grew its wool back) is removed. A
trade with a villager does not count as a change, and neither does what another player's own command did to a creature.
When something stayed, the player hears it in one line: "Undone, except \<n> that changed since (built over, drops
someone has) and \<n> it could not reach (unloaded, offline or not recorded)." Blocks of a mod that is no longer
installed are skipped, never replaced with air.

### What undo puts back, and what it cannot

Undo reverts what the game master's own operations recorded: blocks from builds and block commands (`fill`, `setblock`,
`clone`, `place template`, block data and loot), what it did to online players (items given or taken, place, game mode,
effects, attributes, tags, experience, health, food), the creatures it summoned, the place, tags, effects, attributes,
name and health of creatures it changed (never of one that died or that somebody has tamed, named, mounted or leashed
since; a name the game master gave it later counts too, until that is undone first), scores, what the whole server
shares (time, weather, game rules, difficulty, the world border, the world's spawn, the tick rate, teams, objectives,
boss bars, command storage), and its files, rules, settings, datapacks, resource packs and programs kept on clients.

Some things are `undoable: none`: explosions, fire and spreading fluids, mobs killed, what mobs hold or wear,
`setblock` and `fill` in `destroy` mode, what a bot mines or builds, and what a script changes in its own code. Others
are `partial`: a player who was moved goes back only while they are still near where they were sent, and one who was in
creative keeps what they took. An effect given to another player ends with the undo, but what it did to them meanwhile
stays, so it counts as the first kind. A potion a creature was given since is told from the command's effect by its
strength and its time alone: one of the same strength that lasts no longer than the command's goes with it, a stronger
or a longer one stays. A creature that is not found may have walked into a part of the world that is not loaded: the
answer counts it, and undoing the same change again, by its number, looks for it once more. Below the owner, either
kind of action on another player, and the first kind on the world, waits for the owner's yes first. What a [program run
once on a client](client-programs.md) did is not undone either; it needs the right to run programs there, not the
owner's yes. The full list is in [Audit, undo and the stop button](../admin/audit-and-undo.md).

### Roll back what others did

Where the server has a [logging mod](compatibility.md#world-history), the game master can also put back what others did:
"Roll back what Steve did around the town hall in the last hour." Broken blocks come back with their state and
contents, blocks placed go, and what was taken from containers is in them again.

- What someone built on the place since stays, and the answer counts it.
- What was put into containers in that time is taken out of them and is gone, whoever put it there. Name the player
  unless everyone's work there should go back.
- Items are never taken from players. What a thief carried off is back in the chest, and the thief still has theirs: the
  answer names who took what, so you can ask for it. Items dropped on the ground stay too.
- A place goes back to what stood there before that time. A chest a griefer placed, filled and broke in between does not
  come back.
- A full container that still stands there now is left as it is, even one the griefer placed.
- Below the owner, fire, fluids, explosives and blocks never built for others (command blocks, spawners, bedrock) do not
  come back, and the answer counts them. Waterlogged blocks come back dry.
- It is one change like any other: undo it by its number or as your latest change, and the world is as it was before the
  rollback.
- Asked right after a big blast or collapse, it first waits until the logging mod has written all of it. If that takes
  longer than half a minute it is refused with nothing changed: ask again in a minute.
- While the world's saving is off (`save-off`, a running backup) it is refused: the log could not be written.
- If the server stops half way, the game master's list of changes and the server's log say so, and undoing that change
  puts everything back as it was before the rollback.

A block or container someone changed after the rollback stays as it is when you undo it, and a new rollback leaves that
place alone: what it had put there may already be with someone. A script cannot roll back; ask for it directly.

Undoing a rollback also gives its rows back to the logging mod. Rows that mod's own `/ledger rollback` rolled back would
then stand again too, so a box and time that holds such rows is refused: choose a smaller one, or restore them first.
Do not use `/ledger rollback` on a place the game master has rolled back.

### Restore

A player something was done to can put their own part back without asking anyone. `/gm restore` (the `/gm` menu's `[Done
to me]`) lists what was done to them in the last 24 hours at anyone's request: items given or taken, blocks in a claim
they belong to or where their own requests built, creatures summoned next to them. Each line has `[Restore]`; what
changed since stays, and the player who asked for the change is not told.

## Who may use it

| Node | Default role | Allows |
|---|---|---|
| [`almighty.build`](../reference/permission-nodes.md) | member | Build, and undo one's own changes |
| [`almighty.area`](../reference/permission-nodes.md) | builder | Keep places loaded ahead of a build |
| [`almighty.undo.any`](../reference/permission-nodes.md) | admin | Undo other agents' and players' changes; roll back what others did |

Every player may undo a change made at their own request and restore their own part of any change. Undoing an undo
(putting a change back) is the owner's. Below the owner, a build runs only on chunks the requesting player may build in
when a claim mod is installed ([Other mods](compatibility.md)), and counts toward that player's hourly block quota
([Quotas](../admin/limits.md#quotas)).

## How to use it

- "Build a small stone tower next to me."
- "Undo that." or [`/gm undo`](../reference/commands.md#gm-undo): undo your latest change.
- [`/almighty undo <change>`](../reference/commands.md#almighty-undo): undo one change by its number from the receipt.
- "Roll back what Steve broke at my house today." (an admin, with a logging mod)
- [`/gm restore`](../reference/commands.md#gm-restore) and [`/almighty restore
  <change>`](../reference/commands.md#almighty-restore): put your part back.
- [`/almighty undo since <time>`](../reference/commands.md#almighty-undo-since): undo every change since a time, newest
  first (level-4 operators, the console, verified owners).

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `work.ms_per_tick` | `3.0` | Time per server tick that builds, undos and pictures get however busy the server is, in ms (0.5 to 20) |
| `work.build_max_blocks` | `2000000` | Most block positions in one build, and logged rows in one rollback |
| `work.max_chunks` | `0` | Most chunks the game master keeps loaded at once; `0`: as many as half the server's heap holds |
| `journal.max_days` | `30` | Days a change stays undoable |
| `journal.max_mb` | `256` | Megabytes of changes kept on disk; past it the oldest go first |
| `consistency.hold_seconds` | `60` | How long finished block work keeps its place from other requests (0: off) |

## Limits

- One build: at most `work.build_max_blocks` positions (2,000,000), in any number of operations. The game master sends a
  whole structure as one build, so one undo takes all of it back.
- One picture: at most 100 maps (10 by 10 blocks) and 8 million pixels. Below the owner each new map counts as one
  block toward the hourly quota, each map handed out or framed as an item given, and each frame as a summoned entity.
- One saved place: at most `work.build_max_blocks` positions too; a larger one is saved as several. Saving counts toward
  the hourly block quota below the owner, and so does putting back, by the size of the whole place.
- One command call reaches at most 131,072 positions across its commands; one `fill` or `clone` also keeps vanilla's
  limit (`commandModificationBlockLimit`, 32,768 by default).
- Chunks for a build: ready within 2 minutes, or the build fails.
- One change records at most half of `journal.max_mb` or 2 million positions; past that it stops recording and is marked
  not fully undoable.
- `/gm restore` reaches back 24 hours.

See also: [Audit, undo and the stop button](../admin/audit-and-undo.md) · [Performance](../admin/performance.md) ·
[Zones, quotas and limits](../admin/limits.md) · [Commands](../reference/commands.md)
