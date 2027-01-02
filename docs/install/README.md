# Installation

English · [Русский](../ru/install/README.md)

One command installs Almighty: the mod, the program that runs the game master beside it, and all they need. For
everyone who runs a server or plays alone.

## The command

On Linux and macOS, in a terminal:

```sh
curl -fsSL https://zentixua.github.io/almighty/install.sh | bash
```

On Windows, in PowerShell or in the command prompt:

```powershell
powershell -ExecutionPolicy ByPass -c "irm https://zentixua.github.io/almighty/install.ps1 | iex"
```

Where to run it depends on where you play:

| You have | Follow |
|---|---|
| A world of your own on this computer | [Single player](single-player.md) |
| A server on a machine with a terminal: your PC, a VPS, Crafty | [Server](server.md) |
| A server on a rented panel without a terminal | [Rented panel](panel.md) |
| An AI agent that can use the terminal | Say "install Almighty for me" and give it [this page](agents.md) |

It is done when the game master answers `/gm hello` in the game.

## The two parts

| Part | What it does | Where it is |
|---|---|---|
| The mod | Sees and changes the world, keeps the rights, records every change | One jar in `mods/` |
| The [GM host](gm-host.md) | Thinks: runs Claude Code for each player who talks to the game master | `almighty-host` in the server's folder; for single player, `.almighty-host` in your home folder |

The mod starts the host with the server or the world, stops it with them, and starts it again if it dies. The mod itself
downloads nothing and never sees your sign-in or key. Players install nothing; the same jar in a player's client adds
[voice](../players/voice.md) and [client programs](../features/client-programs.md).

## Requirements

You need a Claude subscription or a Claude API key ([which to choose](../admin/costs.md)), and a server or a game on one
of these. The command picks the jar.

<!-- generated:requirements -->
| Minecraft | Loader | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 or newer | 25 | `almighty-<version>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.155.3 or newer | 25 | `almighty-<version>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 or newer | 25 | `almighty-<version>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.167.0 or newer | 25 | `almighty-<version>+26.3-fabric.jar` |
| 26.4.1 | NeoForge 26.4.1.5-beta or newer | 25 | `almighty-<version>+26.4.1-neoforge.jar` |
| 26.4.1 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.170.0 or newer | 25 | `almighty-<version>+26.4.1-fabric.jar` |
<!-- /generated -->

NeoForge for Minecraft 26.4.1 is itself a beta: its makers have no release build yet. Forge, Quilt, Paper and Spigot are
not supported. Neither is free hosting such as Aternos, which offers only mods from its own library.

The host takes about 550 MB on disk, 90 MB of memory while nobody talks to the game master, and about 165 MB more for
each player it is answering.

While Almighty is in alpha, only the latest release gets fixes
([SECURITY.md](https://github.com/zentixua/almighty/blob/main/SECURITY.md#supported-versions)).

## Pages in this section

| Page | What it is for |
|---|---|
| [Install for single player](single-player.md) | A world on your own computer |
| [Install on a server](server.md) | A server for friends or for anyone, on a machine with a terminal |
| [Install on a rented panel](panel.md) | Hosting where you only have a file manager and a console |
| [Install Almighty for your user](agents.md) | For AI agents: every argument of the command, and how to check the result |
| [The GM host](gm-host.md) | Changing how you pay, the game master's own workspace, where things are |
| [Run the host as a service](service.md) | The host under a Linux user of its own, with systemd |
| [Ship Almighty in a modpack](modpacks.md) | What a pack can carry and what each server's owner still does |
| [Update Almighty](updating.md) | The same command, or a new jar |
| [Uninstall Almighty](uninstalling.md) | The same command with `--remove`, and what stays behind |
