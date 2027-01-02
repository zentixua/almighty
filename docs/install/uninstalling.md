# Uninstall Almighty

English · [Русский](../ru/install/uninstalling.md)

Remove Almighty: undo what you want gone first, run one command, and decide what to do with the files it leaves. For the
server owner.

## Before you begin

Undo needs the mod: once the jar is gone, nothing the game master built can be undone with it. Look at what it did with
`/almighty log`, then undo what you want gone while the mod is still installed:

- `/almighty undo since <time> all` undoes the agents' changes since a time, newest first; what it leaves out is in
  [Commands](../reference/commands.md#almighty-undo-since);
- ask the game master to remove its datapacks: they live in `<world>/datapacks/almighty-<name>/`, and vanilla keeps
  loading them and running their functions without the mod (or delete those folders with the server stopped).

## Remove it

Stop the server and run [the command](README.md#the-command) in its folder with `--remove`:

```sh
curl -fsSL https://zentixua.github.io/almighty/install.sh | bash -s -- --remove
```

On Windows:

```powershell
powershell -ExecutionPolicy ByPass -c "& ([scriptblock]::Create((irm https://zentixua.github.io/almighty/install.ps1))) --remove"
```

It removes the jar and the host with its sign-in. For single player, run it in any other folder: it removes the host;
delete the jar from the game's `mods/` yourself.

Also remove the server from each agent app you connected (for example `claude mcp remove almighty`,
`codex mcp remove almighty`). A host you run as a service: [its page](service.md).

## Decide what to keep

The mod leaves its files in place:

| Path | What | Delete when |
|---|---|---|
| `config/almighty-common.toml`, `config/almighty/` | Settings, policy, roles, rules, scripts, agents' tokens, signed-in apps, the voice key | You will not install Almighty again |
| `<world>/almighty/` | The world's profile, memory and files, minds, streams, the change journal | You will not install it again on this world |
| `logs/almighty/` | The audit log | You no longer need the record |

Without the mod these files do nothing, and anyone who reads a token file still could act on a server that runs
Almighty again. Every file: [Files](../reference/files.md).

## Revoke the keys

- An API key: delete it in the [Claude Console](https://platform.claude.com).
- The voice key: `/almighty voice key clear` in the server console before you remove the mod (or delete
  `config/almighty/voice.key`), then delete the key in your ElevenLabs account.

## Does the world load without the mod

Untested: no automated test loads a world saved with Almighty on a server without it. It is expected to load, because
Almighty adds no blocks, items or entities. What stays in the world is vanilla data: scoreboard tags on players
(`almighty.privacy_notice.1`, `almighty.c<change>` on summoned mobs), the scoreboard team `almighty_bots`, bots' player
files, and the game master's datapacks. On 26.x the mod's chunk ticket type is never saved with the world. Back up the
world first ([Back up and move a server](../admin/backups.md)).

## Check that it works

The server starts with no "Almighty ready" line in its console, and `/almighty` is an unknown command.

See also: [Files](../reference/files.md) · [Back up and move a server](../admin/backups.md) ·
[Audit, undo and the stop button](../admin/audit-and-undo.md)
