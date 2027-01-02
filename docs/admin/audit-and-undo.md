# Audit, undo and the stop button

English · [Русский](../ru/admin/audit-and-undo.md)

See what the game master did and for whom, undo it, and stop it at once.

- **Change journal.** Undo reverts exactly what the game master's own operations recorded, at the operation itself: the
  blocks its builds and block commands (`fill`, `setblock`, `clone`, block data and loot) write, with what was there
  before, recorded on disk so a change can be undone even after a crash. An undo puts back only positions that still
  hold what the change put there; anything changed since stays. A change also records what it did to online players
  (the items it gave or took, in every slot: the inventory, the ender chest, the cursor and the crafting grid, and a
  gift that fell beside a player with no room; and their place, game mode, effects, tags, experience, health and food)
  and the mobs and other entities it summoned, tagged `almighty.c<change>`: an undo takes a gift back (only the gift's
  own count, if more of the item came since), gives taken items back and removes the summoned entities that are loaded,
  except those a player changed since ([Undo](../features/building.md#undo)). A player goes back to where they were
  while they are within 16 blocks of where they were sent, once that place is loaded and its blocks are back, and if
  nobody has built there since; their mode and effects go back while nobody has changed them since, and below the owner
  nobody comes back to creative or spectator mode without the right to it. Of experience, health and food only the
  change's own part goes: what the player earned or lost since stays, and an undo never takes the last of someone's
  health; whoever is flying when creative mode goes back falls, as with `/gamemode`. Items, experience, health and food
  are one trade: what a change took comes back only if all it gave can be taken back, so levels already spent keep the
  diamonds they were given for. What someone did meanwhile (walked on, took things out in creative) stays, so below the
  owner teleporting, pranking, harming or taking levels from another player, giving or taking any effect (a helpful one
  too), or changing their game mode, needs the owner's yes first; items or levels for them, your own teleport or
  effects, and going to another player, do not. The answer to an undo names the players it moved (`moved`).
  Advancements, recipes, the respawn point and what a player rides are not put back. Mobs and other entities a command
  changed (`tp`, `spreadplayers`, `tag`, `effect`, `attribute`, `damage`, `data merge entity`) get back their place,
  tags, effects, attributes, name and health, each while it is as the change left it. One that somebody has tamed,
  named, mounted or put on a lead since stays as it is, whole (a name the game master gave it in a later change counts
  too, until that is undone first); one led away stays where it is now, and one that died is not brought back. One that
  is not found may be in a part of the world that is not loaded: the answer counts it, the change counts as undone, and
  undoing it again by its number looks for it once more. Changing another player's pet or a named mob still needs the
  owner's yes first. What they hold, wear or ride and the rest of their data (`item replace entity`, `enchant`, `ride`)
  is not put back. Explosions, fire and spreading fluids are not undone: what summoned TNT or a mod's strike blows up,
  what fire burns and what lava or water floods stay after an undo (the block the command itself placed is undone). So
  below the owner, a command, a
  build or a game master's bot that sets off explosives (summoned TNT, a mod's strike that a data table marks
  explosive), sets fire or pours a fluid needs the owner's yes first (minigame and single-player profiles lift this).
  The same holds for a `clone` whose source holds fire, a fluid or TNT, and for a summoned falling block that carries
  one: it lands as that block. Any other `clone` is still said to be not fully undoable: what flows or burns out of
  what it copied stays. `place template` comes back except for the template's entities; what the other `place` commands
  generated stays (each is said to be "not fully undoable"). Scores a command set, added to or reset come back, each
  while it still is what the change left; so do teams, objectives, boss bars, command storage, the world's spawn, the
  default game mode, the tick rate and the border's settings, each value by itself, and a team, objective or bar that
  was removed comes back with all it had (a bar is shown again to those of its players who are online). One the change
  made stays when others have used it since. Not brought back, so below the owner such a command needs the owner's yes
  first: an objective with over 2000 scores that is removed, a storage value over 4 MB. A changed tick rate, a freeze
  and the default game mode are set back but need that yes too: what hunger, mobs and crops did meanwhile stays, and so
  does the mode of whoever first joined (and, while `server.properties` forces it, of everyone online). Not recorded:
  the name or number format of a single score, and a command that touches over 1000 scores at once. What a script
  changes through its own code (a `gm.sync` block) rather than the game master's methods, and what a game master's
  datapack's functions do on the tick, are not recorded either: such a change says it is not fully undoable, and below
  the owner a datapack whose functions change anything needs the owner's yes. Sand and gravel are ordinary building: an
  undo takes back the block it placed, and where one has fallen to stays as it is. `setblock` and `fill` in `destroy`
  mode are not undone: the broken blocks drop their loot for anyone to pick up (where they break another player's
  blocks, below the owner they need the owner's yes first). A game master's bot acts as a player does: what it mines,
  builds or takes out of a chest is not in the change journal and no undo takes it back (hitting another player,
  lighting explosives, setting fire or pouring a fluid needs the owner's yes first, as above). Dropped items and
  players who died in the call are not recorded. An attached block (a door half, a torch) that a build, an undo or a
  recorded block command breaks drops no item only where undo puts it back; anywhere else (a lantern someone hung under
  a ceiling an undo removes) it drops as usual, so nothing is lost and nothing is doubled.
- **Receipts.** After a request with an effect, the player who asked gets a line in chat, such as
  `[Almighty] Done for you: “snow over your base” [Undo]` (what ran is on hover). Clicking `[Undo]` answers
  "Undoing it. Blocks changed since then stay as they are."; a second click says the change is already undone.
- **Audit log.** Every call with an effect and every refusal is a line in `logs/almighty/audit-<date>.jsonl` (kept 30
  days, `audit.days`); `/almighty log [agent | player] [count]` shows the latest, of one agent or made for one player,
  at the server's local time (`timezone` in `policy.toml`). Ask the game master about anything older: it reads and
  searches the audit, and for the owner the server's own log files too, but cannot change them.
- **Pause.** `/almighty pause [agent]`: that agent, or every agent, may only look and clean up until
  `/almighty resume`. Its builds wait and its bots stop, and players' `/gm` to it are answered that the game master is
  paused. With a name every rule that agent made stops too; without a
  name every rule with a script and every rule made below the owner.
- **Off switches.** `scripts.enabled = false` refuses scripts and rules with a script; `bridge.enabled = false` turns
  the bridge off. Both in `config/almighty-common.toml`.

## Larger stops and undos

- `/almighty stop [agent]` pauses, then ends at once everything that agent (or every agent) runs: its minds' work,
  rules, jobs, bots, areas and programs on clients. What it changed stays until undone; `/almighty resume` lifts the
  pause.
- `/almighty undo since <time> [agent | all] [force]` undoes every change since a time (`30m`, `1h30m`, or a time of day
  such as `12.30`), newest first, and says at the end what stayed because it changed since and what it could not reach.
- `/almighty cancel <job | all>` ends a job, or every job, now.
- On Minecraft 26.4.1 the game offers `pause`, `resume`, `stop`, `cancel` and `undo since` on Tab to every player. Only
  operators of level 4, the console and verified owners can run them; for anyone else, and inside a datapack function,
  they are an unknown command.

Every command: [Commands](../reference/commands.md#for-operators-of-level-4-and-the-console).

See also: [Safety and security](safety.md) · [Files](../reference/files.md)
