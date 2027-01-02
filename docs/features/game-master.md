# Game master mode

English · [Русский](../ru/features/game-master.md)

The game master answers players as they write and acts in the world for them, within each player's rights. With the
GM host running beside the server it works as minds, one Claude Code session each; without the host, any agent app you
keep running can answer players instead.

## What it can do

### Minds

A mind is one Claude Code session the [GM host](../install/gm-host.md) runs, with its own brief, model, budget and
rights. Each player who talks to the game master gets a companion mind of their own, usually `companion-<name>`, opened
on their first line. A mind can open another mind for a role that must think on its own (a judge, a quest character,
the host of a raid), and a game everyone joins gets a mind that owns it.

A mind's rights are those of whoever opened it, never more than the person it serves may do. Everything it makes
(rules, jobs, bots, areas, forced chunks, buttons, other minds) joins its scope, so one stop or undo covers a whole
game ([Games and scopes](games.md)). Nothing is lost when the host restarts: the server hands every line not yet
answered back to it, with what was already begun for it and still runs, and a mind that was in the middle of something
learns what happened and goes on with it, as it does after the model provider's usage limit.

A conversation belongs to its map. On a new map the list of minds starts empty, and each player's companion opens again
at their first line: it does not remember the talk itself, but it knows the player from the game master's [memory and
their private files](memory.md#its-files). Back on the old map, the minds that lived there are in the list again.

### Where a line goes

With the host running, each line a player says to the game master goes to exactly one mind, chosen by rules:

- **The default route.** A line no game takes goes to the player's companion. The route is the owner's rule file
  `default-route` with the lowest priority (-1000). Write `config/almighty/rules/default-route.json` to replace it, or
  `{"rules": []}` there to turn it off.
- **Games.** While a game runs, its claiming rule may send the lines of the players who joined it to the game's mind.
  Among the claiming rules that match, the highest priority wins.
- **Never silent.** When nothing can take a line (the default route is off, the host is not connected, no mind can
  be opened for the player), the server tells the player so.

Players see and control where their lines go with `/gm who`, `/gm leave` and `/gm stop` ([Games and scopes](games.md)).

### Its role

Who the game master is on your server comes from its role, the Companion by default. Five templates ship with the mod:

| Role | Character |
|---|---|
| Companion | A normal, sensible person with humour; says yes and finishes what it starts |
| Chaos | A theatrical trickster: twists, pranks, raids and wild events where the house norms allow them |
| Helper | Calm and practical: helps with players' own things, no theatrics or surprises |
| Story | The story's narrator: gives through quests and the tale, stays in character |
| Host | Polite and fair for many players who are strangers; complaints go to the staff |

Tell the game master which one you want ("be Chaos", or a role in your own words), and it writes the text as
`roles/gm.md` in `config/almighty/` (`gm` is the GM host's agent). You can edit that file yourself too, an empty file
returns to the Companion, and every version is kept: asking the game master to undo the change walks it back. Each
companion mind carries the role in its brief, so a companion opened after the change has the new role.

### Several game masters

Each agent you connect has its own table `[agents.<name>]` in `policy.toml`, with the `display_name` its lines start
with and the `names` players call it by, and its own role file `roles/<name>.md`. Any agent's name in chat calls the
game master, but the name never decides where the line goes: players' lines go to `feed.default_agent` (the GM host's
agent) and from there to minds by the rules above. With the host, many game masters work at once as minds: a
companion per player and a mind per game.

### Without the host: keep an agent running

Any agent app can be the game master on its own. It keeps running and reads players' lines with the `events` tool,
which waits up to 50 seconds for new events. The prompt to start with, in any app:

```text
You are the game master of my Minecraft server (Almighty). Read file {action: "read", path: "notes/almighty/game_master.md"} first.
Then loop: wait for players' lines with events {streams: ["player/*"], after, wait: 25}; answer each player with
say {deliveries: [{to: "to/<name>", text}]}; keep next as the next after. Keep going until I stop you.
```

| App | How to keep it running |
|---|---|
| Claude Code | Run that prompt in a session; `/loop` repeats a prompt on its own. |
| Codex, ChatGPT desktop app (Codex mode) | Run the prompt in a session, or `codex exec "<prompt>"` from a script or service. |
| Others | Run the prompt; most apps keep a long-running task while it calls tools. |

Such a session answers one message at a time and is not a mind. Each player's message carries a ticket; the app
passes it as `for`, so the call runs with that player's rights. For many players talking at once, run the GM host.

## Who may use it

- **Talking to it:** every player the agent hears. On a private server only owners, on a friends' server verified
  players, on a public server everyone ([Who an agent hears](../admin/permissions.md#who-an-agent-hears)).
- **Opening minds:** `almighty.minds` (member). A guest may have no live mind of their own, a member 1, a builder 3;
  admins and owners have no bound. The companion opened by the default route does not need it.
- **Choosing its role:** `almighty.file.roles` (owner).
- **The default route:** whoever can write `config/almighty/rules/` on the server machine.
- **`/almighty minds`:** level-4 operators and the console ([Commands](../reference/commands.md#almighty-minds)).

All nodes: [Permission nodes](../reference/permission-nodes.md).

## How to use it

- Install it: [one command](../install/README.md#the-command) sets up the GM host that runs the minds.
- Pick a role: "be Story from now on", "be a calm helper who never pranks".
- See the minds: `/almighty minds` lists them with who opened them, their model, what waits in their inbox and what
  they spent.
- Stop everything the game master runs: `/almighty stop` ([Audit, undo and the stop
  button](../admin/audit-and-undo.md)).

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`feed.default_agent`](../reference/configuration.md#configalmighty-commontoml) | `"gm"` | The agent that receives players' lines while it runs |
| [`minds.host_agent`](../reference/configuration.md#configalmighty-commontoml) | `gm` | The agent the GM host runs as |
| [`minds.person_budget_usd`](../reference/configuration.md#configalmighty-commontoml) | `0` | What one person's companion may spend, in USD (0: no limit) |
| [`minds.open_guest`, `open_member`, `open_builder`](../reference/configuration.md#configalmighty-commontoml) | `0`, `1`, `3` | Live minds a guest, member or builder may have open |
| [`minds.quiet_s`](../reference/configuration.md#configalmighty-commontoml) | `0` | Seconds within which a person's lines reach a mind as one turn |
| [`display_name`, `names`](../reference/policy.md#agentsname) | `"Almighty"`; "almighty", "алмайти" | What its lines start with, and what players call it |

The GM host's own settings (models, the hourly budget): [GM host settings](../reference/gm-host.md).

## Limits

- One mind takes each line; when no rule takes it, the player is told why.
- `events` waits at most 50 seconds per call.
- A companion's spend stops at `minds.person_budget_usd`; past it the player's lines wait and they see that the
  budget is used.

See also: [Talking to players](chat.md) · [Games and scopes](games.md) · [Memory, notes and files](memory.md) ·
[The GM host](../install/gm-host.md)
