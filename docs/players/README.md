# For players

English · [Русский](../ru/players/README.md)

You play on a server where an AI game master runs. This page says how to talk to it, what it may do for you, how to
stop or undo what it did, and what it reads. Everything here works with an unmodified Minecraft client.

## Talk to the game master

- **`/gm <text>`** sends it a private message. You see it echoed as "You → Almighty: \<text>"; other players and
  operators do not see it. Its answers to you alone start with "Almighty → you:".
- **`/gm`** alone opens a box for a longer message (up to 2000 characters, several lines) with the buttons `[Stop]`,
  `[Undo last]`, `[Done to me]` and `[Mute]`. On 26.x it is a game dialog. On 1.21.1 the box needs the Almighty jar on
  your client; without it you get the same buttons as a chat line, with `[Ask]` to write.
- **Its name in public chat** addresses it too: "almighty" or "алмайти", or the name the server gave it.
- **After you address it or it talks to you**, your next chat lines reach it without the name for 3 minutes, unless
  the server owner set another time.
- **Alone on the server**, all your chat reaches it.
- **By voice**, with the Almighty jar on your client, if the server owner turned voice on: [Voice](voice.md).

You may send it 120 messages an hour, unless the server owner set another number. While it works, the line above your
hotbar may say what it is doing, such as "Almighty heard you · thinking…", or your place in line.

When nobody can answer, the server tells you why instead of leaving you in silence: the game master is away or
paused (your message is kept), takes requests only from trusted players, nobody is listening right now, or it cannot
answer for a while (its model's usage limit or the owner's budget; the chat says about how long, and your message is
kept).

## What it may do for you

A request you make carries your own rights on this server, never more. The server owner decides them: what each role
may do, where, and how much. Type `/almighty whoami` to see your role, whether the server counts your account as
verified, and what others may do to you here.

When you ask for more than you may do, the game master tells you in one line who can allow it. Some requests wait for
an admin or the owner instead; the answer comes back as one line, such as "Allowed: …" or "An admin said no: …".

## Confirmations

Sometimes the server asks you before it runs a request: for kinds of actions the owner chose, or when someone else's
request concerns you (another player asks to teleport to you). The question says, in the game master's own words in
quotes, what it wants, then what will really run, in the server's words:

```text
[Almighty] Almighty asks to “clear the arena”. Will run: kill (2 other players or what is theirs). [Allow] [Deny] [Details] (answer within 2 min)
```

Click `[Allow]` or `[Deny]`; `[Details]` shows the exact request, a long one page by page. What is unusual in it (lava,
TNT, a chest with contents) is always named in the question itself. Only you can answer, within 2 minutes; nothing
runs without your answer. On 26.x a dialog with the same choice opens too, and `[Later]` keeps the question in chat.

## Stop, undo, restore, mute

- **`[Undo]`** in a receipt ("Done for you: … [Undo]") takes back what that request changed. `/gm undo` takes back your
  latest change. What others built over it since stays.
- **`/gm stop`** stops everything the game master runs for you: its jobs, rules, bots, programs on clients made at your
  request and the minds working for you.
  Nothing of it acts again until you write to it. Other players' games go on.
- **`/gm restore`** lists what was done to you in the last 24 hours, at anyone's request: items given to you or taken
  from you, blocks in your claim or your builds, creatures summoned next to you. `[Restore]` puts your part back;
  nobody is asked or told.
- **`/gm mute`** hides the game master's messages to everyone; its messages to you still arrive. `/gm unmute` shows
  them again.

Every command: [Commands for every player](../reference/commands.md#for-every-player).

## Games

A game is something the game master runs for several players, such as a quest or an arena. You join a game by your
own click on its join button; then the chat tells you what you let it do and until when, for example "You let arena
teleport you until 22:00. /gm leave arena ends it."

- **`/gm who`** lists which rules take your lines to the game master (the server's default one, a game's while you
  play it). Each but the owner's has `[Take back]`: that rule no longer takes your lines. It also shows what the game
  master is doing for you in the background.
- **`/gm leave <game>`** ends what you let that game do, and its hold on your lines. `/gm leave` alone ends it for
  every game. The game goes on for the others.

## Bots

The game master can bring in bots: players it controls. They are marked `[bot]` before their name in the tab list
and in chat, unless the server uses another marker. If the server owner lets the game master hide the marker, you
are told when you join.

## Programs in your game

With the Almighty jar on your client, the game master can run small programs in your game: a window, a panel, a changed
setting, a search for what makes your game lag. They reach the game, not your computer, and nobody asks you before one
starts. While one is kept running, the pause menu has a button **Programs: \<number>**: stop one there, or turn off
**Programs from servers** for good. More: [Programs on players' clients](../features/client-programs.md).

## What it reads and where it goes

On your first join the server tells you what the game master reads: public chat, and what is meant for it (`/gm`, its
name in chat, your next lines after it talks to you, all your chat while you are alone online). It can also see the
world, players' names, positions and inventories, and commands players type. Private messages between players
(`/msg`, `/tell`, `/w`, `/teammsg`) do not reach it from the server, and neither does a password you type in a command
such as `/login`. A program in your game can see what your game holds, your chat window and what you typed there
included.

What it reads goes to the AI model the server owner uses, and from there to that model's provider. With voice, your
speech goes to ElevenLabs on the owner's account. The game master may keep notes about you on the server (what you
like, your games), also after the map changes; you may ask it to show or erase them. The server's owners can see what
it does.

## Who to ask

The server owner sets everything on this page: the game master's name, what it may do for you, voice, the limits.
When it says something needs someone's permission, it names who can allow it. Ask the owner or an admin.

## Pages in this section

| Page | What it is for |
|---|---|
| [Voice](voice.md) | Talking to the game master instead of typing |
