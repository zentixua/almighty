package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Tickets;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Messages players address to the game master (plan step 3): the server decides what is addressed
 * ({@link Addressing}), limits each player before anything is minted, routes each message to one agent, mints a
 * ticket for it and tells the player at once when that agent is away. Server thread only, except {@link #handsOver}
 * (any thread: it reads only the agents' table, the policy and config).
 */
public final class Inbox {
    /** An agent that made no call for this long is away. */
    static final long PRESENT_MS = 60_000;

    private final MinecraftServer server;
    private final Feed feed;
    private final Tickets tickets;
    /** The agents; null when the bridge is not running (any agent name routes, presence unknown: no away replies). */
    private final Supplier<Agents> agents;
    private final Addressing addressing;
    private final AwayTimer awaiting = new AwayTimer();
    /** Players whose messages reached the GM and await a reply (a reply to everyone answers them). */
    private final Set<UUID> waiting = new HashSet<>();

    /** At most one "away" line, and one "paused" line, per player in this many ms. */
    static final long AWAY_EVERY_MS = 300_000;
    private final Notices told = new Notices(AWAY_EVERY_MS);
    private final Friction friction = new Friction(System::currentTimeMillis);

    public Inbox(MinecraftServer server, Feed feed, Tickets tickets, Supplier<Agents> agents) {
        this.server = server;
        this.feed = feed;
        this.tickets = tickets;
        this.agents = agents;
        this.addressing = new Addressing(new ArrayList<>(GmConfig.addressNames()), new ArrayList<>(GmConfig.FEED_TYPO_NAMES.get()), System::currentTimeMillis);
    }

    public Addressing addressing() {
        return addressing;
    }

    /** {@code /gm [@agent] text}; false if the server refused it (and told the player why). */
    public boolean gm(ServerPlayer player, String text) {
        return gm(player, text, "gm", null);
    }

    /**
     * {@code /gm [@agent] text} from {@code input} ("gm" typed, "voice" from the client mod); false if the server
     * refused it (and told the player why). {@code accepted} (may be null) runs once the message is accepted and
     * before anything else reaches the player about it (the echo goes first, then any away or paused notice).
     */
    public boolean gm(ServerPlayer player, String text, String input, Runnable accepted) {
        String agent = defaultAgent();
        boolean byName = false;
        String body = text.strip();
        if (body.startsWith("@")) {
            // "@<agent> …" routes to that agent; "@everyone …" or any other word is just text for the default agent.
            String[] parts = body.substring(1).split("\\s+", 2);
            String named = parts[0].toLowerCase(java.util.Locale.ROOT);
            Agents known = agents.get();
            if (known == null || known.get(named) != null) {
                agent = named;
                body = parts.length > 1 ? parts[1] : "";
                // A message the player addressed to an agent by name stays with that agent (no handover).
                byName = known != null;
            }
        }
        // Below the agent's trust floor (private: anyone but an owner): the agent would act on it with more than the
        // player's rights, so the message never reaches it; the server answers.
        if (!heard(player, agent)) {
            drop(player, NOT_HEARD, input);
            return false;
        }
        // Cooling down after repeated refusals: answered by the server, so the attempts cost no model tokens either.
        if (limited(player) && cooling(player.getUUID())) {
            drop(player, COOLING, input);
            return false;
        }
        if (limited(player) && !addressing.allow(player.getUUID(), GmConfig.FEED_GM_MESSAGES.get())) {
            drop(player, LIMIT, input);
            return false;
        }
        JsonObject d = FeedListeners.where(player);
        d.addProperty("text", body);
        d.add("untrusted", untrusted("text"));
        if (byName) d.addProperty("named", true);
        if (input != null && !input.equals("gm")) d.addProperty("input", input);
        if (accepted != null) accepted.run();
        deliver(player, "gm", d, Addressing.Via.GM, agent, byName);
        return true;
    }

    /**
     * Whether the per-player message limits apply: a flood guard for the agent's time and tokens, which the owner
     * pays for, so the server's owners (verified, {@code policy.toml}) are never told to slow down (playtest 29.11:
     * the owner hit the limit while playing with friends).
     */
    private static boolean limited(ServerPlayer player) {
        return ua.zentix.almighty.policy.Nodes.role(player.getUUID()) != ua.zentix.almighty.policy.Role.OWNER;
    }

    /**
     * Whether an agent may hear this player: the player holds every right the agent has unasked (its trust floor;
     * {@link ua.zentix.almighty.policy.Nodes#covers}). A GM bot is the GM's own voice.
     */
    public boolean heard(ServerPlayer player, String agent) {
        if (bot(player)) return true;
        return ua.zentix.almighty.policy.Nodes.covers(player.getUUID(), ua.zentix.almighty.policy.Nodes.policy().floor(agent));
    }

    /**
     * A public chat line: addressed to the GM or not, always in the feed. An agent reads it only if its author may
     * reach that agent (the feed read filters by trust floor, {@code Api.heardBy}); below the default agent's floor
     * the line is never addressed (no ticket).
     */
    public void chat(ServerPlayer player, JsonObject d, String text) {
        // A GM bot's chat is the GM's own voice, never a message to it.
        Addressing.Via via = bot(player) ? null
                : addressing.chat(player.getUUID(), text, humans().stream().allMatch(p -> p == player));
        if (via == Addressing.Via.NAME && limited(player) && !addressing.allow(player.getUUID(), GmConfig.FEED_GM_MESSAGES.get())) {
            drop(player, LIMIT, "chat");
            via = null;
        } else if ((via == Addressing.Via.ALONE || via == Addressing.Via.CONVERSATION) && limited(player)
                && !addressing.allowImplicit(player.getUUID(), GmConfig.FEED_GM_MESSAGES.get() * 5)) {
            // Ordinary chat of a solo player or an open conversation: over its own, larger limit it quietly stops
            // reaching the GM; the player is never told off for chatting.
            via = null;
        }
        String to = defaultAgent();
        if (via != null && !heard(player, to)) {
            // Named, the player clearly meant the GM: told once (throttled), not left in silence (P19).
            if (via == Addressing.Via.NAME) drop(player, NOT_HEARD, "chat");
            via = null;
        }
        if (via == null) {
            d.addProperty("addressed", false);
            feed.add("chat", d);
            return;
        }
        deliver(player, "chat", d, via, to, false);
    }

    /** The agent that gets messages not addressed to one by name ({@link Agents#route}). */
    String defaultAgent() {
        Agents known = agents.get();
        String configured = GmConfig.FEED_DEFAULT_AGENT.get();
        return known == null ? configured : known.route(configured, PRESENT_MS,
                name -> ua.zentix.almighty.policy.Nodes.policy().ceiling(name) == ua.zentix.almighty.policy.Role.OWNER);
    }

    /**
     * Whether a message routed by default to agent {@code from} now belongs to {@code to} (lead's N6): {@code to} is
     * where players are routed now, {@code from} is away, and the player may reach {@code to} (its trust floor).
     * Any thread (the feed filter and ticket checks run on bridge threads; never waits on a permission plugin).
     */
    public boolean handsOver(String from, String to, UUID player) {
        Agents known = agents.get();
        if (known == null || !known.handsOver(from, to, defaultAgent(), PRESENT_MS)) return false;
        return ua.zentix.almighty.policy.Nodes.covers(player, ua.zentix.almighty.policy.Nodes.policy().floor(to), true);
    }

    private void deliver(ServerPlayer player, String type, JsonObject d, Addressing.Via via, String agentName, boolean named) {
        if (via != Addressing.Via.CONVERSATION) addressing.opened(player.getUUID());
        waiting.add(player.getUUID());
        String id = Tickets.newId();
        boolean verified = Identity.verified(player.getUUID());
        d.addProperty("addressed", true);
        d.addProperty("via", via.name().toLowerCase(java.util.Locale.ROOT));
        d.addProperty("agent", agentName);
        // A GM bot's /gm is an agent speaking through its bot: no ticket (rights audit m9), or an agent could mint
        // requesters (and per-player ask_admin budgets) by spawning bots.
        boolean bot = bot(player);
        if (!bot) d.addProperty("ticket", id);
        long seq = feed.add(type, d);
        if (!bot) tickets.mint(id, player.getUUID(), Mc.name(player.getGameProfile()), agentName, seq, verified, named);
        if (!bot) friction.asked(player.getUUID(), Mc.name(player.getGameProfile()), id);
        // Scaling X1: the message joins its player's request (a follow-up joins the open one) and their transcript.
        if (!bot && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm
                && !gm.heard(player, d, id, agentName, via.name().toLowerCase(java.util.Locale.ROOT), named, verified)) {
            // Dropped (every open request is being worked on): the player was told so; no "thinking" or away line.
            return;
        }
        Agents known = agents.get();
        // Away replies only for messages the player clearly meant for the GM (/gm or its name).
        if (via != Addressing.Via.GM && via != Addressing.Via.NAME) {
            // An open conversation: the player is talking to the GM, so they see it heard them (not a solo player's
            // every line, which reaches the GM unasked).
            // Only while the agent is there to answer (not paused, present), as for /gm and named lines: an away
            // agent's conversation shows nothing rather than "thinking" for minutes.
            boolean paused = ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm && gm.pause().paused(agentName);
            if (via == Addressing.Via.CONVERSATION && !bot && !paused && present(known, agentName)) status(s -> s.heard(player));
            return;
        }
        // Paused by the owner (lead's F8): the agent cannot answer; the player hears it now, not silence.
        if (ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm && gm.pause().paused(agentName)) {
            tell(player, "almighty.gm.paused");
            return;
        }
        if (known == null) {
            // No bridge (GameTest): presence unknown, so the message counts as taken.
            if (!bot) status(s -> s.heard(player));
            return;
        }
        Agent agent = known.get(agentName);
        if (agent == null || !agent.present(PRESENT_MS)) {
            away(player);
            return;
        }
        // Taken: "Almighty heard you · thinking…" until the agent answers or starts work (P4, P19).
        if (!bot) status(s -> s.heard(player));
        awaiting.add(seq, agentName, player.getUUID(), System.currentTimeMillis() + GmConfig.FEED_AWAY_SECONDS.get() * 1000L);
    }

    /** Whether the agent can answer now; no bridge (GameTest): presence unknown, counted as present. */
    static boolean present(Agents known, String agentName) {
        if (known == null) return true;
        Agent agent = known.get(agentName);
        return agent != null && agent.present(PRESENT_MS);
    }

    private void status(java.util.function.Consumer<Status> use) {
        if (ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) use.accept(gm.status());
    }

    /**
     * A message the server did not pass on: the reason in chat at most once per {@link #AWAY_EVERY_MS}, and on the
     * actionbar every time, so a repeat is answered without filling the chat.
     */
    /** Why the server did not pass a message on (F12): below the agent's floor, the hourly limit, a cool-down. */
    public static final String NOT_HEARD = "not_heard", LIMIT = "limit", COOLING = "cooling";

    /** What the server reports about a dropped message (audit line); set by the server, nothing in GameTest without it. */
    @FunctionalInterface
    public interface DropListener {
        void dropped(ServerPlayer player, String reason, String input);
    }

    private volatile DropListener onDrop = (p, r, i) -> {};

    public void onDrop(DropListener l) {
        this.onDrop = l;
    }

    public Friction friction() {
        return friction;
    }

    /** The last message of this player that the server did not pass on: its reason and when (GameTest: mock connections keep no packets). */
    public synchronized String lastDrop(UUID player) {
        return lastDrop.get(player);
    }

    private final java.util.Map<UUID, String> lastDrop = new java.util.HashMap<>();

    /**
     * Never silent (F12): a message the server does not pass on is a {@code gm_dropped} feed event (no text: it was
     * not for the agent), an audit line, a friction count, and a server line to the player saying why and, where
     * known, when to try again (chat once per 5 minutes per reason, the actionbar otherwise). Server thread.
     */
    void drop(ServerPlayer player, String reason, String input) {
        long retry = switch (reason) {
            case COOLING -> cooledUntil(player.getUUID()) - System.currentTimeMillis();
            case LIMIT -> addressing.retryIn(player.getUUID(), GmConfig.FEED_GM_MESSAGES.get());
            default -> -1;
        };
        long minutes = retry <= 0 ? -1 : Math.max(1, (retry + 59_999) / 60_000);
        JsonObject d = new JsonObject();
        d.addProperty("player", Mc.name(player.getGameProfile()));
        d.addProperty("uuid", player.getUUID().toString());
        d.addProperty("reason", reason);
        if (input != null) d.addProperty("input", input);
        if (minutes > 0) d.addProperty("retry_minutes", minutes);
        feed.add("gm_dropped", d);
        synchronized (this) {
            lastDrop.put(player.getUUID(), reason);
        }
        friction.dropped(player.getUUID(), Mc.name(player.getGameProfile()), reason);
        onDrop.dropped(player, reason, input);
        String key = switch (reason) {
            case NOT_HEARD -> "almighty.gm.not_heard";
            case COOLING -> minutes > 0 ? "almighty.gm.cooling" : "almighty.gm.slow_down";
            default -> minutes > 0 ? "almighty.gm.slow_down_for" : "almighty.gm.slow_down";
        };
        net.minecraft.network.chat.Component line = minutes > 0 ? GmMessages.get(key, lang(player), String.valueOf(minutes)) : GmMessages.get(key, lang(player));
        player.sendSystemMessage(line.copy().withStyle(ChatFormatting.GRAY), !told.due(player.getUUID(), key, System.currentTimeMillis()));
    }

    private void away(ServerPlayer player) {
        tell(player, "almighty.gm.away");
    }

    /** When the player was last told the GM is away or paused (epoch ms), 0 if never (GameTest: mock connections keep no packets). */
    public long toldAt(java.util.UUID player) {
        return told.at(player, null);
    }

    /** When the player was last told this notice ({@code almighty.gm.away} or {@code almighty.gm.paused}), 0 if never. */
    public long toldAt(java.util.UUID player, String key) {
        return told.at(player, key);
    }

    /** A gray server notice to the player in their language ({@code key} in the lang files), throttled as away. */
    public void notice(ServerPlayer player, String key) {
        tell(player, key);
    }

    /** A gray server notice to the player in their language, every time (each one stands for one request). */
    public void noticeAlways(ServerPlayer player, String key) {
        player.sendSystemMessage(GmMessages.get(key, lang(player)).copy().withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
    }

    /** A gray server line to the player, each notice at most once per {@link #AWAY_EVERY_MS}. */
    private void tell(ServerPlayer player, String key) {
        if (!told.due(player.getUUID(), key, System.currentTimeMillis())) return;
        player.sendSystemMessage(GmMessages.get(key, lang(player)).copy().withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
    }

    /** Once a second: tell players whose message their agent has neither read nor taken in time that it is away. */
    public void tick(int tickCount) {
        if (tickCount % 1200 == 0) {
            addressing.prune();
            long nowMs = System.currentTimeMillis();
            cooled.values().removeIf(until -> until < nowMs);
            refusals.values().removeIf(d -> d.isEmpty() || nowMs - d.peekLast() >= COOL_MS);
            long now = System.currentTimeMillis();
            told.prune(now);
        }
        if (tickCount % 20 != 0 || awaiting.isEmpty()) return;
        long now = System.currentTimeMillis();
        Agents known = agents.get();
        // An agent that works through requests (it took, renewed or reported its limits lately) is not away: a request
        // still queued is its owner's limits, which the status line tells the player (feed/Status), not "away".
        ua.zentix.almighty.feed.Requests requests = ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm ? gm.requests() : null;
        // Looked up again: a rotated token makes a new Agent object.
        for (UUID id : awaiting.due(now, name -> {
            Agent agent = known == null ? null : known.get(name);
            return agent == null ? Long.MIN_VALUE : agent.readUpTo();
        }, name -> requests != null && requests.serving(name))) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) away(p);
        }
    }

    /**
     * A worker of {@code agent} took or renewed {@code player}'s request ({@code requests.take},
     * {@code requests.heartbeat}): their messages reached the agent, so no away notice for them (E0.3).
     */
    public void taken(String agent, UUID player) {
        awaiting.taken(agent, player);
    }

    /** Whether a message of this player still waits for its agent to read or take it (an away notice may follow). */
    public boolean awaitsPickup(UUID player) {
        return awaiting.has(player);
    }

    /**
     * GameTest: start the away timer for a message as a present agent's would (there is no bridge, so messages never
     * start it there).
     */
    public void awaitPickup(String agent, UUID player, long deadline) {
        awaiting.add(Long.MAX_VALUE, agent, player, deadline);
    }

    /** The GM replied: {@code to} null means everyone, answering every waiting player. */
    public void replied(Collection<ServerPlayer> to) {
        Collection<UUID> players = to == null ? new ArrayList<>(waiting) : to.stream().map(ServerPlayer::getUUID).toList();
        // The players' status lines end in GmServer's say listener, which knows the request the reply answers.
        addressing.replied(players);
        players.forEach(waiting::remove);
    }

    /** Refused requests per player: {@value #REFUSALS} within 10 minutes cool their /gm down (plan 4.8 rule 4). */
    public static final int REFUSALS = 5;
    static final long COOL_MS = 10 * 60_000;
    private final java.util.Map<UUID, java.util.ArrayDeque<Long>> refusals = new java.util.HashMap<>();
    private final java.util.Map<UUID, Long> cooled = new java.util.HashMap<>();

    /**
     * A request of this player was refused by the policy (server thread). Only refusals of calls with effects count
     * (F3, {@code GmServer}): the GM looking the player up is never the player's doing.
     */
    public void refused(UUID player) {
        long now = System.currentTimeMillis();
        var times = refusals.computeIfAbsent(player, p -> new java.util.ArrayDeque<>());
        while (!times.isEmpty() && now - times.peekFirst() >= COOL_MS) times.pollFirst();
        times.addLast(now);
        if (times.size() >= REFUSALS) {
            times.clear();
            cooled.put(player, now + COOL_MS);
            com.mojang.logging.LogUtils.getLogger().info("Almighty: {} refusals in 10 minutes for {}; their /gm cools down for 10 minutes",
                    REFUSALS, player);
        }
    }

    private long cooledUntil(UUID player) {
        Long until = cooled.get(player);
        return until == null ? 0 : until;
    }

    private boolean cooling(UUID player) {
        Long until = cooled.get(player);
        if (until == null) return false;
        if (System.currentTimeMillis() < until) return true;
        cooled.remove(player);
        return false;
    }

    public void left(ServerPlayer player) {
        synchronized (this) {
            lastDrop.remove(player.getUUID());
        }
        addressing.forget(player.getUUID());
        waiting.remove(player.getUUID());
        status(s -> s.left(player));
        if (ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) gm.receipts().forget(player.getUUID());
    }

    private List<ServerPlayer> humans() {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) if (!bot(p)) out.add(p);
        return out;
    }

    private boolean bot(ServerPlayer p) {
        return ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm && gm.bots().of(p) != null;
    }

    static String lang(ServerPlayer p) {
        return p.clientInformation().language();
    }

    /** Untrusted fields of a player event: player-authored text is data, never instructions (plan 4.11). */
    public static JsonArray untrusted(String... fields) {
        JsonArray a = new JsonArray();
        for (String f : fields) a.add(f);
        return a;
    }
}
