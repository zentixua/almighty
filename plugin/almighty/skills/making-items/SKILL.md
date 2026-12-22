---
name: making-items
description: "Making an item with its own look, sound and behaviour in Almighty (a lightning sword, a healing wand) - the resource pack, the marked item and the rule together, what differs between game versions, and one worked example."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/making_items.md by scripts/export_skills.py; edit the note, not this file. -->

# Making items

An item of your own is a vanilla item with a mark (`custom_data`), a look and sounds from a resource pack, and a rule that
answers the mark. The three meet in one name.

- **Look and sound**: `file {action: "write", path: "packs/items"}`, with `players: "all"` so that everyone sees the item, not
  only who asked. Keep every item in this one pack: each write replaces it, and each player's game reloads its resources
  once per write. To add an item, `read` the pack and write it back with the new files. `problems` in the answer names what
  players' games would not show; they say it nowhere else. Who declines the pack has a working item that looks like its
  base (1.21.1) or a purple-black cube (26.x).
- **Picture**: 16x16 PNG with transparency, drawn as rows of letters in a script. **Sound**: an event in
  `assets/gm/sounds.json` made of vanilla sounds with another `pitch` and `volume` needs no sound file; your own must be Ogg
  Vorbis.
- **Behaviour**: a rule whose `when` reads the mark works for whoever holds the item. An event shows an item as
  `{item, count, name, data}`, `data` being its `custom_data`; damage shows the `weapon`. A name is no mark: an anvil
  copies it.

## By version (`status {detail: ["world"]}` names it)

| | 26.x | 1.21.1 |
|---|---|---|
| the file that gives the look | `assets/gm/items/<name>.json` | `overrides` in `assets/minecraft/models/item/<base item>.json`, one list for all items of that base, numbers rising |
| on the item | `item_model="gm:<name>"` | `custom_model_data=<number>`; a number takes the last override not above it |
| `custom_name` | `{text:"...",italic:false}` | `'{"text":"...","italic":false}'` |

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
  'assets/gm/textures/item/lightning_sword.png': [base64: png.toByteArray().encodeBase64().toString()],
  'assets/gm/models/item/lightning_sword.json': json([parent: 'item/handheld', textures: [layer0: 'gm:item/lightning_sword']]),
  'assets/gm/sounds.json': json(['lightning_sword.strike': [subtitle: 'Lightning sword strikes', sounds: [[name: 'item/trident/thunder1', pitch: 1.6, volume: 0.8]]]])]
def give
if (gm.call('status', [detail: ['world']]).version.startsWith('1.21')) {
  files['assets/minecraft/models/item/diamond_sword.json'] = json([parent: 'item/handheld', textures: [layer0: 'item/diamond_sword'],
    overrides: [[predicate: [custom_model_data: 1], model: 'gm:item/lightning_sword']]])
  give = '''diamond_sword[custom_name='{"text":"Lightning Sword","italic":false}',custom_model_data=1,custom_data={gm_item:"lightning_sword"}]'''
} else {
  files['assets/gm/items/lightning_sword.json'] = json([model: [type: 'model', model: 'gm:item/lightning_sword']])
  give = '''diamond_sword[custom_name={text:"Lightning Sword",italic:false},item_model="gm:lightning_sword",custom_data={gm_item:"lightning_sword"}]'''
}
def pack = gm.call('file', [action: 'write', path: 'packs/items', text: json([players: 'all', prompt: 'The look and sound of new items', files: files])])
gm.command('give Alex ' + give)
def rule = gm.call('rule', [action: 'add', name: 'lightning-sword', on: 'LivingDamageEvent.Post', every: 10,
  when: ['source.weapon.data.gm_item': 'lightning_sword'], then: [
    [command: 'execute at {entity.uuid} run summon lightning_bolt ~ ~-12 ~'],
    [command: 'execute at {entity.uuid} run playsound gm:lightning_sword.strike player @a'],
    [command: 'damage {entity.uuid} 12 lightning_bolt']]])
[problems: pack.problems, rule: rule.name]
```

- The bolt is summoned 12 blocks down on purpose: it looks the same, and a bolt at the target burns the ground and hurts
  the one who swings.
- For half a second after a hit only what exceeds it hurts: 12 here adds 5 to the sword's 7.
- `damage ... by <player>` counts as that player's hit with the item in hand, so it would fire the rule again.
- `every` is one pause for all holders together.
- Events: a hit is `LivingDamageEvent.Post` on NeoForge, `ServerLivingEntityEvents.AFTER_DAMAGE` on Fabric; a right click is
  `PlayerInteractEvent.RightClickItem` or `UseItemCallback.EVENT`.

Taking it back: `build {undo_change: n}` of the script's change removes the rule, the unused item and, when nothing was
added to the pack since, the pack. A used item counts as changed and stays (`kept.player_parts`):
`clear @a *[custom_data~{gm_item:"lightning_sword"}]`, which reaches only those online.
