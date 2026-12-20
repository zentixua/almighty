# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Changed

- A start after a crash or a forced stop is a normal start again: rules made below the owner run on `server/restart` as
  usual. Sorting out a crash is the owner's call.
- The lag guard is gone: Almighty no longer pauses rules, slows the game master or bots, or delays a reload while the
  server lags, since anyone able to lag the server could switch it off that way. Its budgets are
  [fixed](../admin/performance.md); the `lag_margin_ms`, `lag_hold_seconds` and `lag_pauses_rules` defaults, the
  `lag_guard` event and the `lag_guard` field of `status` are removed: delete those keys from `policy.toml` if you set
  them, or the policy is refused as having unknown keys.
- The game master's datapacks may hold start-up data (worldgen, dimension types, enchantments and the like) when you
  ask for it: it is the `code` kind, yours alone, and takes effect at the next start. A start such a pack breaks stops
  with the game's own message; removing the pack's folder from `<world>/datapacks` recovers it.
