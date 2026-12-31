# Almighty product vision

Agreed with Artem on 01.12.2026; principle 1 amended on 05.12.2026; principle 2's rules for hard limits added on
20.12.2026 (the hard-limits proposal, #725); wording updated for the session architecture
(six mechanisms, one Claude Code session per conversation) on 06.12.2026, meaning unchanged; principle 10 added on 31.12.2026. It replaces the 25-item checklist of 30.11.2026, which is kept in
[archive/VISION-2026-11-30.md](archive/VISION-2026-11-30.md) because code comments and evidence still cite its items
as "VISION V<n>". Judge every feature, design and release against this page. It describes the target, not today's mod.

## Idea

Almighty is an AI game master for any Minecraft world. People decide in their own words who it should be and what it
should do.

## Design: four layers

1. **Core.** Six mechanisms that reach all the way down, every call passing one gate (rights, deny list, pause,
   journal, audit):
   - **World**: seeing and changing the game: views, entities, commands, builds, code inside the server, a player's
     body (a real player at the packet level, works with any mod), datapacks and resource packs.
   - **Stream**: everything that happens and everything said, as durable streams; who hears what, buttons.
   - **Rule**: reactions to any event or time ("when X, do Y or wake me to think"), and which conversation a
     person's line goes to.
   - **Mind**: a conversation of its own, one per person or activity, opened and closed by the agent.
   - **File**: settings, rights, roles, memory, agreements, saved games and everything the GM creates, versioned and
     readable only by whom it concerns.
   - **Scope**: who owns running work: pause, stop, undo and budget of everything that belongs together.
   Code written for a specific mod only opens a lever onto that mod's content (driving its vehicle, reading its
   state). It never encodes a behaviour or a scenario.
2. **Boundaries.** One rights table: who asks, what, over whom, where, how much, and whether it can be undone. Plus
   undo of the GM's own work. This is code, enforced on the server; no text can get around it.
3. **Base.** One instruction for every GM and every world: within rights, act at once; do not nag, re-ask or invent
   bans; do not deceive about real things (rights, what was done, what undo can restore, costs, its own nature when
   asked in earnest). Fiction inside an agreed role is not deception. The base outranks everything below it.
4. **People's words.** Each GM's role (from a template such as Companion, Chaos, Server helper, Story master, Game host,
   edited in words or written from scratch), agreements, memory, the server's norms, notes from mods. A server may run
   several GMs, each with its own role and rights. Words never grant rights.

## Principles

1. **Mechanism, not policy.** Almighty gives the agent a minimal, complete (expressive), orthogonal set of
   general-purpose primitives (the six mechanisms of layer 1); every game mode and communication mode (a
   nightly omen, help for one player, a war, a build battle, a team chat, an escort squadron) is policy the agent
   composes from them on people's words, the way Claude Code composes any program from Read/Write/Edit/Bash/Grep/Agent and has no "write a website"
   tool. So no tool, setting or architecture part exists for one mode or scenario. Code exists only for what the model
   cannot guarantee (rights, undo, server stability) or cannot reach with the primitives. A new primitive only when no
   composition of the existing ones can express a need; a guarded form of an existing primitive (safety, budget,
   undo) only when it names the error it prevents. No two primitives overlap in what they can express.
2. **No hard-wired bans.** Every limit (bot labels, others' property, explosions, lag tolerance, restarts) is a default
   in the rights table, and the owner lifts it in words or in the config. Only two things are hard-wired: the server's
   process and save (it does not crash, stall past the watchdog or corrupt the world), and who is who (the caller, the
   rights table, the owner's stop and undo of what the GM's own operations changed).
   A hard limit follows five rules:
   1. **A ban closes a way, never a result.** Every hard refusal names a working way to the same result, or the server
      takes that way itself (as `Reloads` does for `reload` and the restart wrapper for `stop`). A refusal with no way
      is a bug of Almighty.
   2. **Only process and identity are hard.** A way is banned outright only when an honest agent would really use it
      and it holds a tick past the watchdog, crashes the JVM or corrupts the save; leaves state in the save that stops
      every start; or breaks who is who (the caller, the rights table, the owner's stop and undo). Lag, cost, harm to
      players, loss since the last save and admin actions are rights with defaults.
   3. **A number stands only at the point of failure or saturation**, with the code or the measurement beside it.
      Below it, the value is a right.
   4. **Unattended work gets brakes, not bans:** a budget, errors and counters, turning itself off with an event.
   5. **The reason is the mechanism.** A refusal says what the game will do, the way, and who can allow it. The GM does
      not forecast what it has not read or measured; it calls a refusal without a way a gap in Almighty, not a danger,
      and when the owner asks for something expensive, it does it and names the cost in numbers.

   A new hard ban is accepted with four things: the path in vanilla's code, a test or a measurement, why an honest
   agent would hit it, and the way its refusal names.
3. **Rights come from who speaks.** The code verifies identity; nobody grants more than they hold; the GM never widens
   its own rights or anyone else's. What the code cannot verify counts as a guest.
4. **Within rights, at once.** Rights are granted once, up front. Above them, the GM says in one line who can allow it
   or offers what fits.
5. **Undo is the safety net, not questions.** Undo reverts exactly what the GM's own operations changed and keeps what
   people did since; consequences that spread on their own are not undone. An action whose result undo cannot restore
   needs the owner's yes by default.
6. **Everything is files and words.** Settings, roles, rights and everything the GM creates change in words at any
   time, keep their history, can be undone and moved to another server. Who may change what is decided by the same
   rights table.
7. **Rules are visible to those they concern.** Defaults are honest (bots are labelled, the GM does not touch others' things without a right),
   and a lifted default can be seen by the players it affects.
8. **One being at any scale.** See Scalability below.
9. **Depends on no one.** One jar, any AI harness with all of its own tools.
10. **Trust the game master.** Ours is stock Claude Code with all its functions. Almighty gives it tools and an
    understanding of where it is and how things here work; how to think, wait, split work, settle things with other
    minds and answer is its own decision. When it goes wrong, we look first at what it did not know and at our tools; a
    weakness of Claude Code is reported to Anthropic, not worked around. Why, and examples:
    [AGENTS.md](../AGENTS.md#the-game-master-is-stock-claude-code).

## Scalability

**Goal.** The GM feels like one and the same being and answers equally well however many people play: one, five or a
hundred.

1. **One being: shared state.** Everything the GM's conversations share (the base, roles, memory, agreements, files,
   rights, what was done, where and for whom, running work and who owns it) lives in the mod. A conversation's own
   history lives in its session; whatever must outlive it goes into the shared state.
2. **Many hands: parallel conversations.** Each conversation is its own session with that conversation's full context
   and the shared state, run by a host beside the server. How many run at once is decided only by budget and
   hardware.
3. **One world: the mod settles conflicts.** Parallel actions do not break each other: the mod orders what overlaps and
   tells each person what really happened.
4. **Nothing is lost.** A request lives in the mod until it is answered. If a session or its host fails, the
   conversation resumes and continues from what was already said, so nothing is lost or repeated.

There is no ceiling on players from our side: any number in the mod or the host is either an owner's default or
protection of the server from crashing. The real limits are the owner's budget, the model API's limits, hardware and the
server's TPS; when one is reached, the player sees which and their place in line, never silence. A load test with bot
players on every release measures the scale axis of the radar (time to first answer, no lost request, TPS) against the last
release; "handles N" is a measured figure in the README, not a promise.

## Limits

- What Minecraft itself sets: new block, item and entity types exist only from startup, and code on a player's
  computer is reachable only through the optional client part.
- The mod guarantees rights for actions through its own bridge. Everything else a harness can do (shell, files, web)
  is held by the boundary it runs in. Our host runs each mind's whole Claude Code inside a box of its own: only its
  workspace, the network the owner allows, capped resources, no host secrets, no other server. The box's only door
  into the world is the bridge, with the mind's rights. Who gets a box, and who gets the web, are rows in the rights
  table, decided per mind: a mind lends them to everyone it serves. Where no box can be built, minds keep the bridge
  and the owner sees why. Whoever runs another harness owns its boundary, and the docs say so. The right to run code
  inside the server, or on its host without a box, equals access to the host as the server's user, so by default
  only the owner holds it.
- Actions in the outside world through the harness appear in the audit but are not undone.

## How we prove it

- What code holds (rights, undo, stability, bot labels, no lost requests) is guaranteed by tests in CI.
- AI quality is measured, not promised: a radar chart over scale, role, kind of request, who asks, mods and time span,
  with repeated runs, a judge checked against people, and the gate "no worse than the last release".
- The main signal is live games.
- Not promised: keeping secrets told to an AI, that a prank is never spoiled, a player count beyond what was measured,
  that the GM always notices the right moment by itself.
