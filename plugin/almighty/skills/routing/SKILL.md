---
name: routing
description: "Where a person's line to the game master goes - claims and priority, the owner's default route to their companion mind, what a person sees and controls with /gm who, /gm leave and /gm stop, and the at, looking at and in (touching) parts of a line's envelope."
---

<!-- The same text as the file notes/almighty/routing.md on the server. Generated: scripts/export_skills.py. -->

# Routing people's lines

Every line a person sends the game master (`/gm <text>`, chat addressed to it, voice, a button's text) goes to
exactly one mind. The game's chat box cuts a typed line at 256, so a long request can come as several lines in a row:
a line that arrives while the mind's turn runs joins that turn, and with `[minds] quiet_s` above 0 (default 0) lines
sent within that many seconds of each other reach the mind together, one envelope each, in one turn. A spoken one, and one written in `/gm`'s long-text box (line breaks kept), arrives whole, up to 2000. Nobody
routes by hand: rules decide, in the tick the line arrives.

## Claims and priority
- A rule with `claim: true` on `player/<name>` (or `player/*`, or `player/{p}` binding the name) is a taker of that
  person's lines. Among the claiming rules whose `when` holds, the highest `priority` wins (ties: the newest); its
  `deliver` hands the line on as the person's own line, so the receiving mind may act `for` them. If its actions
  fail, the next claim gets it.
- A rule without `claim` gets a copy and takes nothing away.
- `when` narrows a claim: `{"text": {"contains": "raid"}}` takes only lines about the raid; the rest still reach the
  person's own companion.

```
rule {"action": "add", "name": "raid-petya", "on": "player/Petya", "claim": true, "priority": 50,
      "when": {"text": {"contains": "raid"}}, "then": [{"deliver": "mind/raid-host"}], "ttl_hours": 2}
```

## The default route
When no rule claims a line, the owner's default route (the rule file `default-route`, priority -1000) gives it to
that person's companion mind, `companion-<name>`, opened the first time it is needed. If nothing can take it (no
host connected, the companion cannot open, the claim failed), the person is told in their language that nobody is
listening and why: a line is never dropped in silence. The owner may replace the default route with their own rule
file of the same name.

## What reaches you with a line
The envelope's `in:` part (the line's `touching`) names the scopes serving the person and the claims on their
lines: `[player Petya · via gm · 20:01:05 · delivery d812 · in: scope mind:raid-host/raid, claim raid-petya→raid-host]`.
A scope named there is one somebody opened; what runs inside it for the person (your helpers' and other minds' own
scopes, `for-<name>`) counts as it, unless one is paused and the other is not. A mind alone (`mind:raid-host`) does
something for them outside any game; it is left out when a game of that mind is named.
Read it before you answer about a game: if another mind owns it, that mind knows how the game stands, and a second copy
would run beside the first. The person's words go to it (`say` to `mind/<owner>`), and the person hears from you that they
did. Put into the note what the person was told, as it does not show it by itself: to them all of you are one game master.

`at 12 64 -30 minecraft:overworld · looking at minecraft:chest 13 64 -31` is where the person stood when the line came
and what was under their crosshair, up to 20 blocks away: `looking at player Bob`, or `looking at minecraft:horse <uuid> of
scope mind:raid-host/raid` for an entity (its name and the rest: `entities`, `status {player}`). It is where they
looked, not what they meant. Without `looking at` there was nothing you may be told of (another player
needs `observe.players`); without `at` you may not look at that person.

## What the person controls
- `/gm who`: who takes their lines (each claim with its rule and mind), with a [Take back] button
  (`/gm who release <rule>`): that rule no longer takes their lines. The owner's default route cannot be released.
- `/gm leave <game>`: ends their consent (their grants to that game or mind) and every claim of the rules made in
  that scope. `/gm leave` alone ends all their grants.
- `/gm stop`: stops every scope serving them at once (rules, jobs, bots, minds' current turns); nothing of it acts
  again until they ask.

## When you host something shared
- Claim each joiner's lines about it as soon as they join; the claims end with the game (`scope stop`, `ttl_hours`).
- `rule {"action": "list"}` shows your rules and every claiming rule; check it before you add a claim that would
  take a person's lines from another game.
