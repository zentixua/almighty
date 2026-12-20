# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Changed

- The game master can keep a far place running: `forceload add` sent as its own command line loads its chunks in the
  background first, then forces them, without a stall. It needs `world.rules` (yours by default); undo unforces only
  the chunks that call forced, and stopping the call's scope unforces them too. Inside a function or behind `execute`
  it is still refused, and the reason names this way.
- A start after a crash or a forced stop is a normal start again: rules made below the owner run on `server/restart` as
  usual. Sorting out a crash is the owner's call.
- The lag guard is gone: Almighty no longer pauses rules, slows the game master or bots, or delays a reload while the
  server lags, since anyone able to lag the server could switch it off that way. Its budgets are
  [fixed](../admin/performance.md); the `lag_margin_ms`, `lag_hold_seconds` and `lag_pauses_rules` defaults, the
  `lag_guard` event and the `lag_guard` field of `status` are removed: delete those keys from `policy.toml` if you set
  them, or the policy is refused as having unknown keys.
- `area` `prepare` with `ttl_seconds` 0 holds the area until it is released or its scope stops. The `work.max_chunks`
  ceiling now follows the server's heap (half of it at 512 KiB a chunk, at least 1500) instead of a fixed 4000, and
  `bots.max` goes up to 10 000.
- `save-off`, `save-all flush` and `tick rate` are no longer refused for every agent: the rights table decides them
  like other commands, by kind (`server.admin`: admins in the shipped profiles; `tick rate` is `world.rules`: builders
  and up in the friends and rp profiles, admins in the others; since undo cannot restore it, the owner is asked first
  where the profile says so).
  `gamerule randomTickSpeed` goes up to 4096 (was 100). A rule's `stop` command or a rule script's `gm.command('stop')`
  on its own line now stops the server through the countdown instead of being refused.
- A script call's own code may sleep, read and write files and start processes, since it runs on its own thread (when
  the script has no `gm.sync` block). Rules and `gm.sync` blocks still may not: the server waits for them.
- The game master's datapacks may hold start-up data (worldgen, dimension types, enchantments and the like) when you ask
  for it: it is the `code` kind, yours alone, and may act only from the next start. A start such a pack breaks stops
  with the game's own message; removing the pack's folder from `<world>/datapacks` recovers it.
- Game rules, server administration and code run only on a person's request, never on the game master's own
  initiative, even at an owner floor the preset gives it: unasked, its scripts run without `gm.sync` and it makes no
  rule with a script. To let your own app do this unasked, write `floor = "owner"` under its `[agents.<name>]`.
