# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- You no longer wait while the game master is busy: if it does not get to your message within about three seconds, a copy
  of it that knows the whole conversation answers, and the work goes on ([While it works](../features/chat.md#while-it-works)).
- A message no longer interrupts the shortening of a long conversation with the game master, so the conversation stays
  quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- A rule's conditions can say "any of these", "not this" and "between", with several operators on one field: `all`,
  `any`, `not`, `gte`, `lte`. An operator given the wrong kind of value, such as `lt` with a text, is
  refused instead of never holding in silence.
- The game master finds players, creatures and things by anything about them and sees what it asks for in one call: team,
  health, speed, what they ride, hold and wear, effects, a pet's owner, and whatever the game or a mod saves about them.
  Ships of Create Aeronautics are in the same list; the separate bridge method `ships` is gone. A misspelt type is refused
  and no longer reads as "none here".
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
