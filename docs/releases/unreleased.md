# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Before you update

- The GM host moves to a folder of its own, once: [Move the GM host from
  1.0.0-alpha.4](../install/updating.md#move-the-gm-host-from-100-alpha4). Settings, state and unit names stay. The
  same steps delete three settings from its systemd unit that kept minds from getting boxes.

## Added

- One command starts the GM host: run in the server's folder, it finds the server, asks what pays for the model (an API
  key or Claude Code's own sign-in) and the most dollars an hour, and starts; later runs ask nothing ([Install the GM
  host](../install/gm-host.md)).
- `/almighty minds` prints that command while no host is connected.
- **Minecraft 26.4.1 on Fabric and NeoForge**, beside 1.21.1, 26.1.2 and 26.3: Fabric Loader 0.20.1 or newer with
  Fabric API 0.170.0 or newer, or NeoForge 26.4.1.5-beta or newer; Java 25. NeoForge for 26.4.1 is itself a beta: its
  makers have no release build yet, so keep backups or use Fabric. Open Parties and Claims, FTB Chunks and Immersive
  Aircraft have no 26.4.1 build yet, so their support is absent there; on Fabric claims are read through the Common
  Protection API, on NeoForge no claim mod is supported there yet. LuckPerms works on Fabric; on NeoForge 26.4.1 [it
  does not yet](../admin/luckperms.md#neoforge-2641), and with it installed players who are not owners have only a
  guest's rights. On 26.4.1 the game offers `/almighty pause`, `resume`, `stop`, `cancel` and `undo since` on Tab to
  every player; only level-4 operators, the console and verified owners can run them. An owner subcommand in the
  console is typed directly there, not through `execute as`.
- The game master makes items with their own look, sound and behaviour more surely: it hears at once when a resource pack
  has something players' games could not show, can add to a pack it made before, tells its own item from any other in a
  rule, and a script you ask for keeps your rights in every call it makes. A new manual note shows it how.
- `status` with the world section names the loader beside the game version.
- Bots have the pick step: the pick-block key on what they look at, and in creative an item by name from the creative
  inventory. A new item is allowed and counted against the hourly quota as `give` is, and so is one a creative bot
  clones in a menu, which was not checked before.
- Who changed what in the world: "who emptied my chest?" is answered from the log of Ledger (Fabric) or Neo-Ledger
  (NeoForge), if the server has it. Players may ask about themselves and their own claim, admins about everyone
  ([World history](../features/compatibility.md#world-history)). Nothing to install otherwise.
- With such a mod an admin can have what others did rolled back: broken blocks, their contents and what was taken from
  chests. What was built since stays, and the rollback itself can be undone
  ([Roll back what others did](../features/building.md#roll-back-what-others-did)).

## Changed

- Bots find their way. `walk_to` on foot goes round walls, up hills and stairs, through doors, over water and down
  ladders, and says why when it cannot; it used to walk straight and stop at the first wall. The height counts now
  (`[x, y, z]`), and whole numbers mean the middle of the block. The way is found by the walking core of
  [Baritone](https://github.com/cabaletta/baritone), which is in the jar.
- A bot walks to a player, or follows them: `{"walk_to": "<player>", "follow": true}`. It searches again as they move
  and says why when it ends.
- The GM host is one npm package, `almighty-gm-host-<version>.tgz`, instead of an archive to unpack, and also runs on
  Windows and macOS, where minds have no boxes ([Install the GM host](../install/gm-host.md)).
- On Windows and macOS `--check` says that there are no boxes instead of failing.
- On Ubuntu 23.10 and later an AppArmor profile for bubblewrap alone is enough for boxes; the machine-wide restriction
  can stay on ([Boxes](../install/gm-host.md#boxes)).

## Fixed

- What a player asked for goes on after they leave the server, with their rights: a script job, a rule and an
  operator's build no longer stop or wait because the player went offline. Commands run from where the player
  left; one that means the player themself (`@s`) does nothing and says so ([Rules and
  scripts](../features/scripts-and-rules.md#while-the-player-is-away)).
- An undo keeps a summoned creature that a player has changed since: tamed, named, dyed, sheared, fed, leashed. One that
  only lived is still removed ([Undo](../features/building.md#undo)).
- After a server restart, an undo again takes back containers the game master placed with items in them, and creatures it
  summoned with equipment. Before, it took them for changed by someone and left them.
- A bot belongs to the player it was made for: only they, or someone with `almighty.undo.any`, may have it removed
  ([Bots](../features/bots.md)). A game master session may also remove the bots it made itself, whoever they were for.
  Before, anyone's request to the same agent removed it. Removing another agent's bot needs `almighty.undo.any` too, no
  longer `almighty.bots.admin`.
- A bot in creative flight stops where `walk_to` sends it, height included, at most about 0.3 blocks off. It used to glide
  3 to 11 blocks past and ignore the height. Its result is read once it is at rest. In flight, whole-number coordinates
  mean the middle of the block.
- Minds get their boxes under the shipped systemd unit: `ProtectKernelTunables`, `ProtectKernelLogs` and
  `ProtectHostname` each stopped them.
- A bot's click with `at` lands on the block, face or creature it names. Points on an edge or corner of a block used
  to miss up to a third of the time, and a click at an empty or hidden place went to whatever was behind it; now such a
  click is not made and its result says why. With nothing at all in reach a use is still made, for throwing and shooting.
- Bots join servers that run LuckPerms, and have the permissions given to them there. Before, LuckPerms kicked a bot
  on Fabric while the game master was told it had joined, and on NeoForge ignored its permissions. A bot now passes
  the step where mods load a player's data; a mod that refuses it there makes the spawn fail with that mod's reason.
  On NeoForge 1.21.1 [use LuckPerms 5.4.149 or 5.4.150](../admin/luckperms.md#neoforge-1211); on NeoForge 26.4.1 bots
  join, but LuckPerms [does not work with Almighty there yet](../admin/luckperms.md#neoforge-2641).
