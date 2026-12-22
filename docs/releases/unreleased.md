# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Before you update

- The GM host moves to a folder of its own, once: [Move the GM host from
  1.0.0-alpha.4](../install/updating.md#move-the-gm-host-from-100-alpha4). Settings, state and unit names stay.

## Changed

- The GM host is one npm package, `almighty-gm-host-<version>.tgz`, instead of an archive to unpack, and also runs on
  Windows, where minds have no boxes ([Install the GM host](../install/gm-host.md)).
- On Windows and macOS `--check` says that there are no boxes instead of failing.
