# Other mods

English · [Русский](../ru/features/compatibility.md)

Almighty depends on no other mod. Its support for the mods below loads only when they are installed, on the Minecraft
versions and loaders listed; elsewhere the mod simply works without it. Any other mod works through what the game
already exposes: the game master reads its blocks, items, recipes, commands and events, and bots use it as a player
does.

## Supported mods

| Mod | What it adds | Versions and loaders |
|---|---|---|
| [LuckPerms](https://luckperms.net/) | Grants the `almighty.*` permission nodes, roles and quotas to players and groups | Every version and loader except NeoForge 26.4.1 ([why](../admin/luckperms.md#neoforge-2641)); on NeoForge 1.21.1 [take 5.4.149 or 5.4.150](../admin/luckperms.md#neoforge-1211) |
| [Open Parties and Claims](https://modrinth.com/mod/open-parties-and-claims) | Below the owner, the game master builds only where the requesting player may build | Every version and loader except 26.4.1, which it has no build for |
| [FTB Chunks](https://www.curseforge.com/minecraft/mc-mods/ftb-chunks-forge) | The same, for FTB Chunks claims | 1.21.1 NeoForge; 26.1.2 NeoForge and Fabric |
| Common Protection API | The same, for every protection mod that registers with it | 26.1.2 Fabric; 26.3 Fabric; 26.4.1 Fabric |
| [Immersive Aircraft](https://modrinth.com/mod/immersive-aircraft) | Bots fly its aircraft with the controls a player uses | 1.21.1 NeoForge; 26.1.2 NeoForge and Fabric |
| Sable (the physics library behind Create Aeronautics) | The game master reads ships; building on a ship's plot is refused | 1.21.1 NeoForge |

## Permissions

With LuckPerms installed, it decides Almighty's permission nodes for players and groups, along with the meta for roles,
command levels and hourly quotas. On Fabric it is reached through fabric-permissions-api, which LuckPerms provides; on
NeoForge through NeoForge's permission API. Without a permission plugin, the role ladder decides. How to set them:
[LuckPerms](../admin/luckperms.md).

## Land claims

With a claim mod installed, a request below the owner changes blocks only on chunks the requesting player may build in,
and the game master's own unasked work only on unclaimed chunks. The same holds for commands, rules and bots. A role can
be allowed to build in others' claims ([Claims](../admin/limits.md#claims)). Players can also put back what was done in
a claim they belong to with `/gm restore` ([Building and undo](building.md#restore)).

Common Protection API answers for every protection mod that registers with it. It checks each column of a chunk at the
bottom of the world, at sea level and at the top, so a claim that lies wholly between those heights is not seen.

## Vehicles and ships

- **Immersive Aircraft:** a bot gets into an aircraft and flies it with the pilot's controls: heading, throttle and
  brake, the flight stick, boost and getting out ([Bots](bots.md#vehicles)).
- **Sable:** the game master reads each ship's name, position, rotation, velocity and bounds, and scripts can reach a
  ship by name. Building, loading chunks and sending bots on Sable's ship plots (x or z from 20,000,000) crashes the
  server, so it is refused for every agent; a ship is reached at its place in the world.

See also: [LuckPerms](../admin/luckperms.md) · [Zones, quotas and limits](../admin/limits.md) · [Bots](bots.md) · [For
mod authors](../develop/mod-authors.md)
