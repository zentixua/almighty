# Maps and views

English · [Русский](../ru/features/views.md)

The game master sees the world in pictures: a top-down map, a side view of a box, or the view through a player's, a
bot's or a creature's eyes. It uses them to find a place, check its work before it says it is done, and answer questions
about what is where.

![A first-person picture from a bot standing above an airfield with an airliner](../images/views-eye.png)

## What it can do

| View | What it shows |
|---|---|
| Map | A place from above, like a vanilla map, north up, with a chunk grid; players and bots as coloured squares. It can look under a ceiling from a given height (caves, the Nether). Also in numbers: the height and the top block of each spot, so the game master knows the ground before it builds. |
| Side view | A box seen from one side (north, south, east, west, above or below), nearer blocks brighter. |
| Blocks | A box as text, in the same layer format a build takes, so the game master can compare a place before and after or copy it. In a box too large to write out, how many of each block stand there, or where certain ones are ("is anything still burning in the arena?"). What is in chests and on signs is shown beside them when asked, and a place can be compared with another or with a [saved one](building.md): only the differences are listed ("what is missing from the arena?"). |
| Eyes | What a player, a bot or any creature sees, or a free camera at any point: the picture with light and time of day, what is under the crosshair, the creatures around with their direction and whether they are visible, and the sounds a bot heard. |
| Creatures and things | Players, creatures, items on the ground, vehicles and ships, near a place or everywhere, chosen by anything about them and shown with what was asked: "who of the red team is riding, and how much health do they have?", "is there a named horse near the stable?". What a mod keeps about its creatures can be asked too. |
| History | Who placed, broke, took or put what in a box, and when, from the log of a [logging mod](compatibility.md#world-history) the server has: players, explosions, commands. The answer says when that mod is still writing and the newest may be missing. |

![A top-down map of the same airfield with a chunk grid](../images/views-map.png)

![A side view of the airliner and the hangar behind it](../images/views-look.png)

Views work in every dimension, mods' included. Only loaded chunks are drawn; the rest is a grey checkerboard (or `?` in
the block text). For a place where no player is, the game master loads it in the background first, without ticking it.

## Who may use it

| Node | Default role | Allows |
|---|---|---|
| [`almighty.observe.world`](../reference/permission-nodes.md) | guest | Maps, side views, block text, a bot's eyes and a free camera |
| [`almighty.observe.self`](../reference/permission-nodes.md) | guest | The requesting player's own eyes (and, for a mind, those of the player it works for) and their own history; in a box wholly inside a claim they belong to, the history of blocks and containers by anyone |
| [`almighty.observe.players`](../reference/permission-nodes.md) | admin | Another player's eyes, and where other players are: their markers on a map, players seen from a free camera or through a player's own eyes; everyone's history |
| [`almighty.area`](../reference/permission-nodes.md) | builder | Load a distant place to look at it |

Without `almighty.observe.players`, a map marks only bots, and other players are left out of what a camera or a
player's own eyes see and of a list of creatures, as riders and owners too, and the answer says so; choosing creatures
by who rides or owns them, or by their team, needs it. What the game or a mod saves about a creature may name players,
so asking for that needs it too. A rule is refused such a list instead, unless it names a type that no player is and
asks for no riders, owners or teams: it goes by the answer alone and would take it for "nobody is here".

What chests and signs hold is read as `/data get block` reads it: with the right to commands (`almighty.command`), and
below the owner not from a container in a claim where the asking player may not build, nor where a zone forbids
commands; the answer says how many were left out and why. Comparing with a saved place needs `almighty.build`, as
laying it down does.

## How to use it

- "Show me a map of spawn."
- "Look at my house from the south: is the roof finished?"
- "What do I see right now?"
- "Who emptied my chest last night?"
- "Find the village west of here and tell me how far it is."

The pictures go to the game master's agent, not to the players; it answers in chat with what it saw. The tools behind
them are in [Tools](../reference/tools.md#view) (in English, as the agent reads them).

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `work.ms_per_tick` | `3.0` | Time per server tick that builds, undos and pictures get however busy the server is, in ms |

## Limits

- Cost to the server: a picture is drawn in portions within the game master's share of each tick, shared with builds and
  undos, and compressed off the server thread. Looking never changes the world
  and loads no chunk by itself.
- Cost to the agent: a picture is scaled to about 512 pixels on its longer side; each one the agent reads takes room in
  its model's context. The game master can ask for the text alone (the map's legend, the eyes' description).
- Map: at most 1,024 blocks per side, drawn at most 512 cells wide (one cell covers several blocks on a larger map).
- Map in numbers: up to 64 by 64 cells; on a larger map one cell covers several blocks and shows one column of them.
- What blocks hold: 64 blocks in one answer, only in a box small enough for block text; no search through every chest.
- Comparing: as many blocks as one build may have (`work.build_max_blocks`); blocks alone, not what is in chests.
- Side view: a face of at most 256 × 256 blocks, at most 256 blocks deep, 4,000,000 blocks in all.
- Block text: at most 64 blocks along each side, 32,768 blocks in all. Counting and finding blocks: up to
  1,024 × 1,024 blocks at full height; the first 64 places of each block are listed, 1,024 in all.
- Eyes: a picture of 224 × 126 by default, up to 480 × 270; sight 96 blocks by default, up to 256; creatures listed
  within 48 blocks, up to 128.
- History: only since the logging mod was installed; about 100 entries in one answer (a whole explosion is a few), then
  the next page. The game master's own builds are not in the log: the answer names those changes beside it.

See also: [Building and undo](building.md) · [Bots](bots.md) · [Performance](../admin/performance.md) ·
[Tools](../reference/tools.md#view)
