# Install the mod on your server

Almighty is one jar on the server. Players join with an unmodified client; the same jar on a player's client adds
[voice](client.md), and nobody has to install it.

## Pick the jar

Every release on the [releases page](https://github.com/zentixua/almighty/releases) has one jar per Minecraft
version and loader:

| Minecraft | Loader | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 or newer | 25 | `almighty-<version>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.155.3 or newer | 25 | `almighty-<version>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 or newer | 25 | `almighty-<version>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.167.0 or newer | 25 | `almighty-<version>+26.3-fabric.jar` |

There is no Fabric build for 1.21.1. Forge, Quilt, Paper and Spigot are not supported. On NeoForge Almighty needs no
other mod; on Fabric, only Fabric API.

!!! note "Pre-releases"
    1.0.0-alpha.1 is a pre-release: GitHub lists it under the releases, but not as "Latest". A tool that installs
    only the latest release skips it; download the jar by hand.

## Download and check the jar

On the release page, each file shows its `sha256:` digest. Download the jar for your server and compare:

```sh
cd <server>/mods
curl -fLO 'https://github.com/zentixua/almighty/releases/download/v1.0.0-alpha.1/almighty-1.0.0-alpha.1%2B1.21.1-neoforge.jar'
sha256sum almighty-1.0.0-alpha.1+1.21.1-neoforge.jar
```

The printed sum must equal the digest on the release page; if it does not, delete the file and download it again.
The same digests come from the GitHub API:
`curl -s https://api.github.com/repos/zentixua/almighty/releases/tags/v1.0.0-alpha.1 | grep -E '"(name|digest)"'`.

Keep one Almighty jar in `mods/`: remove an older one when you put a new one in ([Update](update.md)).

## Start the server

Start the server as usual. When it is ready, the console says:

```
Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp" (all ways: /almighty connect)
```

The first start writes, beside the others in `config/`:

| File | What |
|---|---|
| `config/almighty-common.toml` | The settings, with comments ([Configuration](configuration.md)). |
| `config/almighty/policy.toml` | Who may do what ([Permissions](permissions.md)). A fresh install is a friends' server: every verified player may talk to the game master, and on its own it acts as an ordinary member would. |
| `config/almighty/token` | The token of the agent `gm`, the one the [GM host](gm-host.md) uses. Only the file's owner can read it; anyone who reads it controls the game master. |

Everything else Almighty keeps is listed in [Files](files.md).

The bridge, the address agents connect to, listens on `127.0.0.1:25650`: only programs on the server machine reach
it. For a VPS, a hosting panel or another machine, see [Hosting](hosting.md).

### Single-player and LAN

The bridge starts only on a dedicated server. To try Almighty in a single-player or LAN world, set
`bridge.integrated = true` in `config/almighty-common.toml` of that game instance and reopen the world; it then
listens on the local machine only.

## Optional mods

Almighty depends on no other mod. Its support for these loads only when they are installed:

| Mod | What it adds | Builds |
|---|---|---|
| [LuckPerms](https://luckperms.net/) | Grants the `almighty.*` permission nodes to players and groups ([permissions](permissions.md#luckperms)) | Every version and loader (on Fabric through fabric-permissions-api, which LuckPerms provides) |
| [Open Parties and Claims](https://modrinth.com/mod/open-parties-and-claims) | Below the owner, the game master never builds in a claim the requesting player may not build in | Every version and loader |
| [FTB Chunks](https://www.curseforge.com/minecraft/mc-mods/ftb-chunks-forge) | The same, for FTB Chunks claims | 1.21.1 and 26.1.2 |
| [Immersive Aircraft](https://modrinth.com/mod/immersive-aircraft) | Bots fly its aircraft with the controls a player uses | 1.21.1 and 26.1.2 |
| Sable (the physics library behind Create Aeronautics) | The agent reads ships: position, rotation, velocity, bounds; building on a ship's plot is refused | 1.21.1 |

## Next

1. [Become the owner and connect your first agent](sign-in.md).
2. [Start the GM host](gm-host.md), so the game master answers players on its own.
3. Optionally, [set up voice](voice.md).
