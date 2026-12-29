# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

- A game master's call acts for the person who asked: a note from another mind no longer lowers an owner's rights or
  stops a running script, and `for` names whose request it is when several people spoke
  ([Whose rights a request uses](../admin/permissions.md#whose-rights-a-request-uses)).
- A refusal names the person who asked when they can allow it themself, making an owner says how it is done, and a
  refused button tells the game master why.
- Scripts can use modded objects whose class names a client-only class: inherited and interface methods, their
  properties and public fields work, and for the rest the error says why and shows the way. A mistyped property on
  such an object or on one a mixin extended is now said as "No such property" instead of a class loading error.
- Scripts may read region files, and do anything with a copy of a world in another folder. Only writing the running
  world's own region files is refused, by the place of the file and not by its name.
- **What you decide for the server outlives a world.** The house norms and the profile you chose are now kept in
  `config/almighty/` (`norms.md`, `world.toml`): a new map starts with them, already set up. A world can still have its
  own ("on this map only: ..."), which wins there. The game master's answer says which one it wrote and how long it
  lasts. Norms and a profile a world already has keep holding in that world until you change them.
  [Setting the server up](../features/server-setup.md#house-norms)
- The game master knows that the block log may miss what another mod's own explosions removed.
- Players are no longer disconnected at the end of a long piece of work: the hover of its receipt shows the first
  actions and how many more there were. A line of the game master with a string too long for the game to send (over
  65,535 bytes) is refused to it instead of disconnecting its readers, and so is such text in its commands below the
  owner.
- When the game master looks for a biome or a structure (`locate`), the server no longer freezes: it searches off the
  tick, and the game master gets the place when it is found. Inside a function, a rule or behind `execute store`, where
  the search would hold the game, it is refused with the way that works
  ([Safety](../admin/safety.md#what-protects-the-server)).
- A bot stays in the scoreboard team it was put in, so team games work with bots: death messages, friendly fire, colours
  and `@a[team=...]`. It keeps its `[bot]` in chat and the tab list; over its head it has it while it is in no other team.
- The game master hears you while it works: a long command, job or helper it is waiting on moves to the background
  within seconds when you write, and the GM host's clean-up of a long conversation gives way to you. Notes between minds
  are read during a turn, not after it.
- The GM host keeps a closed mind's transcripts for 30 days in `transcripts/` ([Privacy](../admin/privacy.md)).
- Minds use the Almighty tools without looking them up first, and call them from their shell by the same names and
  arguments.
- The GM host acks a line exactly when the game master has read it, and a request ends as soon as the work for it does,
  also after a restart of the host. Long work of a helper stays cheaper, as its conversation is shortened by itself.
- The GM host tells people at the first refusal that the model provider is overloaded, limited or refuses the account, and
  Sonnet answers while the game master's own model is overloaded. A new model or effort works at once, and a server
  restart no longer restarts the game master's conversations. With a subscription, boxed minds use its one-hour cache
  and know when its limit resets; Claude Code's own model settings reach boxes too
  ([Models](../reference/gm-host.md#models)).
- Each box of the GM host has a temp folder of its own. A folder in the machine's `/tmp` that your minds need goes in
  `[workspace] read_only`; otherwise there is nothing to do ([settings](../reference/gm-host.md)).
- The GM host hardens minds without a box: what people write reaches the game master exactly as written, and a mind
  is kept apart from your other Claude Code sessions and connectors.
- Undo is offered by the number of the change, which works as long as the change is kept (30 days by default), also after
  a restart. Undoing by job number is gone: job numbers start again with every server start, and one change may be the
  work of many jobs.
- A place where the game master is building is held by the conversation doing the work, not by the player who asked. Two
  conversations working for one player no longer overwrite each other, and one that works for several players no longer
  waits for itself. The refusal names the player and the conversation.
- The game master can save a place and put it back: `build` has the operations `save` (a box into a vanilla structure
  template) and `template` (lays one down, writing only the blocks that differ, as one undoable change). What is not
  saved or not written, such as entities, is counted in the answer.
- Bots take no player's place. A server with bots no longer answers "The server is full!" while people's slots are
  free, and reloading the whitelist no longer kicks the bots. The server list counts and names people only
  ([Bots](../features/bots.md#limits)).
- The voice setting `language` takes several languages, the main one first (`ru, en, uk`). Set it when your words come
  back in a language you do not speak: only the ones you list are recognised.
- `/gm who` also shows what the game master is doing for you in the background ([/gm who](../reference/commands.md#gm-who)).
