# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- **A client program can stand in any method of the player's game** and of its mods: hear a call, change its arguments
  or its answer, or leave it out (`game.hook`). It can also extend the game's classes with functions (`game.extend`),
  write an object's final fields, use functions the game made, be asked from the game's other threads, and use Java's
  zip, streams, digests and futures. What it gives the game never leads to the player's files, network, other programs
  or chat. Esc held for 3 seconds ends every program that does this.
- A bot in creative flight finds its way: round and over what is in the way, in and out by doorways, windows and
  holes in a roof, and it opens doors as on foot. A bot made bigger goes by what it fits through; a very big one
  finds its way only round smaller things. It says when there is no way ([Bots](../features/bots.md)).
- You can ask to undo only part of what the game master did, by person, place and time: "take back what you did for
  Petya in the arena before nine". It can list first what that would undo ([Games](../features/games.md#how-to-use-it)).
- For agents: `select` of `scope undo` is now `{from, to, dimension, since, until, between, where}`, and `scope list`
  takes it too and answers with the one to undo by. `since` counts seconds back, no longer epoch milliseconds, and `kind`
  is a condition in `where` ([Tools](../reference/tools.md#scope)).
- A rollback of what others did that waited for a yes counts its time from when it was asked, not from when it was
  allowed: it takes back what whoever allowed it read about.
- An undo gives creatures back what a command changed of them: place, tags, effects, attributes, name and health, a
  whole herd over several ticks. One that somebody has tamed, named, mounted or leashed since stays as they have it,
  one led away stays where it is, and a dead one is not brought back. One that is not found can be looked for by
  undoing the same change again. Players get their attributes back too ([Building and
  undo](../features/building.md#what-undo-puts-back-and-what-it-cannot)).
- A bot puts a certain block in a certain place, or breaks it, in one step: it takes the item, goes where it can reach
  and see the spot, and places the block turned as asked. It can also go to where a chest, a lever or a sign can be
  clicked. What keeps it from that, it says ([Bots](../features/bots.md)).
- Bots in flight no longer block each other in a doorway: they do not push each other. Players, mobs and bots on foot
  are pushed as before ([Bots](../features/bots.md)).
- On 1.21.1 a bot's way counts once in its statistics and for its hunger, no longer twice.
- A bot reads a menu's numbers, a mod's included: how far a furnace or a brewing stand is, what an anvil asks. It also
  sees what the buttons of an enchanting table, a stonecutter and a loom choose between. For programs that read `bot
  state`: `cost` is now `numbers.cost`, and `costs` is `cost` in each of `choices`.
- A bot presses buttons in its chat and answers dialogs (from 26.1), with its own rights; a button of the game master's
  works as if whoever drives the bot had asked for the same or, where they may do more than its sender, as if the sender
  had. Its press answers none of the server's questions, is no click of a player's own and takes over nobody's held work.
- What only an operator's level opens to a bot is bounded by whoever drives it: such a command, typed or pressed, does
  no more than they could ask of the game master themselves.
- The instruction every game master reads first is half as long: it says how things are here, not a rule for each case.
  A new conversation costs a little less.
- A command behind a button meets, when somebody of a higher role clicks it, all that its sender's own command would:
  the zones and claims where it acts, others' work in progress, and the sender's quotas, which it takes from. A player
  ends what they allowed by a button of their own, whatever their role. A click says when the sender's quota is used up
  and whose answer it waits for.
- What the game master does on a request that came through an agent with lower limits keeps those limits in all
  it makes for it: a rule, a bot's program, a program on a client, a helper, and what they do later. A helper's
  instructions are changed only by a request that may do as much as the helper; any other reaches it as a message.
- You get one answer: only the game master talks with you. A helper it hands long work to gives it the result, and no
  longer writes to you beside it. A result that came just as the game master's process ended is no longer lost, nor is
  the line it was reading.
- **On 1.21.1, windows and labels of a program with rounded corners no longer disturb other mods' effects.** The first one
  drawn changed the game's picture underneath, and smoke of Incoming, for one, was cut by an old picture until the window
  was resized.
- **On 26.4.1, rounded corners of windows and labels of a program clip what is inside them.**
- Voice no longer guesses among all languages: it listens for those of your computer, its keyboard layouts and your game,
  so a short line comes less often in a language you do not speak. If you speak one that is not among them, write yours
  in `voice.language` ([Voice for players](../players/voice.md#settings)).
- A village or another structure of the game's (`place jigsaw`, `place structure`) no longer stops the server while the
  game master puts it down, at any depth: its pieces are found off the tick and placed over several ticks. A deep village
  could hold a server for over a minute, long enough for its watchdog to stop it. The answer says how many pieces there
  are and where they reach; later commands of the same call wait until it stands, and a rule gets a job's id at once
  ([Safety](../admin/safety.md)).
- The game master sees what each command cost: one that held the server for a tick or longer says for how long
  (`held_server_ms`), whether it is the game's or a mod's, sent in a call, a function, a script or a rule's script. So it
  can take a lighter way next time; nothing is refused for it ([Methods](../develop/methods.md)).
