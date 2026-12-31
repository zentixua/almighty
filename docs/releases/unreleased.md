# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A rule or a game master that follows a file hears every change of it: undoing the call that wrote it was silent, so a
  score on the screen stayed at what had been undone. The server's own tables (`policy.toml`, `norms.md`, `settings.toml`
  and the others) are followed the same way ([`on`](../develop/scripts.md#on)).
- Giving a player a role that changes nothing says so: a role below what the preset or their operator level gives, a player
  whose UUID is not verified, or a permission plugin's role above it. It used to read as done
  ([/almighty role](../reference/commands.md#almighty-role)).
- What the game master hides from a mind by path (`drop`: `file:<path>`) is hidden wherever it lives: resource packs
  (`packs/<name>`), programs on players' clients (`client/<name>`) and notes a mod or datapack ships were still shown.
- A long conversation with the game master is shortened in the next quiet moment after a message interrupted that, so it
  stays quick and cheap.
- Where zones or claims protect places, `execute if function …` and `execute unless function …` are refused below the
  owner as `function` itself is: a function's lines cannot be checked before they run. A mod's command that runs another
  after an argument (`sudo <player> …`) is checked by the one it runs, in zones and by the hard bans.
- `voice.model = "auto"` is the newest model this release knows: the server no longer asks ElevenLabs once a day for a
  list that names no speech models.
- Undo no longer refills a chest that a hopper or a player emptied after a rule's last change to it, while that rule was
  still at work: the chest stays as it is and counts as changed since.
