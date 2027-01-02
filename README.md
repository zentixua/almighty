<!-- markdownlint-disable MD033 -- the banner, badges, links and screenshot row are HTML -->
<p align="center"><img src="publish/brand/banner/readme-banner-1280x320.png"
  alt="Almighty: a pixel-art cloud with a halo, holding a floating island on strings"></p>

<h1 align="center">Almighty</h1>

<p align="center"><b>An AI game master for your Minecraft server.</b><br>
Minecraft 1.21.1 (NeoForge), 26.1.2, 26.3 and 26.4.1 (NeoForge and Fabric; NeoForge for 26.4.1 is itself a beta). Server-side.</p>

<p align="center">
<a href="https://github.com/zentixua/almighty/releases"><img alt="Latest release"
  src="https://img.shields.io/github/v/release/zentixua/almighty?include_prereleases"></a>
<a href="LICENSE"><img alt="License: GPL-3.0-only" src="https://img.shields.io/github/license/zentixua/almighty"></a>
<a href="https://github.com/zentixua/almighty/actions/workflows/build.yml"><img alt="Build"
  src="https://github.com/zentixua/almighty/actions/workflows/build.yml/badge.svg"></a>
</p>

<p align="center">
<a href="https://github.com/zentixua/almighty/releases">Download</a> ·
<a href="docs/README.md">Documentation</a> ·
<a href="docs/start/quick-start.md">Quick start</a> · <a href="docs/players/README.md">For players</a> ·
<a href="docs/connect/README.md">Connect your agent</a> ·
<a href="docs/releases/">Release notes</a> ·
<a href="README.ru.md">Русский</a>
</p>

Almighty gives your Minecraft server an AI game master that sees the world, talks to players, builds, runs events and
plays with its own bots. It is for owners who want a game master their players can talk to, run by the GM host or by
an agent app they already use, such as Claude Code or Codex. You decide how much of its power it uses, for whom and
where, and every block it changes is recorded and can be put back.

<table>
<tr>
<td width="33%"><img src="docs/images/views-eye.png"
  alt="A first-person picture from a bot standing above an airfield with an airliner"></td>
<td width="33%"><img src="docs/images/views-map.png" alt="A top-down map of the same airfield with a chunk grid"></td>
<td width="33%"><img src="docs/images/views-look.png" alt="A side view of the airliner and the hangar behind it"></td>
</tr>
<tr>
<td>What a bot sees</td>
<td>A map of the area</td>
<td>A side view of a box</td>
</tr>
</table>

## Features

- **[Game master mode](docs/features/game-master.md):** players talk with `/gm` or its name; it answers in chat.
- **[A mind for each player](docs/features/games.md):** with the GM host, each player and game is answered apart.
- **[Permissions](docs/admin/permissions.md):** one rights table, presets, roles, zones, quotas, claims, LuckPerms.
- **[Building with undo](docs/features/building.md):** millions of blocks, all journaled.
- **[Maps and views](docs/features/views.md):** maps, side views and a bot's eyes of any place.
- **[Bot players](docs/features/bots.md):** marked `[bot]`; they walk, mine, build, ride and fly.
- **[Scripts and rules](docs/features/scripts-and-rules.md):** Groovy on any game or mod event, off when over budget.
- **[Any modpack](docs/develop/mod-authors.md):** it reads the server's mods, blocks, items, recipes and notes.
- **[Client programs](docs/features/client-programs.md):** windows, panels and lag hunts in the game of players with the
  client part.
- **[Voice](docs/features/voice.md):** players with the client part talk instead of typing.
- **[Other mods](docs/features/compatibility.md):** LuckPerms, claim mods, Immersive Aircraft, Sable.

## Quick start

1. Put the jar for your Minecraft version and loader ([requirements](#requirements)) into `mods/` and start the server.
2. Tell your agent app, on the same machine: "connect to my Minecraft server at <http://127.0.0.1:25650/mcp>".
3. The app opens a sign-in page with a code; type `/almighty approve <code>` in the game as a verified level-4
   operator. On a new server this makes you its owner and the app your own.

Then ask it "show me a map of spawn". Walkthrough: [Quick start](docs/start/quick-start.md).

## Requirements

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

Players join with an unmodified client; the same jar on a client adds [voice](docs/players/voice.md) and
[client programs](docs/features/client-programs.md). The game
master's minds need the [GM host](docs/install/gm-host.md)
(Node.js <!-- generated:host-node -->22.12<!-- /generated --> or newer, Claude API credits or a Claude
subscription); any other agent is an [MCP app](docs/connect/README.md) on a computer you control.

## Documentation

| I want to… | Read |
|---|---|
| Play on a server that has Almighty | [For players](docs/players/README.md) |
| Install it and connect my first agent | [Quick start](docs/start/quick-start.md) |
| Connect a particular app | [Connect your agent](docs/connect/README.md) |
| Decide who may make the agent do what | [Permissions and policy](docs/admin/permissions.md) |
| Know what can go wrong and what protects the server | [Safety and security](docs/admin/safety.md) |
| Look up a command or a setting | [Commands](docs/reference/commands.md) · [Configuration](docs/reference/configuration.md) |
| Everything else | [The documentation](docs/README.md) |

## About the AI

- **The mod contains no AI model and calls no AI service.** The GM host's minds run under your own Anthropic
  account, and any other agent is an app you run under your own account with its maker (Anthropic, OpenAI, or a
  model on your own computer); its usage and terms are yours.
- **What the agent reads goes to its model provider.** The agent can read the world, player names, UUIDs, positions and
  inventories, public chat, commands players type, and `/gm` messages; private messages between players do not reach it,
  unless a [program on a player's client](docs/features/client-programs.md) reads them there. The server tells each
  player on their first join that an AI game master reads the public chat and what it answers
  ([Privacy](docs/admin/privacy.md)).
- **Bots are marked** `[bot]` unless you lift the `almighty.bots.disguise` right (yours alone by default); then
  joining players are told, and a bot still has its own UUID and gives a name up when the player who owns it joins.
- **Almighty itself contacts nothing on the internet** but an app's public sign-in description, a Mojang skin lookup
  for a bot with a player's skin and, with voice on, ElevenLabs (a one-time token on your key; players' clients
  stream speech there). No telemetry ([privacy](docs/admin/privacy.md)).

## Help

[Getting help](SUPPORT.md) · [Troubleshooting](docs/help/troubleshooting.md) · [FAQ](docs/help/faq.md) ·
[Report a bug](https://github.com/zentixua/almighty/issues/new?template=bug.yml) · [Security](SECURITY.md)

## Contributing

Building, tests, pull requests, docs rules: [CONTRIBUTING.md](CONTRIBUTING.md) · [Code of conduct](CODE_OF_CONDUCT.md)

## Author

I'm the author and designer of Almighty. The concept (an AI with absolute power over the game, and an owner who decides
how much of it is used), the principles it is built on, the way permissions work and the direction of the architecture
are mine. I play it with friends on my own server and decide what goes into each version. The mod is developed with the
use of AI: the code and texts are written with Claude Code under my direction.

ZentixUA

## License

[GPL-3.0-only](LICENSE). Bundled: Groovy 4 (Apache-2.0); in the Fabric jars, NightConfig (LGPL-3.0).
Bots find their way with the walking core of [Baritone](https://github.com/cabaletta/baritone) by leijurv, Brady and
contributors (LGPL-3.0, changed: [NOTICE](NOTICE.md)).
