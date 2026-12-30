# Back up and move a server

English · [Русский](../ru/admin/backups.md)

What to back up so a server with Almighty comes back whole, which of those files are secrets, and how to restore or
move the server to another machine. For the server owner.

## What to back up

Every file, with whether it is a secret and whether to back it up, is in [Files](../reference/files.md). In short:

| What | Holds |
|---|---|
| The world folder, with `<world>/almighty/` inside it | Rules, a profile and house norms of the world's own, the game masters' games and facts about places, minds, the change journal, packs |
| `config/almighty/` | The profile and house norms, the game masters' memory, skills and notes, the policy and its history, roles, grants, rules, approved scripts, agents' tokens, signed-in apps, the voice key |
| `config/almighty-common.toml` | The mod's settings |
| The GM host's `host.toml` and its credential file (`/etc/almighty/host.env` under the systemd unit) | The host's settings and its model credential |
| The GM host's `state_dir` (optional) | The cursor, each mind's session id, cost totals and the hour's spend |

`logs/almighty/` (the audit log) is optional. Back up the world and `<world>/almighty/` together: the change journal
in it matches that world, and undo writes it back block by block.

## Keep the secrets secret

These files give control of the server or spend your money:

- `config/almighty/token` and `config/almighty/agents/*.token`: anyone who reads one acts as that agent;
- `config/almighty/oauth/`: the signed-in apps;
- `config/almighty/voice.key`: your ElevenLabs key;
- the host's credential file: your Anthropic key or subscription token.

Keep backups where only you can read them, and keep the files' permissions when you copy them (for example
`tar -p` or `cp -a`): the mod writes token files readable only by their owner. `/almighty export` writes a zip without
any token or key, for settings you want to share or carry to another server.

## The change journal is not a backup

The change journal keeps what the game master changed so it can be undone: only its own changes, for
`journal.max_days` (30 days) and up to `journal.max_mb` (256 MB). It does not cover what players, mods or the server
did, and it is lost with the world folder. Back up the world as you would without Almighty.

## Restore a backup

1. Stop the server, and the GM host if it runs.
2. Put back the world folder (with `<world>/almighty/`), `config/almighty/` and `config/almighty-common.toml` from the
   same backup.
3. Start the server, then the host. The server hands the host every line that was not answered.

Changes made after the backup are gone, and so is their undo: the journal is the backup's.

## Move the server to another machine

1. Stop the server and the host, and copy the server folder (the world, `config/`, `mods/`) with its permissions.
2. Install Java and the loader as before ([Install on a dedicated server](../install/server.md)).
3. If the GM host moves too, copy `host.toml`, its credential file and its `state_dir`, and point `token_file` (or the
   unit's `LoadCredential`) and `url` at the new places ([Install the GM host](../install/gm-host.md)).
4. If the bridge's address changes, update `bridge.public_url` and any `allow_from` in `policy.toml`, and add the
   server again in each agent app with the new address.

Players keep their memory and rights as long as their UUIDs stay the same: keep the same `online-mode`.

## Check that it works

`/almighty agents` lists your agents, and `/almighty minds` says `host connected` once the host is back.

See also: [Files](../reference/files.md) · [Update Almighty](../install/updating.md) ·
[Audit, undo and the stop button](audit-and-undo.md) · [Privacy](privacy.md)
