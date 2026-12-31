# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Rules

- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. A condition that could never hold as written is refused instead of being kept in silence.
