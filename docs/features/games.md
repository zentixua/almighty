# Games and scopes

English · [Русский](../ru/features/games.md)

The game master runs shared games (a build battle, a raid, a quest, a vote) by composing the same few mechanisms, and
keeps everything a game makes together in one scope, so it can be listed, paused, stopped or undone as a whole.
Players join with a button and leave with one command.

## What it can do

### Scopes

Every rule, job, bot, prepared area, forced chunk, chat button, mind and change a call makes joins the caller's current
scope. A game opens its own scope when it is planned, so one stop ends all of it in one tick (rules end, jobs cancel,
bots leave, areas are released, forced chunks are unforced, buttons expire, its minds close) and one undo takes its
changes back. A scope may carry a budget for the minds working in it. Work done for one player sits in a scope that
serves them, which is what their `/gm stop` stops.

### Composing a mode

The mod has no built-in game modes. Ask for one and the game master builds it from six answers: what changes in the
world (commands, builds, scripts, bots), who hears what (private lines, a team, everyone, buttons), what happens
without a model (rules armed in advance), who judges (a mind of its own for the role), what is kept (the game's files
in `games/<name>/`, a mode that worked saved as a skill in `skills/<name>.md`) and what belongs together (the scope).
A mode saved as a skill can be run again later: "do the raid again, but skeletons, 5 waves".

### Joining by button

A game may invite players with a join button. Clicking it is the player's consent, written as their own file: for an
hour by default, the game's minds may do to them what they allowed, inside the game's zone if it names one, and never
more than they may do to themselves. What a game can ask for:

| Consent | The server tells the player the game may |
|---|---|
| `self.move` | "teleport you" |
| `self.state` | "change your game mode, effects and health" |
| `self.creative` | "put you in creative or spectator mode" |
| `self.items` | "give and take your items" |
| `lines` | "hear your lines to the game master, wherever you are" |

The player reads the server's own words, not only the button's label: "You let bb-judge teleport you in zone arena
until 21:30. /gm leave bb-judge ends it." Only the player's own click writes a consent: the game master's reading of
their words never does. Killing, damage and attribute changes are never given by consent, and an owner's deny of a
kind, for that agent or in a zone, stands above it.

With `lines`, the game's rule takes the player's lines to the game's mind while the game runs (a judge in a duel, the
host of a raid); their other lines still reach their companion. Without their join, only a game whose maker may read
everyone's lines (`almighty.observe.lines`, admin) can take them.

### What players control

- **`/gm who`** lists the rules that take their lines, each but the owner's default route with `[Take back]`: that
  rule takes their lines no more (other players' stay as they are). It also shows what the owner lets them ask a
  particular mind for beyond their own rights, or refuses them through it, and until when.
- **`/gm leave <game>`** ends their consent to that game (a mind's name or a scope) and its hold on their lines at
  once; the game goes on for the others. `/gm leave` alone ends their consent to every game. "leave \<word>" is a
  control only when the word names a live mind, a scope or something they allowed; otherwise it is a message.
- **`/gm stop`** stops everything the game master runs for them (rules, jobs, bots, programs on clients and the minds
  opened for them), and the GM host interrupts the minds working for them. Nothing of it acts again until they write to
  the game master. Other players' games go on.

### Held work and `/gm adopt`

When the person a game's work was for loses a right it needs, that work waits in place instead of acting above them,
and goes on by itself once the right is back. The person is told: "Your work in \<scope> is held: you no longer have
the rights it needs. …" Owners and admins online get the same news with `[Adopt]`. `/gm adopt <scope>` moves each
held piece your own rights cover to you: it acts with your rights from then on, and your `/gm stop` stops it too.

## Who may use it

- **Joining, `/gm who`, `/gm leave`, `/gm stop`:** every player.
- **A game's pieces** need the rights of whoever asks for them, like any request: minds `almighty.minds` (member),
  rules `almighty.rules` (builder), keeping areas loaded `almighty.area` (builder), acting on players who have not
  joined the effect kinds of the world's profile. A claim on everyone's lines needs `almighty.observe.lines`
  (admin).
- **Stopping, pausing or resuming a scope, changing its budget, or closing a game's mind:** whoever it was opened for,
  and the agent that opened it, with everybody's part in it; a player may also stop their own part. Someone else's needs
  `almighty.undo.any` (admin).
- **Undoing a scope's changes:** `almighty.build` (member) for one's own; another's changes need `almighty.undo.any`
  (admin).
- **`/gm adopt`:** anyone whose rights cover the held work.
- **Rights through one mind:** the owner may widen or narrow what players may ask one mind for, for an event, in
  `[agents.<name>.minds.<mind>]` of `policy.toml` ([`policy.toml`](../reference/policy.md#agentsname)); players
  see it in `/gm who`.

All nodes: [Permission nodes](../reference/permission-nodes.md).

## How to use it

- "Run a 20-minute build battle in the arena, with a fair judge."
- "Make a raid at my base in 5 minutes for everyone who joins, 3 waves."
- "Stop the raid" or "undo everything the build battle did."
- "Take back what you did for Petya in the arena before nine." It can say first what that would undo. A change that did
  anything in the arena goes back whole, its part outside too.
- Players: click `[Join]`, then `/gm leave` or `/gm stop` when they are done.

Commands: [/gm who](../reference/commands.md#gm-who) · [/gm leave](../reference/commands.md#gm-leave) ·
[/gm stop](../reference/commands.md#gm-stop) · [/gm adopt](../reference/commands.md#gm-adopt).

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`minds.open_guest`, `open_member`, `open_builder`](../reference/configuration.md#configalmighty-commontoml) | `0`, `1`, `3` | Live minds a guest, member or builder may have open |
| [`minds.person_budget_usd`](../reference/configuration.md#configalmighty-commontoml) | `0` | What one person's companion may spend with everything it opens, in USD (0: no limit) |
| [`max_rules`](../reference/policy.md#defaults) | `100` | Rules on the server at once (without players' own timers) |
| [`rule_ttl_days_below_owner`](../reference/policy.md#defaults) | `7` | How long a rule made below the owner lives at most |

## Limits

- A consent lasts an hour unless the game gives another time, at most 30 days.
- At most 1000 scopes; past it the oldest stopped one goes first. A scope's path is at most 6 levels deep.
- A stopped scope's changes stay until undone.

See also: [Game master mode](game-master.md) · [Talking to players](chat.md) ·
[Scripts and rules](scripts-and-rules.md) · [Memory, notes and files](memory.md)
