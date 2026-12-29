# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **What you decide for the server outlives a world.** The house norms and the profile you chose are now kept in
  `config/almighty/` (`norms.md`, `world.toml`): a new map starts with them, already set up. A world can still have its
  own ("on this map only: ..."), which wins there. The game master's answer says which one it wrote and how long it
  lasts. Norms and a profile a world already has keep holding in that world until you change them.
  [Setting the server up](../features/server-setup.md#house-norms)
- The game master knows that the block log may miss what another mod's own explosions removed.
- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
