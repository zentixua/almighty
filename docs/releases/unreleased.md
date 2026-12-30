# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- The GM host acks a line exactly when the game master has read it, and a request ends as soon as the work for it does,
  also after a restart of the host. Long work of a helper stays cheaper, as its conversation is shortened by itself.
- **A script can be a file.** The game master writes a script once and runs it by its path (`script {path, version,
  args}`) with other values each time, instead of sending the whole text again. A file somebody changed since that version
  does not run. The audit names the file and its version.
- **Code a script loads while it runs is checked too.** Text run with `evaluate`, such as a skill's helpers, now passes
  the same accident guard, has the same imports and stops when the script is stopped. `GroovyShell`, `GroovyClassLoader`,
  `GroovyScriptEngine` and `Eval`, which go past the guard, are refused: use `evaluate(text)`.
- **A script that waits no longer holds up the others.** `scripts.threads` now counts only scripts that compute when
  another wants to start. A battle that sleeps between rounds, waits for its calls or is paused takes no place.
