# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A message you write while the game master works interrupts neither its work nor the shortening of a long conversation:
  it reads it when it has finished its current step, so an answer sometimes waits
  ([While it works](../features/chat.md#while-it-works)).
- A long conversation with the game master is now shortened by Claude Code itself, at about 167,000 tokens instead of the
  host's 120,000: less often, for the same cost in the recorded games. It can now happen in the middle of work, which
  then ends about a minute later. The size is `autoCompactWindow` in `[claude_code]`; `compact_at_tokens` and
  `control_socket` in `host.toml` are gone ([GM host settings](../reference/gm-host.md#claude_code)).
- The GM host names every setting in `[claude_code]` that Claude Code does not take, also one it passes over without a
  word, such as an `autoCompactWindow` under 100,000, and uses its own default instead.
- What you change about work a helper has begun reaches the helper when its running command ends; the command is no longer
  moved to the background for it.
- Every line of a player that reaches the game master carries its whole `in:`, the scopes and claims that touch the player
  now, not only when it changed since their last line. A line without one means that nothing touches them.
- The game master hands work of more than one or two quick steps to a background helper at once, instead of starting on
  it itself, so it stays free to answer you ([While it works](../features/chat.md#while-it-works)).
- Several of the game master's minds and helpers answer you as one: each knows that the others speak to you too, where to
  read what they told you, and passes your words on together with what you have already heard
  ([While it works](../features/chat.md#while-it-works)). It also knows that its bots take no player slot, and carries
  out a "stop" said in words itself instead of handing it to a helper.
- The game master finds events by player, type or words instead of reading a whole stream (`events` with `where`), and a
  stream that does not exist is refused by name instead of being empty.
- An undo puts back the time, the weather, game rules, the difficulty and the world border when a rule or a script of the
  game master changed them, and removes the teams, objectives and boss bars it added, as it did after a direct request.
- An undo puts back everything a server shares, not only the time and the game rules: the world's spawn, the default
  game mode, the tick rate, the border's settings, teams, objectives, boss bars and command storage, each value by
  itself. A team or an objective that was removed comes back with its members and scores. Undoing an undo works for
  such settings too. Since they come back, a player who may change the world's rules no longer waits for the owner's yes
  to have most of them changed; the tick rate, a freeze and the default game mode still need it
  ([Audit and undo](../admin/audit-and-undo.md)).
- What an undo cannot bring back and that changes the world for everybody (the tick rate, the border's damage) now asks
  the owner when a player wants it too; until now only the game master's own idea did.
- An objective the game master added stays after an undo when others have scores in it by then.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- On NeoForge the game master's list of the game's events no longer fails now and then on an event that only a client has.
- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. An operator given the wrong kind of value, such as `lt` with a text, is
  refused instead of never holding in silence.
- A rule can decide, repeat and wait, and use any tool of the game master: `if`, `repeat … until`, `wait`, `call`.
  What took a script, such as a raid in waves, a door that closes again or an answer that decides what comes next, is
  one rule now, within the rights of whoever it was made for.
- In a rule only the command that names a player the server does not know yet waits for the name; the steps after it go
  on at once.
- A rule's `limit` counts over restarts, and a firing skipped because its player is away, before it did anything, does
  not use it up. A rule whose time comes while it is paused catches up as its `missed` says instead of ending without
  having acted. A rule ends at its `ttl_hours`, not at the next event after them. A rule made without a name gets one,
  by which it can be removed.
- A rule can change an event, not only stop it: a blast that spares one house or, by the owner, a blow of a set strength
  (`alter`).
- A game that takes a player's messages keeps every one: a second message, while the game still worked on the first,
  went to the player's own companion.
- A rule on the server's start whose player the permission plugin had not answered for yet acts once it has, instead of
  being skipped in silence.
- A rule can change one field of a file (`edit`). In a rule the whole text of a file is now `text`, as in the `file`
  tool, instead of `set`, and a script is always one of its steps, no longer beside them. Saved rules and rule files
  in the old form still load.
- One rule can be paused and go on later, and one thing about it changed without sending the whole again; how often it
  has fired and its lifetime stay (`rule {action: "set"}`).
- A rule can wait for something to become so, without a script that keeps looking: a score reached, a player in a place,
  low health (`becomes:`), or a time of day in the world (`time:night`).
- A rule can ask the world before it stops something, in the words of the game's `execute if`: a score, a tag, a block,
  an item. Nobody breaks blocks while the duel runs, except for its referee, without a script.
- A rule's program is each player's own: a greeting that waits reaches the second player who joins as well as the first.
  A rule made below the owner opens no minds, and an entity list that had to leave players out stops it instead of
  reading as "nobody is there".
- A rule that could never act is refused as it is made, and the reason names the wrong field: a condition that needs
  what its event does not have, a message that would be refused each time. On a stream, whose events may hold
  anything, the game master is told when no event so far had the field.
- A rule the server turned off, after ten errors for example, stays off after a restart, until it is made anew or, for a
  script in a rule file, the file changes. Messages that came while the game master was away no longer turn off the rule
  that hands them on.
- A saved rule whose condition says "is not there" with `null` keeps that condition after a restart; it was lost.
- Voice: the end of a message is no longer cut. Up to 50 ms of sound was lost when the key was released.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- An undo gives back what `clear` took from a player's cursor and crafting grid and what a command did to their ender
  chest, and takes back a gift that fell on the ground because the player had no room. Before, those items were lost or
  stayed, and nothing said so.
- Pages and programs of the game master play sound through the game, at the player's own volume: music and effects from
  files (Ogg Vorbis, MP3, WAV) and tones the program computes.
- A canvas on a page of the game master can be read and saved, so a drawing a player made can be kept; filters, patterns
  and pictures drawn beside the page work as in a browser, and a canvas stretched by CSS keeps its own pixels.
- Pages of the game master show WebP pictures, still and moving, and a phone's photo stands as it was taken. One program
  can show several pages at once, such as a window over a panel or several boards in the world. Forms, buttons, round
  gradients, dialogs and dragging work as in a browser.
- `event.types` answers on a dedicated server also when an event of the client is among what it lists.
- An undo no longer removes a team or boss bar the game master made when someone has since changed any of its settings
  (name tags, collision, a colour, a style): it stays and is named among what was kept.
- "It lagged" and "I did not see it" can be answered afterwards: the stream `seen/<player>` keeps, a line a minute,
  how each player's game ran in spans of five seconds (frame times, whether the graphics card or the whole computer
  held it, what the server changed around them, where they looked) and what kept the server's own from them: a hidden
  interface, a volume of 0, an outline too far away to be sent. All but that last one needs Almighty on the client.
  `clients.record` switches it off for a server, `record.to_servers` stops what a player's client tells.
- **One field of a file changes without sending the file again.** `file {action: "edit"}` sets fields of a JSON file
  (`set`) or replaces one passage of a text (`old` and `text`). Two game masters who change two fields of the same file
  no longer get in each other's way. Your own tables, such as the rights and the settings, take it too, with the same
  checks as before.
- The game master finds players, creatures and things by anything about them and sees what it asks for in one call: team,
  health, speed, what they ride, hold and wear, effects, a pet's owner, and whatever the game or a mod saves about them.
  Ships of Create Aeronautics are in the same list; the separate bridge method `ships` is gone. A misspelt type is refused
  and no longer reads as "none here".
- A look at what is around counts every type there is, not the thirty commonest, and lists up to 500 instead of 200.
- The game master can see what is in chests and on signs together with the blocks of a place, compare a place with another
  or with a saved one, and read a map as heights and top blocks, so it knows the ground before it builds.
- The game master can look up everything the server has registered: sounds, particles, structures, damage types and
  whatever a mod adds, not only blocks, items and creatures. So it can look such names up instead of guessing.
- A saved place can be laid down mirrored and turned by quarter turns, doors and stairs with it, as `/place template` does.
- **Nothing the agent asks for is left out in silence.** A tool, a build operation, a bot step, a message or a button
  that is given a field it does not take now refuses it by name. Before, a bot told to look and click in one step only
  looked, `keep` on a single block did nothing (it works now), and tool arguments sent as text ran the tool with none.
- **`act` in the compact profile speaks to everyone** when it names nobody; it looked for a player called "all".
- Item frames, paintings, armor stands and mobs can be saved with a place and laid down with it, and an undo takes them
  away again.
- **A long answer cut short no longer invites running the work again.** For a script, a job or a command the note says
  how to read the rest without repeating it.
- The game master is told whom a command runs as and from where, and every answer names the undo it can really call.
- **Nothing of a long answer is lost.** When an answer is too long for one message, the game master now reads the rest of
  it, whatever the tool, instead of asking again more narrowly or doing the work twice.
- **The game master uses its tools from its own shell** with one command, `gm`: whole answers, files as arguments, and a
  helper's work stops with the helper there too.
- Small models (`?profile=compact`) get a sixth tool, `job`: a view or a build that takes longer than its call can now be
  followed and stopped.
- A search of event names says how many there are when it does not show them all.
- **Calls and jobs are counted per scope alone.** The header `X-Almighty-Worker` and `?worker=` are gone: a call that
  names a `scope` has its own `calls_per_minute`, and so has each game master mind and helper. The setting
  `work.jobs_per_worker` is now `work.jobs_per_scope`, and one busy mind no longer uses up the others' jobs.
- **A setting that is gone, renamed or mistyped is named in the server's log at the start.** NeoForge took such a line
  out of `almighty-common.toml` and did not say which.
- **`/rpc` takes no `key` any more.** A script of yours that sent one gets 400: leave it out. After a timeout (504) look
  at `changes` before you repeat a call.
- **A new app can always sign in.** Requests without a key no longer count as wrong ones, so several apps behind one proxy
  or on one computer do not lock each other out of the sign-in.
- A bot chooses a trade, names an item in an anvil, sets a beacon and writes a book, and its state lists a trader's
  offers. Whom it goes for is named by the same words as in the game master's lists: `zombie` is enough, and a word
  there is none of is refused. What a bot sees reads the same way: `equipment` and `vehicle` instead of `holding` and
  `riding`.
- People sleep the night through without waiting for a bot to go to bed.
- A bot's answer says when a step came to nothing: an act the rights refused, a sign that is not open for it, a drop
  from an empty hand, flight where it may not fly. The blocks it broke are counted by what really broke, and a menu's
  items show their given names and lore.
- A bot in creative flight brakes with the opposite key, as a player does, and its step is over once it is where it was
  sent, no longer only when the last of its glide has died away: flying builders no longer hang still between two
  blocks. A larger `within` stops it that much sooner. This holds for slow and fast bodies, up, down and
  sprinting ([Bots](../features/bots.md)).
- Bots find their way for the body they have at that moment: one made bigger goes round a gap it does not fit, a small one
  takes a low one, and a changed step height, jump, safe fall distance or speed is put to use, also when it changes on the
  way; on a horse, mule or camel the way is the mount's. When there is no way for such a body, or a bot gets nowhere for
  some seconds, the game master is told so and why (#986).
- A program on a player's client can read and paint pictures of the running game: the frame the player sees
  (`game.shot`), textures and other large data, up to 12 MB at once (`game.bytes`, `game.paint`); `game.png` makes a
  picture file, and the game does not stand still meanwhile. It may use 32 MB of memory, twice as much as before.
  Files and other programs of the computer stay out of its reach.
- On NeoForge 26.1 and newer a program on a player's client can read textures and other files of the game
  and its mods, as on the other versions; it was refused.
- A program on a player's client can hand files up to the server by name, up to 8 MB each: a picture, a recording, a long
  table. They are files of the game master like any other, with a history and undo
  ([Programs on players' clients](../features/client-programs.md#what-it-can-do)).
- A rule or a game master that follows a file hears every change of it: undoing the call that wrote it was silent, so a
  score on the screen stayed at what had been undone. The server's own tables (`policy.toml`, `norms.md`, `settings.toml`
  and the others) are followed the same way ([`on`](../develop/scripts.md#on)).
- Giving a player a role that changes nothing says so: a role below what the preset or their operator level gives, a player
  whose UUID is not verified, or a permission plugin's role above it. It used to read as done
  ([/almighty role](../reference/commands.md#almighty-role)).
- Ask the game master what somebody may do and until when: it reads every right they have in one form, says who gave
  it and what ends it, and a right given to a role can be ended before its time as a role can. When a role, such a
  right or a player's consent runs out, the player is told and the game masters who may read it hear an `end` event
  ([Asking the owner](../admin/permissions.md#asking-the-owner)).
- A separate mind can be kept from a kind of effect, not only from a right or a file: "may build, but never with TNT"
  (`drop: ["world.explosive"]`). It holds for commands, builds, rules, buttons and bots, whoever the mind works for, and
  such a mind runs nothing the server cannot read beforehand, such as scripts
  ([Whose rights a request uses](../admin/permissions.md#whose-rights-a-request-uses)).
- Ask the game master what waits for a person's yes, and what was refused and why: each player hears about their own, the
  owner about all. A question can be taken back by whoever asked it
  ([Confirmations](../admin/permissions.md#confirmations)).
- What the game master hides from a mind by path (`drop`: `file:<path>`) is hidden wherever it lives: resource packs
  (`packs/<name>`), programs on players' clients (`client/<name>`) and notes a mod or datapack ships were still shown.
- An amount an hour can be put on any kind of action, not only blocks, items and creatures: `"others.move" = 20` or
  `"chat.all" = 30` in `[quotas]`, per 10 minutes in a profile's `[limits]` ([Quotas](../admin/limits.md#quotas)).
- "Look at me again in a minute" works for every player: the game master may wake itself once at a moment without the
  builder's right to rules (`almighty.rules.timer`, a guest's by default), at most `max_timers_per_mind` (5) at a
  time. A rule set for a time after its own end is refused; it used to be accepted and never fired ([Scripts and
  rules](../features/scripts-and-rules.md#who-may-use-it)).
- A change of the time, the weather, a game rule, the difficulty or the world border answers the game master at once,
  not a second later: its answer names what it overrides, and a note tells the game master, once a setting, when
  another request changes it back within `consistency.global_window_seconds`. The setting
  `consistency.global_settle_ms` is gone. An agent connected without a mind has no notes: it reads the `global` event.
- A function the game master sends runs the same way for the owner as for everybody: line by line, with each line's
  own result, and undo now covers its lines that move with `execute`. A `return` that is reached ends it, below the
  owner too, and the answer says what it returned (`returned`). A command that fails for its last target only now says
  `partly`. The owner's is still checked whole before its first line and runs within one tick.
- The game master can read and search the server's log files and the audit log as files under `logs/`, in parts and read
  only: the audit for whoever may read it (`almighty.audit`, admins), the server's log for the owner (the new right
  `almighty.logs`). `logs/` is no longer a folder the game masters write in.
- What a script or a command of the game master answered is told only to whoever it ran for and to the owner. Before, anyone
  who may look at the world could read it in the list of its jobs and in the event of a job's end.
- `/almighty friction` and the `friction` section of the game master's status are gone. What was refused, for whom and
  why, and which messages were not passed on is in the audit log, which the game master now searches when you ask; how
  long replies took is no longer counted.
- The game master sees a picture it keeps under `media/` when it reads the file, at the size it asks for, and reads a text
  there in pages.
- A bot's program can repeat and decide (`repeat`, `if`, `wait` until a condition), choose whom it means by a
  condition and keep results for later steps: a bot fights, guards or patrols for minutes on one call. Outside
  creative it takes what it carries in hand by name. A pause of its scope gives the keys back that were held.
- Bots at long work no longer stand still between two pieces of it: the game master knows that a program holds 256 steps
  and that the next one waits behind the running one, and a program that is too long is refused with the way to split it.
- A bot that dies no longer runs through the work that waits for it while it lies dead: it begins it once it is back.
- The game master knows that each join and leave of a bot is a line in everybody's chat, and keeps a bot that will soon
  work again ([Bots](../features/bots.md#limits)).
- With 100 bots or more the game master sees all of them in its list, up to about 220; it was cut at about 95. Any list
  that is cut short says so in its last item, so a script no longer takes what is missing for gone.
- A bot's answer lists only steps that act, each with its place in `step`: a `wait` has no entry of its own any more.
- Undo gives a player back more than their items: where they were, their game mode, effects, tags, experience, health,
  food and ender chest, each unless it changed since. Of experience, health and food only the change's own part goes.
  Levels given to another player and tags put on them, which an undo now takes back whole, no longer ask the owner
  first; an effect on them, moving them or changing their mode still does. The undo's answer names whom it moved.
- Ask for a bot that is there after every start: the game master keeps a rule that spawns it where it left, with what
  it carried, and hands it its work ([Bots](../features/bots.md)).
- What a mind may not do its bots may not either: a mind opened without `build` digs and places nothing by a bot, and the
  places closed to the mind are closed to its bots.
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
- A line in `almighty-common.toml` that this version does not know, such as a setting an update dropped, no longer stops
  the game master from changing other settings on Fabric. The log names it, and the setting that replaced it if
  there is one.
- The game master's note on scripts opens with what needs none: finding things by any field, changing one field of
  a file, a rule that looks and decides, a bot that repeats, a place mirrored or turned. Every one of these
  examples is run by the tests.
- Work the game master had handed to a background helper no longer stands still after the model provider's usage limit or
  a restart of the GM host: the mind learns what happened, that its helpers can go on from where they were and that what
  runs on the server did not end, and goes on by itself ([Minds](../features/game-master.md)).
- Rolling back the world's history (with a logging mod such as Ledger) no longer fails now and then while another rollback
  is being undone.
- When the GM host restarts while work for your line still runs on the server, the game master is told so with the
  line and looks at that work instead of beginning it a second time ([Minds](../features/game-master.md)).
- The server stands still for less time at each autosave when many bots are on: a bot's advancements are written only when
  it earned or lost one since the last save. With 5,301 advancements and 100 bots a save took about half as long in a
  test. No bot loses what it earned, and players are saved as before ([Performance](../admin/performance.md#the-servers-tick)).
