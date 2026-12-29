# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
- Bots take no player's place. A server with bots no longer answers "The server is full!" while people's slots are
  free, and reloading the whitelist no longer kicks the bots. The server list counts and names people only
  ([Bots](../features/bots.md#limits)).
