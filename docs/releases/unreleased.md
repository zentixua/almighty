# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Before you update

- Delete `default_model` and the `[models]` table from the GM host's `host.toml`: the host no longer has them and does
  not start with a setting it does not know. To pin a model, set `ANTHROPIC_MODEL` in the host's environment
  ([Models](../reference/gm-host.md#models)).
- To have the host keep its Claude Code current, install the new `almighty-gm-host-update.service` and
  `almighty-gm-host-update.timer` from the release archive ([Keep Claude Code current](../install/gm-host.md#keep-claude-code-current)).

## Changed

- [Update Almighty](../install/updating.md) gives every step of updating the GM host: stop it, replace its build,
  delete settings the release removed, copy new systemd units, start it and check it; and updates the plugin in Claude
  Code with `claude plugin update`.
- The [GM host](../install/gm-host.md#keep-claude-code-current) keeps its Claude Code current by itself: a daily
  systemd timer installs the newest `0.3` Agent SDK and restarts the host only when something changed.
- Minds run on Claude Code's default model unless the game master names one; the host's `default_model` and `[models]`
  settings are gone. A game master may name any model Claude Code knows, and a name it refuses is reported
  on the `system` stream. Owners pin models with Claude Code's own `ANTHROPIC_MODEL` and `ANTHROPIC_DEFAULT_*_MODEL`
  ([Models](../reference/gm-host.md#models)).

## Fixed

- Below the owner, a `clone` of fire, a fluid or TNT and a summoned falling block carrying one now need the owner's
  yes, as placing that block does ([Undo](../admin/audit-and-undo.md)).
- Many moving bots can no longer hold the server back until the watchdog stops it: all bots together take at most
  [`bots.ms_per_tick`](../reference/configuration.md) (10 ms) of a tick and take turns past it. After a crash or a
  forced stop, the server starts with the [lag guard](../admin/safety.md) on, so rules made below the owner do not bring
  back on restart the work that stopped it.
- The comment on [`profile`](../reference/policy.md#agentsname) in a new `policy.toml`
  gives the right tool counts: full has 15 tools, compact 5.
