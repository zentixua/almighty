# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Added

- Bots have the pick step: the pick-block key on what they look at, and in creative an item by name from the creative
  inventory. A new item is allowed and counted against the hourly quota as `give` is, and so is one a creative bot
  clones in a menu, which was not checked before.

## Fixed

- A bot's click with `at` lands on the block, face or creature it names. Points on an edge or corner of a block used
  to miss up to a third of the time, and a click at an empty or hidden place went to whatever was behind it; now such a
  click is not made and its result says why. With nothing at all in reach a use is still made, for throwing and shooting.
