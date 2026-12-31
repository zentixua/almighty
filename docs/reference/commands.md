# Commands

English · [Русский](../ru/reference/commands.md)

Every `/gm` and `/almighty` command. `<…>` is required, `[…]` optional; "console" includes RCON. Chat buttons such as
`[Allow]` and `[Undo]` follow the player's game language and type these commands for them.

| Command | Who |
|---|---|
| [/gm](#gm), [/gm stop](#gm-stop), [/gm undo](#gm-undo), [/gm who](#gm-who), [/gm leave](#gm-leave), [/gm adopt](#gm-adopt), [/gm mute](#gm-mute), [/gm unmute](#gm-unmute), [/gm restore](#gm-restore) | Every player |
| [/almighty whoami](#almighty-whoami), [/almighty confirm](#almighty-confirm), [/almighty deny](#almighty-deny), [/almighty show](#almighty-show), [/almighty undo](#almighty-undo), [/almighty restore](#almighty-restore), [/almighty act](#almighty-act) | Every player |
| [/almighty inbox](#almighty-inbox), [/almighty role](#almighty-role) | Admins, the console |
| [/almighty connect](#almighty-connect), [/almighty approve](#almighty-approve), [/almighty agents](#almighty-agents), [/almighty reload](#almighty-reload), [/almighty minds](#almighty-minds), [/almighty log](#almighty-log), [/almighty rights](#almighty-rights), [/almighty check](#almighty-check), [/almighty friction](#almighty-friction), [/almighty voice](#almighty-voice) | Level-4 operators, the console |
| [/almighty pause](#almighty-pause), [/almighty resume](#almighty-resume), [/almighty stop](#almighty-stop), [/almighty cancel](#almighty-cancel), [/almighty undo since](#almighty-undo-since) | Level-4 operators, the console, verified owners |
| [/almighty owner](#almighty-owner), [/almighty agent](#almighty-agent), [/almighty revoke](#almighty-revoke), [/almighty script](#almighty-script), [/almighty policy undo](#almighty-policy-undo), [/almighty grants](#almighty-grants), [/almighty grant](#almighty-grant), [/almighty export](#almighty-export), [/almighty import](#almighty-import) | The console, verified owners who are level-4 operators |

Players can also address the game master in public chat by its name (`names` in its `[agents.<name>]` table of
`policy.toml`); see [Game master mode](../features/game-master.md).

## For every player

### /gm

**Usage:** `/gm`, `/gm <text>`

**Who:** every player, typing it themself.

`/gm <text>` is a private message to the game master. Other players and operators do not see it; you see it echoed as
"You → Almighty: \<text>" in your game language. `/gm` alone opens a box for a long message (up to 2000 characters,
several lines; the chat box stops at 256) with the menu's actions: `[Stop]`, `[Undo last]`, `[Done to me]`, `[Mute]`.
On 26.x it is a game dialog; on 1.21.1 it opens with the optional Almighty client, and without it `/gm` shows the
one-line menu with `[Ask]`. Each player may send `feed.gm_messages` (120) messages an hour.

**Example:** `/gm build a small tower next to me`

### /gm stop

**Usage:** `/gm stop`

**Who:** every player.

Stop everything the game master runs for you (its rules, jobs, bots, programs on clients made at your request and the
minds opened for you); the minds working for you are interrupted. Nothing of it acts again until you write to the game
master. Other players' games go on.

### /gm undo

**Usage:** `/gm undo`

**Who:** every player.

Undo your latest change, made at your request.

### /gm who

**Usage:** `/gm who`

**Who:** every player.

Which rules take your lines to the game master (your companion mind by default, a game while you play it), each but
the owner's with `[Take back]`: your lines go past that rule from then on. It also lists what the owner lets you ask a
particular mind for beyond your own rights, or refuses you through it, and until when. While a mind works in the
background for you alone, it says what each task was started for (the first five, then how many more). Of a mind that
other people talk to as well, it says only that it is working.

### /gm leave

**Usage:** `/gm leave [game]`

**Who:** every player.

End your consent to that game (a mind's name or a scope) and its hold on your lines; without a name, your consent to
every game. The game goes on for the others.

### /gm adopt

**Usage:** `/gm adopt <scope>`

**Who:** anyone whose rights cover the work.

Take over work the game master holds because the person it was for lost the rights it needs (you are offered
[Adopt] when it happens, if you are an admin). Each piece that your own rights cover acts with your rights from now
on, and your `/gm stop` stops it too (as the person's own still does).

### /gm mute

**Usage:** `/gm mute`

**Who:** every player.

Hide the game master's messages to everyone; messages to you still arrive.

### /gm unmute

**Usage:** `/gm unmute`

**Who:** every player.

Show the game master's messages to everyone again.

### /gm restore

**Usage:** `/gm restore`

**Who:** every player.

What was done to you in the last 24 hours, at anyone's request: items given to you or taken from you, blocks in a claim
you belong to or where your own requests built, creatures summoned next to you. Each line has `[Restore]`. The `/gm`
menu's `[Done to me]` runs it.

### /almighty whoami

**Usage:** `/almighty whoami`

**Who:** every player.

Your UUID, whether the server counts it as verified, and your role.

### /almighty confirm

**Usage:** `/almighty confirm <id>`

**Who:** the player the server asked.

Allow a request the server asked you to confirm. Clicking `[Allow]` in chat types it for you. The id is 8 hex
characters; five unknown ids (with `confirm`, `deny` or `show`) in 10 minutes block your lookups until 10 minutes after
the first.

### /almighty deny

**Usage:** `/almighty deny <id>`, `/almighty deny <code>`

**Who:** the player the server asked; for a sign-in code, level-4 operators and the console.

With an id, refuse a request the server asked you to confirm (`[Deny]` types it). With a four-digit sign-in code, refuse
that waiting sign-in: the app cannot start another from the same address for 10 minutes, or until an owner approves any
sign-in.

### /almighty show

**Usage:** `/almighty show <id> [page]`

**Who:** the player asked, admins who may decide it, the console.

The exact call behind a question you were asked (the same as `[Details]`). A call longer than 1,000 characters comes page
by page; the later pages can be read until the question ends.

### /almighty undo

**Usage:** `/almighty undo <change>`

**Who:** every player for a change made at their request; level-4 operators and the console for any change.

Undo a change by its number, shown in receipts and the audit log. Clicking `[Undo]` in the receipt runs it. Positions
changed since are left as they are.

### /almighty restore

**Usage:** `/almighty restore <change>`

**Who:** a player the change touched.

Put back your part of that change (your inventory slots, your blocks, the creatures near you). What changed since
stays. Nobody is asked, and the player who asked for the change is not told. `[Restore]` runs it.

### /almighty act

**Usage:** `/almighty act <id>`

**Who:** the player a chat button was made for.

What the game master's own chat buttons run. The server checks the button is yours; you do not type it.

## For admins

### /almighty inbox

**Usage:** `/almighty inbox`

**Who:** admins who hold what a request needs (for commands, `almighty.approve`), the console.

Requests above a player's rights that wait for an admin (`ask_admin`), with `[Allow]` and `[Deny]`; for an owner, also
the asks that wait for them.

### /almighty role

**Usage:** `/almighty role <player> <role> [duration]`, `/almighty role <player> clear`

**Who:** admins, the console.

Raise a verified player to a role (`member`, `builder`, `admin`) below your own, for a duration such as `30m`, `3h`,
`2d` or `1h30m`, or until cleared; `clear` takes a given role back. `<player>` is a name or a UUID, as for
[`/almighty owner`](#almighty-owner). It never lowers what the preset or operator level gives; when the player's role
stays another one, the answer says which and why.

**Example:** `/almighty role Alex builder 3h`

## For operators of level 4 and the console

### /almighty connect

**Usage:** `/almighty connect`

**Who:** level-4 operators, the console.

The server's MCP address, the line to add it in each app, and links for apps that have install links.

### /almighty approve

**Usage:** `/almighty approve`, `/almighty approve <code> [name] [owner] [player]`

**Who:** level-4 operators and the console list; the console and verified owners who are level-4 operators approve. On
a server whose `policy.toml` lists no owner, a verified level-4 operator may approve and becomes the owner. `<player>`
only from the console.

Without a code, list waiting sign-ins (app and address, never the code). With a code, approve the sign-in showing it,
optionally under a name of your choice. On a new server (no owner and no owner's app yet) the app gets your rights and
players' `/gm`; after that, admin is the most an app may do. With `owner` the app gets your rights as its ceiling
([Your own app](../admin/permissions.md#your-own-app)); with a player after it, that player (who must have joined
once) becomes an owner too. [Approve another app](../admin/permission-tasks.md#approve-another-app) compares them.

**Example:** `/almighty approve 4821 laptop owner`

### /almighty agents

**Usage:** `/almighty agents`

**Who:** level-4 operators, the console.

Every agent with its last call and address.

### /almighty reload

**Usage:** `/almighty reload`

**Who:** level-4 operators, the console.

Reread `policy.toml` and the agent token files. A file with a mistake is refused and the previous policy stays.

### /almighty minds

**Usage:** `/almighty minds`

**Who:** level-4 operators, the console.

The game master's minds: whether the GM host is connected (if not, the one command that starts it, with this mod's
version; in game a click copies it), why it builds no boxes if it does not, and for each mind who opened
it, its model, what waits in its inbox and what it spent.

### /almighty log

**Usage:** `/almighty log [agent | player] [count]`

**Who:** level-4 operators, the console.

The latest audit entries (10 by default, up to 100): all, one agent's calls, or the calls made for one player's
requests, at the server's local time (`timezone` in `policy.toml`).

### /almighty rights

**Usage:** `/almighty rights [player <player> | role <role> | agent <name>] [kind]`

**Who:** level-4 operators, the console.

The rows of the rights table that apply to a player (through the default agent), a role or an agent, each with what it
does, where, how much, its source and until when; with a kind, only that kind's. Without arguments, the default
agent's unasked rights (`feed.default_agent`).

### /almighty check

**Usage:** `/almighty check <player> <command>`, `/almighty check pack <name>`

**Who:** level-4 operators, the console.

What a command would do if that player asked for it (its kind, whom it targets, what it takes) and how it is decided in
the world's profile, every layer named, and whether `confirm_first` or `ask_admin` lists it. Nothing runs. With
`pack`, what a game master's datapack defines, by kind.

**Example:** `/almighty check Alex tp @a 0 100 0`

### /almighty friction

**Usage:** `/almighty friction [hours]`

**Who:** level-4 operators, the console.

What the game master's players met in the last hours (24 by default, 1 to 24): questions they were asked, refusals,
messages not passed on, how long replies took.

### /almighty voice

**Usage:** `/almighty voice`, `/almighty voice key elevenlabs <key>`, `/almighty voice key clear`

**Who:** level-4 operators and the console see it; only the console sets or clears the key.

Whether voice is on and the minutes used; `key` stores the ElevenLabs key in `config/almighty/voice.key`, `clear`
removes it ([Voice](../features/voice.md)).

### /almighty pause

**Usage:** `/almighty pause [agent]`

**Who:** level-4 operators, the console, verified owners.

The red button: that agent, or every agent, may only look and clean up (cancel jobs, release areas, remove rules and
bots). Its builds wait and its bots stop. With a name every rule that agent made stops too; without a name every rule
with a script and every rule made below the owner. A pause outlasts a restart.

### /almighty resume

**Usage:** `/almighty resume [agent]`

**Who:** level-4 operators, the console, verified owners.

Lift the pause.

### /almighty stop

**Usage:** `/almighty stop [agent]`

**Who:** level-4 operators, the console, verified owners.

The pause, then everything that agent (or every agent) runs is stopped at once: its minds' work too, rules removed,
jobs cancelled, bots removed, areas released, and a server stop still counting down called off. What it changed stays
until undone. `/almighty resume` lifts the pause.

### /almighty cancel

**Usage:** `/almighty cancel <job>`, `/almighty cancel all`

**Who:** level-4 operators, the console, verified owners.

End a job (a build, an undo, a picture), or every job, now.

### /almighty undo since

**Usage:** `/almighty undo since <time> [agent | all] [force]`

**Who:** level-4 operators, the console, verified owners.

Undo every change since a time: a duration (`30m`, `1h30m`, `2d`) or a time of day (`12.30`, or `"12:30"` in quotes),
newest first: the named agent's changes, or without a name (or with `all`) every agent's, not the owner's own.
`force` also reverts positions whose new block is gone. The line at the end counts, by kind, what was left because it
changed since and what it could not reach or never recorded.

**Example:** `/almighty undo since 1h gm`

## For owners

These need the console, or a verified owner from `policy.toml` who is also a level-4 operator.

### /almighty owner

**Usage:** `/almighty owner add <player>`, `/almighty owner remove <player>`

Edit `owners` in `policy.toml`. The player must have joined once; a UUID works in place of a name. The last owner
cannot be removed. Beside a [login mod](../admin/permissions.md#login-mods) the name counts letter for letter, only
players who have logged in are found, and a name that two players have needs the UUID.

### /almighty agent

**Usage:** `/almighty agent add <name>`, `/almighty agent remove <name>`

`add` makes a new agent with a token in `config/almighty/agents/<name>.token`, for scripts and CI
([headless](../connect/headless.md)); the token is never printed. `remove` ends an agent: its token stops working at
once.

### /almighty revoke

**Usage:** `/almighty revoke <name>`

Replace an agent's token; the old one stops working at once.

### /almighty script

**Usage:** `/almighty script approve <name>`, `/almighty script revoke <name>`, `/almighty script list`

`approve` lets agents with `almighty.scripts.run` run `config/almighty/scripts/<name>.groovy` by name, until the file
changes; `revoke` withdraws it; `list` shows the approved scripts.

### /almighty policy undo

**Usage:** `/almighty policy undo`

Put back the `policy.toml` saved before the last change made through the game master. Owner commands and hand edits
are not saved in the history, so an undo discards later ones too.

### /almighty grants

**Usage:** `/almighty grants`, `/almighty grants clear <right>`

The rights the owner gave to whole roles by answering an ask (`[Members, tonight]` or `[Members, always]`), and until
when; `clear` takes one back (a node, such as `area`, or `effect:<kind>`).

### /almighty grant

**Usage:** `/almighty grant <id> tonight`, `/almighty grant <id> always`

**Who:** an owner asked about a player's request.

What `[Members, tonight]` and `[Members, always]` type: allow the request and give that right to the player's role,
until 06:00 in the policy's time zone or until taken back ([Asking the
owner](../admin/permissions.md#asking-the-owner)).

### /almighty export

**Usage:** `/almighty export`

Write `almighty-export-<time>.zip` in the server folder: the policy, roles, grants, rules, scripts (without their
approvals), profiles, effect tables, norms, notes, memory and settings, for another server. Never a token, a key, the
sign-in state, the journal or histories, and not the machine's own settings.

### /almighty import

**Usage:** `/almighty import <file>`

Read an export's `.zip` from the server folder. An export from a server whose players have the other kind of UUID
(online or offline mode), or made by another version's export format, is refused. Imported scripts wait for your
approval; rules and memory need a restart.
