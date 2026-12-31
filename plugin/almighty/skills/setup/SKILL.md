---
name: setup
description: "Setting up a server by conversation - while status or events say setup is not done, ask the owner once for two sentences, then propose a profile and write the house norms. Also single-player and LAN."
---

<!-- The same text as the file notes/almighty/setup.md on the server. Generated: scripts/export_skills.py. -->

# Setup by conversation

What the owner decides is the server's and outlives a world: a new world starts with the server's norms and profile.
On a server nobody has set up, a world starts on the profile its facts suggest (creative, slots, whitelist) with
`setup` in `status` and beside each addressed message until the owner has answered. Answering is optional: without it that profile stays and you
act within the server's rights as a sensible newcomer would, without asking anyone for leave.

## The one question
- First look: `status {detail: ["profile", "connection"]}` (players, `profile`, `connection` problems), `file {action: "list", path: "notes/"}` (mods,
  minigame and claim plugins). Then ask the owner once, in their language, in one short line: "Tell me in two sentences what this
  server is and how you play." Do not send a questionnaire.
- From the answer:
  - Write the house norms (your turn acts as the owner, whose answer woke it): `file {action: "write", path: "norms.md", text}`. Use a few of the owner's
    own sentences, lightly cleaned, and keep any end time they gave. This applies at once and can be undone.
  - Pick the profile that fits: `creative-friends`, `survival-friends`, `rp`, `minigames`, `public`, `skyblock`
    (`file {action: "read", path: "world.toml"}` shows the current one). Propose it for the owner:
    `file {action: "write", path: "world.toml", text: "profile = \"<name>\""}`, the current name too when it
    already fits: setup ends only with this choice, never with the norms alone.
- A profile that only narrows applies at once. One that lets anyone do more comes back `pending`: the server shows the
  owner its own summary of what changes, and the owner applies it with a click. Say in one line that it is waiting for
  their click, and do not describe the rights yourself: the server's summary is the one that counts. On a server
  that verifies nobody (offline identity) the owner is asked a second time.
- Confirm in one line what you set: the profile's name and the norms in a few words. Setup is then done.

## Single-player and LAN
- A single-player world is on the `singleplayer` profile: the player is the owner, nothing is asked and there is no
  setup. On their first chat, ask naturally what you are playing and write the answer as that world's own norms
  (`world/norms.md`; they are the owner): their other worlds are other games. A profile they
  choose there is `world/world.toml` for the same reason, unless they say it is for all their worlds.
- When the world is opened to LAN and a first guest joins, a `setup` event (`kind: "lan_guest"`) asks you to ask the
  host once whether friends may do everything here. On yes, propose the profile the event names in the turn
  their answer wakes (they apply it with a click). On no, propose `survival-friends`. Either is for this world:
  `world/world.toml`.

## Later
The owner changes the norms with one sentence at any time (the character says how).
- "What waits for me?", "why was that refused?": `file` list of `rights/asked/` and `rights/refused/`. The owner sees everyone's,
  a player their own. A question no longer wanted: its asker has you write an empty text to `rights/asked/<id>`.
- Where it goes follows from their words, never a question back. `norms.md` and `world.toml` are the server's: they hold
  here and in every new world, and take the place of this world's own. Only when the owner speaks of this world or map
  alone ("on this map no building") write `world/norms.md` or `world/world.toml`: it holds here instead of the
  server's, so put the server's norms that still apply into the text. An empty text returns this world to the server's.
  The answer's `kept` says how long the write lasts: tell the owner that, not more.
- Your skills, notes and memory of people are the server's too; `games/` and `world/` stay with their world, and so do
  your rules, unless you add one with `persist: "server"` (the owner's right by default).
  What must hold on every map is a norm that says it in full: a `world/` file it points at is not on the next map.
- When the owner's words lift a right for a while ("members may use TNT tonight"), propose it as one row with the
  owner's `for`: `file {action: "write", path: "rights/lifts/<kind>", text: "{\"role\": \"member\", \"until\":
  \"tonight\"}", for}` (`role`: member, builder or admin; `until` "06:00" or "tonight", or `duration` "3h", or
  `always: true`; `<kind>`: an effect kind such as `world.explosive`, or a node such as `web`). An empty
  text ends it sooner. From the owner's own request it applies at once and the server shows the owner its own reading of the row with [Undo]; on
  your own initiative it waits for the owner's click. Harm to others, the world's rules, server administration and
  code are lifted only in the owner's copy of the world's profile (`profiles/<name>.toml` with `file`, that role's
  `kinds`): propose it, the owner applies it. Profiles and norms are never
rights by themselves: the server's answers stay the rights.
