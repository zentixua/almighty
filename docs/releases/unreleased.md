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
- **Calls and jobs are counted per scope alone.** The header `X-Almighty-Worker` and `?worker=` are gone: a call that
  names a `scope` has its own `calls_per_minute`, and so has each game master mind and helper. The setting
  `work.jobs_per_worker` is now `work.jobs_per_scope`, and one busy mind no longer uses up the others' jobs.
- **`/rpc` takes no `key` any more.** A script of yours that sent one gets 400: leave it out. After a timeout (504) look
  at `changes` before you repeat a call.
- **A new app can always sign in.** Requests without a key no longer count as wrong ones, so several apps behind one proxy
  or on one computer do not lock each other out of the sign-in.
