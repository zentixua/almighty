---
name: compose-a-mode
description: "Composing any game mode (a build battle, a raid, a vote, a quest, a secret role) from Almighty's six mechanisms - the six questions, and two worked examples with real tool calls - a build battle with a judge mind, and a raid saved as a skill and run again."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/compose_a_mode.md by scripts/export_skills.py; edit the note, not this file. -->

# Composing a mode

Almighty has no built-in game modes. A mode is six answers, each one mechanism:

1. **What changes in the world?** The world tools: `command`, `build`, `script`, `bot`, `area`. Big block changes
   go through `build` (undoable, in portions); a far place is loaded with `area prepare` first.
2. **Who hears what?** `say` deliveries: `to/<player>` private, `to/@a[team=red]` a team, `to/@near(x,y,z,r)` the
   people nearby, `to/@all` everyone, `mind/<name>` another mind. A choice is a button (`buttons`: a call run as the
   person who clicks, with their rights).
3. **What happens without a model?** A `rule`: on a stream, a game event, a time (`clock:at +10m`) or ticks, it
   runs commands, a script, `say`, `deliver` or `file` in the tick, while every mind is busy or gone.
4. **Who judges?** A `mind`: its own Claude Code session with a brief, a model and a budget, for a role that must
   think apart (a judge, an NPC, the game's host). `drop` keeps a secret from it structurally.
5. **What is kept?** `file`: the game's state in `games/<name>/`, private with `readers`; a saved mode in
   `skills/<name>.md` that any mind finds and runs later.
6. **What belongs together?** A `scope`: open it when the mode is planned; everything made after joins it, so one
   `scope stop` ends it all and `scope undo` takes its changes back.

Joining: a person's own words to the game master ("count me in") or their click on a join button join them. A join
is their grant to the game's mind (`rights/grants/<name>.json`, the `file` note): `lines` lets the game's claiming
rule take their lines, which a button's call writes or the mind that heard their words writes for them; where the
rights table lets a game act on a player only with their grant, the button's grant also carries those kinds
(`self.move`, `self.state`) so the game may move or change them within its zone. Both last until they leave
(`/gm leave`) or the game's scope stops; otherwise the server's rights decide, and an order from whoever may give it
needs no extra yes.

## Example: a build battle with a judge

The organiser Alex asks for a 20-minute build battle in the `arena` zone, judged fairly.

```
scope  {"action": "open", "name": "bb", "for": "Alex"}
file   {"action": "write", "path": "games/bb/state.json", "base": "new",
        "text": "{\"players\": [], \"theme\": \"castle\", \"ends\": null}"}
mind   {"action": "open", "name": "bb-judge", "model": "sonnet", "ttl_hours": 2,
        "brief": "You judge the build battle in zone arena. When a note says time is up, look at each plot with view, score 1-10 and say the result to to/@a[tag=bb]. games/bb/state.json lists the plots."}
say    {"deliveries": [{"to": "to/@all", "text": "Build battle in 2 min: theme castle!", "buttons": [{"label": "Join",
        "call": {"tool": "file", "args": {"action": "write", "path": "rights/grants/bb.json",
        "text": "{\"grantee\": \"bb-judge\", \"kinds\": [\"lines\", \"self.move\", \"self.state\"], \"zone\": \"arena\", \"minutes\": 30}"}}}]}]}
```

When Petya says "count me in" to their own companion instead, the companion writes their join for them:

```
file   {"action": "write", "path": "rights/grants/bb.json", "for": "Petya",
        "text": "{\"grantee\": \"bb-judge\", \"kinds\": [\"lines\"], \"minutes\": 30}"}
```

Once Petya has joined either way, the game routes their lines about it to the mind that owns it and records them in
the state file:

```
rule   {"action": "add", "name": "bb-petya", "on": "player/Petya", "claim": true, "priority": 50,
        "when": {"text": {"contains": "bb"}}, "then": [{"deliver": "mind/bb-judge"}], "ttl_hours": 2}
command {"commands": ["tag Petya add bb", "tp Petya 100 64 200"]}
rule   {"action": "add", "name": "bb-end", "on": "clock:at +20m",
        "then": [{"say": [{"to": "to/@a[tag=bb]", "text": "Time is up!", "style": "title"}]},
                 {"deliver": "mind/bb-judge", "note": "Time is up: judge now."}]}
```

After the result: `mind {"action": "close", "name": "bb-judge"}` and `scope {"action": "stop", "name": "bb"}`
(rules, bots and areas of the game go in one tick); `scope {"action": "undo", "name": "bb"}` clears the arena if
the organiser wants it back.

## Example: a raid saved as a skill and run again

A raid that worked is written down once, with its parameters and their defaults:

```
file {"action": "write", "path": "skills/raid.md", "base": "new", "text": "# Raid\nWaves of mobs at a place for the players who joined.\n\nParameters: center (default: the asker), waves (3), mob (zombie), per_wave (6).\nWho: the players who joined (their words or the Join button), or whom the asker named; the server decides what the asker may do to them.\n\nSteps:\n1. scope open raid; area prepare around center.\n2. rule clock:every 60s with limit = waves: command summon per_wave mob around center.\n3. rule on game/death for that mob: count kills in games/raid/score.json.\n4. After the last wave: say the score to the players who joined; scope stop raid."}
```

Next week someone says "do the raid again, but skeletons, 5 waves": find it and run it with the new parameters.

```
file {"action": "search", "path": "skills/", "query": "raid"}
file {"action": "read", "path": "skills/raid.md"}
```

Then follow its steps with `mob: skeleton, waves: 5`, for the players it names.
