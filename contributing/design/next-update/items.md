# Items the GM makes itself: look, sound, behaviour (#745)

**Superseded by #749**, which ran the live check on 1.21.1 and 26.3 with real clients. This file is what was known before.

**State: handed over.** The live check is now done in its own task. **No server or client was started for this file**,
so nothing below proves that a player sees the texture or hears the sound. It has the path on paper, what the code
does, the gaps found by reading, and a draft note. Base: main at b18cec2. Paths are below
`src/main/java/ua/zentix/almighty/`.

**What a player gets:** asked for "a storm wand", the GM makes an item with its own picture, sound and right-click
effect. **Verdict so far:** every step has a mechanism, so no new tool looks needed. Two small gaps are worth closing,
and one note is missing.

## The path

| Step | How today | Evidence |
|---|---|---|
| Pack from files | tool `file {action: "write", path: "packs/<name>", text}`; the text is JSON `{"files": {path: text or {"base64"}}, "players", "required", "prompt"}` | read: `mcp/Tools.java` (`fileLever`), `packs/Packs.java` (`zip`) |
| Push, undo, rejoin | pushed to its players, popped by undo, pushed again on join | **run**, server side only: `GmPacksGameTests` passed on 1.21.1-neoforge |
| Download by a client | the game port serves `/pack/<sha1>.zip` | read: `contributing/design/resource-pack-hosting.md` (tested there on 02.12) |
| Look | 1.21.1: a `custom_model_data` override in the base item's model. 26.x: the `item_model` component | read: client jars, below |
| Sound | `assets/<ns>/sounds.json`, then `/playsound <ns>:<name>` | assumed |
| Item | `/give` with components; undo takes it back | read: `give` is a journaled item command |
| Behaviour | a rule on the right-click event | read; not fired |

Versions differ in two ways (read from the client jars, `version.json` and the asset lists):

| | 1.21.1 | 26.1.2 | 26.3 |
|---|---|---|---|
| Resource pack format | 34 | 84.0 | 97.1 |
| `assets/minecraft/items/*.json` | 0 files | 1507 files | not counted |

So on 1.21.1 a look is an `overrides` entry in a vanilla item's model (vanilla's `bow.json` uses the same field), and on
26.x it is a file `assets/<ns>/items/<id>.json` that the item names in `item_model`. One pack does not serve both
without carrying both forms.

## Gaps found by reading

1. **A rule cannot recognise the item safely.** An item in an event's fields is shown as id, count and custom name only
   (`script/Json.java`, `stack`). The hidden mark an item carries (`custom_data`) is not shown, and an `item_name` is
   not
   shown either. A rule can then match only a custom name, which any player can copy on an anvil.
   - Works without code (assumed): let the command check the hand, `execute as {entity.name} at @s if items entity @s
     weapon.mainhand *[custom_data~{wand:"storm"}] run ...`. The rule then fires on every right click by anyone.
   - **Recommended, S (about 3 lines and a test):** add `custom_data` to `Json.stack` as `data`, so that
     `when: {"itemStack.data.wand": "storm"}` works. This widens an existing field; it is not a new lever.
2. **The GM must know the pack format number.** A pack without `pack.mcmeta` is refused with 400 (**run**, the same
   test), and nothing tells the GM the number. `packs/DataPacks.java:226` already writes it for datapacks.
   - **Recommended, S (about 15 lines):** when `files` has no `pack.mcmeta`, write the running version's own. Until
     then the note has to name the numbers.
3. **A new sound recording needs an encoder.** The game plays Ogg Vorbis, and the mod bundles no encoder. A GM whose
   host has a workspace may use one there if installed; otherwise it can only reuse vanilla sounds at another pitch
   through `sounds.json` (assumed). Not worth code.
4. **Pictures need code to draw them.** A PNG is binary, so it has to come from a script or the workspace. A script's
   own thread is not barred from Java's image classes by `ScriptGuard` (read), but this was not tried, and running
   such code is the owner's right by default. Groovy's JSON classes are not bundled, only the core.
5. **Pack, item and rule are three changes.** Undoing the pack alone leaves the item. On 1.21.1 it should then look like
   the plain item, on 26.x like the missing-model cube (assumed). A scope undoes them together, and `scope stop` ends
   the rule.
6. **Rights.** Putting a pack on players is an admin's right and a required pack the owner's (**run**,
   `gm_packs_rows`); rules need a builder by default (read, `rights/methods.json`).

## Draft note

For `data/almighty/almighty/notes/making_items.md`. **A draft: its examples have not been run.** Run each one on both
versions before it ships. It assumes gaps 1 and 2 stay open; if they are closed, drop `pack.mcmeta` and use `when`.

````markdown
---
name: making_items
description: Making your own item in Almighty - its look (a resource pack), its sound, its components, what it does on a right click, and taking it all back.
---

# Making an item of your own

An item of yours is an ordinary item with components, a pack that gives it a look and a sound, and a rule that gives
it behaviour. Open a scope first (`scope {action: "open", name: "storm-wand"}`): `scope undo` then takes back the pack
and the items, and `scope stop` ends the rule.

1. **Pack**: `file {action: "write", path: "packs/storm", text}`, the text a JSON object `{"files": {...}, "players":
   "all"}`. A file is text, or `{"base64": "..."}` for a PNG or an Ogg Vorbis sound. Paths are lowercase. Write the
   whole pack again under the same name to change it.
   - `pack.mcmeta`: 1.21.1 `{"pack": {"pack_format": 34, "description": ""}}`; 26.1.2 `{"pack": {"min_format": 84,
     "max_format": 84, "description": ""}}`; 26.3 the same with 97.
   - `assets/gm/textures/item/storm_wand.png` (16x16) and `assets/gm/models/item/storm_wand.json`:
     `{"parent": "minecraft:item/handheld", "textures": {"layer0": "gm:item/storm_wand"}}`.
   - 26.x: `assets/gm/items/storm_wand.json`: `{"model": {"type": "minecraft:model", "model": "gm:item/storm_wand"}}`.
   - 1.21.1: `assets/minecraft/models/item/stick.json`: the vanilla file plus `"overrides": [{"predicate":
     {"custom_model_data": 1}, "model": "gm:item/storm_wand"}]`. One file per base item: keep all your looks for it
     there.
   - Sound: `assets/gm/sounds.json`: `{"storm": {"subtitle": "Storm cracks", "sounds": ["gm:storm"]}}` with
     `assets/gm/sounds/storm.ogg`. Without a recording, reuse a vanilla one: `{"name":
     "minecraft:entity.lightning_bolt.thunder", "type": "event", "pitch": 1.6}`.
2. **Item**: mark it with `custom_data`, never by its name (anyone can rename an item on an anvil).
   - 26.x: `give Alex stick[item_model="gm:storm_wand",item_name="Storm Wand",custom_data={wand:"storm"}]`
   - 1.21.1: `give Alex stick[custom_model_data=1,item_name='"Storm Wand"',custom_data={wand:"storm"}]`
3. **Behaviour**: a rule on the right click. NeoForge `PlayerInteractEvent.RightClickItem`, Fabric
   `UseItemCallback.EVENT`; find the name and its fields with `rule {action: "types", query: "UseItem"}`. Its command
   checks the hand: `execute as {entity.name} at @s if items entity @s weapon.mainhand
   *[custom_data~{wand:"storm"}] run playsound gm:storm player @a ~ ~ ~`. `every` spaces the fires.
4. **Tell the player**: they are asked to accept the pack and may decline; then they see the plain item. Whoever joins
   later gets the pack by itself.
````

Shipping it also means regenerating the plugin's skills (`scripts/export_skills.py`) and adding the note's name to
`contributing/architecture/knowledge.md`.

## PRs, size, Artem's word

One PR, S: the note, `custom_data` in `Json.stack` with a test, `pack.mcmeta` written when absent with a test, and
changelog lines in both languages. Risk is low: one more field in events, one more accepted input.
Rejected: a "make item" tool, which would only repeat `file`, `command` and `rule`; bundling an Ogg encoder.
For Artem: nothing beyond agreeing to the two small widenings. My recommendation is yes to both.

## Not run

- No dedicated server, no bridge call, no client, on any version. The live run was queued and cancelled before start.
- No pack was built, so none was validated, statically or by a client. No texture, model or sound was loaded.
- No right-click rule fired; field names on Fabric (its `{entity.name}` too) and on 26.x were not checked.
- The command syntax in the draft note was not parsed by either version.

[spikes/items/](spikes/items/) holds the harness prepared for the live run, **unused so far**: `live.sh` (server plus a
real client under Xvfb), `nx.py` (calls the bridge's tools over MCP) and `client-runs.patch` (adds a client run to both
Gradle files). Paths inside are this session's. Xvfb and Mesa are present in this container, so a real client may be
possible; that was not tried.
