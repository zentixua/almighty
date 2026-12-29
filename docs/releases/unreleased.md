# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Changed

- **What the game master learned outlives a map.** Its skills, notes and memory of players are now the server's, in
  `config/almighty/files/`; games and facts about places stay with their world. Before you update, move the old ones
  there once ([what to move](../install/updating.md#before-you-update)), or they are not read; an export made by an
  earlier version is refused, so export again. Erasing what it remembers about a player now covers every map
  ([Privacy](../admin/privacy.md#deleting-data)).
