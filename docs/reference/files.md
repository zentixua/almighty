# Files

English · [Русский](../ru/reference/files.md)

Every file the mod and the GM host write, whether it holds a secret, and whether to back it up. Paths are relative to
the server folder; `<world>` is the world folder (`world/` by default).

## The server's `config/`

| Path | What | Secret | Back up |
|---|---|---|---|
| `config/almighty-common.toml` | The mod's settings ([Configuration](configuration.md)) | No | Yes |
| `config/almighty/policy.toml` | Who may do what ([`policy.toml`](policy.md)) | No | Yes |
| `config/almighty/policy.history/` | The previous versions of `policy.toml` (50 kept) | No | Optional |
| `config/almighty/token` | The token of the agent `gm` (the GM host) | Yes | Yes |
| `config/almighty/agents/<name>.token` | One token per other agent: 32 random bytes in hex, readable only by the file's owner on Linux and macOS, never printed or logged | Yes | Yes |
| `config/almighty/oauth/` | Signed-in apps and their hashed refresh tokens | Yes | Yes |
| `config/almighty/voice.key` | The ElevenLabs key for voice | Yes | Yes |
| `config/almighty/roles.json` | Roles given with `/almighty role` | No | Yes |
| `config/almighty/kind-grants.json` | Rights given to roles by answering an ask (`/almighty grants`) | No | Yes |
| `config/almighty/pause.json` | Which agents are paused; a pause outlasts a restart | No | No |
| `config/almighty/rules/` | Your own rules as JSON files; `default-route.json` here replaces the default route of players' lines to their companion minds (`{"rules": []}` turns it off) | No | Yes |
| `config/almighty/rules.json`, `rules.state.json` | Rules the game master keeps for the server, on every map; beside them, their next times, those the server turned off and who took their lines back | No | Yes |
| `config/almighty/scripts/` | Scripts you approve to run by name; `approved.json` holds their hashes | No | Yes |
| `config/almighty/rights/`, `effects/`, `profiles/` | Your own default roles, effect tables and world profiles | No | Yes |
| `config/almighty/roles/<agent>.md` | Your copy of one game master's role | No | Yes |
| `config/almighty/world.toml` | The profile you chose for the server; every world without its own uses it | No | Yes |
| `config/almighty/norms.md` | The house norms; every world without its own uses them | No | Yes |
| `config/almighty/files/` | The game masters' files that outlive a world (the `file` tool): memory about players, skills, notes; every version kept | No | Yes |
| `config/almighty/files.meta/` | Who may read and change each of them | No | Yes, with `files/` |

## The world's `almighty/`

| Path | What | Secret | Back up |
|---|---|---|---|
| `<world>/almighty/world.toml` | This world's own profile, instead of the server's | No | With the world |
| `<world>/almighty/norms.md` | This world's own house norms, instead of the server's | No | With the world |
| `<world>/almighty/rules.json` | Rules saved with the world | No | With the world |
| `<world>/almighty/files/` | The game masters' files about this world: games, facts about places, players' consents; every version kept. `files.meta/` beside it: who may read and change each | No | With the world |
| `<world>/almighty/world.id` | This world's id, by which a file written in another world is told apart | No | With the world |
| `<world>/almighty/minds.json`, `scopes.json` | The live minds and the scope tree (what each mind and agent runs) | No | With the world |
| `<world>/almighty/mutes.json` | Players who hid the game master's messages (`/gm mute`) | No | With the world |
| `<world>/almighty/changes/` | The change journal: every block the game master wrote, for undo. Kept for `journal.max_days` and up to `journal.max_mb` | No | With the world |
| `<world>/almighty/streams/` | The streams: what players said to the game master, chat, game and server events, what each player was shown, how each player's game ran; one JSON event per line, kept for `streams.days` and up to `streams.max_events` | No | Optional |
| `<world>/almighty/packs.json`, `packs/` | The game master's resource packs and who has them | No | With the world |
| `<world>/almighty/client/` | The [programs kept on players' clients](../features/client-programs.md): whose clients, code, data | No | With the world |
| `<world>/almighty/media/` | The bytes of the game masters' files under `media/`: pictures and data for programs, pages and resource packs, up to 8 MB each and 512 MB together with their earlier versions (what programs on players' clients hand up: at most 64 MB from one player and 256 MB from all); what they are and their history: `files/media/` | No | With the world |
| `<world>/almighty/maps.json` | Which of the world's maps shows which picture, so the same picture is not made twice | No | With the world |
| `<world>/almighty/datapacks/` | The game master's datapacks, written out to `<world>/datapacks/almighty-<name>/` | No | With the world |

## Logs and exports

| Path | What | Secret | Back up |
|---|---|---|---|
| `logs/almighty/audit-<date>.jsonl` | One line per call with an effect and per refusal, kept `audit.days` | No | Optional |
| `almighty-export-<time>.zip` | What `/almighty export` writes: the policy, roles, rules, notes, memory and settings for another server, never a token or a key | No | It is the backup |

## The GM host

The command installs it into `almighty-host/` in the server's folder, or `~/.almighty-host/` for single player:

| Path | What | Secret | Back up |
|---|---|---|---|
| `host.toml` | Your settings of the host ([keys](gm-host.md)) | No | Yes |
| `host.env` | The API key or subscription token | Yes | Yes |
| `claude/` | Claude Code's own sign-in, in a server's folder; for single player it is your `~/.claude/` | Yes | No: sign in again |
| `host.json`, `host-<version>/` | The program with its own Node.js and Claude Code | No | No: the command brings it back |
| `state/` | The `state_dir` of each server, below | No | Optional |
| `/etc/almighty/`: `host.toml`, `host.env` | The settings and the credential of a host you run [as a service](../install/service.md) | `host.env`: yes | Yes |

In its `state_dir` (as a service `/var/lib/almighty-gm-host`):

| Path | What | Secret | Back up |
|---|---|---|---|
| `host-state.json` | The last cursor, each mind's folder (without this file its workspace and conversation start anew), session id and live tasks, cost totals, the hour's spend | No | Optional |
| `host.jsonl` | The host's log: one line per event (deliveries, results, stops, limits, errors) | No | No |
| `minds/<name>.<id>/` | Each mind's box folders: workspace, home, Claude Code's settings and transcripts, temp; removed when the mind closes | No | No |
| `transcripts/<name>.<id>-<closed at>/` | A closed mind's Claude Code transcripts, for looking into a complaint; deleted after 30 days ([`cleanupPeriodDays`](gm-host.md#claude_code)). Not counted toward `disk_mb` | No | No |

Back up `config/almighty/` with the server; anyone who reads a token file controls the server. The change journal is
for undo, not a backup of the world.
