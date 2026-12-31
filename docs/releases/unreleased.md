# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Rules

- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. An operator given the wrong kind of value, such as `lt` with a text, is
  refused instead of never holding in silence.
