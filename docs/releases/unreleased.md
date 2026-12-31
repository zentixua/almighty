# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- You no longer wait while the game master is busy: if it does not get to your message within about three seconds, a
  copy of it that knows the whole conversation answers, and the work goes on ([While it
  works](../features/chat.md#while-it-works)).
- A message no longer interrupts the shortening of a long conversation with the game master, so the conversation stays
  quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- **One field of a file changes without sending the file again.** `file {action: "edit"}` sets fields of a JSON file
  (`set`) or replaces one passage of a text (`old` and `text`). Two game masters who change two fields of the same file
  no longer get in each other's way. Your own tables, such as the rights and the settings, take it too, with the same
  checks as before.
- **Nothing the agent asks for is left out in silence.** A tool, a build operation, a bot step, a message or a button
  that is given a field it does not take now refuses it by name. Before, a bot told to look and click in one step only
  looked, `keep` on a single block did nothing (it works now), and tool arguments sent as text ran the tool with none.
- **`act` in the compact profile speaks to everyone** when it names nobody; it looked for a player called "all".
- **A long answer cut short no longer invites running the work again.** For a script, a job or a command the note says
  how to read the rest without repeating it.
- **Calls and jobs are counted per scope alone.** The header `X-Almighty-Worker` and `?worker=` are gone: a call that
  names a `scope` has its own `calls_per_minute`, and so has each game master mind and helper. The setting
  `work.jobs_per_worker` is now `work.jobs_per_scope`, and one busy mind no longer uses up the others' jobs.
- **`/rpc` takes no `key` any more.** A script of yours that sent one gets 400: leave it out. After a timeout (504) look
  at `changes` before you repeat a call.
- **A new app can always sign in.** Requests without a key no longer count as wrong ones, so several apps behind one proxy
  or on one computer do not lock each other out of the sign-in.
- **A box has one name for its corners, `from` and `to`,** in every tool, in `gm.call` and on `/rpc` (the tools said
  `start` and `end`). On `/rpc`: `player {player}`, `see {who | eye}`, `look {direction}`, `client.run {on}`. Scripts
  and rules you kept that use the old names need the new ones; a refusal now names what a call was given and what it
  takes, for every tool and method, and a method refuses a parameter it does not know instead of ignoring it.
- **Scripts and rules read and write JSON** with Groovy's own `JsonSlurper` and `JsonOutput`
  ([Scripts and rules](../develop/scripts.md#game-objects)).
- **The first press of a button after a start works.** The time limit of a script leaves out what it does for the
  first time.
- **`script {on}` takes `wait`, `args` and a file** (`path`, `version`), as a script on the server does; `command
  {lines}` takes `wait`.
- **The game master can tell when a line is for another player.** With a line that did not call it, it sees what
  others had just said in chat, and stays silent when the line answers them ([Chat](../features/chat.md)).
- **One wish is answered by one voice:** the helper that takes over the work no longer says once more that it has begun.
- **Prepared areas nobody uses make room.** When `work.max_chunks` is reached, areas unused for 5 minutes give up
  their chunks, and whoever prepared them is told
  ([Configuration](../reference/configuration.md#configalmighty-commontoml)).
