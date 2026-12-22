# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Fixes

- An undo keeps a summoned creature that a player has changed since: tamed, named, dyed, sheared, fed, leashed. One that
  only lived is still removed ([Undo](../features/building.md#undo)). (#575)
- A bot belongs to the player it was made for: only they, or someone with `almighty.undo.any`, may have it removed
  ([Bots](../features/bots.md)). Before, anyone's request to the same agent removed it. Removing another agent's bot
  needs `almighty.undo.any` too, no longer `almighty.bots.admin`. (#577)
