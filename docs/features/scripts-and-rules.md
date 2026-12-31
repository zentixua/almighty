# Scripts and rules

English · [Русский](../ru/features/scripts-and-rules.md)

Rules make the server itself react to what happens, in the tick, while the game master is busy or gone. Scripts are
Groovy programs the game master writes for work one call cannot express. Both stay within budgets and turn themselves
off when they misbehave.

## What it can do

### Rules

A rule waits for something and then acts, with no model involved:

- **When:** a line a player sends to the game master, a chat message, a game or mod event (a death, a login, a block
  broken), a file changing, a time (once, every few minutes, or a cron schedule in a time zone), or every few ticks.
  Times that fell while the server was down or the rule paused are caught up as the rule says.
- **If:** conditions on the event's fields, such as the player's name or a position between two heights: all of them,
  any of them, or not them.
- **Then:** up to 64 steps in order. A step can decide (if this, else that), repeat until something holds, wait, or use
  any tool of the game master and go by its answer. Shorter forms cancel the event (it does not happen) or change it,
  run a command, run a script, say something to players, wake one of the game master's minds with the event, or write a
  file. A rule made for a player opens that player's companion when it is not open, and an owner's rule the companion of
  the player the event is about.
- **With:** what up to 8 of the game master's files hold now, such as a score or a plan, read as whoever the rule was
  made for: a file they may not read is as if it were not there. Reading counts toward the rule's time budget.

A rule acts with the rights of whoever it was made for, checked again at every event. A command it runs is that
player's, an owner's too: `~` and `@s` are the player, and to act where the event happened the command names the
event's dimension and coordinates (in a rule made below the owner, the coordinates only). A rule file, or a rule
nobody asked for, runs its commands at the event's place. A rule made below the owner lives at most 7 days, and pauses
while its creator lacks a right it needs. What its commands change (blocks, items given,
the time, game rules) is one undoable change.

A rule that waits or repeats goes on after its event, one run at a time for each player; while
it does, further events about them only run what it
cancels. So a raid in three waves, or a door that closes again after ten seconds, is one rule, made without the right to
run scripts. It stops with its game, stands still while it is paused, and never asks anybody for a yes: what would need
one is refused.

A rule can also wait for something to become so: a player reaches three wins, walks into the goal or drops to low
health, or night falls in the world. The game master needs no script to watch for it.

A rule that stops something can look at the world as it is at that moment: nobody breaks blocks while a duel's score
says it runs, except for its referee. If it cannot tell, because a place is not loaded, it stops the act and says so.

How long a rule is kept is part of it, and the game master's answer says which it is:

| Kept | Where | A restart | A new map |
|---|---|---|---|
| For this run | nowhere | gone | gone |
| With the world (the default) | `<world>/almighty/rules.json` | stays | gone |
| For the server | `config/almighty/rules.json` | stays | stays |

A rule kept for the server suits a greeting, a schedule or a display that should come back when you change the map. It
acts for the person it was made for, on every map, and waits while they lack the right to keep one
(`almighty.rules.server`, the owner's by default) or another right it needs. Its commands start from where that player
stands or left, and on a map they have never joined, from its spawn; with a permission plugin they wait after a start
until that player joins once ([While the player is away](#while-the-player-is-away)). If a world already has a rule of
its own by the same name, that one is used there. In single-player each world is a game of its own, so keep a rule for
the server only when you mean all your worlds.

You can ask for one thing about a rule to change, or for a single rule to rest and go on later, while the rest of the
game runs; how often it has acted and how long it lasts stay.

When a rule cancels something a player did, that player is told once a minute at most: "A rule stopped that: \<rule>
(made by \<player>)." If the rule ran a command or a script of its own in its place, as an item's rule does, the line
says so: "Instead of that, the rule \<rule> ran (made by \<player>)." A command that names a player the server does not
know yet runs, and the line comes, once the server has asked who that is. [`/almighty
whoami`](../reference/commands.md#almighty-whoami) lists the rules that can stop things where you are.

The owner can also ship rules as files: `config/almighty/rules/*.json`, or `data/<namespace>/almighty/rules/*.json` in a
datapack. The default route, which carries each player's lines to their own companion mind, is such a file; a file of
the same name replaces it.

### Scripts

A script runs on its own thread, never the server's, so the world keeps ticking however long it runs. It reaches the
world only through the game master's own tools, each call checked against the same rights, run within the tick budget
and recorded for undo; everything one script did is one change. Only the owner's code may touch the game's objects
directly (a `gm.sync` block), on the server thread for at most 50 ms by default and never past 1 second, and what such a
block changes is not recorded.

A script runs until it ends, is cancelled, its time limit passes or its game is stopped. One that does not stop within
8.5 seconds of being told is given up and keeps its thread until it returns.

The game master can keep a script in a file of its own (`games/`, `skills/`) and run it from there again and again, with
other values each time; the audit names the file and its version. Such a script runs with the rights of whoever asks, as
one sent with the call does, so it needs the same right (`almighty.engine`). The game master names the version
it knows: a file somebody changed since does not run.

Owner-approved scripts are files in `config/almighty/scripts/<name>.groovy`. Once you approve one with [`/almighty
script approve <name>`](../reference/commands.md#almighty-script), anyone with `almighty.scripts.run` may have the game
master run it by name, until the file changes. It runs as your code, with your rights.

### While the player is away

Work a player asked for, an owner too, goes on after they leave the server: scripts, rules, builds and commands keep
running with that player's own rights, read anew each time (their role, operator level, zones, limits and claims), and
from the place they left at: `~`, `^` and distances count from there. What needs the player there waits for them:

- `@s` or a target left out is nobody: such a command does nothing, and its result says that the player is offline;
- a command that would now do something else is refused with the reason, and nothing of the call runs: `@p` that would
  find someone else in their place, `execute unless entity @s`, `execute if` or `unless` with a predicate or function,
  `execute store` of a command about `@s` (it would store 0), `anchored eyes`;
- a question about who is there gets the true answer: `execute unless entity @a[distance=..10]` runs once nobody is.
  The lines inside a data pack function are not checked at all, and `execute store` of a command whose target is left
  out (`run clear`) stores 0;
- a rule skips such a fire, which is not an error and does not switch it off, and acts again once they are back;
- a question only they can answer (`confirm_first`) is refused.

With a permission plugin (on Fabric: with any mod that brings the permissions API), what it says about the player is
remembered as they leave. After a server restart, their commands wait until they join once, since which commands the
plugin denies them can be read only while they are online; their other work waits until the plugin has answered.

### Automatic switch-off

A rule turns itself off, stays in the list as off, and the game master hears why, when it:

- computes for the third time longer on average than its time budget per tick over 20 ticks (5 ms by default, at most
  2.5 ms for a rule made below the owner). A script run stopped for computing over 20 times its budget (at least 50 ms,
  at most 10 s) counts as one of the three. The very first run does not count, and the first two times are allowed
  because code is slow when it runs for the first time (the limit of one run leaves such time out by itself);
- keeps the server waiting past that budget 10 times, without 10 seconds of normal runs in between;
- fails 10 times in a row;
- emits more than 200 events from its script in 20 ticks.

Only its own work counts: a pause of the whole server now and then, such as Java's garbage collection, does not switch
a rule off. A machine that is short of processor time all the while still can. The bots it was driving stop at once,
so no key stays held. The owner's own rule files without a script stay on past the time budget and only report that
they are slow. A rule that only stops something (a protected place, a forbidden item) stays on past the budget and after
failures too: it protects something, and what its files hold is read at most once a second. It turns off only when it
alone takes all of the server's time.

A rule that turned itself off stays off after a restart. It works again when the game master makes it anew or, for a
script in one of your own rule files, when you change the rule in it. Your rule files without a script are on again
after a restart. Messages that nobody could take because the game master was away do not switch a rule off.

A rule that could never act is refused as it is made, with the reason: its condition needs something the event does
not have, or its message has a wrong field. Where that cannot be known, the game master is told that no event so
far had it.

## Who may use it

| Node | Default role | Allows |
|---|---|---|
| [`almighty.rules`](../reference/permission-nodes.md) | builder | Rules without scripts |
| [`almighty.rules.timer`](../reference/permission-nodes.md) | guest | Timers: the game master wakes itself once at a moment, and does nothing else |
| [`almighty.scripts.run`](../reference/permission-nodes.md) | builder | Run scripts the owner approved |
| [`almighty.engine`](../reference/permission-nodes.md) | owner | Scripts and rules with scripts: code in the server's Java process |
| [`almighty.rules.everywhere`](../reference/permission-nodes.md) | owner | Rules that cancel something with no place in the world (a chat message, a command) for everyone |
| [`almighty.rules.server`](../reference/permission-nodes.md) | owner | Rules kept for the server, on every map |
| [`almighty.file.scripts`](../reference/permission-nodes.md) | owner | Read and write the script files through the game master |
| [`almighty.undo.any`](../reference/permission-nodes.md) | admin | Remove or replace rules made for others |

A rule that passes an event's places or players on needs `almighty.observe.players` as well ([Rules made for
players](../admin/limits.md#rules-made-for-players)).

## How to use it

- "When someone joins for the first time, give them a map and say hello."
- "Every Saturday at 20:00 Warsaw time, announce the build contest."
- "Stop anyone from breaking blocks at spawn."
- "Count how many diamonds each player has and tell me."
- "Greet everyone who joins, on every map we ever play."

To stop them:

- [`/almighty pause`](../reference/commands.md#almighty-pause) with an agent's name stops every rule that agent made;
  without a name it stops every rule with a script and every rule made below the owner. A paused agent's scripts wait
  before their next call. `/almighty resume` lifts it.
- [`/almighty stop`](../reference/commands.md#almighty-stop) removes the rules, those kept for the server too, and ends
  the scripts.
- [`/gm stop`](../reference/commands.md#gm-stop) ends the rules and scripts the game master runs for you. A rule kept
  for the server stays: ask the game master to remove it.
- `scripts.enabled = false` refuses new scripts and new rules with a script; rules with a script saved with the world
  then do not load at the next start, and stay in the file.

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `scripts.enabled` | `true` | Groovy scripts and rules with a script |
| `scripts.threads` | `2` | How many scripts may compute when another wants to start (1 to 16); one that sleeps, waits for a call or is paused does not count |

In `config/almighty/policy.toml`, `[defaults]` ([`policy.toml`](../reference/policy.md#defaults)):

| Key | Default | Meaning |
|---|---|---|
| `rule_budget_ms_below_owner` | `2.5` | A rule's time per tick, in ms, when made below the owner |
| `rule_ttl_days_below_owner` | `7` | How long a rule made below the owner lives at most, in days |
| `script_ms_below_owner` | `50` | How long one `gm.sync` block of an approved script may hold the server thread when someone below the owner runs it, in ms |
| `max_rules` | `100` | Rules on the server at once (without the timers below) |
| `max_timers_per_mind` | `5` | Timers one mind may have waiting for a player without the right to rules |

## Limits

- Rules on the server: `max_rules` (100); timers of a mind whose player may make no rules: `max_timers_per_mind` (5).
- Scripts computing at once when another starts: `scripts.threads` (2); scripts at all: below the owner,
  `live_scripts` per player in the world's profile (1 in every shipped profile).
- A script's or rule script's text: at most 64 KB.
- A `gm.sync` block: 50 ms by default, at most 1 second.
- A rule's steps: 1 to 64. A rule runs one program at a time for each player its events are about, 16 together (past
  that an event is skipped), each for an hour at most, and a server restart ends them.

See also: [Zones, quotas and limits](../admin/limits.md#rules-made-for-players) · [Audit, undo and the stop
button](../admin/audit-and-undo.md) · [Performance](../admin/performance.md) · [Tools](../reference/tools.md#rule)
