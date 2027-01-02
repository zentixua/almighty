# Update Almighty

English · [Русский](../ru/install/updating.md)

Move to a new release. Your settings, owners, rights, sign-in and world stay as they are.

## Update

Stop the server or the game, and do one of these:

- run [the command](README.md#the-command) again in the same folder. It asks nothing;
- or put the new jar into `mods/` in place of the old one. A launcher or a modpack does this for you.

Start it again. The host asks the mod for its version and brings itself to it, which takes up to a minute the first
time.

On Windows a running server holds its jar, so the command waits until you stop the server. In a packwiz modpack the
command leaves the jar alone: the pack updates it.

Read the "Before you update" part of the [release notes](../releases/README.md) first, and have a
[backup](../admin/backups.md) of the world and `config/almighty/`. Until 1.0.0 a release may change a file without
converting it.

## Also yours to update

- **Players' clients** that have the jar, for voice or client programs: replace it there too.
- **The plugin** in an agent app you connected yourself. In Claude Code:
  `claude plugin marketplace update almighty && claude plugin update almighty@almighty`. The host carries its own copy.
- **A host you run as a service:** [its page](service.md).

## From 1.0.0-alpha.6 or older

The game master's files moved from the world's folder to `config/almighty/files/`, and files left behind are not read.
Move them as the [alpha.7
page](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/install/updating.md#before-you-update) says.

See also: [Release notes](../releases/README.md) · [Back up and move a server](../admin/backups.md)
