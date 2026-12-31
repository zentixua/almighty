# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A long conversation with the game master is shortened in the next quiet moment after a message interrupted that, so it
  stays quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- "It lagged" and "I did not see it" can be answered afterwards: the stream `seen/<player>` keeps, a line a minute,
  how each player's game ran in spans of five seconds (frame times, whether the graphics card or the whole computer
  held it, what the server changed around them, where they looked) and what kept the server's own from them: a hidden
  interface, a volume of 0, an outline too far away to be sent. All but that last one needs Almighty on the client.
  `clients.record` switches it off for a server, `record.to_servers` stops what a player's client tells.
- **One field of a file changes without sending the file again.** `file {action: "edit"}` sets fields of a JSON file
  (`set`) or replaces one passage of a text (`old` and `text`). Two game masters who change two fields of the same file
  no longer get in each other's way. Your own tables, such as the rights and the settings, take it too, with the same
  checks as before.
