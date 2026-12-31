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
- A bot's answer says when a step came to nothing: an act the rights refused, a sign that is not open for it, a drop
  from an empty hand, flight where it may not fly. The blocks it broke are counted by what really broke, and a menu's
  items show their given names and lore.
- A bot's program can repeat and decide (`repeat`, `if`, `wait` until a condition), choose whom it means by a
  condition and keep results for later steps: a bot fights, guards or patrols for minutes on one call. Outside
  creative it takes what it carries in hand by name. A pause of its scope gives the keys back that were held.
- A bot's answer lists only steps that act, each with its place in `step`: a `wait` has no entry of its own any more.
