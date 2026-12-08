# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Added

- Where to get help ([SUPPORT.md](https://github.com/zentixua/almighty/blob/main/SUPPORT.md)), a code of conduct, and
  issue forms for questions, feature requests, docs problems and private contact requests (a vulnerability or a conduct
  issue).
- Each release carries the GM host, built, with its plugin, example settings and systemd unit, as
  `almighty-gm-host-<version>.tar.gz` ([Install the GM host](../install/gm-host.md)).
- Install pages for a dedicated server, single-player and updating ([Install](../install/README.md)); a reference for
  every command, setting, `policy.toml` key, permission node, GM host setting, file and error code
  ([Reference](../reference/README.md)); troubleshooting by symptom and an FAQ ([Help](../help/README.md)).

## Changed

- The documentation is organised by section (connect, administration, reference, help) under `docs/`, with every
  Russian page at the same path under `docs/ru/`. Store pages and release notes link the docs of their own release.
- The README is shorter and links the docs; voice setup and the measured load have pages of their own
  ([voice for owners](../features/voice.md), [voice for players](../players/voice.md),
  [performance](../admin/performance.md)).
- The game master answers in chat at the length the moment needs: a confirmation in a few words, a report of finished
  work with its outcome first and the details when you ask, an explanation you asked for in full.
- The settings reference says which settings apply at once and which only after a restart.
- The sign-in page and in-game messages about an app's own tools link
  [Safety and security](../admin/safety.md#your-apps-own-tools).

## Fixed

- The docs said the GM host needs Node.js 20; it needs 22.12 or newer.
- The README and the FAQ said Almighty adds no packets; it has one optional channel, `almighty:ui`, for the voice
  client part.
- The docs listed `/almighty check` among the commands every player may run; it needs operator level 4. The node
  table now has `observe.self`, `packs.write`, `file.settings` and `voice`.
- The FAQ said a player's request that could affect others waits for that player's confirmation; it waits only for the
  kinds the owner lists in `confirm_first`.
- The tools page lost `<name>` placeholders and split tables at `|`; it now shows the tool text as the agent reads it.
