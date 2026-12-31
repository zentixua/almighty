# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A program on a player's client can hand files up to the server by name, up to 8 MB each: a picture, a recording, a long
  table. They are files of the game master like any other, with a history and undo
  ([Programs on players' clients](../features/client-programs.md#what-it-can-do)).
- The game master sees a picture it keeps under `media/` when it reads the file, at the size it asks for, and reads a text
  there in pages.
