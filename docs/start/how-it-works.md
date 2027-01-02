# How it works

English · [Русский](../ru/start/how-it-works.md)

What the parts of Almighty are, how a player's line reaches an AI and comes back as an action, where the game master's
rights come from and how its changes are undone. For server owners who want the picture before the details.

## The parts

```mermaid
flowchart LR
    player[Player in game] -->|/gm, its name in chat| server[Minecraft server with the Almighty mod]
    server --- bridge[Bridge: HTTP and MCP on port 25650]
    bridge <-->|minds' calls| host[GM host: one Claude Code session per mind]
    bridge <-->|your app's calls| app[Your agent app]
    host --> provider[Model provider]
    app --> provider
```

- **The mod** runs inside your Minecraft server, as one jar. It contains no AI model and calls no AI service. It sees
  and changes the world, keeps the rights table, records every change and answers players itself when nobody else can.
- **The bridge** is an HTTP server the mod starts beside the game, on port 25650 of `127.0.0.1` by default. It speaks
  MCP at `/mcp`, so any agent app that speaks MCP can connect. Every call through it passes one gate: rights, the deny
  list, pause, the journal and the audit log.
- **Agents** are what connect to the bridge: the GM host and, if you want, your own agent app (Claude Code, Codex and
  others), signed in once with a code you approve in game. Each agent has a name and its own rights in `policy.toml`.
  Every agent gets the same [tools](../reference/tools.md) (English only): look, build, run commands, speak, bots,
  rules, files and more.
- **The GM host** is a separate program beside the server that runs the game master's **minds**. The mod starts it with
  the server and stops it with it. A mind is one Claude
  Code session with its own brief, model and budget. Each player who talks to the game master gets a companion mind of
  their own, and a mind can open another for a game, a judge or a quest character. On Linux, where a box can be built
  (the default `isolation = "box"`), each mind runs in a box that holds only its own workspace; the bridge is its only
  door into the world.
- **The model provider** runs the AI model behind the host or your app, under your own account. What the agent reads
  from the server goes there ([Safety and security](../admin/safety.md#what-the-ai-is)).

Each player is answered by a mind of their own, in parallel. While no host is connected, your own app can answer players
instead.

## From a line to an action

1. A player types `/gm build me a bridge`, or addresses the game master by its name in chat. The server, not the AI,
   decides what is addressed to it.
2. The line goes to exactly one mind (with the host) or to your app (without it), with a ticket that carries that
   player's identity.
3. The mind or app looks at the world and calls tools through the bridge, passing the ticket. Each call runs with the
   rights of the player who asked, never more than the agent itself may do.
4. The mod checks each call, runs what is allowed on the server's own thread, within its time budget per tick, and
   records what it changed.
5. The player gets the answer and a receipt with `[Undo]`.

## Four layers

Almighty is built in four layers, each above the one before:

1. **The core: six mechanisms.** The world (views, entities, commands, builds, bots, packs), streams (everything that
   happens and everything said), rules (reactions to events or times, and which mind a person's line goes to), minds,
   files (settings, memory, roles, saved games) and scopes (who owns running work). Every game or mode, from a
   nightly omen to a build battle, is composed by the game master from these. There is no special code for one mode.
2. **Boundaries: the rights table and undo.** Code on the server decides who may make the game master do what, and
   undoes what its own operations changed. No text gets around it.
3. **The base instruction.** One text every game master reads first: act within rights at once, do not nag or invent
   bans, never lie about real things (rights, what was done, what undo can restore).
4. **People's words.** Each game master's role (Companion by default, or Chaos, Helper, Story, Host, or your own), the
   house norms, memory and notes from mods. Words shape how it plays. They never grant rights.

## Rights come from the server

Every right comes from the server's rights table: `policy.toml`, the world's profile and, if you use it, LuckPerms.

- Each player has a role (guest, member, builder, admin or owner). A request carries the rights of the player who made
  it.
- Each agent has a ceiling, the most it may ever do, and a floor, what it does when nobody asked. Without a floor of its
  own, the preset (private, friends or public) decides it.
- Nothing anyone writes or says grants a right: not a player's message, not a role or the norms, not the game master's
  own words. Only the owner and admins change rights.
- A refusal says who can allow it. Some requests wait for an admin's or the owner's `[Allow]` in game.

Details: [How permissions work](../admin/permissions.md).

## Changes, undo and scopes

- **Every call with an effect opens a change** in the journal, kept on disk. Undo reverts exactly what the game
  master's own operations recorded: blocks its builds and block commands wrote, what it did to players (items, place,
  mode, effects, experience), creatures it summoned, settings and files it wrote, rules it made. What players changed
  since stays. What the journal does not record (an explosion's spread, a killed mob) is marked as not undoable, and
  below the owner the riskiest of these need the owner's yes.
- **Scopes** keep what belongs together: every rule, job, bot, area, forced chunk, button and mind a call makes joins
  the caller's scope, so a whole game is listed, paused, stopped or undone at once. Work done for a player sits in a
  scope that serves them, so their `/gm stop` stops exactly it.
- **The audit log** records every call with an effect and every refusal; `/almighty log` shows the latest.

Details: [Audit, undo and the stop button](../admin/audit-and-undo.md).

See also: [Quick start](quick-start.md) · [The GM host](../install/gm-host.md) ·
[Features](../features/README.md) · [Safety and security](../admin/safety.md) ·
[For players](../players/README.md)
