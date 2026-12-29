# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- Scripts can use modded objects whose class names a client-only class: inherited and interface methods, their
  properties and public fields work, and for the rest the error says why and shows the way. A mistyped property on
  such an object or on one a mixin extended is now said as "No such property" instead of a class loading error.
- Scripts may read region files, and do anything with a copy of a world in another folder. Only writing the running
  world's own region files is refused, by the place of the file and not by its name.
- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
