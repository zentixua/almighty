# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **A box has one name for its corners, `from` and `to`,** in every tool, in `gm.call` and on `/rpc` (the tools said `start` and
  `end`). On `/rpc`: `player {player}`, `see {who | eye}`, `look {direction}`, `client.run {on}`. Scripts and rules you kept that
  use the old names need the new ones; a refusal now names what a call was given and what it takes, for every tool and method,
  and a method refuses a parameter it does not know instead of ignoring it.
- **Scripts and rules read and write JSON** with Groovy's own `JsonSlurper` and `JsonOutput`
  ([Scripts and rules](../develop/scripts.md#game-objects)).
- **The first press of a button after a start works.** The time limit of a script leaves out what it does for the first time.
- **`script {on}` takes `wait`, `args` and a file** (`path`, `version`), as a script on the server does; `command {lines}` takes
  `wait`.
- **The game master can tell when a line is for another player.** With a line that did not call it, it sees what others had just
  said in chat, and stays silent when the line answers them ([Chat](../features/chat.md)).
- **One wish is answered by one voice:** the helper that takes over the work no longer says once more that it has begun.
- **Prepared areas nobody uses make room.** When `work.max_chunks` is reached, areas unused for 5 minutes give up their chunks, and
  whoever prepared them is told ([Configuration](../reference/configuration.md#configalmighty-commontoml)).
