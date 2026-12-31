# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **A client program can stand in any method of the player's game** and of its mods: hear a call, change its arguments
  or its answer, or leave it out (`game.hook`). It can also extend the game's classes with functions (`game.extend`),
  write an object's final fields, use functions the game made, be asked from the game's other threads, and use Java's
  zip, streams, digests and futures. What it gives the game never leads to the player's files, network, other programs
  or chat. Esc held for 3 seconds ends every program that does this.
- A long conversation with the game master is shortened in the next quiet moment after a message interrupted that, so it
  stays quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
