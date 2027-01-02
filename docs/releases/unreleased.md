# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- Bots that meet no longer block each other in a doorway, a passage or on a ladder, on foot or swimming, as it already
  was in flight: two bots push each other only while both rest. Players and mobs push and are pushed as before
  ([Bots](../features/bots.md)).
- A game whose rule keeps its state in a file ("running") and repeats until that changes, such as waves of mobs, no longer
  ends after its first round: each step sees what the rule itself has just written to the file
  ([Scripts](../develop/scripts.md)).
