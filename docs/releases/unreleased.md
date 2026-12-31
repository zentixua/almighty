# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Added

- "It lagged" and "I did not see it" can be answered afterwards: the stream `seen/<player>` keeps, a line a minute, how each player's
  game ran in spans of five seconds (frame times, whether the graphics card or the whole computer held it, what the server changed around them, where they looked) and
  what kept the server's own from them: a hidden interface, a volume of 0, an outline too far away to be sent. The frame times need Almighty on
  the client. Off with `clients.record` for a server, `record.to_servers` for a player.
