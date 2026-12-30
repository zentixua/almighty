# Other mods

English · [Русский](../ru/features/compatibility.md)

Almighty depends on no other mod. Its support for the mods below loads only when they are installed, on the Minecraft
versions and loaders listed; elsewhere the mod simply works without it. Any other mod works through what the game
already exposes: the game master reads its blocks, items, recipes, commands and events, and bots use it as a player
does.

## Supported mods

| Mod | What it adds | Versions and loaders |
|---|---|---|
| [LuckPerms](https://luckperms.net/) | Grants the `almighty.*` permission nodes, roles and quotas to players and groups | Every version and loader; on NeoForge 26.4.1 not yet tested ([why](../admin/luckperms.md#neoforge-2641)); on NeoForge 1.21.1 [take 5.4.149 or 5.4.150](../admin/luckperms.md#neoforge-1211) |
| [Open Parties and Claims](https://modrinth.com/mod/open-parties-and-claims) | Below the owner, the game master builds only where the requesting player may build | Every version and loader except 26.4.1: Almighty does not support its beta build there yet |
| [FTB Chunks](https://www.curseforge.com/minecraft/mc-mods/ftb-chunks-forge) | The same, for FTB Chunks claims | 1.21.1 NeoForge; 26.1.2 NeoForge and Fabric |
| Common Protection API | The same, for every protection mod that registers with it | 26.1.2 Fabric; 26.3 Fabric; 26.4.1 Fabric |
| [Immersive Aircraft](https://modrinth.com/mod/immersive-aircraft) | Bots fly its aircraft with the controls a player uses | 1.21.1 NeoForge; 26.1.2 NeoForge and Fabric |
| Sable (the physics library behind Create Aeronautics) | The game master reads ships; building on a ship's plot is refused | 1.21.1 NeoForge |
| [MixAuth](https://modrinth.com/mod/mixauth) | Players it lets in by password count as verified, nobody is here before their login, and bots join past it ([Login mods](../admin/permissions.md#login-mods)) | 1.21.1, 26.1.2 and 26.3 NeoForge, with MixAuth 1.4.0 (it has no build for 26.4.1); checked on a server on 1.21.1 |
| [Ledger](https://modrinth.com/mod/ledger), or [Neo-Ledger](https://www.curseforge.com/projects/1848178), its NeoForge port | The game master answers who changed what in the world, and when ([World history](#world-history)) | Ledger: every Fabric version; Neo-Ledger: 1.21.1, 26.1.2 and 26.3 NeoForge |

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

## World history

Almighty records only what the game master itself does. To answer "who emptied my chest?" it reads the log of a block
logging mod, if the server has one; without one, it says so and names the mod to add. Who may ask what:
[Views](views.md#who-may-use-it).

- **On Fabric:** [Ledger](https://modrinth.com/mod/ledger) with Fabric Language Kotlin.
- **On NeoForge:** Neo-Ledger with [Kotlin for Forge](https://modrinth.com/mod/kotlin-for-forge). It is a young mod by
  one author, first released on 2 December 2026: try it on a copy of your world first, and keep backups. Four different
  files carry the version number 1.3.5, and two of them have bugs that crashed servers or cost dying players their
  items, so go by the file, not by the version:

| Minecraft | CurseForge file | Checked by us |
|---|---|---|
| 1.21.1 | [10511436](https://www.curseforge.com/minecraft/mc-mods/neo-ledger/files/10511436) of 21 December 2026, SHA-1 `6797237521facb6cbf0f04102796d4e62075a7df`; needs NeoForge 21.1.265 or newer | In our automatic tests, on NeoForge 21.1.268 |
| 26.1.2 | [10511241](https://www.curseforge.com/minecraft/mc-mods/neo-ledger/files/10511241) | One run on a test server: reading, rolling back, undoing it, a restart; not in our automatic tests |
| 26.3 | [10511422](https://www.curseforge.com/minecraft/mc-mods/neo-ledger/files/10511422) | One run on a test server: reading, rolling back, undoing it, a restart; not in our automatic tests |

The log starts the day the mod is installed and keeps its own database in the world folder; how long it keeps what is
the mod's own setting. It does not see what WorldEdit-like tools change. Both mods log only on a dedicated server.

**On Fabric, large `/fill` commands make the log grow fast.** Ledger writes down every position a `/fill` covers, also
where the block was already the right one: filling 4096 blocks of stone with stone again adds 8192 rows. Only positions
that a `replace` filter skips are left out. This is so for anyone's `/fill`, the game master's too, but not for what it
builds with its own building tool. Neo-Ledger writes only the blocks that changed. If your server runs large fills, from
command blocks for example, add this to `config/ledger.toml` and restart:

```toml
[actions]
sourceBlacklist = ["command"]
```

Then no command's changes are logged, by anyone, so "who changed this" does not name them and they cannot be rolled back
from the log. The game master's own commands can still be undone as [its changes](building.md).

## Vehicles and ships

- **Immersive Aircraft:** a bot gets into an aircraft and flies it with the pilot's controls: heading, throttle and
  brake, the flight stick, boost and getting out ([Bots](bots.md#vehicles)).
- **Sable:** the game master reads each ship's name, position, rotation, velocity and bounds, and scripts can reach a
  ship by name. Building, loading chunks and sending bots on Sable's ship plots (x or z from 20,000,000) crashes the
  server, so it is refused for every agent; a ship is reached at its place in the world.

See also: [LuckPerms](../admin/luckperms.md) · [Zones, quotas and limits](../admin/limits.md) · [Bots](bots.md) · [For
mod authors](../develop/mod-authors.md)
