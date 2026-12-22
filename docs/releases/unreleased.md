# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Fixes

- What a player asked for goes on after they leave the server, with their rights: a script job, a rule and an
  operator's build no longer stop or wait because the player went offline. A command that needs the player themself
  (`@s`, `~`) is refused with the reason, and a rule skips it until they are back ([Rules and
  scripts](../features/scripts-and-rules.md#while-the-player-is-away)). (#693)
- An undo keeps a summoned creature that a player has changed since: tamed, named, dyed, sheared, fed, leashed. One that
  only lived is still removed ([Undo](../features/building.md#undo)). (#575)
- A bot belongs to the player it was made for: only they, or someone with `almighty.undo.any`, may have it removed
  ([Bots](../features/bots.md)). Before, anyone's request to the same agent removed it. Removing another agent's bot
  needs `almighty.undo.any` too, no longer `almighty.bots.admin`. (#577)
