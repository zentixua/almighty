# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- Players are no longer disconnected at the end of a long piece of work: the hover of its receipt shows the first
  actions and how many more there were. A line of the game master with a string too long for the game to send (over
  65,535 bytes) is refused to it instead of disconnecting its readers, and so is such text in its commands below the
  owner.
- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
