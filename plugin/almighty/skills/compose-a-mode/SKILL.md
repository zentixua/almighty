---
name: compose-a-mode
description: "Composing any game mode (a build battle, a raid, a vote, a quest, a secret role) from Almighty's six mechanisms - the six questions, and two worked examples with real tool calls - a build battle with a judge mind, and a raid saved as a skill and run again."
---

<!-- The same text as the file notes/almighty/compose_a_mode.md on the server. Generated: scripts/export_skills.py. -->

# Composing a mode

A mode is six answers, each one mechanism:

1. **What changes in the world?** The world tools: `command`, `build`, `script`, `bot`, `area`.
2. **Who hears what?** `say`: its address is the privacy. A choice is a button.
   One tag names who sees the game, those who take part and never "all but one", or the next to join is flooded: given at the join, taken at
   the end (whoever is offline then keeps it: a new name for each game). Every display goes to it, not to `@a`; a boss bar takes its list once, so set it again after each join:
```
command {"commands": ["tag Petya add war", "bossbar add war \"War\"", "bossbar set war players @a[tag=war]",
  "playsound event.raid.horn master @a[tag=war] 10 64 4 1 1 1", "particle flame 10 64 4 1 1 1 0 50 force @a[tag=war]"]}
command {"commands": ["bossbar remove war", "tag @a[tag=war] remove war"]}
```
   A sidebar goes by team (`scripts_and_rules`). Write the tag's name into the game's state file and every brief: a mind not told of it shows to all.
   Who wants none of it for good ("never show her this") is a line in the house norms (the owner's to write; else in their `memory/`), and a `say` to each open mind.
3. **What happens without a model?** A `rule`: on a stream, a game event, a time (`clock:at +10m`) or ticks, it
   calls your tools, looks, decides, waits and repeats, while every mind is busy or gone (note `scripts_and_rules`).
   What the game announces, its rules do: who is out is out of play, a time limit counts from the start signal, a
   deadline closes the entries.
4. **Who judges?** A `mind`: its own Claude Code session with a brief, a model and a budget, for a role that must
   think apart (a judge, an NPC, the game's host). `drop` keeps a secret from it structurally.
5. **What is kept?** `file`: the game's state in `games/<name>/`, private with `readers`; a saved mode in
   `skills/<name>.md` that any mind finds and runs later.
6. **What belongs together?** A `scope`: open it when the mode is planned; everything made after joins it, so one
   `scope stop` ends it all and `scope undo` takes its changes back (a death and its drops stay), or only some of them
   (`select`: by person, place, time).

Joining: a person's own words to the game master ("count me in") or their click on a join button join them. A
button's call can also write their grant to the game's mind (`rights/grants/<name>.json`, the `file` note): `lines`
lets the game's claiming rule take their lines, and where the rights table lets a game act on a player only with
their grant, `self.move` or `self.state` let it move or change them within its zone. A grant is only ever their own
click, so one who joined in words and whose lines the game should take gets the button too. It lasts until they
leave (`/gm leave`) or it ends; otherwise the server's rights decide, and an order from whoever may give it needs no
extra yes.

## Example: a build battle with a judge

The organiser Alex asks for a 20-minute build battle in the `arena` zone, judged fairly.

```
scope  {"action": "open", "name": "bb"}
file   {"action": "write", "path": "games/bb/state.json", "base": "new",
        "text": "{\"players\": [], \"theme\": \"castle\", \"ends\": null}"}
mind   {"action": "open", "name": "bb-judge", "model": "sonnet", "ttl_hours": 2,
        "brief": "You judge the build battle in zone arena. When a note says time is up, look at each plot with view, score 1-10 and say the result to to/@a[tag=bb]. games/bb/state.json lists the players and plots. When a player joins, claim their lines (rule on player/<name>, claim) and add them to the state file."}
say    {"deliveries": [{"to": "to/@all", "text": "Build battle in 2 min: theme castle!", "buttons": [{"label": "Join",
        "call": {"tool": "file", "args": {"action": "write", "path": "rights/grants/bb.json",
        "text": "{\"grantee\": \"bb-judge\", \"kinds\": [\"lines\", \"self.move\", \"self.state\"], \"zone\": \"arena\", \"minutes\": 30}"}}}]}]}
```

When Petya clicks Join (or said "count me in" to their companion, who offered them the button), the judge, whom
their grant names, routes their lines about the game to itself, and the organiser brings them in:

```
rule   {"action": "add", "name": "bb-petya", "on": "player/Petya", "claim": true, "priority": 50,
        "when": {"text": {"contains": "bb"}}, "then": [{"deliver": "mind/bb-judge"}], "ttl_hours": 2}
command {"commands": ["tag Petya add bb", "tp Petya 100 64 200"]}
rule   {"action": "add", "name": "bb-end", "on": "clock:at +20m",
        "then": [{"say": [{"to": "to/@a[tag=bb]", "text": "Time is up!", "style": "title"}]},
                 {"deliver": "mind/bb-judge", "note": "Time is up: judge now."}]}
```

After the result: `tag @a[tag=bb] remove bb`, `mind {"action": "close", "name": "bb-judge"}` and `scope {"action": "stop", "name": "bb"}`; `scope {"action": "undo", "name": "bb"}` clears the arena if
the organiser wants it back.

## Example: a raid saved as a skill and run again

A raid that worked is written down once, with its parameters and their defaults:

```
file {"action": "write", "path": "skills/raid.md", "base": "new", "text": "---\nname: raid\ndescription: A raid, waves of mobs at a place for the players who joined; use it when someone asks for a raid.\nparameters: center (the asker), waves (3), mob (zombie), per_wave (6)\n---\n\n# Raid\nWho: the players who joined (their words or the Join button), or whom the asker named; the server decides what the asker may do to them.\n\nSteps:\n1. scope open raid; area prepare around center; command scoreboard objectives remove raid (one left over), scoreboard objectives add raid minecraft.killed:minecraft.<mob> (a mod's: <mod>.<mob>): the game counts each player's kills.\n2. rule clock:every 60s with limit = waves: command summon per_wave mob around center.\n3. After the last wave: command scoreboard players list <player> for the score of each who joined, say it to them; command scoreboard objectives remove raid; scope stop raid."}
```

Next week someone says "do the raid again, but skeletons, 5 waves": find it and run it with the new parameters.

```
file {"action": "search", "path": "skills/", "query": "raid"}
file {"action": "read", "path": "skills/raid.md"}
```
