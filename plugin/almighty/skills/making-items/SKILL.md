---
name: making-items
description: "Making an item with its own look, sound and behaviour in Almighty (a lightning sword, a healing wand) - the resource pack, the marked item and the rule together, what differs between game versions, and one worked example."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/making_items.md by scripts/export_skills.py; edit the note, not this file. -->

# Making items

An item of your own is a vanilla item with a mark (`custom_data`), a look and sounds from a resource pack, and a rule that
answers the mark. The three meet in one name.

- **Look and sound**: `file {action: "write", path: "packs/items"}`, the text `{"files", "players": "all", "keep": true}`: `all`
  so that everyone sees the item, not only who asked, and `keep` adds the files to the pack that is there (a null takes one
  out). Give each item a namespace of its own (`assets/<item>/...`), so that none writes over another's file. Each write
  reloads every player's resources, a few seconds of loading screen: send an item's files together. `problems` in the answer
  names what players' games would not show (absent: nothing found); they say it nowhere else. `game/pack` tells when a player's client has loaded it (`state`). Who declines the pack has a working item that looks like
  its base (1.21.1) or a purple-black cube (26.x).
- **Picture**: 16x16 PNG with transparency, drawn as rows of letters in a script. **Sound**: an event in
  `assets/<item>/sounds.json` made of vanilla sounds with another `pitch` and `volume` needs no sound file; your own must be Ogg
  Vorbis.
- **Behaviour**: a rule whose `when` reads the mark works for whoever holds the item. An event shows an item as
  `{item, count, name, data}`, `data` being its `custom_data`; damage shows the `weapon`. A name is no mark: an anvil
  copies it. A right click has the item at `itemStack.data`, a hit at `source.weapon.data`.

## By version and loader (`status {detail: ["world"]}` names both)

| | 26.x | 1.21.1 |
|---|---|---|
| the file that gives the look | `assets/<item>/items/<look>.json` | `overrides` in `assets/minecraft/models/item/<base item>.json`: one file for all items of that base, so `read` the pack first and add to its list, numbers rising |
| on the item | `item_model="<item>:<look>"` | `custom_model_data=<number>`; a number takes the last override not above it |
| `custom_name` | `{text:"...",italic:false}` | `'{"text":"...","italic":false}'` |

| `on` | NeoForge | Fabric |
|---|---|---|
| a hit | `LivingDamageEvent.Post` | `ServerLivingEntityEvents.AFTER_DAMAGE`, not for the killing blow |
| a right click | `PlayerInteractEvent.RightClickItem` | `UseItemCallback.EVENT` |

The item's path and `{entity.uuid}`, the one hit or the one who clicked, are the same on both.

## Example: a lightning sword

One script, so one undo. By default scripts and a marked item are the owner's to allow; without scripts send the three
calls yourself, the PNG as `base64`.

```groovy
def art = ['..............YW', '.............YWY', '............YWY.', '...........CWY..', '..........CWC...', '.........YWC....',
           '........CWC.....', '.......CWC......', '......YWC.......', '..D..CWC........', '..DDCWC.........', '...DDC..........',
           '...BDD..........', '..BB.DD.........', '.BB.............', 'BB..............']
def colors = [Y: 'ffe14d', W: 'ffffff', C: '6fe3ff', D: '5a3fa0', B: '7a4a21']
def raw = new ByteArrayOutputStream(), z = new java.util.zip.DeflaterOutputStream(raw)
art.each { row -> z.write(0); row.each { c -> z.write(colors[c] ? (colors[c] + 'ff').decodeHex() : new byte[4]) } }
z.close()
def png = new ByteArrayOutputStream(), out = new DataOutputStream(png)
out.write('89504e470d0a1a0a'.decodeHex())
[IHDR: '00000010000000100806000000'.decodeHex(), IDAT: raw.toByteArray(), IEND: new byte[0]].each { type, data ->
  def crc = new java.util.zip.CRC32(); crc.update(type.bytes); crc.update(data)
  out.writeInt(data.length); out.write(type.bytes); out.write(data); out.writeInt((int) crc.value)
}
def json = { new com.google.gson.Gson().toJson(it) }
def files = [
  'assets/lightning_sword/textures/item/sword.png': [base64: png.toByteArray().encodeBase64().toString()],
  'assets/lightning_sword/models/item/sword.json': json([parent: 'item/handheld', textures: [layer0: 'lightning_sword:item/sword']]),
  'assets/lightning_sword/sounds.json': json([strike: [subtitle: 'Lightning sword strikes', sounds: [[name: 'item/trident/thunder1', pitch: 1.6, volume: 0.8]]]])]
def server = gm.call('status', [detail: ['world']]), give
if (server.version.startsWith('1.21')) {
  files['assets/minecraft/models/item/diamond_sword.json'] = json([parent: 'item/handheld', textures: [layer0: 'item/diamond_sword'],
    overrides: [[predicate: [custom_model_data: 1], model: 'lightning_sword:item/sword']]])
  give = '''diamond_sword[custom_name='{"text":"Lightning Sword","italic":false}',custom_model_data=1,custom_data={gm_item:"lightning_sword"}]'''
} else {
  files['assets/lightning_sword/items/sword.json'] = json([model: [type: 'model', model: 'lightning_sword:item/sword']])
  give = '''diamond_sword[custom_name={text:"Lightning Sword",italic:false},item_model="lightning_sword:sword",custom_data={gm_item:"lightning_sword"}]'''
}
def pack = gm.call('file', [action: 'write', path: 'packs/items', text: json([players: 'all', keep: true, prompt: 'The look and sound of new items', files: files])])
gm.command('give Alex ' + give)
def hit = server.loader == 'fabric' ? 'ServerLivingEntityEvents.AFTER_DAMAGE' : 'LivingDamageEvent.Post'
def rule = gm.call('rule', [action: 'add', name: 'lightning-sword', on: hit, every: 10,
  when: ['source.weapon.data.gm_item': 'lightning_sword'], then: [
    [command: 'execute at {entity.uuid} run summon lightning_bolt ~ ~-12 ~'],
    [command: 'execute at {entity.uuid} run playsound lightning_sword:strike player @a'],
    [command: 'damage {entity.uuid} 12 lightning_bolt']]])
[problems: pack.problems, rule: rule.name]
```

- The bolt is summoned 12 blocks down on purpose: it looks the same, and a bolt at the target burns the ground and hurts
  the one who swings.
- For half a second after a hit only what exceeds it hurts: 12 here adds 5 to the sword's 7.
- `damage ... by <player>` counts as that player's hit with the item in hand, so it would fire the rule again.
- `every` is one pause for all holders together.

Taking it back: `build {undo_change: n}` of the script's change removes the rule, the unused item and the pack. A pack added to
since stays (`files.conflicts`): write the item's files as null with `keep`. A used item counts as changed and stays
(`kept.player_parts`): `clear @a *[custom_data~{gm_item:"lightning_sword"}]`, which reaches only those online.
