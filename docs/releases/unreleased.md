# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- You can ask to undo only part of what the game master did, by person, place and time: "take back what you did for
  Petya in the arena before nine". It can list first what that would undo ([Games](../features/games.md#how-to-use-it)).
- For agents: `select` of `scope undo` is now `{from, to, dimension, since, until, between, where}`, and `scope list`
  takes it too and answers with the one to undo by. `since` counts seconds back, no longer epoch milliseconds, and `kind`
  is a condition in `where` ([Tools](../reference/tools.md#scope)).
- A rollback of what others did that waited for a yes counts its time from when it was asked, not from when it was
  allowed: it takes back what whoever allowed it read about.
