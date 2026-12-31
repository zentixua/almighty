# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A bot reads a menu's numbers, a mod's included: how far a furnace or a brewing stand is, what an anvil asks. It also
  sees what the buttons of an enchanting table, a stonecutter and a loom choose between. For programs that read `bot
  state`: `cost` is now `numbers.cost`, and `costs` is `cost` in each of `choices`.
- A bot presses buttons in its chat and answers dialogs (from 26.1), with its own rights and never beyond those of
  whoever drives it. Its press is never a person's yes: it answers none of the server's questions, gives nobody's
  consent and takes over nobody's held work.
- What an operator's level opens to a bot is bounded by whoever drives it: a command it types or presses there does no
  more than they could ask of the game master themselves.
