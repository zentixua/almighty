# Setting the server up by asking

English · [Русский](../ru/features/server-setup.md)

You set the server up by talking to the game master: what kind of server it is, the house norms, where it replies,
the mod's settings and the policy. It writes the files for you through the server, which checks each change, keeps
its history and lets you walk it back.

## What it can do

### First setup

What you decide is kept with the server, so a new world starts with the same profile and house norms, and nothing is
asked again. On a server nobody has set up, a world starts on the profile its facts suggest: a world with more than 30
player slots or no whitelist gets `public`, a creative one `creative-friends`, any other `survival-friends`. Until you
answer, the game master asks you once, in one short line, to tell it in two sentences what the server is and how you
play. From your answer it writes the house norms and proposes the profile that fits. Answering is optional: without it
the suggested profile stays.

A single-player world starts on `singleplayer`: the player is the owner, nothing is asked, and what you decide there
stays with that world unless you say it is for all of them. When the world is opened to
LAN and the first guest joins, the game master asks the host once whether friends may do everything there.

### Profiles

A profile decides what each role may have the game master do, by effect, and where its replies go. The templates:

| Profile | For |
|---|---|
| `survival-friends` | Survival with friends: help with your own things; others' things as the house norms say |
| `creative-friends` | Creative with friends: build anything; pranks and wars between friends are part of the game |
| `rp` | Role-play: the game master narrates and gives through quests and the story |
| `minigames` | Minigames: fair matches, fun in the lobby; nothing given during a match |
| `public` | A public server: polite help with each player's own things; others' things are staff matters |
| `skyblock` | Skyblock: help on your own island; the challenge stays a challenge |
| `singleplayer` | Single-player: the player is the owner, no questions |

A choice that only narrows applies at once. One that lets anyone do more waits for your click on the server's own
summary of what changes (on a server that verifies nobody, a second click). How profiles decide:
[Rights by effect](../admin/permissions.md#rights-by-effect-world-profiles). Your own copy of a template goes in
`config/almighty/profiles/<name>.toml` and wins over the shipped one. While the
copy of the profile in use has a mistake or cannot be read, only the owner can act, never by the shipped one's rights;
`status` says what is wrong.

Your choice is the server's (`config/almighty/world.toml`) and holds in every world. Ask for a profile "for this world
only" and it is kept in `<world>/almighty/world.toml`, which wins there. A later choice for the server replaces it in
the world you are in.

### House norms

The house norms are a few sentences of your own about how the server plays ("small pranks are fine, but nobody's base
gets blown up without asking me first"). The game master reads them beside every message addressed to it. Change them
with one sentence at any time. They change no right: rights stay the server's.

They are kept in `config/almighty/norms.md` and outlive a world: change the map, and they still hold. Say that a norm
is for this world only ("on this map nobody builds") and it goes into `<world>/almighty/norms.md`, which holds there
instead of the server's. Norms you give the server later replace it in the world you are in. The game master's answer
says which of the two it wrote. Its memory, skills and notes outlive a world too; its games and facts about places stay
with their world ([Memory, notes and files](memory.md)), and so do its rules unless you ask for one on every map
([Rules](scripts-and-rules.md#rules)).

### Reply style

Each profile's `[style]` says where the game master's replies to a request belong: `public`, `private` (to the
requester alone) or `auto` (public while at most `public_fallback_at` players are online, 20 in the templates, then
private). `public` and `singleplayer` reply privately; the other templates use `auto`. The game master reads it as a
hint and still chooses each line's audience.

### Settings and lifts

Ask to change a setting ("give the game master 5 ms per tick") and it edits `config/almighty-common.toml` for you,
except the machine's own keys (where the bridge listens, its certificate, public addresses, the restart supervision and
the on and off switches), which change only by hand. Its answer lists each setting the edit changed, from what to what.
Ask to let a role do something for a while ("members may use TNT tonight") and it proposes one row of the rights table:
from your own request it applies at once and you see the server's reading of it with `[Undo]`; on the game master's own
initiative it waits for your click. Harm to others, the world's rules, server administration and code are never lifted
this way.

### The policy

The game master can read and edit `policy.toml`:

- **Your request** as an owner applies at once.
- **The game master's own proposal** applies at once only if it restricts. Anything that grants more (a more open
  preset, an owner added or removed, a higher ceiling or floor, a narrower deny zone, larger quotas, the join notice
  turned off) waits for a holder of `almighty.policy.approve` to allow it in game, with a summary of the change.
- **A player's request** to change the policy is refused.

Every write is checked first. The previous file goes to `config/almighty/policy.history/` (50 kept), and
`/almighty policy undo` puts it back. Owner commands keep history too. A hand edit keeps none, and
`/almighty policy undo` refuses to run over one rather than lose it.

## Who may use it

Each kind of file is a row of the rights table, owner by default:

| Node | What it lets a player have the game master change |
|---|---|
| `almighty.file.policy` | `policy.toml` (one that grants still waits for the owner) |
| `almighty.file.world` | The profile, the server's or one world's (one that grants still needs the owner's click) |
| `almighty.file.norms` | The house norms |
| `almighty.file.roles` | A game master's role |
| `almighty.file.settings` | `config/almighty-common.toml`, except the machine's own keys |
| `almighty.policy.approve` | Allow the game master's own changes that grant more |

Lower one in your own `config/almighty/rights/<name>.json`, for example `{"defaults": {"file.norms": "admin"}}`; a
datapack cannot lower them. Your own rights, effect and profile tables (`config/almighty/rights/`, `effects/`,
`profiles/`) stay yours alone. The game master on its own never holds them: it changes these files only for someone who
does. Details: [Permission nodes](../reference/permission-nodes.md).

## How to use it

- "This is a survival server for five friends; pranks are fine, griefing is not."
- "Switch to the role-play profile."
- "On this map only: nobody builds outside the arena."
- "Reply to people privately from now on."
- "Set the bot limit to 4."
- "Make Bob a builder until 23:00."
- "Undo the last change to the policy."

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`norms_max_chars`](../reference/policy.md#defaults) | `1000` | The house norms' length in characters |
| [`privacy_notice`](../reference/policy.md#safety) | `true` | The join notice; turning it off counts as a grant when the game master proposes it |

## Limits

- The house norms: at most `norms_max_chars` (1000) characters.
- `policy.toml` keeps 50 earlier versions.
- A profile choice, a policy change or a lift that grants more never applies without the owner's click.

See also: [How permissions work](../admin/permissions.md) · [Permission tasks](../admin/permission-tasks.md) ·
[`policy.toml`](../reference/policy.md) · [Configuration](../reference/configuration.md) ·
[Game master mode](game-master.md)
