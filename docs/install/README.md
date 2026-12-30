# Installation

English · [Русский](../ru/install/README.md)

What Almighty needs and where each part runs. Read it before you install, then follow the page for your setup.

## Requirements

Download the jar for your server from the [releases](https://github.com/zentixua/almighty/releases):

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

NeoForge for Minecraft 26.4.1 is itself a beta: its makers have no release build yet.

One jar per Minecraft version and loader. Players join with an unmodified client; the same jar in a player's client adds
[voice](../players/voice.md) and [client programs](../features/client-programs.md). Forge, Quilt, Paper and Spigot are
not supported.

## What runs where

| Part | Where it runs | What it needs |
|---|---|---|
| The mod | The Minecraft server: a dedicated server, or a single-player or LAN world with `bridge.integrated` | The loader and Java above |
| The GM host (optional) | The server machine or one that reaches the bridge: Linux, or Windows and macOS without boxes | Node.js <!-- generated:host-node -->22.12<!-- /generated --> or newer, Claude API credits or a Claude subscription |
| An agent app (optional) | A computer you control, usually the server machine | An app that speaks MCP ([Connect an agent](../connect/README.md)) and your account with its maker |
| The client part (optional) | Players' clients | The same jar, for voice and client programs |

The game master answers players on its own only with the GM host or an agent app running. Without either, the mod
waits: players are told the game master is away, and their messages are kept.

## Where you can host it

Almighty runs wherever you can put a jar into `mods/` and restart the server: your own PC, a VPS, a self-hosted panel
(Crafty, Pterodactyl, Pelican) or paid shared hosting. How an agent reaches the bridge in each case:
[Hosting and remote access](../admin/hosting.md). Free hosting such as Aternos is not supported: it offers only mods
from its own library.

## Supported versions

While Almighty is in alpha, only the latest release gets fixes. Which releases are supported:
[SECURITY.md](https://github.com/zentixua/almighty/blob/main/SECURITY.md#supported-versions).

## Pages in this section

| Page | What it is for |
|---|---|
| [Install on a dedicated server](server.md) | NeoForge or Fabric, hosting panels, the first start |
| [Single-player and LAN](single-player.md) | Trying Almighty in a world on your own computer |
| [Install the GM host](gm-host.md) | The game master's minds: one Claude Code session for each player who talks to it |
| [Ship Almighty in a modpack](modpacks.md) | Server side only, the optional client part, the GM host apart |
| [Update Almighty](updating.md) | The mod, the GM host, the plugin and players' clients |
| [Uninstall Almighty](uninstalling.md) | Undo first, stop the host, remove the jar, what stays behind |
