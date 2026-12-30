# Players' clients

What the game master can do on players' screens: by vanilla means on every client, and by programs on a client with our part.

## Without our part: what a plain client answers

Most of what a program shows, vanilla shows too (HUD from boss bars and pack fonts, dialogs, chest windows, a display entity as the
camera, `/posteffect`); the note `every_client` teaches it, with what replaces what for a player a call names in `without`.
Nothing of ours draws there: commands, `packs/` and rules do. Ours is only that rules hear the answers vanilla's own server
code receives and no loader hands on:

- **A dialog's button** (26.x): NeoForge's `CustomClickActionEvent`; on Fabric `CustomClickCallback`, fired by `CustomClickMixin`
  after our own long-text box, under the same names (`identifier`, `payload`), so one rule reads the same on both.
  A rule names our Fabric callbacks' arguments as they are written because the Fabric build keeps parameter names (`-parameters`).
- **A click in a window** (every version): `ContainerClickEvent` / `ContainerClickCallback`, fired by the common `ContainerClickMixin`
  where vanilla is about to act on the click, so every kind of it (shift, number keys, drop) is heard and a cancel leaves the items
  and shows the client its window again. Its place is the block the slot belongs to, if any: a rule below the owner cancels only there.
- **A resource pack loaded or not**: `game/pack` (`ResourcePackMixin`, `Packs.answered`), one event for each push, so a menu waits
  for its pictures. Only for packs the server sent that player.

NBT an event carries (a dialog's payload, an item's mark) is read by its fields (`script/Json.data`), the payload's whole decimals as whole numbers: a
slider sends 3 as 3.0. A payload that fits no command is an error told, never counted toward turning the rule off: any client can send one. A click on something shown is no act in the world (`GameEvents.click`): a rule that cancels it and does anything
else is not told to the player as having stopped them.

Tests: `GmRuleGameTests.aDialogsButtonReachesARule`, `aClickInAWindowReachesARule`, `GmPacksGameTests.aPackFollowsItsDocument`.
What the client itself shows is not testable there: the commands and scripts the note prints are run on plain clients of the oldest and
newest version when it changes.
