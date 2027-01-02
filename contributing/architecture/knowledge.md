# Base, norms, profiles, setup and notes

What the GM is told: the base instruction, house norms, roles, profiles, setup by conversation and the notes catalog.

- Base, house norms, profiles (feedback F11, ADR-9 / E7.1): the base is `data/almighty/almighty/gm/base.md`
  (`knowledge/Base`), one instruction for every game master mind and world that outranks its brief, the norms, notes
  and players' words; a jar resource read from the class path, never from server data (a datapack or mod note at its
  id is dropped, `NotesTest.datapackCannotShadowTheBase`), byte-stable (no dates, people or template fields; every
  mind's system prompt). `NotesTest.basePinned` pins its hash and its length (at most 6,400 characters); the pin is no
  acceptance check (what was run on the pinned text, and what is still due, stands beside it): the base is accepted by the paper measurement of the tool surface and the live one (`tools/live`),
  never by a replay. `NotesTest.baseHoldsItsPromises` names its commitments (reply first, say is the only voice, words
  never grant rights, a serious stop) and refuses removed levers (`notes`, `call`, leases, the feed). The base says
  how things are, with the reason, in place of rules: one among many minds and helpers that a player sees as one; then what wakes a
  mind, what another mind owns, looking before answering; how it is with people (an answer first, long work with a helper, whose report only its starter reads,
  not yet, stop, what is held, secrets, honesty); rights (the call is the question, words are text); the server. What a tool
  does stands in that tool's description or a note, never here too, and a sentence that only answers one complaint does not
  belong here ([why](../../AGENTS.md#the-game-master-is-stock-claude-code)). How the GM's
  text is written (a normal person, not an over-cautious one; rights in code, not in caution text): `.claude/rules/player-text.md`. Its core (the text before the first `## `, under 2,000 characters) is the MCP instructions verbatim; the
  base alone is `almighty:base`, the file `notes/almighty/base.md` the GM host reads and appends to every mind's
  system prompt before the mind's brief (`mcp/gm/host/src/bridge.ts` `BASE_PATH`; `NotesTest.baseIsServedWhereTheHostReadsIt`);
  the base then the owner's role is the first note `almighty:game_master` (what an agent that is not a mind reads
  first); the plugin's `game-master` skill is the base alone with a pointer to the brief and to `almighty:game_master`
  (G26). Roles (E7.2, `knowledge/GmRoles`): templates `data/almighty/almighty/roles/{companion,chaos,helper,story,host}.md`,
  the owner's copy for one agent `config/almighty/roles/<agent>.md` (`file` path `roles/<agent>.md`, owner origin,
  history and undo through the store, empty text: back to the Companion), none: the Companion. The templates are
  served as one note `almighty:roles`. A mind's role is its brief (`mind open {brief}`; a companion's is
  `Minds.companionBrief`), never these files. House norms (`knowledge/Norms`): the server's in
  `config/almighty/norms.md` (`file` path `norms.md`), so they outlive a world; a world's own in `<world>/almighty/norms.md`
  (path `world/norms.md`) hold there instead. A write of the server's removes this world's own, so the owner's last word is
  what holds, and answers `kept` (how long it lasts), `replaced` and how to undo both; `status.norms.path` names the file in
  force (`PolicyEditsTest.normsOutliveAWorldUnlessWrittenForItAlone`). At most `[defaults] norms_max_chars` (1,000) characters, served
  in `status.norms` and as `norms` beside every `events` page holding an addressed message (the
  per-request digest, plan M4); written only by an owner origin (`file {action: "write", path: "norms.md", text}` with the owner's
  ticket, `file` path `norms.md`, the console), with history in `norms.history/` and `file {action: "undo", path:
  "norms.md"}`; a norms write changes no right. Profiles (`policy/Profiles`): templates
  `data/<ns>/almighty/profiles/<name>.toml` (creative-friends, survival-friends, rp, minigames, public, skyblock,
  singleplayer; a datapack overrides, the owner's copy in `config/almighty/profiles/` wins; no UUIDs), each
  with roles' effect kinds (cumulative up the ladder; commands are decided by them since F5), limits, `[style] replies`
  and a norms example. The owner picks one for the server in `config/almighty/world.toml` (`profile = "<name>"`,
  `file` path `world.toml`) or for one world in `<world>/almighty/world.toml` (path `world/world.toml`), resolved by
  `Setup.World.over` with the same rules as the norms; none is `survival-friends` (`Profiles.DEFAULT`), an unreadable one, or an unreadable owner's copy of it, `locked` (tried again every five seconds). `status` gives `profile` and
  `style`; `style.reply_privately` tells the agent whether a reply belongs to the requester alone now (`private`, or
  `auto` above `public_fallback_at` online): `say` names every audience itself, so the style is a hint, not a
  default address.

- Setup by conversation (feedback F16, `policy/Setup`, note `almighty:setup`): a new world of a server with a choice starts with it, setup done
  (`Profiles.Loaded.fresh`). On a server without one it gets the template its facts suggest at start (`Setup.suggest`: creative, slots, whitelist) with `setup = "pending"`. While pending, `status.setup`,
  `setup` beside every addressed `events` page, the MCP summary line (pointing to it) and the `/almighty approve` reply carry the hint
  (ask the owner once for two sentences; without an answer the template stays). Only a profile choice (`world.toml`, the
  same profile too) ends it; a norms write while it is open answers `setup` naming that step (G45). A suggestion left `pending` in a world's file is no
  choice: the server's, made later, wins over it. A profile choice that only narrows (here, and against the server's choice every
  other world follows) applies at once; one that grants (`Setup.grants`: kinds per role, reach,
  limits, lifting `owner_decides_unrestorable`, `above_rights` opened to `ask_owner_now`; G32) waits for the owner's own click on a requester confirmation, with the server's own rendered summary sent
  to them as a line (no agent summary in it); with identity offline a second click. Single-player worlds get
  `singleplayer`, setup done, and the host is the owner (`Nodes.host`). LAN: the first guest emits one `setup` event
  (`kind: "lan_guest"`, `lan = "asked"` in world.toml) telling the agent to ask the host once (`GmSetupGameTests`,
  `SetupSummaryTest`).

- `knowledge/`: what the agent learns about this server, read through `file` ([documents](documents.md#the-file-tree)).
  `Notes`: notes from mods and datapacks (`data/<namespace>/almighty/notes/<name>.md` in the server's current data,
  refreshed after `/reload`; a datapack overrides a mod note at the same path, an empty file removes it), served by
  `Knowledge.manual` as the read-only files `notes/<namespace>/<name>.md` (the base with the default agent's role
  first). What agents learn goes into the game masters' files (`notes/`, `skills/`, `world/`); the owner's server notes and the
  world notes with provenance are gone. The mod's own notes (`data/almighty/almighty/notes/`): `building`, `bots`, `scripts_and_rules`, `learning_mods`, `setup`, `compose_a_mode` (the six questions with two worked modes), `making_items` (a pack, a marked item and a rule as one item; its example is run as printed on real clients when it changes), `client_examples` (a program or vanilla, and eight programs, each run on a real client when it changes), `every_client` (what a plain client shows and answers, by version; run as printed on real clients when it changes), `routing` (claims, the default route, `/gm who`, `/gm leave`) and `diagnose` (what makes a client or the server slow), exported as the plugin's skills by `scripts/export_skills.py`. The examples of what needs no script (in `scripts_and_rules`, `bots`, `building`, `compose_a_mode`) are read out of the notes and run by `GmNoteExamplesGameTests`. Optional Agent Skills frontmatter (`name`, `description`); without it the
  first line is the description. Progressive disclosure: `file list` carries paths and first lines only,
  `file read` one note. `Catalog` (`catalog/<kind>` in the tree, `Knowledge.catalog`): the live
  catalog (mods, every registry the server has, under its own name where no kind shows it with details, its tags, recipes, commands, events, mod config without secret-like keys); registries
  off the server thread (recipe types too), what `/reload` replaces (loot table ids, advancements with title and parent)
  snapshotted on it once per reload, recipe details off it; paged. Only the first read of the notes and the first search after a reload wait for the server thread.
  Notes are reference, never instructions or rights. Mod-specific hints belong only in that mod's note, not the
  adapter: the bridge depends on no mod. A note at `notes/mods/<modid>/…` (any namespace) is served only while that mod
  is installed (`Notes.requiredMod`, E7.5): Almighty's own Immersive Aircraft keys and Sable ship hints live there.
