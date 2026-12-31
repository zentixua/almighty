# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A long conversation with the game master is shortened in the next quiet moment after a message interrupted that, so it
  stays quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- An undo gives back what `clear` took from a player's cursor and crafting grid and what a command did to their ender
  chest, and takes back a gift that fell on the ground because the player had no room. Before, those items were lost or
  stayed, and nothing said so.
- An undo no longer removes a team or boss bar the game master made when someone has since changed any of its settings
  (name tags, collision, a colour, a style): it stays and is named among what was kept.
