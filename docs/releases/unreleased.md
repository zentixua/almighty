# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A bot reads a menu's numbers, a mod's included: how far a furnace or a brewing stand is, what an anvil asks. It also
  sees what the buttons of an enchanting table, a stonecutter and a loom choose between. For programs that read `bot
  state`: `cost` is now `numbers.cost`, and `costs` is `cost` in each of `choices`.
- A bot presses buttons in its chat and answers dialogs (from 26.1), with its own rights; a button of the game master's
  works as if whoever drives the bot had asked for the same or, where they may do more than its sender, as if the sender
  had. Its press answers none of the server's questions, is no click of a player's own and takes over nobody's held work.
- What only an operator's level opens to a bot is bounded by whoever drives it: such a command, typed or pressed, does
  no more than they could ask of the game master themselves.
- A command behind a button meets, when somebody of a higher role clicks it, all that its sender's own command would:
  the zones and claims where it acts, others' work in progress, and the sender's quotas, which it takes from. A player
  ends what they allowed by a button of their own, whatever their role. A click says when the sender's quota is used up
  and whose answer it waits for.
- What the game master does on a request that came through an agent with lower limits keeps those limits in all
  it makes for it: a rule, a bot's program, a program on a client, a helper, and what they do later. A helper's
  instructions are changed only by a request that may do as much as the helper; any other reaches it as a message.
