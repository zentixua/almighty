# Privacy

English · [Русский](../ru/admin/privacy.md)

What the game master reads, where it goes, what Almighty itself sends over the network, how long the server keeps it
and how to delete it. For the server owner, and for what you tell your players.

## What the game master reads

The game master is an agent that reads the server through the bridge, within its rights. Depending on those rights it
can read:

- the world: blocks, entities, maps and views;
- players: names, UUIDs, positions, health and inventories (other players' only with `almighty.observe.players`,
  admin by default, see [Permission nodes](../reference/permission-nodes.md)). Each message a player sends it comes with
  where that player stands and the block or creature under their crosshair (another
  player there only with the same right);
- who changed what, where and when, if the server has a [logging mod](../features/compatibility.md#world-history). With
  `almighty.observe.players` that is everyone's history. Any player can ask for their own, and for what happened to
  blocks and containers inside a claim they belong to. That includes what others did there before it was claimed, and
  every member of the claim who may build in it sees it;
- public chat, the commands players type, joins and leaves, deaths and advancements;
- through a [program on a player's client](../features/client-programs.md), what is on that client: the chat window with
  private messages, what the player types, commands and a login mod's password included, mods, settings, and the
  computer's hardware, Java and memory, also as files the program hands up. Who may send one:
  `almighty.client` (admin by default), on one's own client `almighty.client.self` (member). You switch them all off
  with `[clients] enabled = false`, a player with **Programs from servers**;
- the server's log files (`almighty.logs`, owner by default): players' addresses, and whatever other mods write there,
  private messages or commands in full included. The audit log's files with `almighty.audit` (admin by default);
- how each player's game ran, a line a minute. From a client with Almighty installed: frame times, how busy the
  graphics card was, pauses of Java, how fast the computer ran, blocks and chunks that arrived, how many entities and
  particles there were, the time the server's programs took, how far the player moved and how steeply they looked,
  whether a chat, a container, a menu or another screen was open or the game was in the background, and which settings
  hide something the server sends (interface, chat, volumes, particles, outlines). Nothing typed or read, and no
  position. A player stops this with `[record] to_servers = false`. The server itself adds, for every player, which
  things with an outline were too far away to be sent to them, and how far; who that was and how far away is told only
  with `almighty.observe.players`. `[clients] record = false` switches off both;
- what players say to it: `/gm`, its name in chat, a conversation after it answers, and voice messages as text.

Private messages between players (`/msg`, `/tell`, `/w`, `/teammsg`) and `/almighty` commands do not reach it from the
server, unless a mod writes them to the log and an owner has it read there. Of any other command it reads what the
server understood, without free text: `/login <password>` in place of the password, `/sethome <name>` in place of the
name. The server does not pass on a mistyped command at all. A password typed in public chat does reach it. An agent
with owner rights and scripts can still read anything the server holds ([Safety](safety.md#what-an-agent-can-do)).

## What goes to the model provider

Almighty contains no AI model. Whatever an agent reads goes to the model behind it:

- **The GM host.** Each mind is a Claude Code session, so what a mind reads goes to Anthropic, or to the cloud provider
  you set for Claude Code (Amazon Bedrock, Google Vertex AI, Microsoft Foundry). With the `web` right a mind's box also
  reaches the public sites it looks up.
- **Your own agent app.** What it reads goes to that app's maker, under your account and that maker's terms. A local
  model keeps everything on your machine.

The provider's own terms decide how long it keeps what it receives.

## What Almighty itself sends

The mod sends no telemetry and checks for no updates. The server connects out in these cases:

| When | To | What |
|---|---|---|
| An app signs in whose client id is a web address (for example Claude Code or Codex) | That address, over HTTPS | A request for the app's public sign-in description; only port 443, only public addresses, no redirects |
| The game master names a player who is not in the server's cache (a bot with an account's skin, a role it gives, whose blocks to look up in the history, `whitelist`, `op`, `ban` and `pardon`) | Mojang, through the server's own profile lookup | The name |
| A player sends a voice message, with your ElevenLabs key set | ElevenLabs (`api.elevenlabs.io`) | Your key, to get a single-use token for that message |

With voice, the player's client streams the speech to ElevenLabs with that token, and names the languages to listen
for by their codes (from the player's setting, or their computer, keyboard layouts and game); the audio never passes
through the server, and the text that comes back goes to the game master as `/gm <text>` would
([Voice](../features/voice.md)). Without a key, voice is off and nothing is sent.

## What players are told

On a player's first join the server says, in the player's language (`[safety] privacy_notice` in `policy.toml`, on by
default, see [`policy.toml`](../reference/policy.md#safety)):

"\<name>, an AI game master, plays on this server. It reads public chat and answers what is meant for it: /gm
\<text>, its name in chat, your next lines for a few minutes after it talks to you, and all your chat while you are the
only one online. The server's owners can see what it does."

Clicking it puts `/gm` in the chat box. Bots are not told. While you lift a default that concerns players, such as
bots that look like players, joining players are told of that too ([Safety](safety.md)).

## What the server keeps, and for how long

| What | Where | Kept |
|---|---|---|
| Audit log: every call with an effect and every refusal | `logs/almighty/audit-<date>.jsonl` | `audit.days`, 30 days |
| Streams: what players said to the game master, chat, game and server events, what each player was shown, what programs on clients reported, how each player's game ran | `<world>/almighty/streams/` | `streams.days`, 7 days, and at most `streams.max_events`, 50000 events |
| Change journal: the blocks the game master wrote and what was there before | `<world>/almighty/changes/` | `journal.max_days`, 30 days, and at most `journal.max_mb`, 256 MB |
| What the game masters remember: about players, skills, notes; every version | `config/almighty/files/` | Until erased, also when you change the map |
| Their games and facts about places; every version | `<world>/almighty/files/` | Until erased, or with the world |
| Players who hid the game master's messages (`/gm mute`) | `<world>/almighty/mutes.json` | Until they unmute |

The keys are in `config/almighty-common.toml` ([Configuration](../reference/configuration.md)); every file is in
[Files](../reference/files.md).

The GM host keeps, in its `state_dir`: its log `host.jsonl`, which it does not trim, and each mind's folder, removed
when the mind closes. Claude Code's transcripts of that mind, which hold what players said to it, stay in
`transcripts/` for 30 days after it closed, then the host deletes them
([`cleanupPeriodDays`](../reference/gm-host.md#claude_code) sets another time). Without a box (`isolation = "none"`,
or where no box can be built), Claude Code keeps transcripts in the host user's own `~/.claude/`; the host does not
remove them.

## Deleting data

- **What the game master keeps about one player.** The player, or an owner, asks the game master to forget it: a file
  about a player can be purged by that player or an owner, and a purge removes the file with every earlier version. A
  verified player is known by their account, so this works after a rename and not for the next holder of the name; where
  nobody is verified, the name decides. One
  request covers every map: memory about players is kept once for the server, and no world's change journal holds a copy
  of it. Changing or deleting the map does not erase it. Your backups and the archives of `/almighty export` still hold
  it, and so do files of an older version you have not [moved](../install/updating.md#from-100-alpha6-or-older).
- **The streams and the change journal** go by themselves after the times above; lower the keys to keep less.
- **The audit log:** delete old `logs/almighty/audit-<date>.jsonl` files.
- **Everything:** stop the server and delete `<world>/almighty/` of every map, `config/almighty/files/`,
  `config/almighty/files.meta/` and `logs/almighty/`; for the host, its `state_dir`.
  Without `<world>/almighty/` nothing the game master did can be undone any more.

## What to tell your players

Tell them, in your rules or on your website:

- that an AI game master runs on the server, which model provider it uses, and that what it reads goes there;
- what it reads (above), and that private messages stay out unless a program on a player's client or the server's log
  has them;
- that players with the Almighty jar can stop such programs, or switch them off
  ([how](../features/client-programs.md#stop-a-program));
- how long the server keeps what they said (`streams.days`), that what it remembers about them stays when the map
  changes, and that they can ask it to forget that;
- with voice on, that their speech goes from their client to ElevenLabs.

See also: [Safety and security](safety.md) · [Files](../reference/files.md) ·
[Configuration](../reference/configuration.md) · [Voice](../features/voice.md)
