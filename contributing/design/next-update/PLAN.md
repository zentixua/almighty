# The next big update: plan

**Draft:** bots and world history are still with the critic.

22.12.2026. Marks: (run), (read), (assumed). Evidence is in the file of each area; the critic's findings and what
changed because of them are in [CRITIC.md](CRITIC.md). Speech (#741) was postponed by Artem and is not here.

## What comes, area by area

| Area | What a player or owner gets | Way and ready solution | Size, risk |
|---|---|---|---|
| [Bots](bots.md) #740, #689 | A bot finds its way: walls, hills, doors, water, ladders; follows a player; stops exactly in flight | `walk_to` widened. Baritone's walking core (LGPL-3.0) as relocated source presses our bots' own keys | L by diff, M by work. 10,000 foreign lines to carry |
| Bot hands #690, #689 | A bot picks a block in creative; clicks land where aimed or say why | Built separately: #751 | done, waits for #748 |
| [Three bugs](bugs.md) #693, #575, #577 | Work goes on when the asker leaves; undo keeps what people changed; one player cannot remove another's bot | Built separately: #748 | M |
| [GM host](gm-host.md) #742 | One command on Linux and Windows; it asks for the key and a budget itself | npm package and `npx`. The package is merged (#750); first-run setup is left | S |
| [Minecraft 26.4.1](mc-26.4.1.md) #739 | The mod on 26.4.1 | Fabric now (#747); NeoForge when its beta ends, by its past pace mid-January to mid-February (assumed) | M |
| [World history](history.md) #744 | "Who emptied my chest?" answered; an admin has damage put back, with undo | An installed logger supplies the rows: Neo-Ledger (1.21.1), Ledger (Fabric), one shared Java API. `view` gets a kind, `build` undo gets a form | M + M. Neo-Ledger is 20 days old |
| [GM-made items](items.md) #745 | An item with its own look, sound and behaviour | No new tool: two small gaps and a note. Built separately: #749 | S |

No new tool, setting or right in any area designed here. The jar grows by 0.19 MB (bots). Owners install nothing new
unless they want history.

## Chosen against

- **Bots:** the whole Baritone jar (a client mod), Automatone (stopped at 1.20.1), PlayerEngine (needs Architectury,
  nothing past 1.21.1), vanilla navigation with a proxy mob (plans mob moves), our own pathfinder. Digging and placing
  to get through stay off.
- **GM host:** a container image (boxes need extra security flags that panels do not allow), a single executable (the
  box runner fails), winget, pairing by code, a `service` command.
- **World history:** a logger of our own (Artem's word). GriefLogger: no block state, no rollback (read). CoreProtectNeo
  lost the chest's name, the sword and the sign's text; AquaGuard restored nothing; CervLogger and NeoProtect roll back
  well but give no typed interface with the states (run).

## Order

Merge from the top. Separate PRs, each with its docs and changelog. Among 1-3 only one order binds: #748 before #751.
#747 may go in whenever it is ready; whoever comes later merges `main` first.

| # | PR | Why here; files it shares |
|---|---|---|
| done | #750 GM host package | |
| 1 | #748 three bugs | #751 waits for its bot-owner rule. `bot/Bot`, `bot/Bots`, `audit/Undo`, `audit/Journal`, `Api`, `EffectDecisions` |
| 2 | #751 bot hands | Before the bots PRs: `bot/Steps` (parser), `tools.json`, notes and docs of bots |
| 3 | #747 26.4.1 on Fabric | Command code across the tree and the build files. Shares `Steps`, `EffectDecisions`, `CommandRunner`, `Mc` with 1 and 2. **It raises the node count, so everything after it must also build on 26.4.1** |
| 4 | #749 GM-made items | `Api`, `tools.json`, `mcp/Tools`, `MethodNodes`: before history |
| 5 | Bots 1: flight arrival (S) | `bot/Steps`. Independent of 6 |
| 6 | Bots 2: engine and walking | New `engine/`, `bot/Walk`, `stonecutter.gradle` |
| 7 | Bots 3: walk to and follow a player (S) | after 6 |
| 8 | GM host 2: first-run setup (S) | `AlmightyCommand` (after 3). Otherwise free: any time |
| 9 | History 1: reading | `mcp/Tools`, `Api`, `MethodNodes`, `tools.json`, `versions/*`; after 3 and 4 |
| 10 | History 2: rollback | after 9 and #748 (`audit/Undo`, `audit/Journal`) |

5-7, 8 and 9-10 touch different code and can be built side by side. All of them edit `docs/releases/unreleased.md`, its
Russian twin and, with new GameTests, `gametest/v26/GmTestRegistry`: expect small conflicts there, resolved by keeping
both sides. Every merge from 4 on takes `main` first and runs all nodes again.

## Needs Artem's word

1. **Baritone's trimmed core in our repository and jar** (LGPL-3.0, credited). Recommended: yes.
2. **Neo-Ledger on Open Skies.** Recommended: yes, first on a copy of the world for a few days: it is 20 days old, by
   one author, and on 19.12 it fixed deaths that cost players their items.
3. **Who reads other people's history.** Recommended: admins; everyone their own rows and their own claim.
4. **Rolling back in this update.** Recommended: yes. Dropped and stolen copies stay in the world, so items can double;
   the answer says so. With every logger tested it is the same.
5. **The owner's Claude subscription for the host.** Recommended: document the API key as the way, ask Anthropic before
   promoting the subscription.
6. **A suggested cap of 5 dollars an hour** in setup. Recommended: yes, 0 turns it off.
7. **`almighty-gm-host` on npm.** Optional, only a shorter command. Recommended: later. The first publish needs Artem.
8. **NeoForge on 26.4.1:** wait for the first build without `-beta`. Recommended: yes.

## Only a live game can show

Following a person, a real client watching a bot, Artem's modpack, Create and Sophisticated Storage in the history, a
real Windows PC and macOS for the host. These belong to the check before the release.
