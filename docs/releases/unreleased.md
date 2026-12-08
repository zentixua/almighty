# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Added

- Where to get help ([SUPPORT.md](https://github.com/zentixua/almighty/blob/main/SUPPORT.md)), a code of conduct, and
  issue forms for questions, feature requests, docs problems and private contact requests (a vulnerability or a conduct
  issue).

## Changed

- The documentation is organised by section (connect, administration, reference, help) under `docs/`, with every
  Russian page at the same path under `docs/ru/`. Store pages and release notes link the docs of their own release.
- The README is shorter and links the docs; voice setup and the measured load have pages of their own
  ([voice for owners](../features/voice.md), [voice for players](../players/voice.md),
  [performance](../admin/performance.md)).

## Fixed

- The docs said the GM host needs Node.js 20; it needs 22.12 or newer.
- The README and the FAQ said Almighty adds no packets; it has one optional channel, `almighty:ui`, for the voice
  client part.
- The tools page lost `<name>` placeholders and split tables at `|`; it now shows the tool text as the agent reads it.
