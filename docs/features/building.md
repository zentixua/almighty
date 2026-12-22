# Building and undo

English · [Русский](../ru/features/building.md)

The game master builds anything from one block to millions of them without stalling the server, records every block it
changes, and lets players and owners put it back.

## What it can do

### Build

A build changes blocks in portions between ticks, within the game master's share of each tick (`work.ms_per_tick`, 3 ms
by default), so the world keeps running however large the build is. It loads the
chunks it needs by itself in the background: no player has to be there. A build whose chunks are not ready within 2
minutes fails and says how many were ready. The game master can also prepare a distant place before it starts, so the
build begins at once.

Another request's block work holds its place while it runs and `consistency.hold_seconds` (60) after it ends. A build
there from another player's request is refused as busy and writes nothing; the game master tells that player whose work
is there, and picks another place or waits. One player's own requests never block each other.

### Undo

Every call that changes something opens a change, and the change journal records each block it writes with what was
there before, on disk in the world folder, so a change can be undone even after a crash. After a request, the player who
asked gets a receipt in chat: "Done for you: \<what>" with `[Undo]`. A receipt for a change that is only partly recorded
adds "(not fully undoable: part of it was not recorded)".

Clicking `[Undo]` answers "Undoing it. Blocks changed since then stay as they are."; a second click answers "That is
already undone.". An undo runs within the same tick budget as a build.

Undo is conflict-aware: a block goes back only where it still holds what the change put there (in any state: an opened
door still counts). Anything someone built over, mined or filled since stays as it is, so later work survives. A summoned
creature stays too once a player changed it: tamed, named, dyed, sheared, fed or leashed it, or gave it something to
hold or wear. One that only lived since (it moved, grew, was hurt or grew its wool back) is removed. A trade with a
villager does not count as a change, and neither does what another player's own command did to a creature. When
something stayed, the player hears it in one line: "Undone, except \<n> that changed since (built over, drops someone
has) and \<n> it could not reach (unloaded, offline or not recorded)." Blocks of a mod that is no longer installed are
skipped, never replaced with air.

### What undo puts back, and what it cannot

Undo reverts what the game master's own operations recorded: blocks from builds and block commands (`fill`, `setblock`,
`clone`, block data and loot), items it gave online players or took from them, the creatures it summoned, global
settings (time, weather, game rules, difficulty, the world border), and its files, rules, settings, datapacks and
resource packs.

Some things are `undoable: none`: explosions, fire and spreading fluids, mobs killed, moved or changed, a player's
place, effects, experience and game mode, `setblock` and `fill` in `destroy` mode, what a bot mines or builds, and what
a script changes in its own code. Below the owner, such an action that touches other players or the world waits for the
owner's yes first. The full list is in [Audit, undo and the stop button](../admin/audit-and-undo.md).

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
| [`almighty.undo.any`](../reference/permission-nodes.md) | admin | Undo other agents' and players' changes |

Every player may undo a change made at their own request and restore their own part of any change. Undoing an undo
(putting a change back) is the owner's. Below the owner, a build runs only on chunks the requesting player may build in
when a claim mod is installed ([Other mods](compatibility.md)), and counts toward that player's hourly block quota
([Quotas](../admin/limits.md#quotas)).

## How to use it

- "Build a small stone tower next to me."
- "Undo that." or [`/gm undo`](../reference/commands.md#gm-undo): undo your latest change.
- [`/almighty undo <change>`](../reference/commands.md#almighty-undo): undo one change by its number from the receipt.
- [`/gm restore`](../reference/commands.md#gm-restore) and [`/almighty restore
  <change>`](../reference/commands.md#almighty-restore): put your part back.
- [`/almighty undo since <time>`](../reference/commands.md#almighty-undo-since): undo every change since a time, newest
  first (level-4 operators, the console, verified owners).

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `work.ms_per_tick` | `3.0` | Time per server tick for builds, undos and pictures, in ms (0.5 to 20) |
| `work.build_max_blocks` | `2000000` | Most block positions in one build |
| `work.max_chunks` | `1500` | Most chunks the game master keeps loaded at once |
| `journal.max_days` | `30` | Days a change stays undoable |
| `journal.max_mb` | `256` | Megabytes of changes kept on disk; past it the oldest go first |
| `consistency.hold_seconds` | `60` | How long finished block work keeps its place from other players' requests (0: off) |

## Limits

- One build: at most `work.build_max_blocks` positions (2,000,000). Plan a large structure as several builds, so one
  part can be undone alone.
- One command call reaches at most 131,072 positions across its commands; one `fill` or `clone` also keeps vanilla's
  limit (`commandModificationBlockLimit`, 32,768 by default).
- Chunks for a build: ready within 2 minutes, or the build fails.
- One change records at most half of `journal.max_mb` or 2 million positions; past that it stops recording and is marked
  not fully undoable.
- `/gm restore` reaches back 24 hours.

See also: [Audit, undo and the stop button](../admin/audit-and-undo.md) · [Performance](../admin/performance.md) ·
[Zones, quotas and limits](../admin/limits.md) · [Commands](../reference/commands.md)
