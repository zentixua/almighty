# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Rules

- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. An operator given the wrong kind of value, such as `lt` with a text, is
  refused instead of never holding in silence.
- A rule can decide, repeat and wait, and use any tool of the game master: `if`, `repeat … until`, `wait`, `call`. What
  took a script, such as a raid in waves, a door that closes again or an answer that decides what comes next, is one
  rule now, within the rights of whoever it was made for.
- In a rule only the command that names a player the server does not know yet waits for the name; the steps after it go
  on at once.
