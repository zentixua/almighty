# LuckPerms

English · [Русский](../ru/admin/luckperms.md)

Grant Almighty's permission nodes, quotas and roles to players and groups with LuckPerms. Without a permission
plugin, the [role ladder](permissions.md#roles) decides.

With LuckPerms installed it decides these nodes for players, for example
`/lp group default permission set almighty.build false`. On Fabric, LuckPerms is reached through
fabric-permissions-api, which LuckPerms provides. An unverified player stays a guest whatever a plugin grants.

- **Quotas per player:** the integer meta `almighty.quota.build_blocks`, `almighty.quota.give_items` and
  `almighty.quota.summons` set one
  verified online player's hourly limits in place of `[quotas]`, for example
  `/lp user Alex meta set almighty.quota.build_blocks 200000`.
- **Grants inside one zone (NeoForge):** a node granted in the context `almighty:zone=<zone>` holds only inside that
  zone of `policy.toml`, for example `/lp user Alex permission set almighty.build true almighty:zone=arena`: a
  request beyond Alex's rights then runs when it lies wholly inside the arena. Fabric's permission API has no
  contexts.
- **Roles, levels and effect kinds (worlds on a profile):** the meta `almighty.role` (guest, member, builder or
  admin; never owner) is a verified player's role in place of the preset and `/almighty role`, and `almighty.max_level`
  (0 to 3) the command level their requests run at. Each effect kind is a node `almighty.kind.<kind>`
  (`almighty.kind.others.harm`, `almighty.kind.world.explosive` …): a value set in the plugin wins over the profile,
  `false` too; unset, the profile decides. For example `/lp group builders meta set almighty.role builder` and
  `/lp group default permission set almighty.kind.others.give false`. Nothing here lifts the deny list or the
  content limits, and nothing passes the agent's ceiling. The agent's first `status` lists such lines under
  `connection.permission_setup`, and names FTB Ranks when it is installed (it decides which commands a player may
  type, and a request runs as the player's own command).

The game master's [bots](../features/bots.md) are LuckPerms users too: LuckPerms loads a bot's data when it joins, so
the default group, `/lp user <bot>` and denials apply to it like to a player. A bot has its own UUID, so grants a player
already has do not reach a bot of the same name. But LuckPerms keeps one UUID per name: once such a bot has joined,
`/lp user <name>` means the bot until the player joins again. Do not name bots after players, or give the player's UUID
in the command.

## NeoForge 1.21.1

Use LuckPerms **5.4.149 or 5.4.150**. Modrinth lists them under Minecraft 1.21.3 and 1.21.4, but they run on 1.21.1 with
NeoForge 21.1.264. LuckPerms 5.4.140, the newest build listed for 1.21.1, refuses everyone there with "Capability has
not been initialised", players and bots, with or without Almighty. Builds 5.4.158 and 5.5.0 did not start on 1.21.1 when
we tried them.

## NeoForge 26.4.1

NeoForge changed its permission API in 26.4.1.4-beta, and LuckPerms up to 5.5.96 is built for the old one. With such a
build installed, every player who is not an owner has only a guest's rights with the game master, whatever the plugin,
the preset or `/almighty role` gives, and the log says so once. LuckPerms 5.5.98 is built for the new API, but we have
not tested it with Almighty yet: try it on a copy of your server first, leave LuckPerms out there, or use Fabric.

## Without a permission plugin

Without a permission plugin, roles come from the ladder above and `/almighty role`.

See also: [Permission nodes](../reference/permission-nodes.md) · [How permissions work](permissions.md)
