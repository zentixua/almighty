# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- The game master knows where you stand and which block or creature you look at when you say "here" or "this", and sees
  the game you are in as one game instead of a list of its parts.
- `/gm who` also shows what the game master is doing for you in the background ([/gm who](../reference/commands.md#gm-who)).
- The GM host acks a line exactly when the game master has read it, and a request ends as soon as the work for it does,
  also after a restart of the host. Long work of a helper stays cheaper, as its conversation is shortened by itself.
- The GM host tells people at the first refusal that the model provider is overloaded, limited or refuses the account, and
  Sonnet answers while the game master's own model is overloaded. A new model or effort works at once, and a server
  restart no longer restarts the game master's conversations. With a subscription, boxed minds use its one-hour cache
  and know when its limit resets; Claude Code's own model settings reach boxes too
  ([Models](../reference/gm-host.md#models)).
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
- Busy bots no longer push what people said out of the server's log. Past `streams.max_events` the stream with the
  most events loses its oldest, not whichever event is oldest; the count of missed events covers the gaps, and the files
  on disk shrink with the log.
- A player may have the named creatures the game master summoned at their request removed or changed as any unnamed
  mob, without a question to the owner. All other named creatures stay protected
  ([Rights by effect](../admin/permissions.md#rights-by-effect-world-profiles)).
- **What the game master learned outlives a map.** Its skills, notes and memory of players are now the server's, in
  `config/almighty/files/`; games and facts about places stay with their world. Before you update, move the old ones
  there once ([what to move](../install/updating.md#before-you-update)), or they are not read; an export made by an
  earlier version is refused, so export again. Erasing what it remembers about a player now covers every map
  ([Privacy](../admin/privacy.md#deleting-data)).
- An undo says exactly what it did. Undoing a whole game or task (and `/almighty undo since`) counts everything that stayed
  because it changed since, such as a sword someone has used, and names what it could not reach or never recorded; until
  now it counted blocks only. `[Undo]` in chat tells you too when part of the change was never recorded.
- Undo puts scores back: what the game master set, added or reset on a scoreboard returns to what it was, unless it
  changed since. `/almighty check` names the online players whose scores a command changes
  ([what undo puts back](../features/building.md#what-undo-puts-back-and-what-it-cannot)).
- Undo takes back what `/place template` built, chests that stood there included. The template's entities stay.
- A chest nobody has opened yet spills no loot when the game master's `fill`, `setblock` or `/place template` replaces it, so
  after an undo its loot is there once, not twice.
- **A script can be a file.** The game master writes a script once and runs it by its path (`script {path, version,
  args}`) with other values each time, instead of sending the whole text again. A file somebody changed since that version
  does not run. The audit names the file and its version.
- **Code a script loads while it runs is checked too.** Text run with `evaluate`, such as a skill's helpers, now passes
  the same accident guard, has the same imports and stops when the script is stopped. `GroovyShell`, `GroovyClassLoader`,
  `GroovyScriptEngine` and `Eval`, which go past the guard, are refused: use `evaluate(text)`.
- **A script that waits no longer holds up the others.** `scripts.threads` now counts only scripts that compute when
  another wants to start. A battle that sleeps between rounds, waits for its calls or is paused takes no place.
