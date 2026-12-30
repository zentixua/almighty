---
name: every-client
description: "What a game master can put before any player with no mod on their client - a picture on a wall, a HUD, menus with buttons, a text field, a cutscene camera, screen effects, held keys, sounds, animated models, a clickable board - with the exact form for 1.21.1 and 26.x, and what replaces a client program for the players named in \"without\"."
---

<!-- The same text as the file notes/almighty/every_client.md on the server. Generated: scripts/export_skills.py. -->

# What every client can do

A plain client shows all of this by commands, a resource pack (`packs/<name>`, see `making_items`) and rules. `status {detail:
["world"]}` names the version. Try a command once and read its error: vanilla renames fields between versions.

| A client program would | Every client | 1.21.1 | 26.x |
|---|---|---|---|
| draw a HUD | a boss bar's name with pictures from a pack font; sidebar, action bar | yes | yes |
| open a panel with fields | a dialog | no: a chest window, an anvil for text | yes |
| hear a button | a rule on the click | window | dialog, window |
| fly the camera | a display entity as the camera | yes | yes |
| tint, blur or distort the screen | `/posteffect` | no: `effect` (darkness, nausea, blindness) | from 26.3 |
| hear keys | movement keys only | while riding | always |
| show a picture | on a wall, or a map in the hand: "A picture" below | yes | yes |
| draw in the world | `text_display`, `item_display`, `block_display`, `interaction` | yes | yes |
| play sounds, stop them | `playsound`, `stopsound`, a pack's `sounds.json` | yes | yes |

Nothing replaces these: a layout of your own, the mouse, other keys, hover, an answer sooner than the ping, a window whose
content changes while it stays open (a dialog is sent again whole and forgets what was typed), and settings, frame rate or mods
of that player. Say so instead of a poor copy.

## A picture
Give it a name first: `file {action: "write", path: "media/cat.png", text: {"url": "https://..."}}`: the server fetches it, and the answer says what came
or why not (`{"base64": "..."}` for one you made). Then, for everybody, with nothing to install, accept or load:
```
build {picture: {file: "media/cat.png", at: [10, 70, 4], facing: "north", wide: 4}}
```
It hangs on that wall as maps, across restarts; the answer shows it as it hangs there. Its `maps` are ids for the hand of somebody far from any wall
(`item replace entity Alex weapon.offhand with filled_map[map_id=12]`, their item there put back after), its `tag` names the frames
(`kill @e[tag=picture_12]`), its `change` takes it down. About 128 pixels a block and the maps' own few colours: write words large. One that moves is a page
(`client_pages`) for those with the client part; on a wall it is one picture a scene. On the screen itself, over the game, only a pack's font (next) or a page does it.

## Pictures of a pack: HUD, menus
Send the pack, then wait for it: `game/pack` tells `{player, pack, state: loaded|declined|failed}`; a rule on it with
`{"state": "loaded"}` opens the menu. Without the pack the letters below show as squares: whoever declined gets plain text.

A font makes letters of pictures and moves the pen: `assets/<ns>/font/ui.json`
```
{"providers": [{"type": "bitmap", "file": "<ns>:font/panel.png", "ascent": 8, "height": 34, "chars": ["\ue000"]},
               {"type": "space", "advances": {" ": 4, "\uf001": -8, "\uf002": -112}}]}
```
The picture lies in `assets/<ns>/textures/font/panel.png`; `ascent` is how far it stands above the line and never exceeds `height`; a
letter is as wide as its picture plus 1; a negative advance writes back over it. A list of texts takes its first element's style, so begin it with `""`.

## HUD
```
bossbar add gm:hud "HUD"
bossbar set gm:hud players Alex
bossbar set gm:hud name ["",{"text":"\ue000\uf002","font":"gm:ui"},{"text":"Gold 120","color":"gold"}]
```
Every change is one more `set ... name`; the text stays centred, so keep its width. An empty picture (182x5) at
`assets/minecraft/textures/gui/sprites/boss_bar/white_background.png` and `white_progress.png` hides the bar (colour white, the default). One bar
per player for own numbers. Sidebar without red numbers: `scoreboard players display numberformat <name> <objective> blank`,
its text `scoreboard players display name <name> <objective> <text>`.

## A dialog (26.x)
```
dialog show Alex {type:"multi_action",title:"Smith",body:[{type:"item",item:{id:"diamond_sword"},description:"Sword, 5 gold"}],
 inputs:[{type:"number_range",key:"n",label:"Amount",start:1,end:64,step:1,initial:3},{type:"text",key:"note",label:"Note"},
  {type:"boolean",key:"wrap",label:"Gift wrap"},{type:"single_option",key:"metal",label:"Metal",options:[{id:"iron",display:"Iron"},{id:"gold",display:"Gold"}]}],
 after_action:"close",actions:[{label:"Buy",action:{type:"dynamic/custom",id:"gm:shop",additions:{shop:"smith"}}}]}
```
The button's rule: `on` `CustomClickActionEvent` (NeoForge) or `CustomClickCallback` (Fabric), `when` `{"identifier": "gm:shop"}`, then
`{player.name}` and what was filled in: `{payload.n}`, `{payload.note}`, `{payload.metal}`, `{payload.shop}`; a tick box sends 1 or 0.
Send it as one line. `dialog clear Alex` closes it. The payload is what that player's client says, dialog open or not: check in `when` what
you fill in (`"payload.n": {"gt": 0}`, `"payload.metal": {"in": ["iron", "gold"]}`), and take prices and balances from the server.

## A window of buttons (every version)
Items in a chest window, each marked, fill every slot (an empty one takes a player's own item). A rule answers the mark, whatever the kind of click, and
`cancel` keeps the item there: `on` `ContainerClickEvent` (NeoForge) or `ContainerClickCallback` (Fabric), `when`
`{"itemStack.data.menu": "shop"}`, `then` `["cancel", {"command": "..."}]`, with `{entity.name}`, `{itemStack.data.buy}`, `{slot}`, `{type}`
(`PICKUP`, `QUICK_MOVE` with shift, ...). Without its rule the window gives its items away, and a rule with commands can be turned off: give
it `priority: 10` and put a second rule with the same `when` and only `"cancel"` behind it, and show things worth nothing where you can. A real chest's
click has its block in `pos` (a double chest's has none); below the owner a rule cancels only there. Opening one needs a script (owner's by default):
```groovy
def json = { new com.google.gson.Gson().toJsonTree(it) }
def old = gm.call('status', [detail: ['world']]).version.startsWith('1.21')
def text = { old ? json(it).toString() : it }   // a text on an item: 1.21.1 keeps it as a JSON string
def button = { id, name, does -> [id: id, count: 1, components: ['minecraft:custom_name': text([text: name, italic: false]),
  'minecraft:custom_data': [menu: 'shop'] + does]] }
def slots = (0..<27).collectEntries { [it, button('gray_stained_glass_pane', '', [:])] }
slots[11] = button('diamond_sword', 'Sword, 5 gold', [buy: 'sword'])
gm.sync { server, g ->
  def as = { codec, value -> codec.parse(server.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), json(value)).getOrThrow() }
  def box = new net.minecraft.world.SimpleContainer(27)
  slots.each { slot, item -> box.setItem(slot, as(ItemStack.CODEC, item)) }
  g.player(args.who).openMenu(new net.minecraft.world.SimpleMenuProvider({ id, inv, p -> net.minecraft.world.inventory.ChestMenu.threeRows(id, inv, box) },
    as(net.minecraft.network.chat.ComponentSerialization.CODEC, ['', [text: '\uf001\ue001\uf003', font: 'gm:ui', color: 'white'], 'Smith'])))
}
```
Call it with `sync_ms: 500`. A title may hold a picture of the whole window (176x166, `ascent` 13, 8 back before it, 169 back after). A text field on 1.21.1 is
an anvil: `new net.minecraft.world.inventory.AnvilMenu(id, inv, net.minecraft.world.inventory.ContainerLevelAccess.NULL)` in the same call, a marked paper put in with
`containerMenu.getSlot(0).set(...)`; the click on slot 2 has the typed text as `{itemStack.name}`.

## Camera
`summon item_display <x> <y> <z> {Tags:["cam"],teleport_duration:59,Rotation:[<yaw>f,<pitch>f]}`, then `tp @e[tag=cam,limit=1] <x> <y> <z> <yaw> <pitch>`: it glides
there in 59 ticks (the most). Put the player behind it by script, keeping their mode; they cannot move or leave:
`gm.sync { server, g -> def p = g.player('Alex'); p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCameraPacket(cam)); 1 }`, `cam` being the entity
(`p.level().getEntity(UUID.fromString('...'))`), and `p` itself to give the view back: do that at the end, in a rule too, or they stay there. They stand unprotected
meanwhile. By commands alone: `gamemode spectator Alex`, `spectate @e[tag=cam,limit=1] Alex`, and their mode back at the end; sneak leaves it.
The camera must be within the player's own view distance.

## Screen effects (26.3 on)
`posteffect add Alex minecraft:creeper` (also `invert`), `posteffect clear Alex`. Your own is `assets/<ns>/post_effect/<name>.json` in a pack, by the
game's own as a model. The server never learns whether it showed.

## Held keys
From 26.3: `execute as Alex if predicate {type:"entity_properties",entity:"this",predicate:{"type_specific/player":{input:{jump:true}}}} run ...`
(26.1.2: `condition` for `type`, and `type_specific:{type:"player",input:{...}}`); keys `forward`, `backward`, `left`, `right`, `jump`, `sneak`, `sprint`. In a rule's
script on `tick:2`: `player.lastClientInput.jump()`. 1.21.1: only while they ride (`ride Alex mount <entity>`, an `item_display` does): `player.zza` (forward above 0),
`xxa` (left above 0), `jumping`.

## In the world
- Board: `summon text_display <x> <y> <z> {billboard:"fixed",Rotation:[180f,0f],text:...}` (1.21.1: the text is a JSON string `'{"text":"..."}'`), and over its button
  `summon interaction <x> <y> <z> {UUID:[I;1,2,3,4],width:1.6f,height:0.5f,response:true}`. Rule: `PlayerInteractEvent.EntityInteract` with `target.uuid` (Fabric
  `UseEntityCallback`, `entity.uuid`) `00000001-0000-0002-0000-000300000004` and `hand` `MAIN_HAND`.
- Motion without a tick of yours: `data merge entity <display> {start_interpolation:0,interpolation_duration:20,transformation:{scale:[3f,3f,3f]}}`; a creature is several
  displays riding one, each with its part of the model. A texture moves by itself with `<picture>.png.mcmeta` `{"animation": {"frametime": 3}}` beside frames
  stacked in one picture.
- `playsound <ns>:<event> master Alex ~ ~ ~`: only near its place; for one far away `execute at Alex run playsound ...`.
