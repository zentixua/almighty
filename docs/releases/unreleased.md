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
- A change of the time, the weather, a game rule, the difficulty or the world border answers the game master at once,
  not a second later: its answer names what it overrides, and a note tells the game master, once a setting, when
  another request changes it back within `consistency.global_window_seconds`. The setting
  `consistency.global_settle_ms` is gone. An agent connected without a mind has no notes: it reads the `global` event.
- A function the game master sends runs the same way for the owner as for everybody: line by line, with each line's
  own result, and undo now covers its lines that move with `execute`. A `return` that is reached ends it, below the
  owner too, and the answer says what it returned (`returned`). A command that fails for its last target only now says
  `partly`. The owner's is still checked whole before its first line and runs within one tick.
