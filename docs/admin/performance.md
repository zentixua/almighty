# Performance

English · [Русский](../ru/admin/performance.md)

How much of the server the game master takes, how it stays within that, and how large a machine the GM host needs.

## The server's tick

Game master work (builds, undos, pictures, long functions, other world calls) runs in the time the server would
otherwise sleep until its next tick: about 2 ms at a time, after the server's own tasks (packets, chunks), and it
stops about 2 ms before the tick is due. So it is fast on a server with time to spare and takes nothing from the tick;
the server's CPU use rises while there is work and only then. On a server with no time to spare it still gets a fixed
share of each tick: `work.ms_per_tick`, 3 ms by default. This share is fixed: Almighty never slows itself down, pauses
or switches off because the server lags, since anyone able to lag the server (a redstone clock) could then switch the
game master off. A script runs on its own thread, never the server's. A bot costs the server as much as a player;
`bots.max` (8) caps them, and all bots together take at most `bots.ms_per_tick` (10 ms) of a tick: past it they take
turns. At a save (each autosave, `/save-all`, `/reload`) a bot's advancements are written only when it earned or lost
one since the last; a player's are written every time, as the game does. `status` shows the measured tick rate and
tick time as information. Keys:
[Configuration](../reference/configuration.md) and [`[defaults]`](../reference/policy.md#defaults).

A Minecraft 26.x server without players pauses itself (`pause-when-empty-seconds`); it wakes while the game master
changes something, builds, runs a script or keeps a place loaded, and pauses again afterwards. A paused or held build
keeps its place loaded, so it keeps the server awake until it goes on or is cancelled.

## How many players

A measured figure, not a promise: with the [GM host](../install/gm-host.md) (its prototype: one Claude Code session
per person, Opus 5.5 at low effort, on 4 cores and 15 GB with the server on 2 cores), 10 players talking for 20 minutes
lost no line, every reply reached the right player and none leaked to another, chat replies came at p50 1.8–2.0 s and
the server's tick at p50 6–8 ms (three runs of 170 lines each). The same checks run against the shipped host with
[tools/live](https://github.com/zentixua/almighty/tree/main/tools/live).

## Host size

Each live mind is one Claude Code process of about 200–250 MB in its box (about 100 MB more). `max_live` (default 8)
caps how many live at once: past it, the mind that was idle longest is parked and resumes its session on its next line
(a few seconds more for that reply); when every live mind is busy, a new one waits and the player sees their place in
line. So:

- **Memory ≈ 350 MB × players who talk at once, plus 0.5 GB** (each box adds about 100 MB to its Claude Code, plus
  what its work uses, up to `[workspace] mem_mb`). Set `max_live` to that number of players.
- **The Minecraft server**: keep it on its own cores (`CPUAffinity=` in the unit, or `taskset`), so the GM never
  takes its CPU. The minds are first for the out-of-memory killer, never the server.

See also: [Install the GM host](../install/gm-host.md) · [Configuration](../reference/configuration.md)
