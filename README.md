<!-- markdownlint-disable MD033 -- the banner, badges, links and screenshot row are HTML -->
<p align="center"><img src="publish/brand/banner/readme-banner-1280x320.png"
  alt="Almighty: a pixel-art cloud with a halo, holding a floating island on strings"></p>

<h1 align="center">Almighty</h1>

<p align="center"><b>An AI game master for your Minecraft server.</b><br>
Minecraft 1.21.1 (NeoForge), 26.1.2 and 26.3 (NeoForge and Fabric). Server-side.</p>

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
<a href="docs/guide/getting-started.md">Quick start</a> ·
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

- **[Game master mode](docs/guide/game-master.md):** players talk with `/gm` or its name; it answers in chat.
- **[A mind for each player](docs/guide/many-players.md):** with the GM host, each player and game is answered apart.
- **[Permissions](docs/guide/permissions.md):** one rights table, presets, roles, zones, quotas, claims, LuckPerms.
- **[Building with undo](docs/guide/security.md#undo-audit-and-the-red-button):** millions of blocks, all journaled.
- **[Maps and views](docs/reference/tools.md#view):** maps, side views and a bot's eyes of any place.
- **[Bot players](docs/reference/tools.md#bot):** marked `[bot]`; they walk, mine, build, ride and fly.
- **[Scripts and rules](docs/reference/tools.md#rule):** Groovy on any game or mod event, off when over budget.
- **[Any modpack](docs/develop/mod-authors.md):** it reads the server's mods, blocks, items, recipes and notes.
- **[Voice](docs/features/voice.md):** players with the client part talk instead of typing.
- **[Other mods](docs/guide/getting-started.md#optional-mods):** LuckPerms, claim mods, Immersive Aircraft, Sable.

## Quick start

1. Put the jar for your Minecraft version and loader ([requirements](#requirements)) into `mods/` and start the server.
2. Tell your agent app, on the same machine: "connect to my Minecraft server at <http://127.0.0.1:25650/mcp>".
3. The app opens a sign-in page with a code; type `/almighty approve <code>` in the game as a verified level-4
   operator. On a new server this makes you its owner and the app your own.

Then ask it "show me a map of spawn". Walkthrough: [Getting started](docs/guide/getting-started.md).

## Requirements

| Minecraft | Loader | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 or newer | 25 | `almighty-<version>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 or newer, Fabric API 0.155.3 or newer | 25 | `almighty-<version>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 or newer | 25 | `almighty-<version>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 or newer, Fabric API 0.167.0 or newer | 25 | `almighty-<version>+26.3-fabric.jar` |

Players join with an unmodified client; the same jar on a client adds [voice](docs/players/voice.md). The game
master's minds need the [GM host](docs/guide/many-players.md) (Node.js 22.12 or newer, Claude API credits or a Claude
subscription); any other agent is an [MCP app](docs/connect/README.md) on a computer you control.

## Documentation

| I want to… | Read |
|---|---|
| Know what players can do on a server that has Almighty | [Commands for every player](docs/reference/commands.md#for-every-player) |
| Install it and connect my first agent | [Getting started](docs/guide/getting-started.md) |
| Connect a particular app | [Connect your agent](docs/connect/README.md) |
| Decide who may make the agent do what | [Permissions and policy](docs/guide/permissions.md) |
| Know what can go wrong and what protects the server | [Safety and security](docs/guide/security.md) |
| Look up a command or a setting | [Commands](docs/reference/commands.md) · [Configuration](docs/guide/configuration.md) |
| Everything else | [The documentation](docs/README.md) |

## About the AI

- **The mod contains no AI model and calls no AI service.** The GM host's minds run under your own Anthropic
  account, and any other agent is an app you run under your own account with its maker (Anthropic, OpenAI, or a
  model on your own computer); its usage and terms are yours.
- **What the agent reads goes to its model provider.** The agent can read the world, player names, UUIDs, positions
  and inventories, public chat, commands players type, and `/gm` messages; private messages between players never
  reach it. The server tells each joining player that an AI game master reads the public chat and acts on messages
  addressed to it.
- **Bots are marked** `[bot]` unless you lift the `almighty.bots.disguise` right (yours alone by default); then
  joining players are told, and a bot still has its own UUID and gives a name up when the player who owns it joins.
- **Almighty itself contacts nothing on the internet**, except an app's public sign-in description during sign-in
  and a skin lookup through Mojang when the agent asks for a bot with a player's skin; with voice on, players' clients
  stream speech to ElevenLabs on your key. No telemetry ([details](docs/guide/security.md#what-the-ai-is)).

## Help

[Getting help](SUPPORT.md) · [Troubleshooting](docs/help/troubleshooting.md) · [FAQ](docs/help/faq.md) ·
[Report a bug](https://github.com/zentixua/almighty/issues/new?template=bug.yml) · [Security](SECURITY.md)

## Contributing

Building, tests, pull requests, docs rules: [CONTRIBUTING.md](CONTRIBUTING.md) · [Code of conduct](CODE_OF_CONDUCT.md)

## License

Made by ZentixUA. [GPL-3.0-only](LICENSE). Bundled: Groovy 4 (Apache-2.0); in the Fabric jars, NightConfig (LGPL-3.0).
