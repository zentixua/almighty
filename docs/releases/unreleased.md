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
- The GM host hardens minds without a box: what people write reaches the game master exactly as written, and a mind
  is kept apart from your other Claude Code sessions and connectors.
