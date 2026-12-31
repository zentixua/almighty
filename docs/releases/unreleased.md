# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Fixed

- **Nothing the agent asks for is left out in silence.** A tool, a build operation, a bot step, a message or a button
  that is given a field it does not take now refuses it by name. Before, a bot told to look and click in one step only
  looked, `keep` on a single block did nothing (it works now), and tool arguments sent as text ran the tool with none.
- **`act` in the compact profile speaks to everyone** when it names nobody; it looked for a player called "all".
- **A long answer cut short no longer invites running the work again.** For a script, a job or a command the note says
  how to read the rest without repeating it.
