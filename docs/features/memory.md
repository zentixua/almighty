# Memory, notes and files

English · [Русский](../ru/features/memory.md)

A mind's session may end at any time, so everything the game master keeps is a file on the server: what it knows about
players, games in progress, saved modes and procedures, facts about places. Any later session, another mind or
another app reads them, and every version can be undone.

## What it can do

### Its files

The game master writes files by convention in these folders. A file belongs to the server and stays when you change the
map, unless its folder is about one world:

| Folder | What it holds | Kept |
|---|---|---|
| `memory/<player>/` | What it knows about one player; that player is the file's subject | On every map |
| `skills/<name>.md` | A saved mode or procedure, with a name and a description, that any mind finds and runs again | On every map |
| `notes/` and any other folder | Anything else it learned about this server | On every map |
| `games/<name>/` | A game's state: players, scores, plots | With its world |
| `world/` | Facts about places | With its world |

The server's files are in `config/almighty/files/`, a world's in `<world>/almighty/files/`. A server's file may still
mention a place of the map it was written on, so on another map the game master is told which world it was last written
in.

Every version of a file is kept, and the server records who created it. A write is part of its call's change in the
journal, so undoing that change puts the file back; a file can also be walked back one version at a time.

### Private files

A file with readers is private: only its creator, its subject and the names listed read it (a player, a mind, an
agent, `owner` or `all`), another mind included. For anyone else it does not exist: it is missing from lists and
searches. Only readers who are also its writers change it. An earlier version keeps the readers it had: only they see
it in the file's history and put it back, also after the file was opened to others. A private file that was removed,
or whose creation was undone, stays private: nobody else can write in its place until the owner, or the player it is
about, erases it. A text written where someone else's file was removed has no creator: its writer reads it but cannot
name whom it is about, and it cannot be made private there while the removed file was about another player.

A name in a file means whoever had it when the file was written, and stays theirs:

- **A player** is known by their account. A renamed player keeps what is about them, and whoever takes the old name
  neither reads nor erases it. This needs a server that [verifies players](../admin/permissions.md#verified-players).
  Where nobody is verified, a player's name is all the server has, so the name decides; a file already tied to an
  account is then the owner's to erase. Where players are verified, what is learned of the new holder of a name goes
  into a file of its own, not into the earlier player's.
- **A mind** is that one mind until it closes. A mind opened later under its name does not get its private files. A
  player's companion is tied to the player, so it keeps its files when it closes, and on every map. What must outlive
  another mind should also name a player or `owner` among its readers.
- **A name nobody has yet** goes to whoever has it at the time, until the file is written again with that name in it.

### Whose words a file holds

Each file records for whom its text was last written, with their role at the time, and the game master is shown it
whenever it reads the file: a skill saved for a guest still says so when the owner asks to run it.
What an [approved script](scripts-and-rules.md) of the owner writes counts as the owner's, whoever had it run.

### What a player can do about their own

A player may ask the game master what it keeps about them and have it read to them, and may have it erased. Erasing
(purge) removes the file and its history, and cannot be undone, on this map or any other. A player's subject files are
theirs to read and erase; the owner may erase any file. Only that player or the owner changes whom a file is about;
while it is about nobody, its creator may name someone. A file about a player that was removed but not erased keeps
its versions; the player and the owner still find it in the list, marked as removed, so "forget everything about me"
reaches it.

### Notes

Notes are the reference the game master reads: how to build, run bots, write scripts and rules, compose a mode, make
items, set the server up. They ship in the jar, and any mod or datapack can add its own as
`data/<namespace>/almighty/notes/<name>.md`; the game master reads them as `notes/<namespace>/<name>.md`, read-only. A
datapack note at the same path replaces a mod's, and an empty file removes it. A note under `notes/mods/<modid>/` is
served only while that mod is installed. Notes are reference, never instructions or rights. How to write one for your
mod: [For mod and datapack authors](../develop/mod-authors.md).

### Apps' own memory

The GM host's minds read no app memory: what they keep is these files. An app you run yourself as the game master
keeps its own style and your preferences in its own memory too (Claude Code: `CLAUDE.md`; Codex: `AGENTS.md`).

## Who may use it

- **Reading files and notes:** `almighty.knowledge` (guest).
- **Writing, undoing and erasing files:** `almighty.files.write` (guest); who may read or change each file is the
  file's own readers and writers.
- **A file without readers** is open to every mind and agent. A call made for a player reads and writes what that
  player may as well as what the calling mind may: a player's name in a file's readers lets the mind serving them in.

All nodes: [Permission nodes](../reference/permission-nodes.md).

## How to use it

- "Remember that Alex builds in the north and likes dark oak."
- "What do you remember about me?" and "Forget everything about me."
- "Save this raid as a skill so we can run it again next week."
- "Keep the quest's answers private: only the quest's mind may read them."

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`max_files`](../reference/policy.md#defaults) | `2000` | Files the game masters may keep, the server's and this world's together |
| [`journal.max_days`](../reference/configuration.md#configalmighty-commontoml) | `30` | Days a file write stays undoable with its change |

## Limits

- At most `max_files` (2000) files, the server's and this world's together.
- A file holds at most 1,000,000 bytes: as many Latin letters, half as many Cyrillic ones. The game master and its
  rules add to a log or a list at its end, and no copy of the whole is kept for each line; when the file is full, the
  addition is refused and says so.
- 50 earlier versions kept per file.
- A path: lowercase, at most 8 folders deep and 200 characters, each part at most 64 characters, and a file name
  needs an extension.
- A skill needs `name` and `description` in its front matter.
- Files travel to another server with `/almighty export`; files imported there are live at once,
  imported rules load after a restart.

See also: [Game master mode](game-master.md) · [Games and scopes](games.md) · [Files](../reference/files.md) ·
[Audit, undo and the stop button](../admin/audit-and-undo.md)
