---
name: bots
description: "Driving Almighty player bots - spawning, key and mouse steps, menus, vehicles (horses, boats, mod vehicles), mod packets, timed keys for rule autopilots, and seeing through a bot's eyes."
---

<!-- The same text as the file notes/almighty/bots.md on the server. Generated: scripts/export_skills.py. -->

# Bots

- A bot loads the world around itself, as a player does: it needs no `area prepare` to walk and work anywhere, and an area
  prepared for it only takes room from other work.
- A step is one action: look, then click, is two steps; `hold` takes several keys, `["forward", "sprint"]`. A failed step stops the program.
- A program has at most 256 steps, those inside `if` and `repeat` counted once each; a longer list is refused whole. An `act`
  given while a program runs waits behind it, as many as you send, in order, and begins as the one before ends, in the same tick.
  So send long work in pieces, the next while the last still runs, and the bot never stands waiting for you or your script:
  `programs_queued` in `state` says how many wait, the running one (`program`) not among them; in `list` it counts the running one too,
  and `running` says that there is one.
  With `wait: 0` the call answers at once and `bot_done` tells of the end, unless that answer already gave it (`state` is `done`, `failed` or
  `cancelled`); a longer `wait` also counts while it waits its turn.
  - A bot that dies and comes back by itself (`auto_respawn`) begins what waits once it is back, at its respawn point; the program it died in
    goes on as if nothing had happened and mostly fails or comes to nothing, but for one with `repeat` (below).
  - One that fails ends alone, and those behind it still run: begin each piece so that it holds wherever the last one
    ended (a `walk_to`, not a `turn`). What a step kept with `as` stays in its own program.
  - `replace: true` is for a change of mind: it ends the running program in the middle of its step, drops those waiting and lets
    go of all keys. A key that a program already over left held (`hold` without `ticks`) stays down: then begin with `{"release": "all"}`. It ends only programs given for the same person as this call (or for nobody, as this one); another's go on, and this one waits
    behind them.
- `walk_to` on foot finds the way as a player would: round walls, up hills and stairs, over beds, lanterns and mods'
  blocks no higher than a jump (it cannot tell which of those hurt, a running saw for one: lead it round them), over
  water, down ladders, through doors and gates that a hand opens (it closes none behind it). It breaks and places nothing and does not swim
  under water. `[x, y, z]`: `y` is where the feet stand; `[x, z]`: any height. Whole numbers mean the middle of that
  block, decimals that very point. It ends `within` blocks (0.6; 0.1 to 8). `sprint` is off unless you ask.
  `max_ticks` is 1200, enough for about 150 blocks: give a longer way more, at most 12000.
- The way is planned for the body the bot has now, and again when that changes on the way: its size (`scale`), step height,
  jump strength, gravity, safe fall distance, speed, effects. So a big bot goes round what it does not fit, a small one
  takes low gaps, a high jumper jumps up walls. A door lets through at most 2 blocks of height and 0.8 of width (`scale` 1.1); one over a block wide needs a passage
  of two. To get a big bot through, make it smaller and set the size back later. A jump strength well over the safe fall
  distance hurts at each landing: raise both.
- When it does not get there, `reached` is false and `reason` says why: `no way found` (walled in, or only by digging or
  over a fence, a fire or a cauldron; `for a body 0.9 wide and 2.7 high` when the size decides), `the door at X Y Z stays closed: ...` (a claim, a zone or a right: it neither tries again nor looks for another way),
  `under water with no way up`, `stuck: ...` (it got nowhere for some seconds; `against` names what it stands at), `the bot does not fit where it stands`,
  `the bot cannot walk: ...` (speed or gravity 0, asleep), `does not come down to the ground` (levitation), `did not arrive within N ticks`, `the bot is in another dimension`. Over
  ground that is not loaded yet it walks towards the goal and searches again from there.
- `{"walk_to": "Steve"}` (a player's name or an entity's UUID) walks to them wherever they go meanwhile and ends
  within 2 blocks (`within`: 1 to 8). `"follow": true` stays with them until `max_ticks`: `reached` is true if it is
  near them then, so send the step again to go on. Without `sprint` it falls behind a player who keeps walking. It
  ends early with the reason when they leave or change dimension, when a door stays shut, or when five tries, 2
  seconds apart, find no way from one place or get nowhere. Someone in the air or under water is met on the ground or the surface: a
  follower waits there, a plain `walk_to` ends with `right below them` or `right above them`. A bot that rides is
  refused; one in creative flight flies to them (see below).
- On a horse, donkey, mule or camel the bot steers, `walk_to` finds the way for the mount's body; the mount does not jump. In a boat, on a pig or
  a strider or in a mod's vehicle it goes straight and ends in `stuck` at something in the way: choose the points yourself.
- `at` in `click` and `pick` turns the bot and checks the crosshair before the button goes down. Whole numbers `[10,
  64, 3]` mean that block, from any side the bot can see; decimals mean that very point on a face (`[10.5, 65, 3.5]`
  is the top of that block), never the empty cell in front of it. A name or UUID means that entity. If the point is
  too far, on a face turned away, behind something or in the air, the click is not made and `ignored` says why;
  `walk_to` with `reach` brings the bot where it can (below). `missed`: nothing was in reach, and the item in hand was
  used in that direction all the same (a throw, a shot). To throw or shoot past something near, `look_at` the target
  and `click` without `at`.
- `ignored` in an answer: the game made nothing of the step, and why (an empty hand, a sign not open for the bot, no
  flight in survival, no menu). `refused`: an act a right, a claim or a zone stopped while the step ran, a held key's
  or an arrow's too, and who can allow it. Another mod may stop an act without a word: look at the place. `release`
  counts the blocks that really broke. To write on a sign, `click use` it first.
- A menu's items show their given `name` and `lore` in `state`: in a menu a plugin or datapack makes of items, that is
  what each one does. `inbox_dropped` counts mail older than the 200 lines a bot keeps.
- What a line in the `inbox` lets a player click is its `buttons` (`label`, `does`, `value`). `{"press_button": "Join"}`
  presses the newest one with those words (their case aside), `{"press_button": 1, "line": 12}` the second of line 12. On
  26.x `state` has the open `dialog` (`text`, `inputs`, `buttons`): `press_button` is then one of its, with
  `"with": {"<input's key>": value}` for what the inputs shall hold; `close` closes it as Escape does.
  A button runs with the bot's own rights, whoever wrote it, and its command is checked as one typed with `chat`: read
  `value` before you press a stranger's. A game master's own `say` button, pressed by your bot, is your call (for whoever
  you act for), no more than its sender may either; `@s` and the place are the bot's (its command is
  `execute as <bot> at @s run …`, refused as yours would be where zones or claims protect places or you lack command level 2, as a member
  does in the profile `public`). `shows` says what it calls (of a bot made
  for somebody else, only to who may read others' lines). A press answers no question of the server (`/almighty confirm`) and is
  nobody's click: a player's grant needs their own. A link, a text to copy or a command to complete is only told (`only_shown`).
- `{"cell": [x, y, z], "block": "minecraft:oak_stairs[facing=east]"}` is "this block, there", in one step: the bot
  takes the item, goes where it can be done, on foot or in flight, and clicks as a player until the block stands as
  named. You need no place to stand, no face, no `pick`. What you do not name does not matter; a whole state as
  `blocks` gives it will do. `"block": "air"` breaks what is there, with what the bot has in hand. `max_ticks` is
  1200. It is for building that is watched, and for bots with jobs: nothing a bot does can be undone. A large build
  nobody needs to watch goes through `build`.
- The answer is short: `done`, or `reason` why not. `already`: it stood so before. `is`: what stands there instead;
  the step never breaks to place, so give `air` first. `differs`: what you named and the game made otherwise, since no
  click decides it (a fence's sides, the shape of stairs, the bend of a rail, a lamp's light, which half of a pair a
  chest is). Some of it comes with the neighbours, some never; look again when they stand. Of a vine or lichen on
  several sides name one side; each further side is a step of its own. What has nothing to carry it (a lever on no
  ceiling, sand over a hole) is not placed. `would_be`: what the game would place instead: with nothing but a floor,
  no log lies and no stairs hang upside down; place a neighbour first. A door is named by its lower half, a bed by its
  foot. Go from the ground up and from the inside out, so that each cell has something beside it and a way to it. When
  it is done the bot stays where it is, perhaps in a cell another one is to fill: the reason then names it, and
  sending it off is yours.
- `{"walk_to": {"reach": [x, y, z]}}` goes to the nearest place from which that block (or with decimals that point)
  can be clicked, and ends looking at it: then `click` a lever, a chest, a sign. A bot that can click it already
  stays.
- `{"pick": "block", "at": ...}` is the pick-block key: the block's (on 26.x also the entity's) item comes to the hand
  if the bot carries it; in creative a new one is made. `{"pick": "minecraft:oak_stairs", "count": 16}` brings what the bot carries of it to hand; in creative it takes that many
  from the creative inventory. Either puts it in the hotbar and selects it: `hand` is what the bot
  holds, `replaced` what was in that slot before. A new item, also one a
  creative bot clones in a menu, is allowed and counted as `give` is; `refused` says why not.
- A program decides and goes on by itself, so a fight, a guard or a patrol is one call, not one call a blow:
  - `{"if": condition, "then": [steps], "else": [steps]}`, `{"repeat": [steps], "until": condition, "times": n}` (either or
    both; at most one round a tick), `{"wait": ticks, "until": condition}` (on as soon as it holds, after the ticks anyway).
  - Conditions are written as in a rule's `when` (`lt`, `gte`, `in`, `contains`, `exists`, `any`, `not` ...), on the fields
    `state` answers with (`health`, `food`, `pos.1`, `keys`, `on_ground`, `attack_strength`: 1 is a full blow, `inventory`,
    `effects`, `menu`, `carries`: the ids of what it has with it), `ticks` the program has run (20 a second; a pause does
    not count), `last` (the last step's result) and whatever a step
    kept: `"as": "foe"` beside a step keeps its result as `foe`, and `"{foe.uuid}"` puts a value of it into a later step.
  - Whom a step means may be a condition: `{"nearest": {"type": "zombie"}, "within": 24}` (up to 64) in `at`, `look_at`, `walk_to` and `find`. Its fields are those of `entities` (`hostile`, `health`, `equipment.mainhand.item`, `vehicle.type`, `tags` ...) but `data`, and `visible` (asked of the 32 nearest that fit in all else). Of other players a
    bot tells what its eyes see, near by; their team, tags, effects and mode only to who may see players. Nobody there is no failure: the step says `ignored`.
    `{"find": whom, "as": name}` answers with the usual ones of them, or `found: false`.
  - A key held in a loop is let go when the loop ends, fails or is replaced. The answer has one result for each step that acts, by its place (`"step": 3`, `"step": "0.repeat.2"`; `wait`, `if` and
    `repeat` have none, so go by `step`, not by the position in the list): of one done often the latest, with `times`. A loop without `times` runs until its
    condition holds, its scope is stopped or the bot leaves; a bot that dies goes on once it is back (`auto_respawn`).
  - Five minutes of fighting, eating when hurt; and a patrol that calls out what it meets:
```
bot {"action": "act", "name": "Guard", "wait": 0, "actions": [{"repeat": [
  {"if": {"health": {"lt": 8}, "carries": {"contains": "minecraft:bread"}}, "then": [{"pick": "minecraft:bread"}, {"hold": "use", "ticks": 34}, {"wait": 35}]},
  {"pick": "minecraft:iron_sword"}, {"find": {"nearest": {"hostile": true}}, "as": "foe"},
  {"if": {"foe.found": true}, "then": [{"walk_to": "{foe.uuid}", "max_ticks": 60}, {"wait": 15, "until": {"attack_strength": 1}},
    {"click": "attack", "at": {"nearest": {"hostile": true}}}], "else": [{"wait": 20}]}], "until": {"ticks": {"gte": 6000}}}]}
bot {"action": "act", "name": "Watch", "wait": 0, "actions": [{"repeat": [
  {"walk_to": [10, 64, 4]}, {"walk_to": [10, 64, 12]}, {"find": {"nearest": {"hostile": true}, "within": 16}, "as": "foe"},
  {"if": {"foe.found": true}, "then": [{"chat": "A {foe.type} at the gate!"}]}], "until": {"foe.found": true}, "times": 50}]}
```
- Rule autopilots hold keys with `ticks` (at least 2 for a rule running every tick): the key releases itself, so if
  the rule is turned off the controls return to neutral instead of staying held.
- In creative flight `walk_to` goes to `[x, y, z]`, the feet at `y`: straight when the way is free, else round, over
  or in by any opening its body fits through, doors and gates opened as on foot; it brakes with the opposite key and
  stops there, at most about 0.3 blocks off across and 0.2 in height. `{"fly": true}` and then `[x, y, z]` takes off
  by itself. `[x, z]` keeps the height the bot has when the step starts: from the ground, first `{"hold": "jump",
  "ticks": 8}` and `{"wait": 30}`. Whole numbers mean the middle of that block. It breaks nothing on its way. It
  searches so far and no further, a big body less far: `no way found in N places looked at` means what is in the way
  is too wide (a roof of 60 blocks; for `scale` 5 a wall of 30, for 8 one of 15, for 16 one of 8), so name a point
  beside its edge first. It keeps out of portals unless the point is in one. Bots in flight pass through each other,
  so many get through one doorway; two can hang in one place, and only what they place needs a cell free of them.
- In flight the step is over as soon as the bot is within `within` and stays there without a key; it may still glide
  on, always inside `within`: a few tenths of a block at the usual 0.6, with a wide one up to about half of it (2.4 at
  5). A larger `within` stops it that much sooner, a smaller one brings it nearer; below 0.2 the step may end with
  `this is as near as flight stops`, since one press up or down moves an ordinary bot 0.375 blocks. Other reasons: `no
  way found` (closed in; `for a body 1.8 wide and 5.4 high` when the size decides; `the ground further on does not
  load`), `the door at X Y Z stays closed: ...`, `stuck, against ...` (held up eight times) and the time limit; then
  the bot first brakes to rest, and `distance_left` and `pos` are read there. If the bot dies, stops flying or changes
  dimension, they are from that moment. The movement keys are up after a flight, also ones held before it.
- `{"walk_to": "Steve"}` in creative flight goes to them at their height, in the air too, and stops short of them, on
  its own side; `within`, `follow` and `max_ticks` are as on foot. Following, it gives up after five searches without
  a way, 2 seconds apart. With `sprint` it keeps up with a player who flies.
- Vehicles: get in with `click use` on it, out with `sneak`. Horses, boats, pigs and camels are driven with keys.
  A mod vehicle that reads rider input works once a datapack adds it to the entity tag `almighty:driven_by_rider`.
  A mod's own keys and quirks are in its note when the mod is installed (`file {action: "search", query: "<mod id>"}`).
- What a menu asks for beside clicks on its slots, `payload` sends too, by the game's own names and with the bots' ordinary
  right: `select_trade` (`state` lists a trader's `offers`; data is the number: `AA==` the first, `AQ==` the second, `Ag==` the
  third; then take slot 2), `rename_item` in an anvil (one byte with the length of the name, then the name; `state` shows
  `numbers.cost`), `set_beacon`, `place_recipe`, `container_slot_state_changed` (a crafter's slots), `edit_book` (its slot, the pages, a title to sign it with; at most 100 pages of 1024 characters and a title of 32, plain text). What a step sends (chat, clicks, creative items) goes by that step, and any other of the game's packets is refused.
- `state` reads an open menu as its screen shows it: `numbers` (a furnace's `burn_left` and `cooked` of `cook_total`, a brewing
  stand's `brew_left`, in ticks; a mod's by their place in its list) and `choices`, what `menu_button` picks by its place
  from 0: the three offers of an enchanting table with `cost` (0: none), the enchantment it shows and its level, the
  items of a stonecutter, the patterns of a loom.
- Mod buttons that send their own packets: the `payload` step with the bytes after the packet id, from the mod's
  sources or its note.
- See what a bot sees: `view {kind: "eye", who: "<bot>"}` - where it looks, the block or entity under the
  crosshair, entities around with angles and visibility, sounds heard, and a small picture.
- A marked bot in no team is in `almighty_bots`, which puts the marker over its head. Put it in a team of your own
  (`team join`) and it stays there; out of that team it is back in `almighty_bots` within a second.
- Bots leave when the server stops, and nothing spawns them again by itself. `spawn` with the same name and no `pos`
  brings one back where it was and as it left (in mid-air it goes on falling), with its inventory. With `pos`, or a
  `dimension` it was not in, it is placed there afresh: free of a fall, a fire, a bed or a saddle, alive if it left
  dead, still flying if it left in creative flight. Repeat `skin`, `marker` and `auto_respawn` if you had set them.
  For a bot that must be there after every start keep a rule, which needs nobody awake:
  `rule {action: "add", name: "guard-back", on: "server/restart", then: [`
  `{"call": {"tool": "bot", "args": {"action": "spawn", "name": "Guard"}}},`
  `{"call": {"tool": "bot", "args": {"action": "act", "name": "Guard", "actions": [...], "wait": 0}}}]}`.
  What it was doing is not kept: the second step is what it shall begin (first a `walk_to` or a `wait`, so the world
  around it is there); without it, a `{"deliver": "mind/<you>", "note": ...}` tells you it is back. One rule for each bot: a
  spawn refused (`bots.max`, `bot_minutes`) ends its rule's steps. The rule goes with your scope and when your mind closes;
  below the owner it expires (`ttl_hours`, at most 7 days): renew it. With a permission plugin (LuckPerms) a rule somebody
  asked for waits at the start until they have joined, for up to an hour, as the plugin does not answer for them before.
- A bot costs the server as much as a player: remove bots you no longer need. Each join and leave is also a line in
  everybody's chat, as a player's is, and neither the game nor Almighty has a setting against it: a crew that leaves whenever it is idle and
  comes back buries what people write. Keep a bot that will soon work again. It takes no player slot: `max-players`
  counts people only, so bots never keep a person out (`/list` counts both), and `bots.max` limits the bots. Whether a
  bot may take a real player's name or skin is the server's call: a refusal says so.
