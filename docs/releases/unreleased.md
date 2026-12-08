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
- New pages: a quick start, a first session and how it works ([Getting started](../start/README.md)); a page for
  players ([For players](../players/README.md)); one page per feature ([Features](../features/README.md)); privacy,
  costs, and backups and moving a server ([Server administration](../admin/README.md)); modpacks and uninstalling;
  getting help; a glossary; and, for developers, the bridge API, its methods, the command line and hand-written
  scripts and rules ([For developers](../develop/README.md)).

## Changed

- The documentation is organised by section (connect, administration, reference, help) under `docs/`, with every
  Russian page at the same path under `docs/ru/`. Store pages and release notes link the docs of their own release.
- The README is shorter and links the docs; voice setup and the measured load have pages of their own
  ([voice for owners](../features/voice.md), [voice for players](../players/voice.md),
  [performance](../admin/performance.md)).
- The settings reference says which settings apply at once and which only after a restart.
- The sign-in page and in-game messages about an app's own tools link
  [Safety and security](../admin/safety.md#your-apps-own-tools).
- The GM host's README in the release archive links the docs of that release.
- Links from the mod (the sign-in page; in-game messages, in the player's language) open the docs of the jar's own
  release; a jar built from `main` links `main`.
- The game master's private answers are easier to read: its name in colour, a gray "→ you", the text white and
  upright like any chat line; your own lines to it stay gray, so a new answer stands out.

## Fixed

- A script's calls (`gm.call`) and bot programs got texts over 4000 characters and lists over 1000 items cut short and
  acted on the cut: a settings change was lost, files were saved truncated, a large build was refused. What a script
  gives a call now arrives whole.
- A GM's helpers no longer share one call limit: a call without a worker name counts in the scope it acts in, so one
  helper's looping script no longer refuses its siblings' and the GM's calls, and cleaning up (`cancel`, releasing an
  area, removing a rule or a bot) counts only toward the agent's overall ceiling, so the loop can be stopped. The
  refusal names the scope.
- When the game master's model provider refused it for hours (a usage limit), players who wrote to it read only
  "thinking…" and then nothing. The GM host now learns when the limit lifts, waits until then, and each player whose
  message waits is told once in chat about how long, and that the message is kept; the same goes for the owner's hourly
  budget. A wait with no known end is told once it has lasted two minutes. Retrying a refused turn no longer hands the
  GM the waiting messages again: each retry added another copy of them, so the GM would have read the same question many
  times.
- Tools now keep their own promises: `events` waits at most 50 seconds like every other `wait` (at 60 it timed out
  before answering), a number given as text (`"88"`) is taken wherever a number is due, and listing a catalog kind
  takes the `offset` its answer hands back. Changing the mod's settings in words answers with each setting the edit
  changed, from what to what.
- The docs said the GM host needs Node.js 20; it needs 22.12 or newer.
- The README and the FAQ said Almighty adds no packets; it has one optional channel, `almighty:ui`, for the voice
  client part.
- The docs listed `/almighty check` among the commands every player may run; it needs operator level 4. The node
  table now has `observe.self`, `packs.write`, `file.settings` and `voice`.
- The FAQ said a player's request that could affect others waits for that player's confirmation; it waits only for the
  kinds the owner lists in `confirm_first`.
- Messages players see were quoted wrongly in the docs (the game master away or paused, not taking requests from a
  player, too many messages, an `[Undo]` click); the docs now quote the game's own text. The join notice is quoted as
  the game says it and is shown once, on a player's first join; the docs said every join.
- The docs left out that with voice on the server itself asks ElevenLabs for a one-time token on the owner's key.
- The docs said `reload` is refused for every agent; it is refused only inside a function or behind `execute`, and
  runs off the tick on its own line. A rule whose creator loses `almighty.rules` is held until they get it back, not
  stopped for good. The default typo-tolerant name is only "almighty".
- The errors reference now has 403 `for`, 403 `owner_only`, 405 `method_not_allowed` and 409 `conflict`.
- The Russian game text for `/gm leave` without a game used a wrong word for minds.
- The `script` tool's description and the scripts note gave an `area` example with 3-number corners, which the tool
  refuses; the example now uses `[x, z]` corners.
- The docs said `minds.person_budget_usd` applies at once; it applies to companions opened after the change.
- The policy reference listed a `version` key that `policy.toml` does not have. The Russian permission-node table
  named four default roles in English.
- The tools page lost `<name>` placeholders and split tables at `|`; it now shows the tool text as the agent reads it.
