# Getting started

English · [Русский](../ru/guide/getting-started.md)

From a jar to an AI game master on your server, in four steps. You need a Minecraft server you can restart, an AI
agent app on a computer you control and, for the game master to answer players on its own, Node.js and Claude
credentials for the GM host.

## 1. Install the mod

Download the jar for your server's Minecraft version and loader ([requirements](../install/README.md#requirements)),
put it into the server's `mods/` folder and start the server. Players install nothing. When the server is ready, the
console says:

```text
Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp" (all ways: /almighty connect)
```

Fabric API, hosting panels and the files the first start writes: [Install on a dedicated server](../install/server.md).
To try it in a single-player or LAN world: [Single-player and LAN](../install/single-player.md).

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

To become the owner in game you must be verified ([verified players](../admin/permissions.md#verified-players)). On an
offline-mode server with the default `identity` nobody is, so type the same command in the server console instead.
The app still becomes the owner's own; then make yourself the owner with `/almighty owner add <your player name>`
(you must have joined the server once), and behind Velocity set `identity = "proxy"` so your requests in game count
as an owner's. Once the server has an owner, only the console and owners who are also level-4 operators approve
sign-ins.

What an agent does unasked is limited further by the preset: on a friends' server it acts as a member, so it can
look, talk, build and drive bots, but runs commands only as an ordinary player could. A request you send in game with
`/gm <text>` carries your own rights, and as an owner you can change the policy by asking the game master. To give
your own app your rights for everything it does, see [Your own app](../admin/permissions.md#your-own-app).
`/almighty whoami` shows your UUID, whether it is verified, and your role.

To approve another app with other rights, or to add an owner: [Permission tasks](../admin/permission-tasks.md).

## 4. Start the game master

The GM host runs the game master's minds: one Claude Code session for each player who talks to it, and one for each
game. Install it on the server machine or one that reaches the bridge: [Install the GM host](../install/gm-host.md).
Without it, players' messages to the game master go to your own app while it runs.

## What next

- Ask the agent to look around: "show me a map of spawn", "who is online", "what mods does this server have".
- Players talk to the game master with `/gm <text>` or by its name in chat. How their lines reach minds, and how they
  stop or leave a game: [Game master mode](game-master.md).
- Teach it your server: "remember that the arena is at 5000 70 5000" goes into a file under `world/` that every mind
  and agent on this server reads next time.
- Install the [Almighty plugin](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md) for the game
  master skills in your app (optional).
- Set who may do what before you open the server to people you do not know: [Permissions](../admin/permissions.md),
  [Safety](../admin/safety.md).

## Optional mods

Almighty depends on no other mod. Its support for these loads only when they are installed:

| Mod | What it adds | Builds |
|---|---|---|
| [LuckPerms](https://luckperms.net/) | Grants the `almighty.*` permission nodes to players and groups ([permissions](../admin/luckperms.md)) | Every version and loader (on Fabric through fabric-permissions-api, which LuckPerms provides) |
| [Open Parties and Claims](https://modrinth.com/mod/open-parties-and-claims) | Below the owner, the game master never builds in a claim the requesting player may not build in | Every version and loader |
| [FTB Chunks](https://www.curseforge.com/minecraft/mc-mods/ftb-chunks-forge) | The same, for FTB Chunks claims | 1.21.1 and 26.1.2 |
| [Immersive Aircraft](https://modrinth.com/mod/immersive-aircraft) | Bots fly its aircraft with the controls a player uses | 1.21.1 and 26.1.2 |
| Sable (the physics library behind Create Aeronautics) | The agent reads ships: position, rotation, velocity, bounds; building on a ship's plot is refused | 1.21.1 |

Something did not work: [Troubleshooting](../help/troubleshooting.md).
