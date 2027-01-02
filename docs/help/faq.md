# FAQ

English · [Русский](../ru/help/faq.md)

Short answers to questions people ask before installing Almighty, each with a link to the page that explains more.

## Do players need to install anything?

No. Almighty adds no blocks, items or entities, so vanilla clients join as usual. Its one packet channel
(`almighty:ui`) serves only the optional client part, for [voice](../players/voice.md) and [client
programs](../features/client-programs.md), which players may install or not.

## Which Minecraft versions and loaders?

1.21.1 on NeoForge; 26.1.2, 26.3 and 26.4.1 on NeoForge and on Fabric. NeoForge for 26.4.1 is itself a beta. See
[Requirements](../install/README.md#requirements). Forge, Quilt, Paper and Spigot are not supported.

## Does it work in single-player or on LAN?

Yes. Run the command once, add the mod in your launcher, and the game master starts with every world you open
([Single player](../install/single-player.md)).

## Which AI does it use?

Claude, through Claude Code, which the command installs. You can also connect an agent app of your own that speaks MCP,
such as Codex or one with a model on your own computer ([Connect your agent](../connect/README.md)).

## Do I need an API key?

No, a Claude subscription works as well: you sign in once in the browser. For a server open to anyone take a key
([Who pays](../admin/costs.md#choose-how-to-pay-for-the-model)).

## Does it cost anything?

Almighty is free and open source. You pay Anthropic for the model, by your plan or by use, and a new install with a key
stops at 5 US dollars an hour ([Control what it costs](../admin/costs.md)).

## Does it update itself?

The GM host does: it follows the version of the mod. The mod is updated by you, your launcher or your modpack
([Update Almighty](../install/updating.md)).

## Can I use it in a modpack?

Yes, under the GPL-3.0 license. It needs no other mod, and players need it only for the optional client
part ([Ship Almighty in a modpack](../install/modpacks.md)).

## Can several agents work at once?

Yes. Each app you approve is its own agent with its own rights, audit trail and token. Players' lines go to the
agent in `feed.default_agent` (`gm`, the GM host) while it runs, otherwise to your own app (approved with `owner`).
With the host, many minds work at once: a companion for each player and one for each game
([Game master mode](../features/game-master.md)).

## Can players tell the game master to do anything?

No. A player's request runs with that player's rights, never above the agent's ceiling. What is beyond their rights
is refused, put to an owner online (on profiles that ask the owner), or put to an admin for the kinds you list in
`ask_admin` ([How permissions work](../admin/permissions.md)); what must wait for the player's own yes is yours to list
in `confirm_first`.

## Is it safe on a public server?

A fresh install starts as a friends' server; set `preset = "public"` and read
[Safety and security](../admin/safety.md) first. A connected agent with owner rights is as powerful as shell access
to the server machine, so approve only apps you run yourself.

## What if it breaks something?

Every block its builds and block commands write is journaled: the player who asked gets
an `[Undo]` button, and you can undo any change with `/almighty undo <change>`. `/almighty pause` at once stops every
agent's builds, bots, rules with scripts and rules made below the owner
([Safety](../admin/audit-and-undo.md)).

## Does it slow the server down?

Game master work gets a fixed slice of each tick (3 ms by default), whether or not the server lags. A bot
costs as much as a player; `bots.max` limits them (8 by default).

## Are bots real players?

They are server players without a client: they stand in the player list and act only through the packets a client
sends. They are marked `[bot]`, never take a player's UUID and [take no player slot](../features/bots.md#limits).

## Can a cloud chat (claude.ai, ChatGPT in the browser) connect?

Yes, with a public HTTPS address in front of the bridge ([cloud apps](../connect/cloud.md)). A local app is simpler and
keeps the bridge private.
