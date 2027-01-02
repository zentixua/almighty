# Your first session

English · [Русский](../ru/start/first-session.md)

Your first hour as the owner: ask for a build in game and undo it, tell the game master what your server is, see what a
player sees, stop it and read its log. It follows the [Quick start](quick-start.md) and takes about an hour.

## What you need

- The [Quick start](quick-start.md) done: the game master answers `/gm hello`, and you are the server's owner.
- A friend who can join the server for step 4.

## 1. Talk to it in game

In game, type `/gm` and a message:

```text
/gm hi, who are you?
```

You see your line echoed as "You → Almighty: hi, who are you?"; other players and operators do not see it. The answer
comes as "Almighty → you: …". Your `/gm` request carries your own rights, the owner's.

## 2. Tell it what your server is

While the server is new, the game master asks you once, in one line, to say in two sentences what the server is and
how you play. Answer with `/gm`:

```text
/gm This is a survival server for five friends. We build a town together and like small surprises in the evening.
```

From your answer it writes the house norms (a short text every game master on this server reads) and picks a profile:
the set of what each role may do here, such as `survival-friends` or `creative-friends`. A profile that only narrows
what players may do applies at once. One that lets anyone do more is sent back to you as a question with the
server's own summary of what changes, `[Allow]`, `[Deny]` and `[Details]`: click `[Allow]` to apply it. It then says in
one line what it set. You can change the norms with one sentence at any time
([Setting the server up by asking](../features/server-setup.md)).

## 3. Build something and undo it

Ask for a small build:

```text
/gm build a small stone tower next to me
```

When it is done, you get a receipt in chat, such as:

```text
[Almighty] Done for you: “a small stone tower next to you” [Undo]
```

Hover over the quoted words to see what really ran. Click `[Undo]`: the server answers "Undoing it. Blocks changed
since then stay as they are." and the tower is gone. `/gm undo` does the same for your latest change.

## 4. See what a player sees

Ask your friend to join. On their first join they read, once:

```text
[Almighty] Almighty, an AI game master, plays on this server. It reads public chat and answers what is meant for it: /gm <text>, its name in chat, your next lines for a few minutes after it talks to you, and all your chat while you are the only one online. The server's owners can see what it does.
```

Their `/gm` requests carry their own rights, not yours: on a new server that is a member's, who may build and give
themselves items. Anything beyond that is refused in one line naming who can allow it, or waits for you. They can
type `/gm` alone for the menu with `[Stop]`, `[Undo last]`, `[Done to me]` and `[Mute]`. What players can do:
[For players](../players/README.md); give the page's link to your players.

## 5. Stop it

Type:

```text
/gm stop
```

Everything the game master runs for you ends: its jobs, rules and bots made for your requests. You see "Stopped
everything Almighty was doing for you.", or "Almighty is not doing anything for you right now." if nothing was running.
Nothing of it acts again until you write to the game master. Other players' work goes on. `/almighty pause` pauses the
game master for everyone, until `/almighty resume`.

## 6. Read the log

Type:

```text
/almighty log
```

You see the latest 10 calls the agents made, at the server's local time: which agent, which method, the outcome and the
job number. `/almighty log <player>` shows only the calls made for that player's requests, `/almighty log 50` more lines
(up to 100). The full log is in `logs/almighty/`.

## What you did

- You talked to a mind of the [GM host](../install/gm-host.md); every other player who writes gets one of their own
  ([How it works](how-it-works.md)).
- You set up the server by conversation: house norms and a profile ([How permissions
  work](../admin/permissions.md#rights-by-effect-world-profiles)).
- You saw receipts, `[Undo]`, `/gm stop` and the audit log ([Audit, undo and the stop
  button](../admin/audit-and-undo.md)).
- You saw a player's view: their own rights, the join notice and their controls ([For players](../players/README.md)).

Next: [Server administration](../admin/README.md), before you open the server to people you do not know.
