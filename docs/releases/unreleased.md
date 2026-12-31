# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- You no longer wait while the game master is busy: if it does not get to your message within about three seconds, a copy
  of it that knows the whole conversation answers, and the work goes on ([While it works](../features/chat.md#while-it-works)).
- The game master finds events by player, type or words instead of reading a whole stream (`events` with `where`), and a
  stream that does not exist is refused by name instead of being empty.
- An undo puts back the time, the weather, game rules, the difficulty and the world border when a rule or a script of the
  game master changed them, and removes the teams, objectives and boss bars it added, as it did after a direct request.
- A message no longer interrupts the shortening of a long conversation with the game master, so the conversation stays
  quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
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
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- An undo gives back what `clear` took from a player's cursor and crafting grid and what a command did to their ender
  chest, and takes back a gift that fell on the ground because the player had no room. Before, those items were lost or
  stayed, and nothing said so.
- An undo no longer removes a team or boss bar the game master made when someone has since changed any of its settings
  (name tags, collision, a colour, a style): it stays and is named among what was kept.
- **One field of a file changes without sending the file again.** `file {action: "edit"}` sets fields of a JSON file
  (`set`) or replaces one passage of a text (`old` and `text`). Two game masters who change two fields of the same file
  no longer get in each other's way. Your own tables, such as the rights and the settings, take it too, with the same
  checks as before.
- The game master finds players, creatures and things by anything about them and sees what it asks for in one call: team,
  health, speed, what they ride, hold and wear, effects, a pet's owner, and whatever the game or a mod saves about them.
  Ships of Create Aeronautics are in the same list; the separate bridge method `ships` is gone. A misspelt type is refused
  and no longer reads as "none here".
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
- People sleep the night through without waiting for a bot to go to bed.
- A bot's answer says when a step came to nothing: an act the rights refused, a sign that is not open for it, a drop
  from an empty hand, flight where it may not fly. The blocks it broke are counted by what really broke, and a menu's
  items show their given names and lore.
- Bots find their way for the body they have at that moment: one made bigger goes round a gap it does not fit, a small one
  takes a low one, and a changed step height, jump, safe fall distance or speed is put to use, also when it changes on the
  way; on a horse, mule or camel the way is the mount's. When there is no way for such a body, or a bot gets nowhere for
  some seconds, the game master is told so and why (#986).
- A program on a player's client can read and paint pictures of the running game: the frame the player sees
  (`game.shot`), textures and other large data, up to 12 MB at once (`game.bytes`, `game.paint`); `game.png` makes a
  picture file. It may use 32 MB of memory, twice as much as before. Files and other programs of the computer stay out
  of its reach.
- A program on a player's client can hand files up to the server by name, up to 8 MB each: a picture, a recording, a long
  table. They are files of the game master like any other, with a history and undo
  ([Programs on players' clients](../features/client-programs.md#what-it-can-do)).
- The game master sees a picture it keeps under `media/` when it reads the file, at the size it asks for, and reads a text
  there in pages.
- A bot's program can repeat and decide (`repeat`, `if`, `wait` until a condition), choose whom it means by a
  condition and keep results for later steps: a bot fights, guards or patrols for minutes on one call. Outside
  creative it takes what it carries in hand by name. A pause of its scope gives the keys back that were held.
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
