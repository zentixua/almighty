# Quick start

English · [Русский](../ru/start/quick-start.md)

Put Almighty on your server, connect the agent app you already use and ask it the first questions. For the server
owner; it takes about 15 minutes.

## What you need

- A Minecraft server you can restart, on a version and loader Almighty supports
  ([requirements](../install/README.md#requirements)), with `online-mode=true`.
- An agent app that speaks MCP, such as Claude Code or Codex, on the same machine as the server
  ([Connect an agent](../connect/README.md) lists them all).
- A Minecraft account you play with on that server.

## 1. Install the mod

Download the jar for your server's Minecraft version and loader from the
[releases](https://github.com/zentixua/almighty/releases), put it into the server's `mods/` folder and start the
server. Players install nothing. When the server is ready, the console says:

```text
Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp" (all ways: /almighty connect)
```

Fabric API, hosting panels and the files the first start writes: [Install on a dedicated server](../install/server.md).

## 2. Make yourself an operator

In the server console, make your player an operator, then join the server:

```text
op <your player name>
```

Almighty's sign-in command needs operator level 4, which `op` gives with the default `op-permission-level` in
`server.properties`.

## 3. Tell your agent to connect

Say it in your agent app, in your own words:

```text
Connect to my Minecraft server (Almighty) at http://127.0.0.1:25650/mcp
```

The agent adds the server to its own settings; most apps ask you to allow that once. Some apps show the new server's
tools only in a new session. If your app cannot change its own settings, [its page](../connect/README.md) has the one
line to use instead.

## 4. Approve the sign-in

The first time the agent calls the server, your app opens a sign-in page in the browser. It shows a four-digit code,
the app's name and the command to type. In game, type it in chat:

```text
/almighty approve 4821
```

The page returns to your app, and the agent is connected. On a new server this one command sets everything up: you
become the server's owner (your UUID goes into `owners` in `config/almighty/policy.toml`), and the app becomes your
own, with your rights as the most it may do. The server's reply says so: "\<you> is now an owner of this server
(policy.toml). Approved: it connects as agent \<name>. As this server's first app it has your rights, …".

> [!NOTE]
> On a server with `online-mode=false`, the server cannot verify anyone, so the command is refused in game. Type the
> same command in the server console instead, then make yourself the owner with `/almighty owner add <your player
> name>` in the console, once you have joined. An owner who is not verified still acts as a guest (the command says
> so): set `identity = "offline"` in `config/almighty/policy.toml` (or `"proxy"` behind Velocity's modern forwarding),
> then type `/almighty reload`. Details: [Verified players](../admin/permissions.md#verified-players).
> With the login mod MixAuth none of this is needed: leave `identity = "auto"` ([Login
> mods](../admin/permissions.md#login-mods)).

## 5. Ask the first questions

Ask your agent app, in your own words:

- "Show me a map of spawn."
- "Who is online, and where are they?"
- "What mods does this server have?"

The agent looks through the bridge and answers in the app. A map comes back as a picture.

## What you did

- You installed the mod, which runs the bridge: the HTTP endpoint agents connect to
  ([How it works](how-it-works.md)).
- You became the server's owner and approved your own app. Who may make an agent do what is decided by the server's
  rights table: [How permissions work](../admin/permissions.md). To approve another app or add an owner:
  [Permission tasks](../admin/permission-tasks.md).
- Your app is connected from the same machine. For a server on a VPS or a panel:
  [Hosting and remote access](../admin/hosting.md).

Next: [Your first session](first-session.md)
