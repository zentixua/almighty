# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A village or another structure of the game's (`place jigsaw`, `place structure`) no longer stops the server while the
  game master puts it down, at any depth: its pieces are found off the tick and placed over several ticks. A deep village
  could hold a server for over a minute, long enough for its watchdog to stop it. The answer says how many pieces there
  are and where they reach; later commands of the same call wait until it stands, and a rule gets a job's id at once
  ([Safety](../admin/safety.md)).
