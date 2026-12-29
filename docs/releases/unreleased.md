# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Fixed

- **Rolling back right after a big collapse puts all of it back.** The game master now waits until the logging mod has
  written every row, and its history answers say while that mod is behind. Before, it put back only what was already
  written and counted the rest as changed since ([Roll back what others
  did](../features/building.md#roll-back-what-others-did)).
