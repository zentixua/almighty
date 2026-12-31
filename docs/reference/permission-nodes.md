# Permission nodes

English · [Русский](../ru/reference/permission-nodes.md)

Each capability is a permission node `almighty.<name>`. Without a permission plugin each one answers from the role
ladder at its default role.

The default roles are data: the mod's `data/almighty/almighty/rights/methods.json`. A datapack's
`data/<namespace>/almighty/rights/*.json` or your own `config/almighty/rights/*.json` changes them, for example
`{"defaults": {"web": "guest", "bots.admin": "builder"}}` (a later file wins). Only your own files may lower
a node whose default is admin or owner. Changes apply within two seconds.

| Node | Default role | Allows |
|---|---|---|
| `almighty.knowledge` | guest | Read notes, the server catalog and the event streams |
| `almighty.observe.world` | guest | Look at the world: status, maps, views, blocks, entities, jobs |
| `almighty.observe.self` | guest | Look at the requester themself, or a mind at the player it works for: status, position, inventory, view, their history and that of their claim |
| `almighty.rules.timer` | guest | Have the game master wake itself at one moment ("look at me again in a minute") |
| `almighty.speak.reply` | guest | Answer players privately |
| `almighty.command` | guest | Run commands and functions at the requester's own operator level |
| `almighty.policy` | guest | Read and propose changes to Almighty's own files |
| `almighty.files.write` | guest | Write, undo and purge the game masters' files (who may read or change each file is the file's own readers and writers) |
| `almighty.minds` | member | Open, change and close minds: separate game master sessions with the opener's rights minus what each drops (how many at once: `[minds] open_guest`, `open_member`, `open_builder` in `config/almighty-common.toml`, 0, 1 and 3; admins and owners have no bound) |
| `almighty.speak.all` | member | Speak to everyone, titles |
| `almighty.workspace` | member | A mind runs its full Claude Code toolset (shell, files, subagents) inside a box that holds only its own workspace. The game master's host enforces it; a mind lends its box to everyone it serves |
| `almighty.web` | member | A mind reaches the web (WebSearch, WebFetch, curl) from your server's IP address, and the server itself reads a web address (`https` only, never one in your own network) for a file under `media/` or in a resource pack. Outside actions show in the audit but are not undone; a mind lends its web to everyone it serves |
| `almighty.build` | member | Build, undo one's own builds, and make maps of a picture |
| `almighty.bots` | member | Bots in survival or adventure |
| `almighty.voice` | member | Speak to the game master by voice (the owner's speech-to-text minutes) |
| `almighty.area` | builder | Keep areas loaded |
| `almighty.rules` | builder | Rules without scripts |
| `almighty.scripts.run` | builder | Run scripts the owner approved |
| `almighty.observe.players` | admin | Look at other players: where they are, what they see and what they changed in the world, and what the game saves about creatures and players (`data` in a list of entities) |
| `almighty.observe.lines` | admin | Read what players said to another agent and what others were shown and how their game ran (`player/`, `to/` and `seen/` streams) |
| `almighty.bots.admin` | admin | Creative or spectator bots, mods' client packets, skins |
| `almighty.bots.disguise` | owner | Bots that look like players: no `[bot]` marker, or a name or skin of a player your server knows. Lower it in your own `config/almighty/rights/` file; joining players are then told |
| `almighty.undo.any` | admin | Undo other agents' and players' changes; roll back what others did, from a logging mod's log; cancel jobs, stop, pause or re-budget scopes, close minds, remove bots, and remove or replace rules made for others |
| `almighty.audit` | admin | Read the audit log |
| `almighty.logs` | owner | Read the server's log files (`logs/`) through the game master |
| `almighty.approve` | admin | Decide players' commands above their rights (`ask_admin`) |
| `almighty.engine` | owner | Scripts and rules with scripts: code in the server's Java process |
| `almighty.rules.everywhere` | owner | Rules that cancel something with no place in the world (a chat message, a command) for everyone |
| `almighty.rules.server` | owner | Keep rules for the server: they act on every map, for the player they were made for |
| `almighty.policy.approve` | owner | Allow the game master's own changes to the policy and roles |
| `almighty.client` | admin | Run programs on other players' clients (those with the client part): their screens, settings and view |
| `almighty.client.self` | member | Run programs on the asking player's own client |
| `almighty.packs` | admin | Put resource packs on players (a player may decline an optional one) |
| `almighty.packs.required` | owner | Put required resource packs on players (declining one disconnects them) |
| `almighty.packs.write` | owner | Write the game master's datapacks (their functions run on the server at level 2; start-up data such as worldgen acts from the next start) |
| `almighty.file.policy` | owner | Ask for `policy.toml` changes (one that grants still waits for the owner) |
| `almighty.file.world` | owner | Choose the profile, the server's or one world's (one that grants still needs the owner's click) |
| `almighty.file.norms` | owner | Write the house norms |
| `almighty.file.roles` | owner | Write a game master's role (`roles/<agent>.md`) |
| `almighty.file.settings` | owner | Change the mod's settings (`config/almighty-common.toml`, except the machine's own keys) through the game master |
| `almighty.file.scripts` | owner | Read and write scripts (they run only once the owner approves them) |

The `almighty.file.*` rows decide who may change which of Almighty's files through the game master. Lower one in
`config/almighty/rights/<name>.json`, for example `{"defaults": {"file.roles": "builder"}}` lets builders write the game
masters' roles and nothing else; a datapack cannot lower them. Walking back script approvals, granted roles and grants
to roles stays the owner's whatever these rows say.

## Effect kinds and meta

On a world that runs on a profile, each effect kind is a node too, `almighty.kind.<kind>` (`almighty.kind.others.harm`,
`almighty.kind.world.explosive` …), and the meta `almighty.role`, `almighty.max_level` and
`almighty.quota.build_blocks`, `almighty.quota.give_items`, `almighty.quota.summons` set a player's role, command
level and hourly limits. How to set them: [LuckPerms](../admin/luckperms.md).

See also: [How permissions work](../admin/permissions.md) · [LuckPerms](../admin/luckperms.md)
