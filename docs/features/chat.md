# Talking to players

English · [Русский](../ru/features/chat.md)

How players reach the game master and how it answers them: private messages, its name in chat, conversations,
titles, buttons and receipts. The server, not the agent, decides what is addressed to it, and a player is never left
without an answer.

## What it can do

### How players reach it

- **`/gm <text>`** is a private message to the game master. The player sees it echoed as "You → Almighty: \<text>";
  other players and operators do not see it.
- **Its name in public chat** addresses it: "almighty" and "алмайти" by default, or the `names` and `display_name` of
  its `[agents.<name>]` table in `policy.toml`. Stretched letters still count ("almiiighty"), and a name in
  `typo_names` ("almighty" by default) is heard with one typo.
- **A conversation** stays open for 3 minutes after the player addressed the game master or got an answer: their
  chat lines reach it without the name. With such a line it sees what others had just said in chat, so when you answer
  another player it can tell and stays silent.
- **A player alone on the server** reaches it with any chat line.

Server lines follow the player's game language: Russian for a Russian game, English otherwise. A renamed game master
is called by its `display_name` in all of them.

### The `/gm` box

The chat box cuts a typed line at 256 characters. `/gm` alone opens a box for a long message, up to 2000 characters,
line breaks kept:

- On 26.x it is a game dialog with the menu's actions as buttons.
- On 1.21.1 it opens when the player's client has the Almighty jar; every player also gets a one-line menu in chat:
  `[Ask]` `[Stop]` `[Undo last]` `[Done to me]` `[Mute]`. `[Ask]` puts `/gm` in the chat box.

A longer message is refused whole, never cut: "Not sent: a message is at most 2000 characters."

### While it works

You can write while the game master is in the middle of something: your line cuts nothing and is not lost. The game
master reads it when it has finished its current step, so an answer sometimes waits: for a long reply it is writing,
for one command to end, or while it sums up a long conversation, which can take about a minute. Work of more than one
or two quick steps it hands to a helper in the background, and it goes on talking meanwhile. Under the [GM
host](../reference/gm-host.md) a helper does not write to you: it gives its result to the game master, who tells you.
Several of its minds may talk to you, such as your companion and the one that runs a game; to you they are one game
master, and each one working for you can look up what the others told you.

The player's action bar shows "Almighty heard you · thinking…" until the first answer, and "Almighty is on it…" once
work for them starts. When the GM host holds the line back, it says why: "Almighty is busy · you are #2 in line", or
that it has used its budget, waits for its model provider, or has no room for another
conversation. When a hold will be long (the model provider's usage limit, the owner's budget) the player also reads it
once in chat: about how long, and that their message is kept. Long is more than a minute; a hold with no known end is
told once it has lasted one. A build or undo made for the player shows them alone a boss bar, "Building · 43%". A
question that waits for the player's answer chimes.

### Its lines: chat, titles and the action bar

The game master speaks to one player privately, to a team or the players near a place, or to everyone. Each line is
chat, a title, a subtitle or an action bar line. It may speak as a character (a name of its own choosing, never a
player's). Its chat lines take MiniMessage markup: below the owner colours, bold, italic, underline, line breaks,
hover text, web links and copy or `/gm` suggestions; a tag outside that set stays plain text. A line to a player who
is offline is kept and shown at their next join.

### Buttons

A chat line may carry buttons: a teleport (`[Teleport]`), clickable coordinates, `[Undo]`, or any call of the game
master's tools. A click runs as the clicker's own request, with the clicker's rights, and never more than the game
master that sent it may do. If your role is above theirs, your click only sets off what they could do themselves, with
their rights, and what it makes is theirs; a command still acts on you, but only where they might run it themselves
and out of their quotas, and what you allow a game is always your own word. Between two players of the same role whom
a permission plugin gives different rights, the click is the clicker's request, if the sender may use that tool at
all. The server checks the button was sent to that player. Each recipient may click once. A click that ran gets its
own receipt, with the button's label, and a click that allows the game master something is answered with what you
allowed. A refused click says why, for example "This button has expired." or "This button was sent to someone else.",
and one that waits for somebody's answer says whose.

### Receipts

When a request's work is done, the player hears once: "Done for you: “\<summary>” [Undo]". The summary is the game
master's own words; the exact call shows on hover (of a long request, the first few and how many more there were; a very
long call is cut). `[Undo]` reverts the whole request. A request with nothing left to show (only replies, files, or a
look at the world, also by a command or a script) gives no receipt; what an owner's code does inside `gm.sync` gives one
only when undo has something of it to take back. A player who left gets theirs at the next join.

### When nobody answers

| The player sees | When |
|---|---|
| "Almighty is away right now; it will read your message when it is back." | The agent has not read the message within `feed.away_seconds` (30), or made no call for a minute |
| "Almighty is paused by the server owner; it will read your message when it is back." | The owner paused the agent (`/almighty pause`) |
| "No game master is connected to this server right now: Almighty will read your message once one connects." | No bridge runs (single-player without `bridge.integrated`, the bridge off) |
| "Nobody is listening: …" with the reason | No rule takes the line, the GM host is not connected, or no mind can be opened |
| "Almighty finished without answering you. Ask again, or say it another way." | A mind's turn ended with nothing for the player |

The message is kept: the game master reads it when it is back. If the agent stays away and players are routed to
another app now (your own app while the host is stopped), that app gets the kept messages, unless the player may not
reach it. Each notice comes in chat at most once in 5 minutes. A solo player's ordinary chat never gets the away or
paused line.

### Mute

`/gm mute` hides the game master's lines to everyone from that player; lines to them by name still arrive.
`/gm unmute` shows them again. The choice is kept with the world.

### The join notice

On their first join each player is told, in their language: "Almighty, an AI game master, plays on this server. It
reads public chat and answers what is meant for it: /gm \<text>, its name in chat, your next lines for a few minutes
after it talks to you, and all your chat while you are the only one online. The server's owners can see what it
does." A click puts `/gm` in the chat box. Bots are not told. `[safety] privacy_notice = false` turns it off.

## Who may use it

- **`/gm` and its controls:** every player, typing it themself. The agent hears only players trusted with what it
  can do unasked: on a private server only owners, on a friends' server verified players, on a public server
  everyone ([Who an agent hears](../admin/permissions.md#who-an-agent-hears)). Others get "Almighty takes requests
  here only from trusted players. An admin can give you access."
- **Private answers to the requester** (chat or the action bar): `almighty.speak.reply` (guest).
- **Lines to others, titles and subtitles:** `almighty.speak.all` (member).
- **Markup beyond the basic set:** owners only.

All nodes: [Permission nodes](../reference/permission-nodes.md).

## How to use it

- Players: `/gm build a small tower next to me`, or "almighty, what's the time?" in chat.
- `/gm` alone for a long request; `/gm mute`, `/gm stop`, `/gm undo` and `/gm restore` from the menu.
- Owners: rename it with `display_name = "Merlin"` and `names = ["merlin"]` in its `[agents.<name>]` table.

Every command: [Commands](../reference/commands.md#gm).

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`feed.gm_messages`](../reference/configuration.md#configalmighty-commontoml) | `120` | Messages one player may address to it per hour |
| [`feed.away_seconds`](../reference/configuration.md#configalmighty-commontoml) | `30` | Seconds before the player is told the agent is away |
| [`feed.default_agent`](../reference/configuration.md#configalmighty-commontoml) | `"gm"` | The agent that receives players' messages while it runs |
| [`streams.kept_lines`](../reference/configuration.md#configalmighty-commontoml) | `8` | Lines kept for an offline player and shown at their next join |
| [`names`, `typo_names`, `display_name`](../reference/policy.md#agentsname) | "almighty", "алмайти"; "almighty"; `"Almighty"` | What players call it and what its lines start with |
| [`conversation_seconds`](../reference/policy.md#defaults) | `180` | How long a conversation stays open |
| [`privacy_notice`](../reference/policy.md#safety) | `true` | The join notice |

## Limits

- `/gm` and lines with its name: `feed.gm_messages` (120) per player per hour. Conversation lines and a solo
  player's chat have their own limit, five times that. The server's owners have no limit. Past it the player reads
  "You have sent Almighty a lot of messages this hour; you can write again in \<n> min." A solo player's chat
  over the limit simply stops reaching it.
- The `/gm` box: 2000 characters.
- One `say` call: at most 32 deliveries; a line at most 8 buttons, each label at most 48 characters. A button works
  for 60 minutes by default (from 6 seconds to 7 days).
- One string in a line (its text, or any string of a JSON component): at most 65,535 bytes of UTF-8, the most the game
  can send. A longer one is refused to the game master, also in its commands and builds (a title, a sign, an item's
  name), whoever asked. One that got into the world another way (a script, another mod) shows as an empty text in the
  game's own lines, titles, signs and names, or not at all, and disconnects nobody. A name (a team, an objective):
  32,767 characters.
- Markup over 8192 characters, a tag over 512 characters or more than 32 open tags stays plain text.
- A display name: 2 to 24 letters, digits, spaces, `_`, `'` or `-`.

See also: [Game master mode](game-master.md) · [Games and scopes](games.md) · [Commands](../reference/commands.md) ·
[`policy.toml`](../reference/policy.md) · [Voice](voice.md)
