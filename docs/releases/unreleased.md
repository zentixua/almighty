# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- The GM host acks a line exactly when the game master has read it, and a request ends as soon as the work for it does,
  also after a restart of the host. Long work of a helper stays cheaper, as its conversation is shortened by itself.
- The GM host tells people at the first refusal that the model provider is overloaded, limited or refuses the account, and
  Sonnet answers while the game master's own model is overloaded. A new model or effort works at once, and a server
  restart no longer restarts the game master's conversations. With a subscription, boxed minds use its one-hour cache
  and know when its limit resets; Claude Code's own model settings reach boxes too
  ([Models](../reference/gm-host.md#models)).
- A large box of blocks, a resource pack's items or a long file reaches a game master as the mod sent it. Claude Code used
  to save results over 50,000 characters to a file and show only their start, which a game master without file tools could
  not open. A datapack too long for one answer comes as the list of its files, and the game master reads them one by one.
- When two conversations change one long file, the later one is told to read it again, so it no longer merges from a
  text with its middle missing.
