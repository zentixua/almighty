# Three plain bugs: #693, #575, #577

**Superseded by #748**, which builds them and chose differently in places (for #693: no waiting, the absent person's
command runs from the place they left). Read that PR for what ships; this file is the evidence gathered before it.

**State: handed over.** These bugs are now built in their own task, so this file stops where the work stood: what was
confirmed, what was reproduced, what I would choose. Base: main at b18cec2, node 1.21.1-neoforge.
Paths are below `src/main/java/ua/zentix/almighty/`. Out of scope as agreed: #691, #743, new bugs.

| Bug | Confirmed in current code | Reproduced |
|---|---|---|
| #575 | yes (read) | **yes (run)**: GameTest `tamedsummonstays` failed |
| #693, an operator's build is held when they leave | yes (read) | **yes (run)**: the log line below; the test itself passed, see "Not done" |
| #693, a script job dies | yes (read) | **no**: the first test did not take the failing path; the corrected one was not run |
| #693, a rule is turned off | yes (read) | **no**: test written, not run |
| #577 | yes (read) | **no**: the first test failed for another reason (a 403); the corrected one was not run |

Files in [spikes/bugs/](spikes/bugs/):

- `reproductions.patch`: a new GameTest class, `GmNextBugsGameTests`. The version saved is **later** than the one that
  ran: the script, rule and bot tests were corrected or added afterwards and have not been compiled.
- `candidate-fix-unrun.patch`: the fixes described below as code. **Never compiled, never tested.** A sketch only.

Command (run): `./gradlew :1.21.1-neoforge:runGameTestServer`, exit 1, `2 required tests failed`
(`anothersbotstays`, `tamedsummonstays`); the rest of the suite passed.

## #575: undo removes a summoned mob a player tamed or named

**Cause (read).** `audit/Undo.java:642` (whole undo) and `:756` (a victim's part) keep a summoned entity only when
`Fingerprints.held` changed. That hash covers item slots and nothing else (`audit/Fingerprints.java`, `held`). It is
taken at the summon (`audit/Journal.java:513`) and stored as an int in record type 7.

**Reproduced (run).** Two horses summoned, one tamed and named by a player, both undone 100 ticks later:

```text
tamedsummonstays failed ... #575: undo removed the horse Bob tamed and named: {"change":1420,...,"entities":{"removed":1},...
```

**Is "any NBT change counts" possible? Measured (run): not safely.** 82 summonable types were spawned in one spot, made
invulnerable, teleported back each tick, and watched for 6000 ticks. Saved keys that changed after creation:

- on all 82: `attributes` (and `Invulnerable`, which the test itself set); `Motion` on 81, `Rotation` on 31;
- on some: `Fire` 11, `Air` 8, `Brain` 6, `Health` 5, `NoGravity` 5, `TimeInOverworld` 3;
- on one type each: `Age`, `AngerTime`, `AngryAt`, `AttachFace`, `BatFlags`, `DespawnDelay`, `EggLayTime`,
  `HurtByTimestamp`, `LastGossipDecay`, `Lifetime`, `Moistness`, `OnGround`, `Peek`, `PuffState`, `Sitting`,
  `TicksSincePollination`, `listener`, `scute_time`, `state`.

Some of this is the test's own doing (the crowding, the teleports), and a real world adds fights, breeding, grazing and
trades. Read it as "at least this kind of thing", not as a complete list. An ignore list would be about 25 keys for one
game version, may differ on 26.x, and cannot be known for mods. Each missed key makes undo stop removing untouched mobs.

**Choice.** Fingerprint what a person can give a mob, through interfaces rather than a list of mobs: items (today),
owner (`OwnableEntity`, as `Mc.ownerId` reads it), custom name, and whether it is leashed. The rights table already uses
the same idea of "someone's mob" (`EffectReader.whom`, `policy/effect/EffectReader.java:864`: owner, rider, name). The
value is compared with the one at the summon, so a boss the GM named itself still goes. One method changes (about 4
lines); both undo paths and the file format stay as they are.

- Not covered: dyeing, shearing, a villager's trades. An undo still removes such a mob; say so in the docs.
- Risk: if the GM names its own mob in a later command, undo keeps it. The answer already reports `kept` and the tag.
- Rejected: comparing NBT around each player interaction. It needs a hook on every interaction and misses a horse tamed
  by riding, since that happens in a later tick (assumed from vanilla, not run).

## #693: a job dies when its requester goes offline

**Cause (read): two separate things.**

1. **Op levels are read from online players only.** `policy/Nodes.java:33` (`refresh`) copies them once a second. When
   an operator leaves, their role drops, and `work/Jobs.java` (`held`) freezes their build as if they had lost the
   right. Reproduced (run); vanilla still knew the level (3) while they were away:

   ```text
   NX693 op build: opLevel offline by list=3 job {"id":70,"kind":"build",...,"state":"held",
     "held":"its requester may no longer build and undo own builds there",...,"total":4,"done":0,...
   ```

2. **Commands run as the player's entity.** `policy/effect/EffectDecisions.java:184` (rules), `:281`, `:286` and `:403`
   (commands) answer 409 "is offline". In a script job that becomes an error (`script/ScriptCalls.java`, `call`), and an
   uncaught one fails the job. In a rule it counts as an error, and 10 in a row turn it off (`rules/Rule.java:394`).

The script path needs a caller that acts for a person inside the script, which is a mind's call. A plain agent's
`gm.call` carries no `for`, so it acts at the agent's floor (read, `policy/Gate.java`, `rights`). That is the likely
reason my first test passed.

**Choice: wait at the call that needs the person, and only there.**

- Read op levels for players seen since the start, not only for those online. Builds then go on.
- Give the 409 its own code, `offline`. Nothing has run at that point, so the call can be repeated.
- A script call that meets it waits on the script's own thread until the player is back, then goes again. The job says
  whom it waits for. The wait does not count towards `timeout_s`; cancel, `/gm stop` and a scope stop end it.
- Bound the wait at 10 minutes (`Tickets.TTL_MS`), then fail as today: `scripts.threads` is 2 by default, so one absent
  player must not hold a slot for good.
- A rule skips the fire without counting an error.
- Undo and scopes: the change stays open while the job waits, so `undo` answers "still running: cancel it first".

**Rejected.** Running without the entity: `~`, `^` and `@p` would silently mean another place, and `@s` nobody.
Holding every job of an absent person: a script that only builds or reads needs no entity and would stop for nothing.

## #577: another player's request removes a bot

**Cause (read).** `bot/Bots.java:461` (`mine`) compares only the spawning agent. `Bot` keeps `spawner` and `scope` but
no
requester. A job does better (`Api.java:267-273`): same agent and same requester, or the mind it was made in, else
`undo.any`; `Undo.revert` repeats that rule.

**Choice.** Store the requester at spawn and apply the job's rule to `bot.remove`, ideally as one shared helper for
cancel, undo and remove. Driving stays shared: programs are already kept per requester (`bot/Bot.java`, `cancelFor`).

**Limits that stay (read).** One mind serving several people owns all its bots, as it does its jobs. One agent can still
stop another person's scope by name when both lie in that agent's own tree.

## Tests, size, order

Tests: the five in the patch, then an untouched, a tamed, a named and a leashed mob; cancel during a wait. Size, by the
sketch: S for each (#575 about 4 lines, #577 about 15, #693 about 60). Three separate PRs; they do not depend on each
other. Docs: a changelog line each in `docs/releases/unreleased.md` and its Russian twin, and the architecture pages
`journal.md`, `scopes.md`, `bots-compat-voice.md`. Nothing here needs Artem's word.

## Not done

- The corrected script and bot tests and the rule test: not compiled, not run. No fix was compiled or run.
- `opsBuildGoesOnOffline` cannot fail as written: `succeedWhen` retries after the job is cancelled and then passes. Its
  evidence is the log line. Assert outside `succeedWhen`.
- 26.x and Fabric: nothing run.
