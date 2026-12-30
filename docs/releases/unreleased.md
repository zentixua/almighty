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
- **The owner's rules mean the same while the owner is away.** A rule made at an owner's request runs its commands as
  that owner from where they left, as everyone else's rules do; it used to run them as the game master at the event's
  place or the world spawn. Check your existing rules: one that counted on `~` being the event's place, which was so
  only while you were offline, now needs the event's own dimension and coordinates in the command
  ([how](../develop/scripts.md#rules)). One that would act on someone else in your stead (`@p`) waits until you are
  back; with a permission plugin, your rules' commands wait after every restart until you have joined once, so keep a
  nightly restart or an announcement in a rule file. Rule files, and rules nobody asked for, run as the game master at
  the event's place as before ([While the player is away](../features/scripts-and-rules.md#while-the-player-is-away)).
- A player can no longer have the game master stop, pause or resume what it runs for somebody else, or change its
  budget, by naming its scope: that needs `almighty.undo.any`, as removing one job, rule or bot does. Whoever a game
  was opened for still ends all of it, and so does the agent that opened it ([Who may use
  it](../features/games.md#who-may-use-it)).
- **A script can be a file.** The game master writes a script once and runs it by its path (`script {path, version,
  args}`) with other values each time, instead of sending the whole text again. A file somebody changed since that version
  does not run. The audit names the file and its version.
- **Code a script loads while it runs is checked too.** Text run with `evaluate`, such as a skill's helpers, now passes
  the same accident guard, has the same imports and stops when the script is stopped. `GroovyShell`, `GroovyClassLoader`,
  `GroovyScriptEngine` and `Eval`, which go past the guard, are refused: use `evaluate(text)`.
- **A script that waits no longer holds up the others.** `scripts.threads` now counts only scripts that compute when
  another wants to start. A battle that sleeps between rounds, waits for its calls or is paused takes no place.
- A rule that fills an event's place into its command works beyond ten million blocks too: `{entity.pos.0}` no longer
  comes out as `1.2E7`, which no command takes.
