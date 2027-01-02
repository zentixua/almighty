# Bots and vision

A bot is a real `ServerPlayer` (our `BotPlayer` subclass) with a networkless connection, like a Carpet player.
Everything it does goes through client packets and the normal handler (`channel.writeInbound` →
`ServerGamePacketListenerImpl`). Client-side calculations (movement, aim, tick-based mining, click delays,
vehicles) are reproduced from client code in `Controls` and `Vehicles`. Servers, permission plugins and mods thus
see an ordinary player: events, advancements, permissions, vanilla anticheat. `bot.act` steps and results:
`mcp/almighty.py` (`bot`). A timed key (`hold` with `ticks`) releases itself at tick start after `ticks` of the bot's
own ticks (`Bot.ticks`: bots take turns, so a key never runs out between two turns; another `hold` extends it);
rule-driven autopilot controls must use this. The bot executes a rule's step on its next tick,
after releasing expired keys: a rule running every tick needs `ticks` at least 2, or the key releases and presses
again (a new click for `attack`/`use`).

- Programs (`Program`): a `flow/` program (`if`, `repeat`, `wait`) whose leaves are `Steps`, read anew from their JSON each
  time they are done, since a step keeps its own progress. Its conditions see `Bot.fields` (what `state` answers, without
  mail and programs), `ticks`, `last` and results kept with `as`; `{name.field}` in a step is filled from kept results
  only, with letters, digits and `_ : . -`, so nobody's words become a command. `Steps.Target` is a point, a name or
  UUID, or `nearest` with a condition on the fields of `world/EntityFields` that eyes tell (`Eye.ASKED`; of a player the caller may not know, `Eye.SEEN`); `Steps.Nobody` (nobody matches) is told in the step's result and does
  not end the program, unlike `Failed`. At most 256 steps (past that the refusal says to split: the next `act` queues, without a bound of its own) and 64 begun in a tick, one round of a loop per tick; the bot's fields are worked out
  once between two steps (without bag, menu and crosshair unless a condition asks), and once 512 creatures were looked at the
  next step waits for the next tick (`aCrowdDoesNotHoldTheTick`: 40 searches among 300 creatures take 24 ticks, the worst 7 ms). Rights that depend on what a step holds read
  every object of the program (`Flow.objects`), so nothing nested passes unseen. What a loop
  holds is let go when it is over (`Run.Host.left`). A paused scope lifts the keys and presses them again (`Controls.rest`).
- Clicks (`Aim`, #689): a crosshair always lands on something, so a step with `at` turns the bot, reads the crosshair
  (`Controls.pick`) and presses only when it is on the named block, face or entity; otherwise `ignored` says why. The
  measured causes of misses: look angles are floats through the sine table, up to about 0.001 of a block off, so a ray
  aimed exactly at an edge passed it in 17 to 31 % of clicks on a full block (up to 79 % at a snow layer's corner):
  points on a face are looked at 0.01 inside it, and a whole block is looked for at its shape, not at the middle of its
  cell, which passes over a snow layer or ladder; and the line of sight: a point in an empty cell, behind a block placed
  a click earlier or on a face turned away sent the click on to whatever was behind. Motion, several clicks in one tick
  and reach were not causes. A use with nothing at all in reach is still made (`missed`): throwing and shooting need it.
- Walking (`Walk`, #740): `walk_to` on foot is driven by `engine/`, the walking core of Baritone (LGPL-3.0). Each tick it
  says where to look and which keys to hold; `Controls` holds them, so it moves as a client does.
  - Source: `scripts/sync_baritone.py <checkout>` writes the vendored files from the pinned commit (`--check` compares);
    never edit those by hand. Of what our settings keep off, breaking blocks, jumps over
    gaps, sprint jumps and ways round mobs are not taken: to have one, take its files again there and drop its cuts and the
    names it needs (`NAMES`, `stonecutter.gradle`). Files that say "Written for Almighty" replace
    upstream's client parts (`PathingBehavior`, `BlockStateInterface`, `IPlayerContext`...). One 1.21.1-form tree serves
    every node: name changes are plain renames in `stonecutter.gradle`, the few real differences conditions the script writes.
  - Chunks: every block read goes through `getChunkNow` (`EngineSourceTest` has no exemption; `ChunkLoads` sees it at run
    time). The search runs on one low-priority thread for all bots over a copy of 121 columns, taken 24 a tick; the start
    is computed after the copy. Unloaded ground is unknown, so a far goal is walked in parts.
  - Start-up: the first bot's spawn loads the engine's classes and block tables on that thread (`Warm`), else the first
    walk costs tens of ms of one tick.
  - Keys are compared with `controls.held()`, not with what the step pressed: a paused scope lifts them all.
  - Water: a path starts at the surface, so a sunken bot holds jump first; not rising for 40 ticks is a roof. Under a ledge,
    or in the bubble column over magma that drags down faster than a swimmer rises, it first swims to the nearest open water
    within 4 blocks.
  - Doors: the only click is on a block with the `open` property under the crosshair. The first refused one ends the step
    with the refusal (`Bot.takeRefusal`).
  - Blocks the core does not know by class are judged by their collision shape (`BlockStateInterface`), a mod's and
    vanilla's alike.
    - In the way: vanilla's `isPathfindable` lets anything but a full cube pass, so a shape higher than 0.6 counts as solid
      (`tall`), ladders and scaffolding aside.
    - Stood on (`footing`, #773): a player's body is let down on the middle of the shape with vanilla's own
      `VoxelShape.collide`; where it stops, up to 1.2 (the head then still clears the third cell), is the height. Held at
      the four corners of the cell too, at most a step off, it is ground like any other. Held only in the middle (a
      lantern, a shaft, a pane), it is gone up onto to hop over it, never walked along: between two of those a body falls.
    - Nothing to stand on: a pit deeper than a step (a cauldron, a composter), what hurts (vanilla's `isBurningBlock` and
      the core's `avoidWalkingInto`), what holds a jump back (honey), a shape that changes with its place
      (`hasDynamicShape`: shulker boxes, powder snow) or gives way (a big dripleaf). Nothing tells
      which of a mod's blocks hurt; the bots note says so.
    - Upstream's rules for bottom slabs go by that height: a jump when the rise is over 0.6, none over 1.25; on
      a top below 0.875 the feet still lie in the block's cell and count as one higher (`playerFeet`). From a top below 0.4
      the block beside it is no step up: a jump, and no diagonals.
    - The shape is asked with a context of its own (`SOMEBODY`), not `CollisionContext.empty()`: Create's blaze burner
      answers that one with a lower shape than bodies meet. 353 distinct shapes of Create, Sophisticated Storage,
      Supplementaries, Farmer's Delight and Handcrafted, each alone in a passage one wide (a sweep by hand, 30.12.2026):
      334 are crossed; fences, walls, shut doors, pits (a basin), spikes and what hangs at the cell's side stay closed.
  - Stuck: the executor's own time limit starts anew when the body slips back a step, so `PathingBehavior` also counts
    ticks without a further step along the path.
  - Following (`walk_to` with a name): a new way is searched for when they are a third of the distance (2 blocks at
    least) from where the present one leads, at most once a second, or every 8 ticks when it is about to end. The copy
    and the search go on while the old way is walked, and the new one is taken where `PathExecutor` says the body is
    safe; standing still for each search never caught a walking player. For someone on the move the goal is the cell
    they will be in 15 ticks on, and the walk ends as soon as the bot is within `within` of them, wherever the way
    leads. Within 24 blocks the copy is 25 columns; a way that leaves it is searched for again with all 121. Losing
    paths 8 blocks apart does not add up to being stuck. Beside a swimmer jump stays held: a body without a key sinks
    and drowns. Within 1.5 blocks of them it steps back, up a block if need be: a body where they must land from a jump
    pushed the leader back down until it gave up.
  - Any other body (#986). The core's moves have a player's body built in, each in the cells it asks for and in how it
    steers, so no setting makes one of them right for another. The body is one value, `Body`: the box and what the
    attributes and effects let it do, read anew each tick from the game (`Body.Gauge`). A player's
    (`Body.ordinary`: 0.6 by 1.8, step 0.6, jump 1.25, fall 3, a speed the usual effects give) walks by the core's moves,
    untouched. Any other gets the one move `MovementStride`, eight ways to the places of the next column, whatever takes it
    there: step, jump, fall, swim, ladder. `Moves.of` chooses the set, once, by the context's `Room`.
    - `Room` alone says where a body stands and what it gets through: it lays the body's box against the blocks' own
      collision shapes along the way (lift, across, down), a door or gate a hand opens taken as open, what hurts given a
      berth. A cell has one place: its middle, or where the body does not fit there, the nearest spot flush with what is in
      the way; so one wider than a block walks a passage two wide. Cells are counted as the core counts them (`Room.cell`
      is `playerFeet`), since goals are.
    - `Tread` holds the keys for a body of any speed on any ground: vanilla keeps a part of the speed each tick, so the key
      goes up when the glide covers the rest, looking against the drift; when one press would carry it past, it sneaks.
    - A move that did not work (slipped off, 50 ticks without getting nearer) is left out of the searches of the same walk
      (`IPlayerContext.avoid`), so the next way is another one; the final reason counts them.
    - A move is done only where the next one of the path takes over (`MovementStride.goesOn`): the executor looks for an
      earlier move that knows the body's cell otherwise, does it again, and so on without end within one tick.
    - Measured (31.12.2026). A player's body: the same way to the last digit on seven legs, 34.7 µs of a tick against 30.9
      (the median of 25 laps; measuring the body is 1.2 of it), the search the same. Other sizes on one field: 48 µs at scale 1.5, 60 at 3,
      140 at 8, 1 ms at 16, where a player's took 61 to 68; a search 2.4 ms against 1.1 to 1.6, 32 ms at 8, 250 ms at 16, on
      the worker. In random rubble three blocks high, 12 fields and seven sizes, 160 of 168 ways were walked to the end, and six
      of the others ended in `no way found`.
    - To a floor under water a body sinks: at most 40 ticks a block, less where falling water beside a wall pushes it down. The
      cost counts it; the clocks do not have to, since they run only while the body gets no nearer.
    - Somebody in the way: vanilla pushes two touching bodies apart by 0.1 a tick, and a walk presses with 0.098, so two whose
      middles are a block or more apart when they touch hold each other for good; players' bodies slip past. After 12 ticks
      without getting nearer the way is searched again with the living things around counted as taken (`PathingBehavior.goRound`);
      with no way round, the body stands aside for 30 ticks without a key, which lets it be pushed along. A player's body has no such
      search: it keeps the core's moves. Another bot holds nobody up (below).
    - A jump always goes its full height, so one whose top is further above the landing than the body falls unhurt is no way.
    - The body changes on the way: path, copy and search are dropped in that tick and begun anew (`PathingBehavior.tick`).
      `Body.Gauge.unable` names what no plan helps against (speed or gravity 0, asleep).
  - A mount that walks on the ground and stands still without a key (`Vehicles.walks`; not a pig or a strider) is such a body too: `IPlayerContext.mover` is it, up to the rider's
    head, without a jump (that is a charge of the key), steered by the forward key alone, since sneak gets off. Everything
    else that is ridden goes straight (`Ride`).
  - No headway: 160 ticks on a way within one block of one place end the step, whatever holds the body (`Walk`), and `stuck`
    names the block or the one it stands against (`WalkTo.against`). A body that never comes down to the ground
    (levitation) ends it after 100. Searching, waiting for chunks and standing beside whom it follows do not count.
- Bots that meet (`BotPlayer.push`): two bots push each other only while both rest: no key that moves them along, and ground or water to stop them.
  - Why they hung: on the server each of two touching bodies pushes both, in its own turn. That is up to 0.077 a tick for ordinary bodies
    that touch, against 0.049 of a key of flight, 0.02 of a swimmer's and 0.098 of a walker's, and it adds up with each body more. The push is
    there as long as they touch, so nobody gets through by pressing on.
  - Measured (2.1.2027), a doorway one wide and two high, half the bots on each side, four trips each (trips done, ticks):

    | | Vanilla's push | Not between two in flight (#1119) | While both rest |
    |---|---|---|---|
    | 12 on foot | 48 of 48, 1203 | as vanilla | 48 of 48, 820 |
    | 12 in flight | 47 of 48, 1311 | 48 of 48, 515 | 48 of 48, 516 |
    | 12 mixed | 47 of 48, 1129 | 48 of 48, 892 | 48 of 48, 737 |
    | 100 on foot | 347 of 400, 1517 | as vanilla | 400 of 400, 1066 |
    | 100 in flight | 264 of 400, 3009 | 400 of 400, 600 | 400 of 400, 638 |
    | 100 mixed | 322 of 400, 2572 | 384 of 400, 1345 | 400 of 400, 1114 |
    | 12 swimming | 30 of 48, 2758 | as vanilla | 48 of 48, 1779 |
    | 12 up and down a ladder | 47 of 48, 1282 | as vanilla | 48 of 48, 1000 |

    Stairs, a bridge and a passage one wide and big bodies gain 14 to 48 % of the ticks. Ridden mounts are the same: vanilla never pushes one.
    With 100 on foot a server tick takes 6.1 to 6.7 ms, 9.0 to 9.2 with vanilla's push.
  - Other rules measured. Never between bots: as quick, but 20 sent to one spot on foot stand in one another for good, 0.05 blocks apart
    (now 0.78, as with vanilla's push). While neither holds a key, in the air too: those who hover at one spot slide 2 to 10 blocks
    off it, since nothing stops them. Each pushed only in the other's turn, as a person's client has it: 355 of 400 with 100 in
    flight. Standing aside for who comes (#1119): 32 of 39 trips with 8.
  - The price: in flight bots can stay in one place, and a bot on its way goes through one that stands.
  - Vanilla hurts who stands among 24 others or more (`maxEntityCramming`), and counts them whether they push or not. In survival: 100 on foot
    through the doorway, no damage; 60 who swim to one point, none, with vanilla's push 6 died; 60 on foot to one point, one hit in
    all. Bots that rest in water without pushing were crushed: 6 of 30, 36 of 60. That is why water counts as rest.
- Flight (`FlyTo`, `Flight`, #689): `walk_to` takes it when `abilities.flying` and not riding, chosen as the step starts.
  - The body's numbers come from the game each tick (`Flight.of`): a key's push from its flying speed, and the part of the
    speed kept: 0.91 across (26.4: by `air_drag_modifier`) and 0.6 up or down. Let go at speed `v`, an ordinary bot glides
    `v / 0.09` and `v / 0.4` further, and one press moves the end of its glide by 0.54 blocks across and 0.375 up or down.
  - The way (`Airway`, `AirSearch`, #1111): straight while that is free, which is asked of the live world and costs no search;
    else from corner to corner of a way searched off the tick (`Lookout`, the same copy, worker and queue as walking; a flier
    takes columns another bot copied within the last second: 100 bots in one town held 0.9 MB of copies instead of 10).
    - The search has its own loop. The core's ends by a clock and with a way to anywhere, and makes each step a movement of
      feet. This one takes the core's nodes and open set and asks `Room` where a body of any size fits in the air.
    - Two searches take turns, from the bot and from the goal, and the way is where they meet. One that runs dry without
      meeting ground it cannot read proves `no way found`: a closed house in a few hundred cells, where the air outside
      would take seconds. Together they give up after 60,000 cells, a big body after fewer (`Room.bulk`), since all bots share the worker. A way that leads only to the edge of what is loaded is
      flown, and looked for again there.
    - Steps a straight line can replace are joined with room to spare, since a slanting flight leaves its line by up to half
      a block. At a corner in the open the bot runs on past it as far as it is free; into a narrow place it goes from rest.
    - A gap lower than the body and a press (a window two blocks high) is entered pressed against the wall above or below
      it, by single presses: a tick moves the body less than the gap leaves it, so it slips in as it passes the height.
      Where a press moves it more than that, the gap counts as shut.
    - What hurts and the body touches as it starts, or at the goal, is flown through, with all that hangs together with it: a
      lava lake (`Room.spare`, `spread`). A portal only when the body is in it at the start or its point is: beside one it stops
      a little off (`Room.aside`).
    - A way is left for the straight line only where that is seen free to its end, or past what shut it (`Airway.past`).
    - Held up by something for half a second it searches anew with fresh copies, never straight again from there, and from
      the second time on without joined steps round that place; after eight times it says `stuck`.
  - It flies no faster than the opposite key can still stop it at the goal (`Flight.fastest`, reckoned back from the
    stop). Up and down the air itself stops a body within a few ticks, so there the key only goes up in time.
  - The end of a glide moves by whole presses, whenever they are made, so presses along one line end only at every 0.54
    blocks. Across, the bot can press any way: two presses at an angle add up to anything shorter than two
    (`Flight.settle`), so it stops at any point, also a fast one, whose press carries it 2 blocks. In height nothing finer
    than a press exists with a player's keys.
  - The step is over when the bot is within `within` and its glide with every key up ends at most half of that off,
    and at most 0.25 blocks past the goal (`FlyTo.stays`). With a `within` over the usual 0.6 (a fast body: over what it may come to rest off) it goes to a place that much
    short of the goal, so a wide one ends it sooner. Waiting for the dead stop instead held a hop of 5 blocks for 30 ticks
    after the bot was there. One that gives up brakes to rest first (`Flight.stop`).
  - What a block keeps from it, a slab under a point named by whole numbers or a wall's face, is not waited for
    (`FlyTo.touches`): on that side the bot is as near as it gets, and no key goes on pressing down there. A bot held down
    on a floor is on the ground to vanilla, which slows and pushes it like one on foot: reckoned with the air's numbers it
    slid about and did not arrive.
  - Braking is the key back or aside, never a turn round: `press` takes the key nearest to the way and turns by the rest.
  - Across and up are separate keys with their own speeds, and pressing both would fly an L: the height follows the line
    from the start to the goal at the bot's place, and the bot goes across no faster than its climb can follow (within a
    block of the line). It owns the movement keys while it runs (one left held by an earlier step would carry it off). A
    wait for chunks is not `stuck`.
  - To someone (#770) the goal is the place `within` short of them on the bot's side, named anew each tick, and their
    speed is taken off the bot's own when the glide is worked out: without that a follower trails by eleven times what
    they move in a tick (2.4 blocks behind a walker, 12 behind a sprinting flier). When they stop, it presses back
    towards the place and brakes. After someone who moves more than a press a tick it steers by what the glide leaves
    alone, not by the braking law: that one counts where they are now nearly whole, a late packet of theirs too. It
    sprints from ten presses off, after someone about as fast as flight without sprint from six: nearer, a late packet
    of theirs, which counts elevenfold, would make it sprint into them. Their speed is smoothed over some ticks, since a
    client's movement packets do not come evenly. `GmBotFlightGameTests` measures the legs and logs them (`Almighty #689
    flight`).
- One cell (`Cell`, #1113): this block, there.
  - The game is asked, no list of blocks: `Placing` lets `BlockItem.getPlacementState` (`mixin/BlockItemAccess`) say what each click on
    each neighbour's face would place, for the looks that differ, with the bot's look and sneak key stood so for the question. From where
    the bot is some twenty questions mostly do; else up to some hundreds, 64 a tick at about 4 µs.
  - What cannot stay is refused before any click (`Placing.falls`): a lever on a ceiling that is not there, sand over a hole. A click
    would leave it otherwise.
  - Of the rest each named property is the placer's choice or the game's. The game's is what the neighbours make of the wanted block as
    soon as it stands there (`Block.updateFromNeighbourShapes`: a fence's sides, the shape of stairs), and what no click brings, not even
    one on a face that is not there (`Placing.imagine`: a second slab, the bend of a rail, a lamp's light). The step clicks without regard
    to it and looks again: what is otherwise then goes into `differs`. A choice that only a face that is not there would bring (a log that
    lies, on a bare floor) is refused, and so is a direction that is only turned from what a click brings (`turned`: a bed asks for
    room inside `getStateForPlacement`, so the way that has none is never answered).
  - Nothing is written while it is asked: `updateShape` may change the world (bamboo), so it gets a level that reads only (`Unwritten`).
  - Where no place does for crouching eyes, the same is looked for standing, on what does nothing when it is used
    (`Placing.standing`, `inert`).
  - More clicks on the block itself (a double slab, candles, snow) go on while the game says each brings it nearer.
  - Every click is made sneaking, since what a mod's block does when used is not known, unless only a click without brings the block (a
    chest beside a chest). In flight jump goes with sneak, or the bot would sink.
  - Mods' code never runs on the worker: the search asks `Sight`, geometry over outline shapes.
- To where something can be clicked (`Approach`, #1113): from afar near the point, then a search whose goal is any place from which `Sight`
  holds. On foot that is a goal of the core that sees the copy (`PathingBehavior.Seeing`), in flight `AirSearch` with a test of its own.
  `walk_to` with `reach` (`Reach`) and `cell` use it. The crosshair decides at the end; a place where it fails is left out of the next of
  four tries.
- `pick` (`Pick`, #690) sends the client's packets: 1.21.1 works the item out on the client (carried item or
  `ServerboundPickItemPacket`, a new one through `ServerboundSetCreativeModeSlotPacket`), 26.x names the target
  (`ServerboundPickItemFromBlockPacket`/`FromEntityPacket`) and the server does the rest. A new item is decided as the
  `give` of it (`EffectDecisions.botItem`): creative is a game mode, not a right. So is what a creative
  menu click makes (middle click, middle-button drag: `Steps.MenuClick.made`). Like `give`, it is not in the undo
  journal when the holder is a bot.
- Vanilla moves player-controlled vehicles (horse, boat, pig and strider with a fishing rod, camel) where the
  driver is local (`Entity.isControlledByLocalInstance` → `isLocalPlayer`): on a real player's client, while the
  server waits for coordinates. The common path is player input: `BotPlayer.isLocalPlayer` is true while the bot
  drives a vehicle tagged `almighty:driven_by_rider` (`Vehicles.local`), so the server simulates it. The tag lists
  vanilla vehicles; a mod or datapack can add vehicles driven by rider input (`xxa`/`zza`, jump, sneak), rather than
  client keys. Code behind the local-driver check may access client classes and crash a dedicated server, so a bot
  does not drive untagged mod vehicles as local. Input uses `ServerboundPlayerInputPacket` (also sent by clients).
  Vanilla's extra client behavior is reproduced from client code in `Vehicles`: riding jumps (`LocalPlayer.aiStep`:
  hold charges power, release calls `onPlayerJump` and sends `START_RIDING_JUMP`) and boat controls (`Boat.controlBoat`,
  client only). Bots apply boat controls after the boat tick; clients apply them between drag (`floatBoat`) and
  movement, so divide thrust and turn by the next tick's drag (`getStatus`, fields `status`, `deltaRotation`,
  `landFriction`, via reflection): speed and heading match the client exactly.
- Mod vehicles driven by client code (client keys, pilot-side flight) cannot use the common path: that code cannot
  run on a server without client classes. Use a mod compatibility driver (`VehicleDriver`: pilot tick with bot
  input axes, named mod keys for `press`). Without a driver or tag, the bot cannot drive it (`steering` in `bot`).
- Immersive Aircraft (`compat/immersiveaircraft`; `compileOnly` and present in GameTest, absent from our jar and
  `mods.toml`): IA reads `KeyBindings` for a local pilot (crashes on a dedicated server), so after the aircraft tick
  the bot performs the pilot step using IA methods in client tick order: `setInputs`, `updateVelocity`, `applyBoost`
  (using boost before the tick reduces it), `updateController`, `move`, control smoothing. Three protected methods
  use reflection (no public path to the pilot step; checked against IA 1.5.2, 1.6.0 and 1.7.0 for 1.21.1). If missing,
  log a warning and disable bot aircraft control. Controls: `left`/`right`, `jump`/`sneak`, `forward`/`back`
  (aircraft: heading, throttle with brake, flight stick). Collision uses the client formula and
  `CollisionMessage.receiveServer`; dismount and boost use `press` with the key name (`CommandMessage.receiveServer`).
  Airborne dismount requires a second press within a second, as on the client. IA disables vanilla sneak dismount
  for its vehicles.
- `press_button` (`Talk`, `Buttons`, `OpenDialog` on 26.x) does what the client does at a click: a command goes the way of the `chat` step
  (deny list, content limits, drops), a custom click to the server, a link or a text only into the result.
  The game master's own button (`almighty act <id>`, `ChatActions.pressed`) is the call of whoever drives the bot, as if they made it
  directly: their caller unchanged, so nobody gets by a press what they are refused, and what it leaves (a rule, a mind) is theirs. The
  button's sender bounds it as in a person's click, the driver being the one who clicks: where the driver may do more than the sender, a call that is no
  command is the sender's own ([Feed and chat](architecture/feed-and-chat.md)). The bot is only the body: a command runs by `execute as <bot> at @s run …`, judged as the
  driver's own: below the owner it is refused where zones or claims protect places (`CommandZones`), as any `execute as` is, and where
  the driver's level does not reach `execute` (a member in the `public` profile, whose bot presses such buttons only for what is no command). The bot's role plays no part, since the driver could do it all without the bot. The bot hears that it was done, or why not. The audit has a `click` with the bot, the button
  and its `driver` just before the call. A bot the server itself drives (a script's or the console's program) is refused and told the way: call the
  method (`GmBotButtonGameTests.aPressIsItsDriversOwnCall`).
  A press answers no question: `Decisions` takes no answer from a bot and `/gm adopt` moves nothing to one, whatever way it came. It is no click of a person either
  (`Tickets.isOwn`), so below the owner it writes no grant; an owner's own call may write theirs, and so their own button pressed by their bot, never a weaker sender's
  (`GmBotButtonGameTests.aBotsPressIsNobodysConsent`).
  The bot's inbox has what a button shows on pointing at it (`shows`: of the game master's own, the call; only for whoever's bot it is
  and for `observe.lines`, `GmBotButtonGameTests.whatAButtonCallsIsNotForEverybody`) and the refusal's own words.
  A command an operator bot types or presses that it could not run without that level is bounded by its driver's kinds of effect as well
  (`EffectDecisions.botCommand`, `GmBotButtonGameTests.anOperatorBotIsBoundByItsDriver`).
- `payload` sends the game's own packets of a menu as well (`ClientPackets`: a row names the codec, what must be open and which of its texts others read, which pass `Forgery`), with the right `bots` as `menu` has; one a step sends is refused with that step's name, and any other of the game's, since nothing here can tell what it would do. `state` shows what such a choice is made by (`MenuView`): `offers`; `numbers`, every number the menu sends its screen, a mod's too, by name for the game's own menus and by its place for others; `choices`, what `menu_button` picks between.
- Client mod packets use the `payload` step (id and bytes after the id in base64): decode using the serverbound
  packet codec (`ServerboundCustomPayloadPacket.STREAM_CODEC` on `RegistryFriendlyByteBuf` with server registries
  and a NeoForge connection, like the network layer); handle with the mod's normal handler through the bot's
  connection. A common path for mods whose buttons and menus send custom packets (server-side simulation), with
  no mod-specific code: agents get bytes from mod sources or notes. Unknown id (`DiscardedPayload` from the codec)
  is a step error: the server silently discards it, so the agent would never know. Trailing bytes and any codec
  error (including `StackOverflowError` on nested items) are step errors, like the network layer disconnecting a
  client, never a tick crash. Reject over 32767 bytes (vanilla limit). The step is allowed: the bridge is already
  host-only with operator scripts, and the bot sends what a client could send.
- Respawn (death, leaving the End): `PlayerList.respawn` recreates the player with `new ServerPlayer`; no NeoForge
  event selects the class. `PlayerListMixin` (`@WrapOperation` on that `new`, MixinExtras) creates `BotPlayer` only
  for bots, leaving others untouched, like Carpet: a narrow mixin rather than bot relogin or our own `respawn` copy.
- Slots and whitelist: a bot enters past vanilla's login checks but stands in its player list. Where vanilla goes over
  that list and means people, `BotPlayer.people` leaves the bots out: the slot limit (`PlayerListMixin`), the kick of
  unlisted players and the server list's number and names (`MinecraftServerMixin`). Elsewhere a bot stays a player:
  `/list`, the query protocol and `PlayerList.getPlayerCount`, which also keeps a server with only bots from pausing as
  empty (26.x).
- Saves (`BotAdvancementsMixin`): vanilla writes every player's advancements at each save and goes over all of the
  server's to do it, so with thousands of them bots made up most of an autosave's pause. A bot's are written only when it earned
  or lost one since the last write (a failed write counts as none), or when the file is missing; one changed by hand while
  its bot is online stays so until the bot's next change. They are not left out altogether: `/reload` saves
  everybody and reads the files again, and a bot that comes back would earn, and be rewarded for, everything anew. Its
  data and statistics change every tick and are written each time, as a player's. Measured on 1.21.1 (31.12.2026, 4 cores,
  5,301 advancements, `PlayerList.saveAll`, median ms, two runs each): 50 bots 131 and 134 before, 80 and 63 after; 100 bots 280 and
  253 before, 131 and 123 after. When every bot has earned something since, a save costs what it did. What is left is
  mostly the files themselves.
- Connection: `BotConnection` (a `Connection(SERVERBOUND)`) + `EmbeddedChannel(BotSink, connection)` (active in the constructor),
  then `NetworkRegistry.configureMockConnection`: NEOFORGE connection type with every mod channel (otherwise mod
  packets to bots would fail). Login: `placeNewPlayer` with `CommonListenerCookie(…, ConnectionType.NEOFORGE)`.
  Register the bot in `Bots` before login (tab names and login events already know the bot).
- Before `placeNewPlayer` a bot passes the loader's pre-login step (`Platform.preLogin`, #760), where mods load a player's
  data off the server thread or refuse them (LuckPerms does both). NeoForge: `RegisterConfigurationTasksEvent` is posted
  for a real configuration listener (`neoforge/BotConfiguration`) and the mods' tasks run in order; NeoForge's own tasks
  are skipped (they negotiate with a client), and tasks that send something to the client get 1 s in all (at least
  0.2 s each), since nobody answers. Fabric: `ServerLoginConnectionEvents.QUERY_START` with a real login listener (`fabric/BotLogin`), its
  `waitFor` futures awaited. Fabric's `ServerConfigurationConnectionEvents` are deliberately not fired: a bot negotiates
  no channels, so registry sync and mods that require a client would refuse it as a vanilla client. No server-thread
  wait; 30 s at most (`BotLogin.LOGIN_WAIT`). `BotConnection.ended` carries the reason when a mod disconnects the bot,
  there or in a join event; one login per name runs at a time; the spawn then fails with it and nothing stays in the player list.
- Just before `placeNewPlayer` the server vouches for the bot's connection (`Logins.vouch`), for a login mod that lets in
  only whom its own check saw. A login packet instead would not do: MixAuth would give the bot the UUID of
  `OfflinePlayer:<name>` and ask it for a password, or ask Mojang when the name is somebody's account. What a login mod
  decides otherwise still refuses the spawn with its reason.
- `EmbeddedEventLoop.inEventLoop()` is always true: writes run immediately on the server thread. `BotSink` must
  complete the promise (`trySuccess`) and release the message: protocol changes wait for writes with
  `syncUninterruptibly`, otherwise deadlocking the server thread. Packet queue: at most 20000, discard oldest entries.
- Bot connections are not in `ServerConnectionListener`, so nothing ticks them; `Bots.tick` (start of the mod's
  `ServerTickEvent.Post`) calls `doTick` and steps itself. All bots' ticks share `bots.ms_per_tick` in turns (`Turns`,
  #654: 100 moving bots held the server thread until the watchdog stopped it): at least one bot per server tick, the rest while the
  budget lasts, round robin, so a bot left out goes first next tick, like a player on a slow connection. Bots skip `ServerGamePacketListenerImpl.tick` (keepalive,
  idle kick, position reset to client coordinates with `absMoveTo`); vanilla `disconnect` still calls
  `handleDisconnection` via `executeBlocking`. That tick also reduces spam counters (chat and commands +20 per
  message, kick above 200; creative dropping). Bots decrement them by one per tick themselves (reflection), or the
  11th message over their entire lifetime would disconnect them.
- After movement, reproduce the movement handler: `chunkSource.move` (`Controls.track`), only when the bot comes into
  another section or turns to or from a spectator. `ChunkMap.move` goes over every tracked entity of the world: called at
  each step, as a client's packets do, it was 87 % of what walking bots cost (10 bots, 2,400 entities). Tickets change
  only at section borders, and vanilla works out who sees a mob there too. A bot waiting for chunks calls it once a second.
  Also `doCheckFallDamage`, player movement (`setKnownMovement`, added to projectiles: bow, trident,
  pearl), statistics and hunger (`checkMovementStatistics`). `ServerPlayer.checkFallDamage` is empty; fall damage
  requires this path.
- The vehicle, not physics, positions the rider. The world's vehicle tick seats riders (`rideTick` →
  `positionRider`) only where the world ticks entities (simulation distance from the player's chunk, with the
  chunk ready; not yet ahead of a fast aircraft over unloaded terrain; only the player's chunk in GameTest).
  Vehicles moved by the bot's pilot step (`VehicleDriver`) move there too, like on the client. After the pilot
  step, seat the bot like a player after client vehicle movement (`handleMoveVehicle` → NeoForge's
  `resyncPlayerWithVehicle`: `positionRider`, keep own view), and revert rider physics (`doTick`) as the handler
  tick does (`absMoveTo` to tick start). Otherwise the aircraft leaves entity-ticking chunks, the bot stays behind
  (and falls while still riding), its chunks stay with it, and the aircraft freezes in midair.
- Chunks: until chunks around the bot's bounding box plus its per-tick velocity, and two blocks more (vanilla's collisions
  look one further, and a key pressed in the tick adds to the speed), are ready (`getChunkNow`), do not
  tick the bot, as with a client loading the world (player physics reads blocks and fluids underfoot; unready
  chunks would load synchronously in the tick). NeoForge teleports load destination chunks synchronously (patch
  in `Entity.setPosRaw`, also used by `/tp`). Login with `pos` or another dimension first holds the location with
  a GM ticket (`Areas`, chunk plus ring), waits in the background up to 30 s (`BotLogin.PLACE_WAIT`), then teleports and
  releases the lease. Player tickets retain the chunks (`chunkSource.move` immediately after teleport; keep the
  lease 100 more ticks, as player tickets enter through a queue). Create `ServerPlayer` in the Overworld, like
  vanilla login (`getPlayerForLogin`): its constructor searches around spawn, which would load chunks in a mod
  dimension with a sky. Bot/player responses (`looking_at`) use `Rays`, not `pick`.
- The player ticket itself (`PlayerTicketTrackerMixin`, before 26.4, which fixed it): vanilla compares a chunk's level with a record a worker thread
  writes later. With the workers busy, someone who came and left within that time made the next one to come to that place
  get no ticket, and a bot hung there for good. Any player's fault, a bot's only shows it: a person walks on
  (`GmBotGameTests.chunksComeForTheNextOneToo`).
- While its level loads (26.x: after login, respawn and a change of dimension, `Bot.loading`) a bot's keys do nothing, so
  its steps wait, except those on their way somewhere (`Steps.Walking`): they count `max_ticks` and end when the bot is
  in another dimension or whom they follow is gone. Keys pressed meanwhile are sent once it is loaded, as a client does.
- Teleports: reply with `ServerboundAcceptTeleportationPacket` to every `ClientboundPlayerPositionPacket`, or
  `isChangingDimension` stays set and the bot remains invulnerable after a dimension change. Acknowledgment moves
  the player (`absMoveTo`), so send it only when the chunks round its box are ready (`Controls.ready`, `loading` in `bot`):
  returning bots log in at their saved location, and login teleport acknowledgment occurs in the world. The block it stood
  on is forgotten then (`mainSupportingBlockPos`): the next step of its physics would read that place in the new level,
  outside what `Controls.ready` looked at, and wait for its chunk (#778).
  Head: `setYHeadRot` on login and rotation; a living entity's view (`getViewYRot`) uses head rotation.
- Chat: acknowledge signed messages with `ServerboundChatAckPacket` (server disconnects at 4096 unacknowledged).
  Bots have no Mojang key: servers with `enforce-secure-profile` (dedicated, online) expect signatures, and clients
  hide unsigned player messages. Chat then follows the command-block path: `ServerChatEvent` and broadcast as a
  "disguised" message; commands with signable text (`/msg`, `/me`) use the bot's source without signatures.
  GameTest cannot test this path (`enforceSecureProfile` exists only on dedicated servers).
- Bots do not acknowledge chunk batches: the server sends one batch and waits. They receive no entity/block
  packets for unsent chunks (unneeded: vision and state read the server); chunk loading is unaffected.
- Bots do not handle connection reconfiguration (`ClientboundStartConfigurationPacket`); they disconnect.
- Profile cache: login writes the bot to `usercache.json`, so `/op`, `/whitelist`, `/ban` by name would find it;
  restore the entry (`GameProfileCache` reflection; GameTest has no cache, `NO_SERVICES`).
- Markers and protection: tab list and chat show `bots.marker` ("[bot]") in gray before the name (`TabListNameFormat`,
  `BotPlayer.getDisplayName`: worked out at each call, since the loader caches the name of its `NameFormat` event and the
  team changes meanwhile). Over the head clients draw only the team's prefix, so a marked bot in no team is put in
  `almighty_bots`, whose prefix is the marker; a bot in any other team stays there. Unless the caller holds `almighty.bots.disguise` (E10.2: a rights row, the owner's
  alone by default, lifted in `config/almighty/rights/`; joining players are told while it is lifted), a bot cannot log
  in unmarked or use a server player's name or skin (online, whitelist, operators, profile cache; a skin's owner is in the `textures`
  property's base64 JSON, `profileName`/`profileId`). UUID is always its own. A player logging in with a bot's name
  takes it over (`PlayerLoggedInEvent`, `HIGHEST`). Bot limit: `bots.max` (8).
- Vision (`see`): eyes of a player, bot, any entity, or a free camera; rays use `Rays` (only `getChunkNow`, unloaded
  chunks are walls). Entity visibility: three rays through blocks' visual shapes to its bounding box. The image
  (`EyeView`) is a job under the tick budget: one ray per point through blocks (shape, map color, brighter/darker
  faces, sky/block light, water/glass tint, haze); entities are boxes colored by kind. A filled map on an item frame
  (glow frames too) is drawn as its picture from the server's `MapItemSavedData`, oriented by the frame's facing and
  rotation, also on an invisible frame (a player sees the map there; game 07.12: a map screen on invisible frames looked
  black); a frame with any other item stays a box (`GmViewGameTests`).
