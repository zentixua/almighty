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

## Changed

- The GM host is one npm package, `almighty-gm-host-<version>.tgz`, instead of an archive to unpack, and also runs on
  Windows and macOS, where minds have no boxes ([Install the GM host](../install/gm-host.md)).
- On Windows and macOS `--check` says that there are no boxes instead of failing.
- On Ubuntu 23.10 and later an AppArmor profile for bubblewrap alone is enough for boxes; the machine-wide restriction
  can stay on ([Boxes](../install/gm-host.md#boxes)).

## Fixed

- Minds get their boxes under the shipped systemd unit: `ProtectKernelTunables`, `ProtectKernelLogs` and
  `ProtectHostname` each stopped them.
