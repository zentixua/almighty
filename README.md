<!-- markdownlint-disable MD033 -- the banner, links and screenshot row are HTML -->
<p align="center"><img src="publish/brand/banner/readme-banner-1280x320.png"
  alt="Almighty: a pixel-art cloud with a halo, holding a floating island on strings"></p>

<h1 align="center">Almighty</h1>

<p align="center"><b>An AI game master for your Minecraft server.</b></p>

<p align="center">
<a href="https://github.com/zentixua/almighty/releases">Download</a> ·
<a href="docs/README.md">Guide</a> ·
<a href="docs/connect/README.md">Connect your agent</a> ·
<a href="https://github.com/zentixua/almighty/issues">Issues</a> ·
<a href="README.ru.md">Русский</a>
</p>

Almighty is a server-side mod that gives your Minecraft server an AI game master. The game master sees the world, talks
to players, builds with undo, runs events and plays with its own bot players. It runs as minds: Claude Code sessions
that the GM host, a small program beside the server, starts as players talk to it. Any agent you already use, such as
Claude Code, Codex or the ChatGPT desktop app, can connect and act too. You decide how much of that power it uses, for
whom and where; every block it changes is recorded and can be put back.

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

**Three layers of power.**

- **A player's body.** Bots are server players that act only through the packets a real client sends: they walk,
  mine, build, open chests, chat, ride horses and boats and fly Immersive Aircraft planes. The tab list and chat
  mark them `[bot]`.
- **An operator's hands.** Commands and functions, builds of up to millions of blocks placed a few milliseconds per
  tick, messages and titles, streams of chat, joins, deaths and advancements, maps and views of any place.
- **The engine itself.** Groovy scripts and rules that react to any event of the game or of another mod in the same
  tick. A rule that runs over its time budget or keeps failing turns itself off.

**It learns any modpack.** The agent reads the running server's mods, blocks, items, recipes, commands and events,
plus notes that mods, datapacks and you leave for it.

**Many players, a mind for each.** With the [GM host](docs/guide/many-players.md) running, each player who talks to
the game master gets a companion mind of their own, a separate Claude Code session, so players are answered in
parallel. A shared game has one mind that owns it; players who join it speak to that mind while it runs. A player
types `/gm stop` to stop everything running for them, and `/gm who` to see who hears their lines. Everything a mind
remembers is a versioned file in the world, so a new session picks up where the last one left off.

**The owner stays in charge.**

- **One permission system.** `config/almighty/policy.toml` sets who the owners are, how much each agent may do, and
  what it does unasked. Presets for a private, friends' or public server; roles from guest to owner; zones, hourly
  quotas and land claims; LuckPerms nodes. Roles are given only below one's own.
- **Requests are not orders.** A player's request runs with that player's rights: within them it runs at once,
  beyond them it is refused or goes to you. Only the kinds you list wait for the requester's own confirmation in chat.
- **Recorded and reversible.** Every block the agent writes is journaled on disk, so a change can be undone even
  after a crash. Every call with an effect is in the audit log. `/almighty pause <agent>` stops that agent's builds,
  bots and rules until you resume it.
- **Safe defaults.** The bridge listens only on the server machine, every app signs in with a code you type on the
  server, and commands that crash or freeze servers are refused for every agent.

## Install

1. Put the jar for your Minecraft version and loader ([requirements](#requirements)) into the server's `mods/`
   folder and start the server. The console says:
   `Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp"`.
2. Tell your agent exactly that, on the same machine as the server. It adds the server to its own settings.
3. The agent opens a sign-in page with a four-digit code. Join the server as a verified level-4 operator and type
   the command the page shows, `/almighty approve <code>`. On a new server this one command makes you its owner and
   the app your own: it gets your rights, and players' `/gm` reaches it. You can type the same command in the
   console instead; then make yourself the owner with `/almighty owner add <your player name>`.

Then ask it something: "show me a map of spawn", "who is online", "what mods does this server have". The full
walkthrough, other machines and other apps: [Getting started](docs/guide/getting-started.md).

To have the game master answer players on its own, start the GM host beside the server (`mcp/gm/host` in this
repository): [Getting started, step 4](docs/guide/getting-started.md#4-start-the-game-master).

## Voice (optional client)

Players can talk to the game master instead of typing `/gm`. It needs the same Almighty jar on the player's client
as well; everyone else keeps joining with an unmodified client, and a client with the jar still joins servers
without it. Every node's jar has the client part.

**Owner.** Voice uses ElevenLabs' newest realtime speech-to-text model (`[voice] model = "auto"`, today Scribe v3 Live;
set an id there to pin one) with your API key, which stays on the server: type `/almighty voice key elevenlabs <key>` in
the server console (or put `elevenlabs <key>` in `config/almighty/voice.key`, readable only by the server's user), and
`/almighty voice key clear` to remove it. For each message the server gives the player's client a single-use token (15
minutes, one session) and the client streams the speech to ElevenLabs with it. ElevenLabs bills the key's account by
audio time, about $0.22 per hour of speech. Limits in `config/almighty-common.toml`, `[voice]`:
`player_minutes_per_hour` (60) and `server_minutes_per_day` (600); each message is at most `utterance_seconds` (60) and
counts at least 15 seconds. `/almighty voice` shows whether voice is on and the minutes used. Who may speak: the
permission `almighty.voice` (default: member, as `/gm` on a friends server).

**Players.** Put the jar for your Minecraft version and loader into your client's `mods/` folder, then hold V
("Talk to Almighty" in Controls, where you can change it; the game reminds you once). Hold the key and speak, then
release it to send; or tap it once, speak, and tap again to send. Your words appear above the hotbar as you talk and
you keep playing. Esc cancels. The text goes to the game master exactly as `/gm <text>` would.
Settings (`config/almighty-client.toml`, or the mod list on NeoForge): microphone, language (auto).
On macOS the launcher needs microphone access (System Settings, Privacy and Security, Microphone).

## Requirements

Almighty runs on the server. Players join with an unmodified client of the server's Minecraft version; the same jar
on a client adds [voice](#voice-optional-client).

| Minecraft | Loader | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 or newer | 25 | `almighty-<version>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 or newer, Fabric API 0.155.3 or newer | 25 | `almighty-<version>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 or newer | 25 | `almighty-<version>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 or newer, Fabric API 0.167.0 or newer | 25 | `almighty-<version>+26.3-fabric.jar` |

No other mods are needed on NeoForge; on Fabric, only Fabric API (table above). When installed, Almighty works with
LuckPerms, Open Parties and Claims, FTB Chunks, Immersive Aircraft and Sable
([compatibility](docs/guide/getting-started.md#optional-mods)).

The game master's minds need the [GM host](docs/guide/many-players.md) on the server machine or one that reaches it
(Node.js 22.12 or newer, Claude API credits or a Claude subscription). Any other agent is an MCP app on a computer you
control: Claude Code, Codex (also inside the ChatGPT desktop app), Cursor, VS Code, opencode, Gemini CLI,
Antigravity, a local model app, or your own script. [One page per app](docs/connect/README.md).

**How many players.** A measured figure, not a promise: with the [GM host](docs/guide/many-players.md) (its
prototype: one Claude Code session per person, Opus 5.5 at low effort), 10 players talking for 20 minutes lost no
line, every reply reached the right player and none leaked to another, and chat replies came at p50 1.8–2.0 s (three
runs of 170 lines each). The same checks run against the shipped host with [tools/live](tools/live/README.md).

## About the AI

- **The mod contains no AI model and calls no AI service.** The GM host's minds run under your own Anthropic
  account, and any other agent is an app you run under your own account with its maker (Anthropic, OpenAI, or a
  model on your own computer); its usage and terms are yours.
- **What the agent reads goes to its model provider.** The agent can read the world, player names, UUIDs, positions
  and inventories, public chat, commands players type, and `/gm` messages; private messages between players never
  reach it. The server tells each joining player that an AI game master reads the public chat and acts on
  messages addressed to it.
- **Bots are marked** `[bot]` unless you lift the `almighty.bots.disguise` right (yours alone by default); then
  joining players are told, and a bot still has its own UUID and gives a name up when the player who owns it joins.
- **Almighty itself contacts nothing on the internet**, except an app's public sign-in description during sign-in
  and a skin lookup through Mojang when the agent asks for a bot with a player's skin. It sends no telemetry.

## Documentation

| I want to… | Read |
|---|---|
| Install it and connect my first agent | [Getting started](docs/guide/getting-started.md) |
| Connect a particular app | [Connect your agent](docs/connect/README.md) |
| Have the game master answer players as they write | [Game master mode](docs/guide/game-master.md) |
| Answer many players at once (the GM host) | [Many players at once](docs/guide/many-players.md) |
| Decide who may make the agent do what | [Permissions and policy](docs/guide/permissions.md) |
| Know what can go wrong and what protects the server | [Safety and security](docs/guide/security.md) |
| Run the server on a VPS, a panel or behind HTTPS | [Hosting and remote access](docs/admin/hosting.md) |
| Look up a command or a setting | [Commands](docs/reference/commands.md) · [Configuration](docs/guide/configuration.md) |
| See every tool the agent gets | [Tools](docs/reference/tools.md) |
| Fix a problem | [Troubleshooting](docs/help/troubleshooting.md) · [FAQ](docs/help/faq.md) |
| Teach agents about my mod or datapack | [For mod and datapack authors](docs/develop/mod-authors.md) |

## FAQ

**Do players need to install anything?** No. Almighty adds no blocks, items or entities, and vanilla clients join as
usual; its one packet channel
(`almighty:ui`) serves only the optional client part for voice.

**Single-player or LAN?** The bridge starts on dedicated servers. For a single-player or LAN world set
`bridge.integrated = true`; it then listens on the local machine only.

**Forge, Paper or Spigot?** No: NeoForge and Fabric only, for the versions above.

**Is it safe on a public server?** A fresh install starts as a friends' server; set `preset = "public"` and read
[Safety and security](docs/guide/security.md) first. A connected agent with owner rights is as powerful as shell
access to the server machine, so approve only apps you run yourself.

More: [FAQ](docs/help/faq.md).

## For developers

The bridge API, the command line and the source layout: [docs/developers.md](docs/developers.md). Building, tests
and pull requests: [CONTRIBUTING.md](CONTRIBUTING.md). Security problems: [SECURITY.md](SECURITY.md).

## License

Made by ZentixUA. [GPL-3.0-only](LICENSE). The jar bundles Groovy 4 (Apache License 2.0); the Fabric jars also bundle
NightConfig (LGPL-3.0).
