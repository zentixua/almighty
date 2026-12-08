# Getting started

English · [Русский](../ru/guide/getting-started.md)

From a jar to an AI game master on your server, in four steps. You need a Minecraft server you can restart, an AI
agent app on a computer you control and, for the game master to answer players on its own, Node.js and Claude
credentials for the GM host.

## 1. Install the mod

Download the jar for your server from the [releases](https://github.com/zentixua/almighty/releases):

| Minecraft | Loader | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 or newer | 25 | `almighty-<version>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.155.3 or newer | 25 | `almighty-<version>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 or newer | 25 | `almighty-<version>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api) 0.167.0 or newer | 25 | `almighty-<version>+26.3-fabric.jar` |

Put it into the server's `mods/` folder and start the server. Players install nothing. When the server is ready, the
console says:

```text
Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp" (all ways: /almighty connect)
```

The first start writes `config/almighty-common.toml` ([settings](configuration.md)) and
`config/almighty/policy.toml` ([permissions](permissions.md)). A fresh install is a friends' server: every verified
player may talk to the game master, and on its own it acts as an ordinary member would.

The bridge starts only on a dedicated server. To try Almighty in a single-player or LAN world, set
`bridge.integrated = true` in `config/almighty-common.toml` of that game instance and reopen the world.

## 2. Tell your agent to connect

Say it in your agent app, in your own words:

```text
Connect to my Minecraft server (Almighty) at http://127.0.0.1:25650/mcp
```

The agent adds the server to its own settings (most apps ask you to allow that once). Some apps need a new session
before the new server's tools appear. If your app cannot change its own settings, [its page](../connect/README.md) has
the one line or the link to use instead; `/almighty connect` in the server console shows them too.

The address above works when the agent runs on the same machine as the server. For a server on a VPS or a hosting
panel, see [Hosting](../admin/hosting.md).

## 3. Approve the sign-in with its code

The first time the agent calls the server, your app opens a sign-in page in the browser. It shows a four-digit code,
the app's name and the command to type. Join the server as a level-4 operator and type it in chat:

```text
/almighty approve 4821
```

The page returns to your app, and the agent is connected. Nobody copies a token or edits a file, and only someone who
sees the page and can type on the server can approve it.

On a new server, one whose `policy.toml` lists no owner and no app of the owner's yet, this one command sets everything
up: you become the server's owner (your UUID is written to `owners`), and the app becomes your own, with your rights as
the most it may do (`[agents.<name>] ceiling = "owner"` in `policy.toml`). Players' `/gm` messages and chat lines
addressed to the game master then go to it while it runs, unless the agent named in `feed.default_agent` (`gm` by
default, the agent the GM host runs as) is running too. The server's reply says so. If the app was not yours, end it
with `/almighty agent remove <name>`.

To become the owner in game you must be verified ([verified players](permissions.md#verified-players)). On an
offline-mode server with the default `identity` nobody is, so type the same command in the server console instead.
The app still becomes the owner's own; then make yourself the owner with `/almighty owner add <your player name>`
(you must have joined the server once), and behind Velocity set `identity = "proxy"` so your requests in game count
as an owner's. Once the server has an owner, only the console and owners who are also level-4 operators approve
sign-ins.

Later approvals give an app less unless you say otherwise:

| You type | The app gets |
|---|---|
| `/almighty approve <code>` | On a new server: your rights, as above. After that: a name made from the app's own name, with admin as the most it may do: no script code of its own (only scripts you approved), and commands only up to operator level 3 |
| `/almighty approve <code> <name>` | The same, under the name you chose |
| `/almighty approve <code> <name> owner` | Your rights as the most it may do: `[agents.<name>] ceiling = "owner"` is added to `policy.toml`. Use it for a second app of your own |
| `/almighty approve <code> <name> owner <player>` | Console only: the same, and that player (who must have joined once) becomes an owner |

What an agent does unasked is limited further by the preset: on a friends' server it acts as a member, so it can
look, talk, build and drive bots, but runs commands only as an ordinary player could. A request you send in game with
`/gm <text>` carries your own rights, and as an owner you can change the policy by asking the game master. To give
your own app your rights for everything it does, see [Your own app](permissions.md#your-own-app).
`/almighty whoami` shows your UUID, whether it is verified, and your role.

Each app you approve becomes its own agent: `/almighty agents` lists them with their last call, and
`/almighty agent remove <name>` ends one.

Operators are admins to Almighty, not owners: owners are listed by UUID in `policy.toml`, because a name alone can be
taken by anyone on an offline-mode server. To add another owner later, type `/almighty owner add <player>` in the
console or in game as an owner.

## 4. Start the game master

The GM host runs the game master's minds: one Claude Code session for each player who talks to it, and one for each
game. Run it on the server machine or one that reaches the bridge, as the user that may read the server's
`config/almighty/token` (the `gm` agent's token, written at first start). It needs [Node.js](https://nodejs.org) 22.12
or newer and Claude credentials: an API key, or your Claude subscription ([who
pays](many-players.md#who-pays-api-credits-or-a-subscription)).

```sh
git clone https://github.com/zentixua/almighty && cd almighty/mcp/gm/host
npm ci && npm run build
cp host.example.toml host.toml                     # set token_file to the server's config/almighty/token
export ANTHROPIC_API_KEY=…                          # or CLAUDE_CODE_OAUTH_TOKEN=… from `claude setup-token`, or `claude login`
node dist/src/main.js --config host.toml --check   # checks the bridge and credentials; no model call
node dist/src/main.js --config host.toml
```

`/almighty minds` in the console then says the host is connected. A player's first `/gm` line opens their companion
mind. To keep the host running, set a budget (`budget_usd_per_hour`) and size the machine, see
[Many players at once](many-players.md).

## What next

- Ask the agent to look around: "show me a map of spawn", "who is online", "what mods does this server have".
- Players talk to the game master with `/gm <text>` or by its name in chat. How their lines reach minds, and how they
  stop or leave a game: [Game master mode](game-master.md).
- Teach it your server: "remember that the arena is at 5000 70 5000" goes into a file under `world/` that every mind
  and agent on this server reads next time.
- Install the [Almighty plugin](../../plugin/almighty/README.md) for the game master skills in your app (optional).
- Set who may do what before you open the server to people you do not know: [Permissions](permissions.md),
  [Safety](security.md).

## Updating

Stop the server, replace the jar in `mods/` with the new one for the same Minecraft version and loader, and start
it. Your settings, policy, agents and world data stay. Read the release notes on the
[releases page](https://github.com/zentixua/almighty/releases) first.

## Optional mods

Almighty depends on no other mod. Its support for these loads only when they are installed:

| Mod | What it adds | Builds |
|---|---|---|
| [LuckPerms](https://luckperms.net/) | Grants the `almighty.*` permission nodes to players and groups ([permissions](permissions.md#luckperms)) | Every version and loader (on Fabric through fabric-permissions-api, which LuckPerms provides) |
| [Open Parties and Claims](https://modrinth.com/mod/open-parties-and-claims) | Below the owner, the game master never builds in a claim the requesting player may not build in | Every version and loader |
| [FTB Chunks](https://www.curseforge.com/minecraft/mc-mods/ftb-chunks-forge) | The same, for FTB Chunks claims | 1.21.1 and 26.1.2 |
| [Immersive Aircraft](https://modrinth.com/mod/immersive-aircraft) | Bots fly its aircraft with the controls a player uses | 1.21.1 and 26.1.2 |
| Sable (the physics library behind Create Aeronautics) | The agent reads ships: position, rotation, velocity, bounds; building on a ship's plot is refused | 1.21.1 |

Something did not work: [Troubleshooting](../help/troubleshooting.md).
