# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- What people said stays in the server's log however busy the bots are. Past `streams.max_events` the stream with the
  most events loses its oldest, not whichever event is oldest; the count of missed events covers the gaps, and the files
  on disk shrink with the log.
