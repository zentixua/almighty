# Uninstall Almighty

English · [Русский](../ru/install/uninstalling.md)

Remove Almighty from a server: undo what you want gone first, stop the GM host, remove the jar, and decide what to do
with the files it leaves. For the server owner.

## Before you begin

Undo needs the mod: once the jar is gone, nothing the game master built can be undone with it. Look at what it did with
`/almighty log`, then undo what you want gone while the mod is still installed:

- `/almighty undo since <time> all` undoes the agents' changes since a time, newest first; what it leaves out is in
  [Commands](../reference/commands.md#almighty-undo-since);
- ask the game master to remove its datapacks: they live in `<world>/datapacks/almighty-<name>/`, and vanilla keeps
  loading them and running their functions without the mod (or delete those folders with the server stopped).

## Stop the agents

1. `/almighty stop` ends everything the agents run: minds' work, rules, jobs, bots and areas.
2. Stop the GM host: Ctrl+C in its window. Under systemd:

   ```sh
   systemctl disable --now almighty-gm-host
   systemctl disable --now almighty-gm-host-update.timer    # if you enabled the update timer
   rm -r /etc/systemd/system/almighty-gm-host* && systemctl daemon-reload
   ```

3. Remove the server from each agent app (for example `claude mcp remove almighty`, `codex mcp remove almighty`), and
   the Almighty plugin if you installed it.

## Remove the mod

Stop the server, delete the Almighty jar from `mods/`, and start it. On Fabric, keep Fabric API if other mods need it.
Players who installed the jar for voice may remove it from their clients; a client with it still joins any server.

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

- The model credential the GM host used: delete the key in the [Claude Console](https://platform.claude.com) or end the
  subscription token. Then remove the host's settings and state: in the home folder of the user who ran the command,
  `.almighty-gm-host` and `.local/state/almighty-gm-host`; of a service, `/etc/almighty`, `/srv/almighty-gm-host` and
  `/var/lib/almighty-gm-host`.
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
