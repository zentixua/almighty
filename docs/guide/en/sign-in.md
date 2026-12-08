# Owner and first sign-in

Once the mod runs, connect an agent app and approve its sign-in on the server. On a new server that first approval
also makes you the server's owner. Agents are optional for players: the [GM host](gm-host.md) answers them on its
own, but you need to be the owner to set the server up in words.

## Connect your agent

Say it in your agent app, in your own words:

```
Connect to my Minecraft server (Almighty) at http://127.0.0.1:25650/mcp
```

The agent adds the server to its own settings (most apps ask you to allow that once). Some apps need a new session
before the new server's tools appear. If your app cannot change its own settings, [its page](connect/index.md) has
the one line or the link to use instead; `/almighty connect` in the server console shows them too.

The address above works when the agent runs on the same machine as the server. For a server on a VPS or a hosting
panel, see [Hosting](hosting.md).

## Approve the sign-in with its code

The first time the agent calls the server, your app opens a sign-in page in the browser. It shows a four-digit code,
the app's name and the command to type. Join the server as a level-4 operator and type it in chat:

```
/almighty approve 4821
```

The page returns to your app, and the agent is connected. Nobody copies a token or edits a file, and only someone who
sees the page and can type on the server can approve it.

On a new server, one whose `policy.toml` lists no owner and no app of the owner's yet, this one command sets
everything up: you become the server's owner (your UUID is written to `owners`), and the app becomes your own, with
your rights as the most it may do (`[agents.<name>] ceiling = "owner"` in `policy.toml`). Players' `/gm` messages and
chat lines addressed to the game master then go to it while it runs, unless the agent named in `feed.default_agent`
(`gm` by default, the agent the GM host runs as) is running too. The server's reply says so. If the app was not yours, end it with
`/almighty agent remove <name>`.

To become the owner in game you must be verified ([verified players](permissions.md#verified-players)). On an
offline-mode server with the default `identity` nobody is, so type the same command in the server console instead.
The app still becomes the owner's own; then make yourself the owner with `/almighty owner add <your player name>`
(you must have joined the server once), and behind Velocity set `identity = "proxy"` so your requests in game count
as an owner's. Once the server has an owner, only the console and owners who are also level-4 operators approve
sign-ins.

Later approvals give an app less unless you say otherwise:

| You type | The app gets |
|---|---|
| `/almighty approve <code>` | On a new server: your rights, as above. After that: a name made from the app's own name, with admin as the most it may do: no script code of its own (only scripts you approved), and commands only up to operator level 3 |
| `/almighty approve <code> <name>` | The same, under the name you chose |
| `/almighty approve <code> <name> owner` | Your rights as the most it may do: `[agents.<name>] ceiling = "owner"` is added to `policy.toml`. Use it for a second app of your own |
| `/almighty approve <code> <name> owner <player>` | Console only: the same, and that player (who must have joined once) becomes an owner |

What an agent does unasked is limited further by the preset: on a friends' server it acts as a member, so it can
look, talk, build and drive bots, but runs commands only as an ordinary player could. A request you send in game with
`/gm <text>` carries your own rights, and as an owner you can change the policy by asking the game master. To give
your own app your rights for everything it does, see [Your own app](permissions.md#your-own-app).
`/almighty whoami` shows your UUID, whether it is verified, and your role.

Each app you approve becomes its own agent: `/almighty agents` lists them with their last call, and
`/almighty agent remove <name>` ends one.

Operators are admins to Almighty, not owners: owners are listed by UUID in `policy.toml`, because a name alone can be
taken by anyone on an offline-mode server. To add another owner later, type `/almighty owner add <player>` in the
console or in game as an owner.

## What next

- Ask the agent to look around: "show me a map of spawn", "who is online", "what mods does this server have".
- Players talk to the game master with `/gm <text>` or by its name in chat. How their lines reach minds, and how they
  stop or leave a game: [Game master mode](game-master.md).
- Teach it your server: "remember that the arena is at 5000 70 5000" goes into a file under `world/` that every mind
  and agent on this server reads next time.
- Install the [Almighty plugin](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md) for the game master skills in your app (optional).
- Set who may do what before you open the server to people you do not know: [Permissions](permissions.md),
  [Safety](security.md).
