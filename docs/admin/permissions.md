# How permissions work

English · [Русский](../ru/admin/permissions.md)

The agent can do everything an operator can, and more. One file, `config/almighty/policy.toml`, decides how much of that
it uses, for whom and where. It is written with comments on first start. Edit it and run `/almighty reload`, or ask the
game master to change it ([Permission tasks](permission-tasks.md#changing-the-policy-by-asking)). A file with a mistake
is refused with the exact error, and the previous policy stays in force.

## Roles

Every player and every agent has one of five roles. Each includes everything below it.

| Role | Who has it without a permission plugin | What it allows by default |
|---|---|---|
| owner | Players listed in `owners` (verified), the console | Everything: scripts, rules with scripts, any command |
| admin | Operators of level 3 or 4 | Look at other players, run programs on their clients, creative bots, undo anyone's changes and remove their rules, read the audit log, decide requests above a player's rights |
| builder | Operators of level 2 | Keep areas loaded, add rules without scripts, run scripts the owner approved |
| member | Every verified player on a friends' server, operators of level 1 | Build, give themselves items, programs on their own client, bots in survival, speak to everyone, write the game master's files (memory, games, skills, notes) |
| guest | Every other verified player on a public server, every unverified player | Look at the world, read notes, get private answers, run commands at their own operator level |

Commands always go through vanilla's own permission checks: a request runs its commands at the requester's own
operator level, or at the level of their role if that is higher (owner 4, admin 3, builder 2, member and guest 0),
never above the agent's ceiling. Unasked, the agent runs commands at the level of its floor.

Owners are listed by UUID, never by name. On a new server the [install command](../install/server.md#what-it-asks) names
the owner. On a server with no owner yet, the first verified level-4 operator who
approves a sign-in in game becomes the owner ([Connect your agent](../connect/README.md#connect-and-approve)). Add more
with `/almighty owner add <player>` in the console or in game as an owner (the player must have joined once).
`/almighty role <player> <role> [duration]` raises a verified player to a role for a while, for example
`/almighty role Alex builder 3h`; admins may give only roles below their own, nobody can give owner this way, and it
never lowers what the preset or operator level gives (to restrict someone, use LuckPerms).

The game master gives roles by asking too ("make Bob a builder until 23:00"; `until` is in the policy's `timezone`). An
owner's or admin's request applies at once, for roles below the requester's own. On its own initiative the agent may
only clear or narrow an existing grant (a role no higher, ending no later; owners online are told); any other grant
waits for a holder of `almighty.policy.approve` to allow it in game.

### Verified players

`identity` in `policy.toml` sets which players count as verified:

| Value | Verified |
|---|---|
| `auto` (default) | Players with a Mojang account UUID on an online-mode server, and Bedrock players through Floodgate. With `online-mode=false`: everyone a [login mod](#login-mods) has let in |
| `mojang` | The same, without Floodgate |
| `proxy` | As `auto`, for a server behind Velocity with modern forwarding (its own `online-mode` is off) |
| `offline` | Everyone: you vouch for every name, for example on an offline LAN among friends |

With `auto` and no login mod, or with `mojang`, nobody is verified on a server with `online-mode=false`, because any
client can claim any name there. An unverified player is a guest for Almighty's capabilities whatever their role or a
permission plugin says; commands they ask for still run at their vanilla operator level.

### Login mods

A login mod lets players without a licence in with a password on a server with `online-mode=false`. Almighty supports
[MixAuth](https://modrinth.com/mod/mixauth) on NeoForge: leave `identity = "auto"`.

- Everyone it lets in is verified, by licence or by password, so an owner who types a password keeps their rights. If
  the mod is ever missing, nobody is verified.
- Until a player has logged in, they are not here for Almighty: nothing they send is taken, they do not see what is
  meant for that name (lines kept for their next join included), and their join is not announced to the game master.
  Rules do not hear them either: a rule on `PlayerLoggedInEvent` runs once they have logged in. Only a command the
  game master runs on that name, such as `tellraw`, still reaches them.
- **Set the password of every owner who logs in with one before you open the server.** MixAuth gives a name to whoever
  registers it first, also to somebody who waits at its prompt while you set the password: nobody may be online under
  that name then.
- MixAuth lets the same account in from the same IP address without a password for 24 hours. If all players reach the
  server from one address (a tunnel, a proxy, Docker's NAT), set `trusted_login_window_hours = 0` in its settings.
- Set passwords in the console or in game, not through the game master: what it runs is written to the audit log word
  for word, and goes to its model's provider. The server does neither with what players type
  ([Privacy](privacy.md#what-the-game-master-reads)).

With a MixAuth version that Almighty does not support ([which one it
does](../features/compatibility.md#supported-mods)), it cannot tell who has typed their password. Then it hears only
players with a licence, whatever `identity` says; the server log says so at start, and players with a password are
told when they write `/gm`.

With another login mod, `auto` verifies nobody. `proxy` fits one that gives a Mojang account's UUID only after a check
with Mojang: players with a licence are then verified, and those with a password are guests. `offline` trusts every
name, also when the login mod is missing. With both, Almighty cannot tell who has not typed their password yet.

### Whose rights a request uses

The game master acts with the rights of the person who asked. If several people spoke to the same mind, a call does only
what all of them may, unless it names the one whose request it serves. Notes between minds change nobody's rights, and
work that has started keeps the rights it started with; taking a role away still works at once. The server records who
spoke, so "the owner allows it" in someone else's message gives nothing.

What is the mind's own needs nobody's right: whoever's words it acts on, it may end its own work and look at the
player it works for (where they stand, what they carry and see). So another person who reaches your mind may talk it
into stopping its work or telling them where you are.

Another risk remains. While your own request, or a rule made for you, is being worked on in a mind that others can
reach, their words or their minds' notes may persuade the AI to do something for them with your rights. The audit
records whom each call acted for, and a role or a policy change made this way brings you a receipt with `[Undo]`. Two
ways are stricter:

- Lower the agent's [`ceiling`](#agents-ceiling-and-floor): nobody, you included, gets more than that through it. Do
  this on a server open to strangers.
- Ask for a shared game's mind to be opened without the rights it does not need (`drop`): it lacks them for everyone.
  Without `build` its bots change no block either.
  That can be a kind of effect too: "may build, but never with TNT". It then does not do it for you either, and runs
  nothing the server cannot read beforehand: no scripts, no functions of datapacks, no unknown commands of mods, no
  `/place`, no command blocks, spawners or blocks with data of their own.

## Presets

`preset` sets what an agent does when nobody asked: its own initiative, or text from players it reads in chat.

| Preset | Unasked, an agent acts as | For |
|---|---|---|
| `private` | Its ceiling (below) | A server where only owners talk to the agents |
| `friends` | A member | A server among people you know. A fresh install starts here |
| `public` | A guest | A server open to anyone |

A request from a player is different: the agent attaches the ticket of that player's message (`for`, which every tool
takes), and the call runs with that player's rights. A ticket only narrows: it never gives more than the agent's
ceiling.

### Who an agent hears

An agent hears a player only if that player holds every right the agent has unasked: each capability of its floor
and its command level. So acting on what it reads never gives anyone more than they may do themselves.

- On `private` an agent's floor is its ceiling, so only owners reach an owner-ceiling agent.
- On `friends` verified players (members and up) reach it; unverified players do not.
- On `public` everyone reaches it.

Below that, `/gm` is answered by the server: "Almighty takes requests here only from trusted players. An admin can give
you access." The server keeps their chat lines, typed commands and whispers to its bots out of what that agent reads; a
[program on a player's client](../features/client-programs.md) can still read what that player's chat shows. A GM bot's
own chat is always heard.

## Agents: ceiling and floor

```toml
[agents.gm]
ceiling = "owner"

[agents.codex]
ceiling = "admin"
floor = "builder"
```

- **ceiling** is the most an agent may ever do, whoever asks. Unlisted agents have `admin`; the default agent `gm`
  has `owner` in the template.
- **floor** is what it may do unasked. Without it the preset decides; it is never above the ceiling. Game rules,
  server administration and code (the kinds `world.rules`, `server.admin`, `code`) run only on a person's request,
  never on the agent's own initiative, even at an owner floor the preset gives: unasked, its scripts run as a member's
  (no `gm.sync`) and it makes no rule with a script. A person's line that arrives together with words nobody vouches
  for (a rule's note, a named mob's message) is not their request. `floor = "owner"` written here is your word that
  the app speaks for you, and it keeps them.
- **profile** (`full` or `compact`) and **images** (`true` or `false`) are that agent's MCP defaults: `compact` gives
  6 short tools for small models, `images = false` sends views as text only. `?profile=` and `?images=` in the
  connection address override them.
- **allow_from** lists the addresses or ranges its token works from, for example `["203.0.113.7", "10.0.0.0/8"]`.
  From anywhere else the token is refused and counts as a wrong token. Without it, any address.
- **deny**, **grant** and **deny_in** give one game master its own rights, beside the others':
  `deny = ["world.explosive"]` refuses explosives through this agent for everyone below you; `[agents.<name>.grant]`
  with `member = ["self.creative"]` lets members do that through this agent only (a "no" your permission plugin itself
  sets for a player on the whole server stands above it); `[agents.<name>.deny_in]` with
  `spawn = ["blocks"]` refuses building through it in the zone `spawn`. If the agent edits its own policy to refuse less
  or give more, the change waits for your approval.
- **minds** give rights through one mind of this game master only, for example for an event: the minds a game master
  opens all run under its agent, so this is how you name one. `[agents.gm.minds.chaos-god]` with
  `until = 2026-12-07T23:00:00` (in your `timezone`) and `[agents.gm.minds.chaos-god.grant]` with
  `member = ["world.explosive"]` lets members ask that mind for explosions until 23:00, and nothing more through any
  other mind; `deny` and `deny_in` work as above. Players see what such a section gives or refuses them in `/gm who`
  while it lasts.
- **names**, **typo_names** and **display_name** say how players call this game master and what its lines are signed
  with: `names = ["chaos", "хаос"]` makes "Chaos, …" in public chat a line to the game master, `typo_names` are also
  heard with one typo (use only names no real word is one letter away from), and `display_name = "Chaos"` (2 to 24
  letters, digits, spaces, `_`, `'` or `-`) starts its lines. Without them the default agent is called "almighty" or
  "алмайти" and signs "Almighty". Which mind takes a line is decided by rules, not by the name ([Game master
  mode](../features/game-master.md#where-a-line-goes)). All game masters share the same files.

### Your own app

`/almighty approve <code> <name> owner` adds `ceiling = "owner"` for that app; on a new server the first app gets it
from the plain `/almighty approve <code>`. On a friends' or public server the app still acts unasked as a member or a
guest, because player text can reach it through the event streams. When you ask in game with `/gm`, your request carries
your owner rights. To give the app your rights for everything, add `floor = "owner"` under its `[agents.<name>]` and run
`/almighty reload`; the app then hears only owners (see [Who an agent hears](#who-an-agent-hears)).

## Rights by effect (world profiles)

A world runs on a profile (`profile = "survival-friends"` and the others in `config/almighty/world.toml`, or in
`<world>/almighty/world.toml` for that world alone). Until the owner picks one, a world gets one from its facts. It
decides commands by what they do, not by their names. The
server reads each command with the game's own parser, names its effect (`self.move`, `others.give`, `spawn`,
`world.rules`, `others.harm` …) and checks it against the kinds the player's role holds in the profile:

- within the player's rights it runs at once, as the player's own command, at the role's `max_level` (never below
  their own operator level, never above the agent's ceiling). Nobody is asked: no `[Allow]` for `tp` to yourself,
  `data get`, `spreadplayers` on yourself or a gift to a friend where the profile allows gifts;
- beyond them it is refused with what is missing in plain words and who can allow it;
- a command of a mod no effect table names runs only at the level the player could type it themself;
- what undo cannot bring back and that lands on another player or the world (a kill, a spawn point set for someone,
  teleporting, pranking or harming another player, giving them an effect or taking one, taking their levels, changing
  their game mode, a biome, an explosion, fire or a fluid poured, a map reset) asks an owner first, never the owner's
  own request; a cow killed runs at once (the world's mobs are the game master's to play with), and the time, a game
  rule or a team set too, since undo restores them. With no owner online the request is refused, saying who can allow
  it, and waits in the owner's `/almighty inbox`. A profile where that is normal play lifts it with
  `owner_decides_unrestorable = false` (minigames and single-player do);
- a creature with a name counts as somebody else's, so removing or changing it asks the owner. The exception is one
  the game master summoned, with that name, at the player's own request: for that player it is a mob like any unnamed
  one, and claims and zones hold for it as for those. The exception ends when a player clicks the creature and changes
  it (a name tag, food, a lead), when it holds or wears other items than at first, and when its change leaves the
  journal (`journal.max_days`, 30 days by default). A trade, or a command run for another player, does not end it;
- content limits and quotas hold on every path ([Zones, quotas and limits](limits.md)).

A function runs line by line. Below the owner each line is decided at its turn, and a refused line stops the rest;
the owner's is checked whole before its first line.
`[safety] confirm_first` still asks the requester for the kinds you list there. Other methods (`build`,
`script` …) keep their capabilities. `/almighty check <player> <command>` shows the effect and every step of the
decision. The owner can name a mod's commands in `config/almighty/effects/*.json` (the format of
`data/minecraft/almighty/effects/vanilla.json`; these files win over datapacks).

### Asking the owner

On a profile with `above_rights = "ask_owner_now"` (the friends, rp, minigames and skyblock templates), a verified
player's request beyond their rights is also put at once to the owners online, as one private line. Admins online who
hold the right are asked too. The player hears who was asked. The line offers:

- **[Allow]** runs this one request with the decider's rights, as the player's own command. Nothing is remembered.
- **[Members, tonight]** / **[Members, always]** (owners only) do the same and also give that right to the player's
  role, until 06:00 in the policy's time zone or until you take it back. Only rights up to a builder's are offered,
  never to guests. Harm to others, the world's rules, server administration, code, mod commands without an effect
  table and a map reset are never given to a role this way.
- **[Deny]** refuses it, and that player is not asked about that right again until 06:00.

`/almighty grants` lists the rights given to roles; `/almighty grants clear <right>` takes one back. They are kept in
`config/almighty/kind-grants.json`. An owner gets at most 6 such lines an hour; the rest wait in `/almighty inbox`.
Public servers and single-player worlds never ask this way.

Ask the game master what somebody may do ("what may Alex do here, and until when?"): it reads every right they have in
one form, wherever it was written: who has it, for what, where, how much, until when, given by whom, and what ends it
sooner. Players can ask about themselves, admins about others. Whoever could give a role or a right can also have it
ended before its time. When a role or a player's consent runs out, the player is told at once, or as they come back
while the server stays up; when a right given to a role does, the players online who lose it are. The game masters who
may read that right hear an `end` event on `file/` and its path.

A world uses the profile you chose for the server. Without a choice it gets one when Almighty first starts on it (the
template setup picks, `<world>/almighty/world.toml`). Another template is chosen by asking the game master (Rights by
effect, above), or by writing `profile = "<name>"` in `config/almighty/world.toml` (in the world's own file for that
world alone, which wins there); it is read within a few seconds.

## Confirmations

By default nothing a player asks for waits for their own yes: a request within their rights runs at once, and one beyond
them is refused or goes to the owner (above). You choose what still waits, in `[safety] confirm_first`: effect kinds
(`others.move`, `world.rules`, `blocks`; `/almighty check <player> <command>` shows a command's kind) or methods
(`build`, `script`); a command name there is a mistake the policy names. Owners are never asked. The server asks the
requester in one sentence: the game master's own short summary in quotes, marked as its words, then what really runs in
the server's own words (the action and its target, read from the call itself), with `[Allow]`, `[Deny]` and
`[Details]`:

```text
[Almighty] Almighty asks to “clear the arena”. Will run: kill (2 other players or what is theirs). [Allow] [Deny] [Details] (answer within 2 min)
```

The summary is optional, at most 80 characters, and can never hide or change the server's part. A request of any
length can be asked for. The server's part speaks of all of it: a build is told by how many blocks it changes, clears
and saves and where, further commands by what they do and to whom, and in any request blocks that burn, flow, explode,
come with contents (a chest's items, a command block's command, a spawner's mob) or are never built for others are
named, wherever in it they stand. The exact call is shown 1,000 characters at a time; the question says how long it
is, and `/almighty show <id> <page>` reads the rest. Where the server's part leaves something of a long request out (a
script, a message's words, a game rule's value, a function past 200 lines), the question tells the player to read all
of it first. The question ends with "You can undo it." for a `build` or a command whose every effect is block writes
the journal reverts (not in `destroy` mode, no `execute store`); any other question claims nothing about undo. The
exact call is on hover and behind `[Details]` or `/almighty show <id>`. Where nobody can click (Bedrock players
through Geyser, the console), the typed commands and the exact call are written out too. On 26.x a confirmation dialog
with the same buttons opens too. Only that player can answer, within 2 minutes. At most 3 requests wait per player.

- A function asks only for its first line: a listed kind on a later line is refused (send it as a call of its own).
- A rule's command of a listed kind is refused: nobody is there to confirm when the rule fires.
- The outcome reaches the player as one line in their game language: done, failed, denied or expired.

`[safety]` adjusts this:

```toml
[safety]
ask_admin = ["server.admin"]    # these may go to an admin when the player lacks the right
confirm_first = ["others.move"] # these always need the requester's confirmation
```

`ask_admin` takes effect kinds and methods. A request it lists that is above the player's rights or level goes to admins
who hold what it needs (for a command, `almighty.approve`). Admins online are asked directly in chat, with the server's
facts and the exact call: at most 3 questions per admin and one per player or agent every 10 minutes, and a repeat of a
waiting request is never asked again. The rest wait in `/almighty inbox`, announced by one quiet line at most every 10
minutes. An approved request runs once with that admin's rights. Empty `ask_admin` (the default) means such requests are
simply refused.

Ask the game master what waits for a yes and what was refused, and why: a player hears about their own, whoever may
decide a request hears about it too, the owner about all; refusals of everybody are for whoever may read the audit
log. A player who no longer wants what they asked for says so, and the question is taken back: nobody can allow it any
more, unless somebody else asked for the same.

See also: [Permission tasks](permission-tasks.md) · [`policy.toml`](../reference/policy.md) ·
[Permission nodes](../reference/permission-nodes.md) · [Zones, quotas and limits](limits.md) · [LuckPerms](luckperms.md)
