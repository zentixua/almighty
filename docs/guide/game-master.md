# Game master mode

English · [Русский](../ru/guide/game-master.md)

Connected, the agent answers you. To have the game master answer players as they write, run the **GM host** beside
the server ([step 4 of Getting started](getting-started.md#4-start-the-game-master)): it runs the game master as
minds, each a separate Claude Code session. Each player who talks to it gets a companion mind of their own; a game
everyone joins gets a mind that owns it. Without the host, any agent app you keep running can answer players
instead ([below](#without-the-host-keep-an-agent-running)).

## How players reach the game master

- **`/gm <text>`** is a private message to the game master. The player sees it echoed as "You → Almighty: \<text>" (in
  their game language); other players and operators do not see it, and the game master can answer that player alone.
  **`/gm`** alone opens a box for a long message (up to 2000 characters, line breaks kept): a game dialog on 26.x, the
  optional client's window on 1.21.1.
- **Its name in public chat** addresses it too, even with stretched letters or, for names in `typo_names`, one typo:
  "almighty" and "алмайти" by default, or the `names` and `display_name` of an `[agents.<name>]` table in
  `policy.toml`.
- **A conversation** stays open for 3 minutes after a player addressed the game master or got an answer: their lines
  reach it without the name.
- **A player alone on the server** reaches it with any chat line.

Messages go to the agent named in `feed.default_agent` (`gm` by default, the agent the GM host runs as) while it
runs; otherwise to your own app (approved with `owner`) while that runs. No setting is needed for a freshly
signed-in app of yours to hear players. Each joining player is told that an AI game master reads the public chat and
acts on messages addressed to it (`[safety] privacy_notice`).

An agent hears only players trusted with what it can do unasked: on a private server only owners, on a friends'
server verified players, on a public server everyone ([Who an agent hears](../admin/permissions.md#who-an-agent-hears)).

The server, not the agent, decides what is addressed. Each player may address the game master 120 times an hour
(`feed.gm_messages`; the server's owners have no limit); more get "Too many messages to the game master; try again
later." from the server. If the agent has not read a `/gm` message or a line with its name within 30 seconds
(`feed.away_seconds`), or made no call for a minute, the server tells the player the game master is away; the message is
kept. If that agent stays away for over a minute and players are now routed to another app (for example your own app
while the host is stopped), that app gets the kept messages, for up to 10 minutes, unless the player may not reach the
new app. While you pause it (`/almighty pause`), the server answers "The game master is paused by the server owner; your
message is kept." These lines follow the player's game language: Russian for `ru_ru`, English otherwise.

Each addressed message carries a ticket. When the game master acts on it (every tool takes `for`: a mind names the
person, another agent passes the ticket), the call runs with that player's rights
([Permissions](../admin/permissions.md)), and anything that affects others waits for the player's confirmation. Every
tool also takes a short `summary` in the agent's own words, which players see in quotes beside the server's own account
of what runs in a confirmation; a receipt shows the summary alone, with what ran on hover.

## Minds and where a line goes

With the host running, each line a player says to the game master goes to exactly one mind, chosen by rules:

- **The default route.** A line no game takes goes to the player's companion, the mind `companion-<name>`, opened on
  their first line. It is the owner's rule file `default-route` (lowest priority); write
  `config/almighty/rules/default-route.json` to change it, or `{"rules": []}` there to turn it off.
- **Games.** A mind opens another mind for a role that must think on its own (a judge, a quest NPC, the host of a
  raid) with its own brief, model and budget. While a game runs, a claiming rule sends the lines of the players who
  joined it to the game's mind; the highest priority wins.
- **Players stay in control.** `/gm who` lists the rules that take your lines, each but the owner's with
  `[Take back]`. `/gm leave <game>` ends your consent to that game and its hold on your lines; `/gm leave` alone ends
  your consent to every game. `/gm stop` stops everything the game master runs for you (rules, jobs, bots and minds
  opened for you), and the host interrupts the minds working for you; nothing of it acts again until you speak.
  `/gm undo` undoes your latest change and `/gm restore` lists what was done to you, with `[Restore]`.
- **Never silent.** When nothing can take a line (the default route is off, or the host is not connected), the server
  tells the player so.

A mind's rights are those of whoever opened it, never more than the person it serves may do. Everything it makes
(rules, jobs, bots, areas, buttons, other minds) joins its scope, so one `scope stop` or undo covers a whole game.
`/almighty minds` lists the minds with who opened them, their model and what they spent; `/almighty stop` stops
everything the game master runs. Many players, budgets and host size: [Many players at once](many-players.md).

## Its role

Who the game master is on your server comes from its role: the Companion by default. Five templates ship with the mod
(Companion, Chaos, Helper, Story, Host); the game master reads them in the note `almighty:roles`. Tell it which one you
want ("be Chaos", or your own words), and it writes the text as `roles/gm.md` in `config/almighty/` for you (`gm` is
the host's agent); you can edit that file yourself too, and `file {action: "undo"}` walks a change back. Each player's
companion mind carries the role in its brief: a companion opened after the change has the new role.

## Without the host: keep an agent running

Any agent app can be the game master on its own: it keeps running and reads the players' lines with the `events`
tool, which waits up to 60 seconds for new events. The prompt to start with, in any app:

```text
You are the game master of my Minecraft server (Almighty). Read file {action: "read", path: "notes/almighty/game_master.md"} first.
Then loop: wait for players' lines with events {streams: ["player/*"], after, wait: 25}; answer each player with
say {deliveries: [{to: "to/<name>", text}]}; keep next as the next after. Keep going until I stop you.
```

| App | How to keep it running |
|---|---|
| Claude Code | Run that prompt in a session; `/loop` repeats a prompt on its own. |
| Codex, ChatGPT desktop app (Codex mode) | Run the prompt in a session, or `codex exec "<prompt>"` from a script or service for an unattended game master. |
| Others | Run the prompt; most apps keep a long-running task while it calls tools. |

One session answers one message at a time and is not a mind: it acts with its own token's rights. For many players
talking at once, run the GM host: [Many players at once](many-players.md).

## Memory

A mind's session may end at any time, so everything the game master keeps is a file in the world
(`file {action: "write", path, text}`, under `<world>/almighty/files/`): memory about players in `memory/<player>/`,
games in `games/<name>/`, saved games and procedures in `skills/<name>.md`, facts about places in `world/`. Any later
session or another app reads them; every version is kept and can be undone, and the server records who wrote each file.
A file with `readers` is private: only those names read it, another mind included. A player may read and erase what is
kept about them. The host's minds read no app memory; an app you run yourself keeps its own style and your preferences
in its memory (Claude Code: `CLAUDE.md`; Codex: `AGENTS.md`).
