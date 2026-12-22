# The next big update: plan

22.12.2026. Marks: (run), (read), (assumed). Evidence is in the file of each area; the critic's findings and what
changed because of them are in [CRITIC.md](CRITIC.md). GM host, bots, world history and
[stale issues](STALE-ISSUES.md) passed the critic; the other three are built and reviewed in their own PRs. Speech (#741) was postponed by Artem and is not here.

## What comes, area by area

| Area | What a player or owner gets | Way and ready solution | Size, risk |
|---|---|---|---|
| [Bots](bots.md) #740, #689 | A bot finds its way: walls, hills, doors, water, ladders; follows a player; stops exactly in flight | `walk_to` widened. Baritone's walking core (LGPL-3.0) as relocated source presses our bots' own keys | L by diff, M by work. 10,000 foreign lines to carry |
| Bot hands #690, #689 | A bot picks a block in creative; clicks land where aimed or say why | Built separately: #751 | merged |
| [Three bugs](bugs.md) #693, #575, #577 | Work goes on when the asker leaves; undo keeps what people changed; one player cannot remove another's bot | Built separately: #748 | M |
| [GM host](gm-host.md) #742 | One command on Linux and Windows; it asks for the key and a budget itself | npm package and `npx`. The package is merged (#750); the first run is in #752 | S |
| [Minecraft 26.4.1](mc-26.4.1.md) #739 | The mod on 26.4.1 | Fabric merged (#747). NeoForge is in #756, on NeoForge's beta | M |
| [World history](history.md) #744 | "Who emptied my chest?" answered; an admin has damage put back, with undo | An installed logger supplies the rows: Neo-Ledger (1.21.1), Ledger (Fabric), one shared Java API. `view` gets a kind, `build` undo gets a form | M + M. Neo-Ledger is 20 days old, by one author |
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

Merged already: #750 (host package), #747 (26.4.1 on Fabric), #751 (bot hands). Everything below also builds on 26.4.1.

| # | PR | Waits for | Shares files with |
|---|---|---|---|
| 1 | #748 three bugs | - | history 2: `audit/Undo`, `audit/Journal`; items: `Api` |
| 2 | #756 26.4.1 on NeoForge | - | build files, `versions/*` |
| 3 | #752 GM host, first run | - | nothing below |
| 4 | #749 GM-made items | - | history 1: `Api`, `mcp/Tools`, `MethodNodes`, `tools.json` |
| 5 | #757 bots 1: exact flight arrival (S) | - | bots 2: `bot/Steps` |
| 6 | #758 bots 2: engine and walking (L by diff) | 5; Artem's word 1 | `stonecutter.gradle` |
| 7 | Bots 3: walk to and follow a player (S) | 6 | `bot/Steps`, the new `bot/Walk` |
| 8 | History 1: reading (M) | 4 is better first | `versions/*` with 2 |
| 9 | History 2: rolling back (M) | 1 and 8 | - |

1-5 and 8 can go side by side; whoever merges second takes `main` first and runs all nodes again. All edit
`docs/releases/unreleased.md`, its Russian twin and the GameTest list `gametest/v26/GmTestRegistry`: keep both
sides there.

What the builders must not miss: bots, first build the one committed form of the engine on every node, then the rest;
history 2, the three cases where the critic's runs lost or doubled items or marks, and a chunk load found by reading
(rules 7-10 in history.md).

## Needs Artem's word

1. **Baritone's trimmed core in our repository and jar** (LGPL-3.0, credited). Recommended: yes.
2. **Neo-Ledger on Open Skies.** One author, 20 days old, no code review; earlier builds cost dying players their items or
   crashed servers. Recommended: yes, only the tested file (10511436), first on a copy of the world for a few days, with a
   backup before it goes live. The reading PR can merge without installing anything.
3. **Who reads other people's history.** Recommended: admins; everyone their own rows and their own claim, which shows also
   what others did there before it was claimed.
4. **Rolling back in this update.** Recommended: yes. Dropped and stolen copies stay in the world, so items can double, as
   with every logger tested; the answer lists what a player had taken.
5. **The owner's Claude subscription for the host.** Recommended: document the API key as the way, ask Anthropic before
   promoting the subscription.
6. **A suggested cap of 5 dollars an hour** in setup. Recommended: yes, 0 turns it off.
7. **`almighty-gm-host` on npm.** Optional, only a shorter command. Recommended: later. The first publish needs Artem.
8. **26.4.1 on a NeoForge beta** (#756): LuckPerms does not work there yet. Recommended: ship it marked as beta, as #756
   does; a stable NeoForge came 26 to 54 days after the first beta before (read).

## Only a live game can show

Following a person, a real client watching a bot, Artem's modpack, Create and Sophisticated Storage in the history, a
real Windows PC and macOS for the host. These belong to the check before the release.
