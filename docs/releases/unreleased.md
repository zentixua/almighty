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
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
- **One field of a file changes without sending the file again.** `file {action: "edit"}` sets fields of a JSON file
  (`set`) or replaces one passage of a text (`old` and `text`). Two game masters who change two fields of the same file
  no longer get in each other's way. Your own tables, such as the rights and the settings, take it too, with the same
  checks as before.
- Undo gives a player back more than their items: where they were, their game mode, effects, experience, health, food and
  ender chest, each unless it changed since. Of experience, health and food only the change's own part goes. A helpful
  effect or levels for another player, which an undo now takes back whole, no longer ask the owner first; moving them or
  changing their mode still does.
