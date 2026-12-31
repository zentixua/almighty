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
- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. An operator given the wrong kind of value, such as `lt` with a text, is
  refused instead of never holding in silence.
- A rule can decide, repeat and wait, and use any tool of the game master: `if`, `repeat … until`, `wait`, `call`.
  What took a script, such as a raid in waves, a door that closes again or an answer that decides what comes next, is
  one rule now, within the rights of whoever it was made for.
- In a rule only the command that names a player the server does not know yet waits for the name; the steps after it go
  on at once.
- A rule's `limit` counts over restarts, and a firing skipped because its player is away, before it did anything, does
  not use it up. A rule whose time comes while it is paused catches up as its `missed` says instead of ending without
  having acted. A rule ends at its `ttl_hours`, not at the next event after them. A rule made without a name gets one,
  by which it can be removed.
- A rule can change an event, not only stop it: a blast that spares one house or, by the owner, a blow of a set strength
  (`alter`).
