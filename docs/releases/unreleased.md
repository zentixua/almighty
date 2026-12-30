# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- The game master knows where you stand and which block or creature you look at when you say "here" or "this", and sees
  the game you are in as one game instead of a list of its parts.
- `/gm who` also shows what the game master is doing for you in the background ([/gm who](../reference/commands.md#gm-who)).
- The game master builds a whole structure in one go, however many operations it takes: the limit of 10,000 is gone, and
  one undo takes all of it back. `work.build_max_blocks` still bounds its size
  ([Limits](../features/building.md#limits)).
- A request of any length can wait for a yes: one over 1,000 characters used to be refused. The question tells what all
  of it does, names what is unusual in it (lava, TNT, a chest with contents) and says how long it is; `/almighty show`
  reads the exact text page by page ([Confirmations](../admin/permissions.md#confirmations)).
- The GM host acks a line exactly when the game master has read it, and a request ends as soon as the work for it does,
  also after a restart of the host. Long work of a helper stays cheaper, as its conversation is shortened by itself.
- A boxed mind without the `web` right, or with a `[workspace] domains` list, keeps to that at the model's provider too;
  only web search is not limited by the list ([GM host settings](../reference/gm-host.md)).
- The GM host tells people at the first refusal that the model provider is overloaded, limited or refuses the account, and
  Sonnet answers while the game master's own model is overloaded, or Opus where that model is Sonnet.
  A new model or effort works at once, and a server
  restart no longer restarts the game master's conversations. With a subscription, boxed minds use its one-hour cache
  and know when its limit resets; Claude Code's own model settings reach boxes too
  ([Models](../reference/gm-host.md#models)).
- The game master runs on Claude Code's default model and moves on to new ones by itself. If you want to choose, name a
  family or a model, and which models stand in while it is overloaded, or none: `model` and `fallbackModel` in the new
  `[claude_code]` table of `host.toml`, which passes any of Claude Code's own settings on to every mind
  ([`[claude_code]`](../reference/gm-host.md#claude_code)). Your variables for limits (`CLAUDE_CODE_MAX_…`) and for a task
  list now reach boxed minds too, and boxes start for a service whose bubblewrap is installed for its user only.
- **If you pay with a token from `claude setup-token`, boxed minds change their model.** Until now they ran on Claude
  Code's default for API keys (Opus), from this release on they run on its default for such a token (Sonnet). To keep
  Opus, write `model = "opus"` in `[claude_code]` of `host.toml` ([Models](../reference/gm-host.md#models)).
- What boxed minds spend is counted closer to the real cost, with the newer models' cheaper cache reads and the fee for
  web searches, in `budget_usd_per_hour` and the reports ([Set a budget](../admin/costs.md#set-a-budget)).
- A large box of blocks, a resource pack's items or a long file reaches a game master as the mod sent it. Claude Code used
  to save results over 50,000 characters to a file and show only their start, which a game master without file tools could
  not open. A datapack too long for one answer comes as the list of its files, and the game master reads them one by one.
- When two conversations change one long file, the later one is told to read it again, so it no longer merges from a
  text with its middle missing.
- Before Minecraft 26.4, a bot sent to a place someone had just passed through could hang there for good, its
  chunks never loading, while the server was busy making chunks. Players who stood still in such a place were affected too.
- A bot's first moments after a teleport no longer hold the server up to load the chunks around it.
- On Minecraft 26.x a bot's `walk_to` ends for its own reasons (`max_ticks`, another dimension) also while the bot's level
  is still loading.
- An undo right after a call's answer is no longer refused now and then as "still running".
- Rolling back from the logging mod's history: a chest left alone by a redo, because somebody had used it since, no longer
  drops out of later rollbacks once another rollback over the same place is undone.
- Rolling back, undoing that and rolling back again no longer leaves out torches and other blocks whose support the undo
  took away first: they were logged as broken by the world, and the next rollback took them for changed since.
  A large undo no longer drops such blocks as items either.
- Busy bots no longer push what people said out of the server's log. Past `streams.max_events` the stream with the
  most events loses its oldest, not whichever event is oldest; the count of missed events covers the gaps, and the files
  on disk shrink with the log.
- A player may have the named creatures the game master summoned at their request removed or changed as any unnamed
  mob, without a question to the owner. All other named creatures stay protected
  ([Rights by effect](../admin/permissions.md#rights-by-effect-world-profiles)).
- The game master is told when its long work ends (a build, an undo, a script, a picture) and no longer looks after it by
  the clock, so it goes on talking and answers sooner once the work is done.
- **What the game master learned outlives a map.** Its skills, notes and memory of players are now the server's, in
  `config/almighty/files/`; games and facts about places stay with their world. Before you update, move the old ones
  there once ([what to move](../install/updating.md#before-you-update)), or they are not read; an export made by an
  earlier version is refused, so export again. Erasing what it remembers about a player now covers every map
  ([Privacy](../admin/privacy.md#deleting-data)).
- **Large builds are several times faster**, as are undos and other work on the world: they use the time the server
  would sleep between ticks, and take no more of a tick than before. A script starts and ends at once also while a
  large build runs. On Minecraft 26.x an empty server that has paused itself answers the game master, wakes while the
  game master works and pauses again afterwards ([Performance](../admin/performance.md#the-servers-tick)).
- **A script can be a file.** The game master writes a script once and runs it by its path (`script {path, version,
  args}`) with other values each time, instead of sending the whole text again. A file somebody changed since that version
  does not run. The audit names the file and its version.
- **Code a script loads while it runs is checked too.** Text run with `evaluate`, such as a skill's helpers, now passes
  the same accident guard, has the same imports and stops when the script is stopped. `GroovyShell`, `GroovyClassLoader`,
  `GroovyScriptEngine` and `Eval`, which go past the guard, are refused: use `evaluate(text)`.
- **A script that waits no longer holds up the others.** `scripts.threads` now counts only scripts that compute when
  another wants to start. A battle that sleeps between rounds, waits for its calls or is paused takes no place.
