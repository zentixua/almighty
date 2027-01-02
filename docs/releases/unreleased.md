# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **One command installs Almighty and its game master host,** with nothing to install beforehand: run it in the
  server's folder, answer how you pay for Claude, start the server. The same command updates it, and `--remove` takes it
  away. For a rented panel it makes one archive to upload. The `npx` command is gone ([Installation](../install/README.md)).
- **A client program can stand in any method of the player's game** and of its mods: hear a call, change its arguments
  or its answer, or leave it out (`game.hook`). It can also extend the game's classes with functions (`game.extend`),
  write an object's final fields, use functions the game made, be asked from the game's other threads, and use Java's
  zip, streams, digests and futures. What it gives the game never leads to the player's files, network, other programs
  or chat. Esc held for 3 seconds ends every program that does this.
- A sentence a program brought into the game and the player takes into the chat line with Tab counts as the program's: it
  is not sent in the player's name. A single name or id from the list is the player's own choice, as before.

## Fixed

- **`/almighty minds` gives the command that starts the GM host again** while none is connected, and links in the mod
  open the docs of its own version. In 1.0.0-alpha.7 it called itself a development build and linked the docs of `main`.
