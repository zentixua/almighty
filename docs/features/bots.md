# Bots

English · [Русский](../ru/features/bots.md)

The game master can bring its own player bots onto the server: a guide, a fighter, a crowd, a pilot. A bot is a server
player without a client, so the game and other mods treat it as an ordinary player.

## What it can do

A bot joins like a player and acts only through what a player's client has: keys, mouse, hotbar, inventory and menus,
signs, chat and commands with its own permissions. With that it walks and sprints to a place, jumps, mines and fights,
walks up to a player and follows them, places and uses blocks and items, opens chests and other menus, writes signs,
drops items, and respawns after death (by default). Mods see a player, so their events, advancements and permissions
work for it as for anyone. A mod's own keys and buttons that send the mod's packets work too.

A bot in creative flies when told to, to a player and along with them too. Sent to a place in flight, it goes straight
when the way is free, else round and over what is in the way, in by a doorway, a window or a hole in the roof its body fits
through, and opens doors as on foot. It stops where it was told, height included, at most about 0.3 blocks off. Where no
way leads, the game master is told so.

Bots that meet get past each other, on foot, in flight or swimming, so that many can use one door, stair or bridge: two bots
push each other only while both rest on the ground or in water, and one on its way walks through one that stands. Those sent
to one spot spread out around it; only in flight can they end up in the same place. Players and mobs push bots and are pushed by them as usual, and a team's
`collisionRule` against pushing holds for bots too.

Joining goes through the step where mods load a player's data or turn them away. A mod that refuses the bot there makes
the spawn fail with that mod's reason, and no half-joined bot stays behind.

A click lands on the block, point or creature the game master names, or is not made and the game master is told why:
too far, turned away, behind something. It is told as well when a sign is not open for the bot, its hand is empty, it
may not fly, or a right or a claim kept it from a block or a person. With nothing at all within reach, an item can
still be thrown or shot that way. The pick-block key works as it does for you, and a bot in creative also takes items
by name from the creative inventory; any other takes in hand what it carries.

Told to put a certain block in a certain place, a bot takes it in hand, goes where it can reach and see the spot, and
places it as a player would, turned the way it was asked for; it breaks a block the same way. It never breaks one to make
room: when something else is there, or the game would place the block otherwise, the game master is told.

Any item a creative bot picks or clones
in a menu follows the rules for giving items: the same [never-given items and hourly quota](../admin/limits.md#quotas)
apply.

Sent to a place, a bot finds the way as you would: round walls, up hills and stairs, over water, down ladders, and
through doors and gates that a hand opens. It breaks and places nothing on the way, keeps out of lava, fire and portals,
and leaves the doors it opened open. When it cannot get there, the game master is told why: no way without digging, a
door that a claim or a zone keeps closed, water with a roof over it. A bot that is held up on the way, whatever holds it,
says so after a few seconds instead of walking on the spot.

The way is planned for the body the bot has at that moment. One made bigger goes round a gap it does not fit, a small one
takes the hole in the wall; one that steps higher, jumps higher or falls further unhurt uses that, and one made faster or
slower still stops where it should. If its body changes on the way, it looks for a new one. Where there is no way for
its size, the game master is told the size. On a horse, a mule or a camel the way is planned for the mount; in a boat,
on a pig or on a strider the bot goes straight instead.

A bot can go on by itself: the game master gives it a program that repeats and decides, such as "go to the nearest
zombie, hit it, eat when your health is low, for five minutes", and the bot carries it out without a word in between.
It ends when it is done, when the game master stops it, or when the bot leaves. In a menu it does what a player can:
move items, press buttons, choose a trade, name an item in an anvil, set a beacon, write a book. It presses the buttons
in its chat and, from 26.1, answers dialogs, with its own rights. A button of the game master's works for it as if
whoever drives the bot had asked for the same, or, where they may do more than its sender, as if the sender had. A bot's
press answers none of the server's questions and is no player's click: it gives no consent, save that an owner's own
button, pressed by a bot the owner drives, may write the owner's.

The game master sees through a bot's eyes ([Maps and views](views.md)) and reads its state: health, inventory, its
vehicle, the open menu with what is written on its items, what a trader offers, the menu's
numbers (an anvil's price, how far a furnace is, a mod's too) and what its buttons choose between (the enchantments of a
table, the cuts of a stonecutter), and the chat, whispers and titles it received.

### Vehicles

A bot gets in with "use" and out with "sneak", and drives with the keys a player uses: horses, donkeys, mules, camels,
pigs and striders, boats and rafts. A mod's vehicle that reads its rider's keys works once a datapack adds it to the
entity type tag `almighty:driven_by_rider`. With [Immersive Aircraft](compatibility.md) installed, bots also fly its
aircraft with a pilot's controls.

### What players see

- A bot is in the player list like anyone, and its name in the tab list and chat starts with a grey `[bot]` (the
  `bots.marker` setting). Over its head it is there too, through the scoreboard team `almighty_bots`, unless the bot is
  in another team: a bot put into a team stays in it, with that team's rules, and its colour and prefix in chat and over
  the head (its line in the tab list stays white).
- A bot that looks like a player (no marker, or the name or skin of a player the server knows) needs the
  `almighty.bots.disguise` right, which only the owner holds by default. While you let anyone below you have it, joining
  players are told.
- A bot always has its own UUID. A player who joins with a bot's name takes that name over.
- A bot belongs to the player it was made for. Anyone who may have bots can ask the game master to have it do something
  ("bot, follow me"), but only its player, or someone with `almighty.undo.any`, can have it removed. A game master
  session may also remove the bots it made itself, whoever they were for.
- What a bot mines, builds or takes out of a chest is a player's work: no undo puts it back. Below the owner, a bot
  hitting another player, lighting explosives, setting fire or pouring a fluid waits for the owner's yes first.

## Who may use it

| Node | Default role | Allows |
|---|---|---|
| [`almighty.bots`](../reference/permission-nodes.md) | member | Bots in survival or adventure |
| [`almighty.bots.admin`](../reference/permission-nodes.md) | admin | Bots in creative or spectator, a mod's packets, skins, a bot without the marker |
| [`almighty.undo.any`](../reference/permission-nodes.md) | admin | Remove bots made for others |
| [`almighty.bots.disguise`](../reference/permission-nodes.md) | owner | Bots that look like players: no `[bot]` marker, or a name or skin of a player your server knows |

To let others disguise bots, lower the row in your own `config/almighty/rights/` file, for example `{"defaults":
{"bots.disguise": "admin"}}` ([Permission nodes](../reference/permission-nodes.md)).

## How to use it

- "Spawn a bot called Guide at spawn and have it walk new players to the village."
- "Have Guide come with me while I look for a place to build."
- "Have a bot fly the plane around the island."
- "Remove the bots."

[`/gm stop`](../reference/commands.md#gm-stop) stops the bots the game master runs for you. [`/almighty
pause`](../reference/commands.md#almighty-pause) stops every agent's bots, or one agent's, until `/almighty resume`;
[`/almighty stop`](../reference/commands.md#almighty-stop) removes them.

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `bots.max` | `8` | Most bots on the server at once (0 to 10 000) |
| `bots.marker` | `"[bot]"` | The marker before a bot's name in the tab list and chat; empty means `[bot]` |
| `bots.ms_per_tick` | `10.0` | Time per server tick for all bots together, in ms (1 to 40) |

## Limits

- `bots.max` bots at once (8). A bot costs the server as much as a player.
- Each join and leave of a bot is a line in everybody's chat, as a player's is; no setting turns these lines off.
- Nobody waits for a bot at night: people in their beds sleep it through while bots are up.
- A bot takes no player slot: `max-players` counts people only, and so do the number and the names in the server list.
  `/list` and the tab list show bots too. The whitelist is for people as well: enforcing or reloading it kicks no bot.
- All bots together take at most `bots.ms_per_tick` (10 ms) of each server tick.
  Past that they take turns: some skip a tick, as a player on a slow connection does, and move more slowly. However
  many bots the game master runs, they hold a tick for at most that time plus one bot's own tick.
- `bot_minutes` in `[quotas]` of `policy.toml` (240): minutes per hour the bots an agent spawned below the owner may be
  online; then a running bot is removed and new ones are refused ([Quotas](../admin/limits.md#quotas)).
- A bot's name is 3 to 16 Latin letters, digits or `_`, and cannot be the name of a player who is online.
- A bot on foot looks about 80 blocks ahead at a time, only over ground the server has loaded, and searches again as it
  walks. It does not swim under water, dig or build to get through, and does not look for another way round a door it may
  not open.
- A body wider or taller than a player's keeps to the middle of the blocks it walks on or flush with a wall. It takes
  steps, single jumps up and drops, but does not leap over gaps; neither does a player-sized bot.
- A bot follows or goes up to someone only in the same dimension, and not while it rides. On foot it follows someone who
  flies or dives from below or from the surface; in flight it follows them in the air too.
- On foot a bot steps over low blocks, those of mods too, and cannot tell which of a mod's blocks hurt.
- A bot spawned at a place waits up to 30 seconds for its chunks to load before it appears there, and does not move until
  the chunks around it are ready.
- Bots leave when the server stops. Ask the game master to keep one there after every start: a rule brings it back
  under the same name, where it was and with what it carried, and it begins what you asked for, not what it was in the
  middle of (asked by anyone below the owner, that lasts at most 7 days). With a permission plugin such as
  LuckPerms, a bot a player asked for comes back once that player has joined, if that is within an hour of the start.

See also: [Maps and views](views.md) · [Other mods](compatibility.md) · [Permission
nodes](../reference/permission-nodes.md) · [Performance](../admin/performance.md)
