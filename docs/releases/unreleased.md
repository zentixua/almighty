# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Before you update

- The GM host moves to a folder of its own, once: [Move the GM host from
  1.0.0-alpha.4](../install/updating.md#move-the-gm-host-from-100-alpha4). Settings, state and unit names stay. The
  same steps delete three settings from its systemd unit that kept minds from getting boxes.

## Added

- One command starts the GM host: run in the server's folder, it finds the server, asks for an API key and the most
  dollars an hour, and starts; later runs ask nothing ([Install the GM host](../install/gm-host.md)).
- `/almighty minds` prints that command while no host is connected.
- **Minecraft 26.4.1 on Fabric**, beside 1.21.1, 26.1.2 and 26.3: Fabric Loader 0.20.1 or newer, Fabric API 0.170.0 or
  newer, Java 25. Open Parties and Claims, FTB Chunks and Immersive Aircraft have no 26.4.1 build yet, so their
  support is absent there; LuckPerms has a build, and claims are read through the Common Protection API. On 26.4.1 the
  game offers `/almighty pause`, `resume`, `stop`, `cancel` and `undo since` on Tab to every player; only level-4
  operators, the console and verified owners can run them. An owner subcommand in the console is typed directly there,
  not through `execute as`.
- Bots have the pick step: the pick-block key on what they look at, and in creative an item by name from the creative
  inventory. A new item is allowed and counted against the hourly quota as `give` is, and so is one a creative bot
  clones in a menu, which was not checked before.

## Changed

- The GM host is one npm package, `almighty-gm-host-<version>.tgz`, instead of an archive to unpack, and also runs on
  Windows and macOS, where minds have no boxes ([Install the GM host](../install/gm-host.md)).
- On Windows and macOS `--check` says that there are no boxes instead of failing.
- On Ubuntu 23.10 and later an AppArmor profile for bubblewrap alone is enough for boxes; the machine-wide restriction
  can stay on ([Boxes](../install/gm-host.md#boxes)).

## Fixed

- Minds get their boxes under the shipped systemd unit: `ProtectKernelTunables`, `ProtectKernelLogs` and
  `ProtectHostname` each stopped them.
- A bot's click with `at` lands on the block, face or creature it names. Points on an edge or corner of a block used
  to miss up to a third of the time, and a click at an empty or hidden place went to whatever was behind it; now such a
  click is not made and its result says why. With nothing at all in reach a use is still made, for throwing and shooting.
