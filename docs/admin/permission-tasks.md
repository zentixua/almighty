# Permission tasks

English · [Русский](../ru/admin/permission-tasks.md)

Common changes to who may do what, step by step. How the rights behind them work: [How permissions
work](permissions.md).

## Approve another app

The first app you approve on a new server gets your rights ([Connect
your agent](../connect/README.md#connect-and-approve)). Later approvals give an app less unless you say otherwise:

| You type | The app gets |
|---|---|
| `/almighty approve <code>` | On a new server: your rights, as above. After that: a name made from the app's own name, with admin as the most it may do: no script code of its own (only scripts you approved), and commands only up to operator level 3 |
| `/almighty approve <code> <name>` | The same, under the name you chose |
| `/almighty approve <code> <name> owner` | Your rights as the most it may do: `[agents.<name>] ceiling = "owner"` is added to `policy.toml`. Use it for a second app of your own |
| `/almighty approve <code> <name> owner <player>` | Console only: the same, and that player (who must have joined once) becomes an owner |

Each app you approve becomes its own agent: `/almighty agents` lists them with their last call, and
`/almighty agent remove <name>` ends one.

## Add another owner

Operators are admins to Almighty, not owners: owners are listed by UUID in `policy.toml`, because a name alone can be
taken by anyone on an offline-mode server. To add an owner, type `/almighty owner add <player>` in the console or in
game as an owner (the player must have joined once); `/almighty owner remove <player>` removes one, never the last.
`/almighty whoami` shows a player their UUID, whether it is verified and their role.

## Give a player a role for a while

`/almighty role <player> <role> [duration]` raises a verified player to `member`, `builder` or `admin`, below your own
role, for example `/almighty role Alex builder 3h`; without a duration, until `/almighty role <player> clear`. Or ask
the game master: "make Bob a builder until 23:00". Roles never lower what the preset or the operator level gives; to
restrict someone, use [LuckPerms](luckperms.md).

## Act with your own rights from your app

1. Approve the app with `owner`: `/almighty approve <code> <name> owner`.
2. When you ask in game with `/gm`, your request already carries your owner rights.
3. For everything it does, also unasked, add `floor = "owner"` under its `[agents.<name>]` in `policy.toml` and run
   `/almighty reload`. It then hears only owners ([Your own app](permissions.md#your-own-app)).

## Changing the policy by asking

What else the game master sets up by conversation (profiles, house norms, style):
[Setting the server up by asking](../features/server-setup.md).

The game master can read and edit `policy.toml` and, for owners only, scripts in `config/almighty/scripts/` (notes for
every agent are files under `notes/`, [Memory, notes and files](../features/memory.md)):

- **Your request** (you are an owner and ask in game with `/gm`) applies at once.
- **The agent's own proposal** applies at once only if it restricts. Anything that grants more (a more open preset, a
  new or removed owner, a higher ceiling or floor, a narrower deny zone, a wider arena, larger quotas) waits for a
  holder of `almighty.policy.approve` to allow it in game; you see a summary of the change.
- **A player's request** to change the policy is refused.

Every write is checked first; the previous file goes to `config/almighty/policy.history/` (50 kept), and
`/almighty policy undo` puts it back. Owner commands keep history too. A hand edit keeps none, and
`/almighty policy undo` refuses to run over one rather than lose it. Raising an agent to an owner ceiling is done only
in the file or with `/almighty approve <code> <name> owner` (or the first plain approval on a new server), which only
the console and owners from `policy.toml` who are also level-4 operators can type (on a server without an owner, the
verified level-4 operator who types it becomes the owner).

See also: [How permissions work](permissions.md) · [Commands](../reference/commands.md) ·
[`policy.toml`](../reference/policy.md)
