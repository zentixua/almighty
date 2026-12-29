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
- A boxed mind's calls to the model carry only the tools the mind has: its own, and with the `web` right the model
  provider's web search too ([Safety](../admin/safety.md#your-apps-own-tools)).
