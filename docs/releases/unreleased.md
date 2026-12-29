# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- Undo is offered by the number of the change, which works as long as the change is kept (30 days by default), also after
  a restart. Undoing by job number is gone: job numbers start again with every server start, and one change may be the
  work of many jobs.
- A place where the game master is building is held by the conversation doing the work, not by the player who asked. Two
  conversations working for one player no longer overwrite each other, and one that works for several players no longer
  waits for itself. The refusal names the player and the conversation.
- The game master can save a place and put it back: `build` has the operations `save` (a box into a vanilla structure
  template) and `template` (lays one down, writing only the blocks that differ, as one undoable change). What is not
  saved or not written, such as entities, is counted in the answer.
