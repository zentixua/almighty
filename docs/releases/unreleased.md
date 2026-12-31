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
- A bot's first moments after a teleport no longer hold the server up to load the chunks around it, nor does a
  bot that speeds up at the edge of a chunk still being made.
- On Minecraft 26.x a bot's `walk_to` ends for its own reasons (`max_ticks`, another dimension) also while the bot's level
  is still loading.
- A bot on foot gets over a low block that fills a narrow passage as a player does: a bed, a lantern, a hopper, a Create
  seat or shaft, a mod's chest. Before, `walk_to` ended with `no way found` unless there was a way round.
- A bot in creative flight goes to a player and follows them with `walk_to`, in the air too. Before, it refused.
- An undo right after a call's answer is no longer refused now and then as "still running".
- Rolling back from the logging mod's history: a chest left alone by a redo, because somebody had used it since, no longer
  drops out of later rollbacks once another rollback over the same place is undone.
- Rolling back, undoing that and rolling back again no longer leaves out torches and other blocks whose support the undo
  took away first: they were logged as broken by the world, and the next rollback took them for changed since.
  A large undo no longer drops such blocks as items either.
- An undo no longer loses vines, rails on a slope and other blocks held by one beside them: they came off when they were
  put back before what holds them. Rails on a slope in a saved place are laid whole too.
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
- **No text can disconnect the players who see it.** A title, sign, item name or other text with a string longer than the
  game can send (65,535 bytes) is refused to the game master whoever asked, the owner too, and one that is already in the
  world shows as an empty text or not at all ([Limits](../features/chat.md#limits)).
- When the game master whitelists, ops, bans or pardons a player the server does not know yet, the server no longer
  stands still while Mojang is asked who that is (16 seconds when Mojang does not answer). A name nobody has is said
  before anything of the call runs, a rule says what it did only once it did it, and a pause, a stop or a right taken away
  meanwhile counts. A line to a stranger, `/almighty role` and `/almighty owner` no longer ask Mojang
  at all: they take players who have joined, as their messages say.
- An undo says exactly what it did. Undoing a whole game or task (and `/almighty undo since`) counts everything that stayed
  because it changed since, such as a sword someone has used, and names what it could not reach or never recorded; until
  now it counted blocks only. `[Undo]` in chat tells you too when part of the change was never recorded.
- Undo puts scores back: what the game master set, added or reset on a scoreboard returns to what it was, unless it
  changed since. `/almighty check` names the online players whose scores a command changes
  ([what undo puts back](../features/building.md#what-undo-puts-back-and-what-it-cannot)).
- Undo takes back what `/place template` built, chests that stood there included. The template's entities stay.
- A chest nobody has opened yet spills no loot when the game master's build, `fill`, `setblock` or `/place template`
  replaces it, so after an undo its loot is there once, not twice. It comes back unopened, from a saved place too, and a
  loot chest the game master sets out stays unopened: the loot is rolled for whoever opens it.
- On Minecraft 1.21.1 a build that puts a block where the same block already stands gives it the contents the plan names:
  building a house a second time no longer leaves its chests empty or its signs with their old text.
- Undoing a summoned chest minecart or chest boat takes what it was summoned with along, instead of dropping it.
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
- A click on any button of the game master's is answered in chat, with the button's own words; an undo also says what
  it had to leave. A question that only made it look something up no longer ends with "Done for you", also when it looked
  with a command or a script ([Receipts](../features/chat.md#receipts)).
- An item's rule that does something in place of the usual action no longer reads like a refusal: "Instead of that, the
  rule \<rule> ran" ([Rules](../features/scripts-and-rules.md#rules)).
- With several game masters, a private line names the one that speaks, also when it was kept for a player who was away.
- When the game master is held by a limit for more than a minute, the player hears it in chat; it used to take two.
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
- Hardens the game master's files: an earlier version keeps the readers it had, only the person a file is about or the
  owner changes whom it is about, and a mind told to leave a folder alone gets no news of it
  ([Private files](../features/memory.md#private-files)).
- A name in the game master's files means whoever had it when the file was written: a player who changes their name keeps
  what is about them, and a mind opened later under another's name does not get its private files. A companion keeps its
  files for as long as it serves the same player, on every map ([Private files](../features/memory.md#private-files)).
- The game master sees for whom a skill, a note or any other file was last written, and what role they had
  ([Whose words a file holds](../features/memory.md#whose-words-a-file-holds)).
- A companion belongs to one player: two players whose names read alike no longer share one, and a player who changes
  their name keeps theirs. A helper mind's brief and settings are changed only for the player it works for, or by someone
  with rights over others' work; a player's request closes a game's mind under the same rule.
- "Forget everything about me" also finds files that were removed but not erased. If files of an older version still lie
  in the world's folder, the server log names it at start and the game master says so instead of "no such file"; what to
  do with several maps is in [Before you update](../install/updating.md#before-you-update).
- Old copies of file texts kept for undo go after `journal.max_days`; a file's own versions stay. On a map not played
  for longer than that, undoing an old change of a file may say that its earlier text is gone. Changing only who may
  read a file keeps the note that it was written in another world.
- After a crash that left the newest file of the server's log unreadable, new events no longer go into that file.
- A rule that fills an event's place into its command works beyond ten million blocks too: `{entity.pos.0}` no longer
  comes out as `1.2E7`, which no command takes.
- **A rule can be kept for the server.** Ask for a greeting, a schedule or a display "on every map", and it comes back
  after you replace the world, acting for whoever asked. It needs the new right `almighty.rules.server`, the owner's by
  default, and the game master's answer now says how long a rule lasts
  ([Rules](../features/scripts-and-rules.md#rules)).
- **A rule can show what a file holds:** a score, a plan or a list, read with the rights of whoever the rule was made for.
- A rule can wake a companion that is not open yet: the one of the player it was made for, or, in an owner's rule, of
  the player the event is about.
- The game master no longer writes a rule into a file where it would never run: such a write is refused with the way
  that works.
- Work for a player who has never joined the current map runs from its spawn instead of waiting for them (with a permission
  plugin their commands still wait until they join once).
- The game master's files hold up to 1,000,000 bytes instead of 64,000 characters, and a long one is read in parts. A
  log grows line by line without a copy of it being kept for each line, by the game master (`file append`) and by its
  rules ([Memory, notes and files](../features/memory.md#limits)).
- When a rule fails, for example because its log is full, the mind that made it is told at once. Until now it heard
  only once the rule had failed ten times in a row and turned off ([When a rule turns itself
  off](../develop/scripts.md#when-a-rule-turns-itself-off)).
- **Almighty works beside the login mod MixAuth** (NeoForge, `online-mode=false`): bots join, and with
  `identity = "auto"` everyone it lets in counts as verified, owners with a password included. Until a player has logged
  in, nothing they send is taken, no rule hears them and nothing meant for that name is shown to them
  ([Login mods](../admin/permissions.md#login-mods)).
- **The server never passes the game master a password typed in a command**, whatever the command is called. Of what
  players type it reads only commands the server understood, with the name of each free-text argument in place of its
  text (`/login <password>`); a rule on `CommandEvent` reads the same in its field `command`
  ([Privacy](../admin/privacy.md#what-the-game-master-reads)).
- Beside a login mod a name means one player: `/almighty owner add`, `/almighty role` and lines for an absent player
  take it letter for letter, never for somebody who did not log in, and ask for a UUID when two players have it. Each
  of two players with one name is shown only the lines kept for them.
- A rule is switched off for its own work only. Before, one pause of the whole server inside a rule's run, such as
  Java's garbage collection, could switch it off with "147 ms over 20 ticks". A rule that keeps the server waiting is
  still switched off, after 10 times. `sync_ms` of a script counts the same way: a `gm.sync` block that waits may now
  hold the server for up to twice that ([Automatic
  switch-off](../features/scripts-and-rules.md#automatic-switch-off)).
- **Minecraft with Almighty installed starts on NeoForge 26.1.2, 26.3 and 26.4.1.** The mod on a player's own game, for
  talking to the game master by voice, stopped it with "Some clientbound payloads are missing client-side handlers".
- The game master knows the commands `/posteffect`, `/swing`, `/compute`, `/stopwatch`, `/unpublish`, `/item fill` and
  `/item override` of Minecraft 26.x. Before, they counted as an unknown mod's commands, which only the owner may have it
  run. `/item fill` counts toward the `give_items` quota for every slot it fills, and
  `/item` with a computed slot source now needs the owner: it could change another player's items.
- A rule no longer switches itself off in its first runs, when its code runs for the first time and is slow. A rule that
  is slow all the time is switched off the third time it passes its budget ([Automatic
  switch-off](../features/scripts-and-rules.md#automatic-switch-off)).
- Hardens what reaches the game master: every note says whose words it holds, whichever way they came, and the work it
  starts is bound by those people's rights. The note about a script or a command that ended in the background names
  what failed; its text, value and output are in the `job` event.
- Hardens rules that only cancel: past their time budget and after failures they stay on and report `rule.slow` or
  `rule.error` ([Automatic switch-off](../features/scripts-and-rules.md#automatic-switch-off)). A rule that reads
  files reads them at most once a second while they do not change, so a long file no longer costs the server time at
  each firing.
- Hardens commands that carry a huge number of random rolls, such as `/compute` with `minecraft:binomial`: below the
  owner they are refused past 1,000,000 rolls, instead of holding the server for seconds
  ([Limits](../admin/limits.md)).
- The game master no longer takes a command for done when it said nothing back: some mods refuse later, in the player's
  own chat. Nor an `execute` whose condition matched nothing. It can name Almighty and its version to players who are
  not owners.
- On a new map a companion starts its own conversation also when you write right after the start, and no line is taken
  for one it read on the earlier map ([Minds](../features/game-master.md#minds)). Going back to an earlier map no longer
  counts what its conversations cost then as spent now, which could end `budget_usd_per_hour` at once.
- Hardens the GM host's boxes: each mind starts with a folder of its own, also under the name of an earlier one, and no
  closed mind's folder stays behind when two closed at the same moment.
- **The game master can run programs in the game of players who have the mod.** It makes windows, panels on the screen
  and boards in the world on the spot, changes settings while a program runs, and finds which mod makes a game lag. A
  program reaches almost everything in the running game, mods included, on every supported version. The player's own files,
  network, other programs, account token and chat in their name stay out of reach. A program can read the chat window,
  private messages included, and what the player types ([Programs on players' clients](../features/client-programs.md)).
- **The game master shows pictures from the web.** It names an address, the server fetches the picture and keeps it
  with the world, and windows, panels and resource packs use it by its name. Windows and panels show photos (JPEG) as
  well, in their own size unless told another, and the game master learns which picture is not shown. Large data for a
  program works the same way ([Programs on players' clients](../features/client-programs.md#what-it-can-do)).
- Players stop such a program from the pause menu or turn "Programs from servers" off; you switch all of them off with
  `clients.enabled`, without a restart. By default members ask for their own client (`almighty.client.self`), admins for
  everyone's (`almighty.client`). A window in which nothing can be seen closes by itself and gives the player the game
  back, and the game master is told what a player does not see.
- A key that a player's game or another mod uses stays the player's when a program names it too, and the game master
  learns which keys are free. A program that hears every frame no longer ends after some seconds with `error: null`.
- **Menus, HUDs and cutscenes for players without the mod too.** Rules now hear a click in a chest window on every
  version, a dialog's button on Fabric as on NeoForge, and whether a player's resource pack has loaded.
- **The game master's calls take less than half of the server time they did**, and a script's answer and a picture come
  about twice as fast. Bots make 42 % less garbage for Java to collect, and the streams take an eighth of the memory
  (about 33 MB for 50,000 events instead of 270).
- **The game master answers at once with 50 and more players talking:** its host no longer runs into the limit on calls
  a minute ([Limits](../admin/limits.md)). On Minecraft 1.21.1 every call is answered about 40 ms sooner.
- The game master hands big work to a background copy of itself that knows the whole conversation, so it can answer your
  next message meanwhile.
- **The undo history from before this version is not carried over.** The first start deletes the old undo records of a
  world: what was done earlier can no longer be undone with `undo`. If you may want something back, undo it before you
  update. The new records are smaller, and the server no longer waits for the disk while they are written.
- **An agent's own grants work for players.** A right given in `policy.toml` through one game master or mind
  (`[agents.gm.grant] member = ["bots.admin"]`) now reaches the players who ask through it, beside LuckPerms on NeoForge
  too. There, a right given to a role with [Tonight] or [Always] and a player's consent to a game work as well. A "no"
  that the permission plugin itself sets for a player still stands above all of them.
- A teleport to a place nobody has been to no longer makes the whole server stand still while the place is generated: the
  player goes there once it is ready.
- A long function that the game master runs for a player goes on over several ticks instead of stopping the server until
  its last line.
- On Minecraft 1.21.1 a server stopped while the game master was working in new terrain could hang and not finish saving.
  It now stops.
- On Minecraft 26.3 and 26.4.1 a bot is no longer kicked for spamming after a few commands sent far apart.
- `execute summon … run …` counts as acting on the new creature, not on the player who asked. A command or datapack that
  makes an explorer map needs the owner, since the server stands still while it searches, and a datapack's own numbers and
  predicates are held to the same number of random rolls as a command's.
- `[minds] open_guest`, `open_member` and `open_builder` hold at once, also when lowered. While your copy of the world
  profile in use is broken or cannot be read, only the owner can act; the shipped profile no longer stands in for it.
- `/almighty owner` and `/almighty role` name the UUID they chose, so another player under the same name is noticed.
- `/almighty minds` also shows a mind as paused when the scope it was opened in is paused, and opening a scope no longer
  fails on a server that already has 1,000 of them.
- The game master finds or counts blocks in a place of up to 1,024 × 1,024 blocks in one look ("is anything still
  burning?") instead of writing a script. A picture from under water no longer paints the air above it blue.
- A rule's script gets the whole numbers of a stream event and of its files whole (`5`, not `5.0`), and the first
  `gm.sync` after a server start is no longer cut short.
- The game master hangs pictures on walls: every player sees them with nothing installed, they stay across restarts, and
  one undo takes them down ([Hang a picture](../features/building.md#hang-a-picture)).
- For agents: tools describe themselves shorter; `events` without a cursor shows the latest events, not the oldest, at
  most 12,000 characters a page; long job lists show the running and the newest jobs; `view blocks` and `build` write
  repeated layers once, with `times`; `view map` no longer takes `marks`, players and bots are still marked; `status` and
  `/almighty friction` no longer show `ask_backs`, which was always 0.
- The server's notices about the game master (away, paused, nobody listening, a bot's refused act) are plain gray, no
  longer italic.
- The GM host's setting `worker` is gone; delete the line if your `host.toml` has it.
- **A correction reaches a helper that waits.** When the game master passed your words on to a helper of its own that was
  waiting on a long shell command, the helper read them only when the command had ended, which could take minutes, and went
  on the old way until then. Now it reads them within seconds.
- `forceload add` with no room left among the chunks the game master holds fails as any other command does, with the
  reason, and the commands after it in the same call run. Before, the whole call ended with an internal error.
- The game master's look at what slows the server down, by mod, no longer misses code of classes that also have a client
  side, and no longer fills the server's log with their stack traces.
- A script refused for what it touches is told the line.
- Whoever's words woke it, the game master can end and pause its own work, note where it stands and look at the player
  it serves. Before, a note from another agent or a rule could take those rights away. Everything else stays bound by
  whose words they are. A refusal says whose words the work serves and which of them lacks the right.
- `work.max_chunks` is `0` by default: as many chunks as half the server's heap holds (4096 with 4 GB) instead of
  1500, so one large prepared area no longer leaves other work without room. A config file written before keeps its
  `1500`: set it to `0`.
