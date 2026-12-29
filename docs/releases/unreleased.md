# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- When the game master looks for a biome or a structure (`locate`), the server no longer freezes: it searches off the
  tick, and the game master gets the place when it is found. Inside a function, a rule or behind `execute store`, where
  the search would hold the game, it is refused with the way that works
  ([Safety](../admin/safety.md#what-protects-the-server)).
- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
