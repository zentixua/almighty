# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **A client program can stand in any method of the player's game** and of its mods: hear a call, change its arguments
  or its answer, or leave it out (`game.hook`). It can also extend the game's classes with functions (`game.extend`),
  write an object's final fields, use functions the game made, be asked from the game's other threads, and use Java's
  zip, streams, digests and futures. What it gives the game never leads to the player's files, network, other programs
  or chat. Esc held for 3 seconds ends every program that does this.
