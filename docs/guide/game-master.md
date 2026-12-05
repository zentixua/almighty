# Game master mode

English · [Русский](game-master.ru.md)

Connected, the agent answers you. To have it answer players as they write, it needs to keep running and watch the
server's event feed. Each app has its own way to keep a session running; the server side is the same for all: the
`events` tool waits up to 25 seconds for new events and returns them.

## How players reach the game master

- **`/gm <text>`** is a private message to the game master. The player sees it echoed as "You → Almighty: <text>" (in their game language); other
  players and operators do not see it, and the agent can answer that player alone. With several agents, `/gm @<agent> <text>` picks one.
- **Its name in public chat** addresses it too, even with stretched letters or, for names in `typo_names`, one typo:
  "almighty" and "алмайти" by default, or the `names` and `display_name` of its `[agents.<name>]` table in
  `policy.toml`. With several game masters, each has its own names: "Chaos, …" goes to the one called Chaos, and they
  all share one memory of the players.
- **A conversation** stays open for 3 minutes after a player addressed the game master or got an answer: their lines
  reach it without the name.
- **A player alone on the server** reaches it with any chat line.

Messages go to the agent named in `feed.default_agent` (`gm` by default) while it runs; otherwise to your own app
(approved with `owner`) while that runs. No setting is needed for a freshly signed-in app of yours to hear players.
Each joining player is told that an AI game master reads the public chat and acts on messages addressed to it
(`[safety] privacy_notice`).

An agent hears only players trusted with what it can do unasked: on a private server only owners, on a friends'
server verified players, on a public server everyone ([Who an agent hears](permissions.md#who-an-agent-hears)).

The server, not the agent, decides what is addressed. Each player may address the game master 120 times an hour
(`feed.gm_messages`; the server's owners have no limit); more get "Too many messages to the game master; try again later." from the server. If the agent
has not read a `/gm` message or a line with its name within 30 seconds (`feed.away_seconds`), or made no call for a
minute, the server tells the player the game master is away; the message is kept. If that agent stays away for over a
minute and players are now routed to another app (for example your own app while `gm` is stopped), that app gets the
kept messages, for up to 10 minutes, unless a message named its agent with `/gm @<agent>` or the player may not
reach the new app. While you pause it
(`/almighty pause`), the server answers "The game master is paused by the server owner; your message is kept." These
lines follow the player's game language: Russian for `ru_ru`, English otherwise.

Each addressed message carries a ticket. When the agent acts on it (every tool takes it as `for`), the call runs with that player's rights
([Permissions](permissions.md)), and anything that affects others waits for the player's confirmation. Every tool
also takes a short `summary` in the agent's own words, which players see in quotes beside the server's own account of
what runs in a confirmation; a receipt shows the summary alone, with what ran on hover.

## Its role

Who the game master is on your server comes from its role: the Companion by default. Five templates ship with the mod
(Companion, Chaos, Helper, Story, Host); the game master reads them in the note `almighty:roles`. Tell it which one you
want ("be Chaos", or your own words), and it writes the text as `roles/<agent>.md` in `config/almighty/` for you; you
can edit that file yourself too, and `file {action: "undo"}` walks a change back. A new conversation starts with the
new role.

## Keep the agent running

The prompt to start with, in any app:

```
You are the game master of my Minecraft server (Almighty). Read file {action: "read", path: "notes/almighty/game_master.md"} first.
Then loop: wait for events with events {after, wait: 25}; answer players who write to you (gm events, or chat
that names you) with say {to}; keep next as the next after. Keep going until I stop you.
```

| App | How to keep it running |
|---|---|
| Claude Code | Run that prompt in a session; `/loop` repeats a prompt on its own. For players to wake the session the moment they write, use the optional chat channel in [`mcp/gm`](../../mcp/gm/README.md) (a Claude Code plugin). |
| Codex, ChatGPT desktop app (Codex mode) | Run the prompt in a session, or `codex exec "<prompt>"` from a script or service for an unattended game master. |
| Others | Run the prompt; most apps keep a long-running task while it calls tools. |

One session answers one message at a time. For many players talking at once, run the GM runner instead:
[Many players at once](many-players.md).

## Memory

Everything the game master keeps between sessions is a file in the world (`file {action: "write", path, text}`,
under `<world>/almighty/files/`): memory about players in `memory/<player>/`, games in `games/<name>/`, saved games and
procedures in `skills/<name>.md`, facts about places in `world/`. Any later session or another app reads them; every
version is kept and can be undone, and the server records who wrote each file. A file with `readers` is private: only
those names read it, another game master included. A player may read and erase what is kept about them. Its own style
and your preferences belong in the app's memory (Claude Code: `CLAUDE.md`; Codex: `AGENTS.md`).
