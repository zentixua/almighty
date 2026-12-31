package ua.zentix.almighty;

import ua.zentix.almighty.platform.Setting;

import java.util.List;

/**
 * Game master bridge settings: {@code config/almighty-common.toml} in the server directory (each Crafty server has its own).
 * The bridge token is a separate file alongside it ({@link ua.zentix.almighty.bridge.Token}).
 */
public final class GmConfig {
    /** Every setting in file order (the loader binds them to its config file). */
    public static final java.util.List<Setting<?>> ALL;

    public static final Setting<Boolean> BRIDGE_ENABLED;
    public static final Setting<String> BRIDGE_HOST;
    public static final Setting<Integer> BRIDGE_PORT;
    public static final Setting<java.util.List<? extends String>> BRIDGE_ALLOWED_ORIGINS;
    public static final Setting<String> BRIDGE_PUBLIC_URL;
    public static final Setting<String> BRIDGE_TLS_CERT;
    public static final Setting<String> BRIDGE_TLS_KEY;
    public static final Setting<Boolean> BRIDGE_PLAIN_OFF_LOOPBACK;
    public static final Setting<Boolean> BRIDGE_INTEGRATED;
    public static final Setting<Integer> BRIDGE_CALL_THREADS, BRIDGE_CALL_QUEUE, BRIDGE_WAIT_THREADS, BRIDGE_WAIT_QUEUE,
            BRIDGE_POLL_THREADS, BRIDGE_POLL_QUEUE;
    public static final Setting<Integer> JOBS_PER_SCOPE, JOBS_PER_AGENT;
    public static final Setting<String> MINDS_HOST_AGENT;
    public static final Setting<Integer> MINDS_OPEN_GUEST, MINDS_OPEN_MEMBER, MINDS_OPEN_BUILDER;
    public static final Setting<Integer> MINDS_QUIET_S;
    public static final Setting<Double> MINDS_PERSON_BUDGET_USD;
    public static final Setting<Integer> STREAMS_MAX_EVENTS, STREAMS_DAYS, KEPT_LINES;
    public static final Setting<Double> WORK_MS_PER_TICK;
    public static final Setting<Integer> BUILD_MAX_BLOCKS;
    public static final Setting<Integer> MAX_CHUNKS;
    /**
     * Bytes one loaded chunk is taken to cost: an upper estimate. A chunk of 24 sections holds per
     * section a block palette (at most 8 KiB packed), biomes and two 2 KiB light arrays, plus heightmaps, block entities
     * and entities: about 300 KiB for dense terrain, so 512 KiB leaves room.
     * Measured on 1.21.1 without other mods, 4 GB of heap and all 4096 chunks held (new terrain): 130 KiB a chunk after a full
     * collection, 5 ms a tick, at worst 51 ms as they were released.
     */
    static final long CHUNK_BYTES = 512L * 1024;
    /** The work.max_chunks ceiling: half the heap (a fixed 4000 was too low for a large heap),
     * never below 1500, which every heap a server runs on already holds. The default too: a lower one stops honest work
     * long before the server is in trouble (#989). */
    static final int CHUNK_CEILING = (int) Math.max(1500, Math.min(1_000_000, Runtime.getRuntime().maxMemory() / 2 / CHUNK_BYTES));
    public static final Setting<Integer> LAG_MS;
    public static final Setting<Integer> AUDIT_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_MB;
    public static final Setting<Integer> FEED_GM_MESSAGES;
    public static final Setting<String> FEED_DEFAULT_AGENT;
    public static final Setting<Integer> FEED_AWAY_SECONDS;
    public static final Setting<Boolean> SCRIPTS_ENABLED;
    public static final Setting<Integer> SCRIPTS_THREADS;
    /** The game master's name when policy.toml gives the default agent no {@code display_name}. */
    public static final String DEFAULT_NAME = "Almighty";
    public static final Setting<Boolean> RESTART_SUPERVISED;
    public static final Setting<Integer> RESTART_EXIT_CODE, RESTART_COUNTDOWN;
    public static final Setting<Boolean> PACKS_HOST;
    public static final Setting<String> PACKS_PUBLIC_URL;
    public static final Setting<Boolean> CLIENTS_ENABLED;
    public static final Setting<Boolean> CLIENTS_RECORD;
    public static final Setting<Integer> BOTS_MAX;
    public static final Setting<String> BOTS_MARKER;
    public static final Setting<Double> BOTS_MS_PER_TICK;
    public static final Setting<Integer> HOLD_SECONDS;
    public static final Setting<Integer> GLOBAL_WINDOW_SECONDS;
    public static final Setting<Integer> GLOBAL_SETTLE_MS;

    /** work.max_chunks as it holds: what the owner set, else the ceiling this heap gives; never below one chunk with its ring. */
    public static int maxChunks() {
        int set = MAX_CHUNKS.get();
        return set == 0 ? CHUNK_CEILING : Math.max(9, set);
    }

    static {
        Setting.Declarer b = new Setting.Declarer();
        b.section("bridge");
        BRIDGE_ENABLED = b.bool("enabled", true, "HTTP bridge on a dedicated server (the integrated server of single-player never starts it).");
        BRIDGE_HOST = b.string("host", "127.0.0.1", "Address the bridge listens on. The bridge grants operator rights: use loopback or a network that only",
                        "the host can reach (for example, the address of a Docker container whose port is not published).");
        BRIDGE_PORT = b.integer("port", 25650, 1, 65535, "Bridge port.");
        BRIDGE_ALLOWED_ORIGINS = b.strings("allowed_origins", "", o -> o instanceof String, "Browser origins allowed to call the bridge (for example \"https://example.org\"). Requests from a browser",
                        "page carry an Origin header and are refused unless it is listed here; agents and command-line clients send none.");
        BRIDGE_PUBLIC_URL = b.string("public_url", "", "The bridge's public address when a reverse proxy or tunnel puts it on the internet, for example",
                        "\"https://mc.example.org\" (cloud agents such as claude.ai need public HTTPS). Sign-in links and the address the",
                        "agent is given use it. Empty: the bridge's own address.");
        BRIDGE_TLS_CERT = b.string("tls_cert", "", "HTTPS: a PEM certificate chain file (for example a reverse proxy's or Let's Encrypt's fullchain.pem), relative",
                        "to the server directory. With tls_key set, the bridge speaks only HTTPS. Empty: plain HTTP (fine on loopback).");
        BRIDGE_TLS_KEY = b.string("tls_key", "", "HTTPS: the matching unencrypted PKCS#8 PEM private key (BEGIN PRIVATE KEY, for example privkey.pem).");
        BRIDGE_PLAIN_OFF_LOOPBACK = b.bool("allow_plain_http_off_loopback", false, "Without TLS the bridge starts only on loopback (127.0.0.1, ::1, localhost): elsewhere the token would",
                        "cross the network in plain text, so a host such as 0.0.0.0 is refused. true: start anyway, for a network only this",
                        "machine reaches (a container's private address whose port is not published). Never on a public address.");
        BRIDGE_INTEGRATED = b.bool("integrated", false, "Also start the bridge on the integrated server of single-player and LAN worlds (for mod developers and",
                        "filming). Loopback only: with another host the bridge does not start there.");
        // No ceiling on players from our side, only the owner's defaults; every queue stays bounded.
        BRIDGE_CALL_THREADS = b.integer("call_threads", 8, 1, 1024, "Threads for ordinary calls (answered at once or after one world call). Measured: 8 serve hundreds of",
                        "conversations at 275 calls a second.");
        BRIDGE_CALL_QUEUE = b.integer("call_queue", 64, 1, 65_536, "Ordinary calls that may wait for a thread; past it the bridge answers 503 busy at once.");
        BRIDGE_WAIT_THREADS = b.integer("wait_threads", 64, 1, 4096, "Threads for calls that wait for a job or a player's answer (build, map, job wait...):",
                        "one per call waiting at once.");
        BRIDGE_WAIT_QUEUE = b.integer("wait_queue", 64, 1, 65_536, "Waiting calls that may queue for a thread; past it, 503 busy.");
        BRIDGE_POLL_THREADS = b.integer("poll_threads", 128, 1, 8192, "Threads for parked polls (events and the GM host's host.poll with wait): one per standing poll.");
        BRIDGE_POLL_QUEUE = b.integer("poll_queue", 128, 1, 65_536, "Parked polls that may queue for a thread; past it, 503 busy. Keep it at least poll_threads: an",
                        "event answers every standing poll at once and each sends the next at once.");
        b.section("work");
        WORK_MS_PER_TICK = b.real("ms_per_tick", 3.0, 0.5, 20.0, "Time per server tick for builds, undos and image views, in ms: what they get",
                        "however busy the server is. In the time the server would sleep between ticks they work on, whatever this says.");
        BUILD_MAX_BLOCKS = b.integer("build_max_blocks", 2_000_000, 1, 16_000_000, "Maximum number of block positions in one build.");
        MAX_CHUNKS = b.integer("max_chunks", 0, 0, CHUNK_CEILING, "How many chunks the game master keeps loaded at once (builds and prepared areas, including",
                        "the ring of neighbouring chunks). 0: as many as fit half the server's heap at 512 KiB a chunk (never below 1500),",
                        "which is also the most it can be.");
        JOBS_PER_SCOPE = b.integer("jobs_per_scope", 32, 1, 65_536, "Jobs (builds, undos, image views) one scope of an agent (a mind, a helper of it) may have waiting or running; more are",
                        "answered 429 until some finish.");
        JOBS_PER_AGENT = b.integer("jobs_per_agent", 256, 1, 1_048_576, "Jobs all of one agent's scopes may have waiting or running together.");
        b.section("feed");
        LAG_MS = b.integer("lag_ms", 1000, 100, 60_000, "Emit a lag event when more than this many ms pass between two server ticks.");
        FEED_GM_MESSAGES = b.integer("gm_messages", 120, 1, 10_000, "How many messages one player may address to the game master per hour; more are answered by the server",
                        "(\"slow down\") and never reach the agent. The server's owners have no limit.");
        FEED_DEFAULT_AGENT = b.string("default_agent", "gm", "Agent that receives messages addressed to the game master while it has made a call in the last minute. Otherwise they go to the most recently active agent with an owner ceiling, if it called within the last minute; if none is, they wait for this agent. /gm @<agent> <text> picks another.");
        FEED_AWAY_SECONDS = b.integer("away_seconds", 30, 5, 3600, "If the agent has not read a message this many seconds after it arrived, the server tells the player",
                        "the game master is away (the message is kept).");
        // The minds the GM host runs (one Claude Code session each), <world>/almighty/minds.json.
        b.section("minds");
        MINDS_HOST_AGENT = b.string("host_agent", "gm", "The agent the GM host runs as (its token: config/almighty/token for gm). Only it gets the minds'",
                        "tokens (host.minds) and their lines (host.poll); people's lines routed to it go to their minds.");
        MINDS_QUIET_S = b.integer("quiet_s", 0, 0, 10, "A person's lines to a mind that follow each other within this many seconds reach it together, as one turn (0: each at once;",
                        "a line that arrives while a turn runs joins that turn anyway). Raise it when an input splits one thought into fast lines.");
        MINDS_PERSON_BUDGET_USD = b.real("person_budget_usd", 0.0, 0.0, 1_000_000.0, "What one person's companion mind may spend, with all it opens (USD); its lines wait past it",
                        "and the system stream says so. 0: no budget per person.");
        MINDS_OPEN_GUEST = b.integer("open_guest", 0, 0, 1000, "Live minds a guest may have open (opened by their own call or for them); admins and owners: no bound.");
        MINDS_OPEN_MEMBER = b.integer("open_member", 1, 0, 1000, "Live minds a member may have open.");
        MINDS_OPEN_BUILDER = b.integer("open_builder", 3, 0, 1000, "Live minds a builder may have open.");
        b.section("consistency");
        HOLD_SECONDS = b.integer("hold_seconds", 60, 0, 3600, "Block work for one request (a build, or a command's fill, setblock or clone) holds its box while it runs and",
                        "this many seconds after: other requests' block work there is refused as busy, naming the holder, so two requests",
                        "never silently overwrite each other. One mind never blocks itself; two do, also for one player. 0: off.");
        GLOBAL_WINDOW_SECONDS = b.integer("global_window_seconds", 60, 0, 3600, "When another request changes the same global setting (time, weather, a game rule, difficulty, the world",
                        "border) within this many seconds of a player's request, that player is told what holds now. 0: never told.");
        GLOBAL_SETTLE_MS = b.integer("global_settle_ms", 1000, 0, 5000, "A call that changes a global setting answers after this many ms, with the state then and any later change of",
                        "the same setting by another request, so the agent tells its player the true end state. Counted in server ticks (50 ms each).");
        // The streams' retention is the owner's; each maximum is the stability bound (kept events live in the heap).
        b.section("streams");
        STREAMS_MAX_EVENTS = b.integer("max_events", ua.zentix.almighty.stream.Streams.MAX_EVENTS, 1_000, 1_000_000,
                        "Events kept in the world's streams (<world>/almighty/streams/: what players said to the game master, chat, game",
                        "events, what each player was shown...). Past it the stream with the most events loses its oldest; readers are told how many went.");
        STREAMS_DAYS = b.integer("days", ua.zentix.almighty.stream.Streams.DAYS, 1, 365, "Days an event stays in the streams; older ones go.");
        KEPT_LINES = b.integer("kept_lines", 8, 2, 256, "Lines shown at a player's next join that reached them while they were offline (the game master's",
                        "lines to them, receipts, dropped requests); past it the oldest are left out and they are told how many.");
        b.section("audit");
        AUDIT_DAYS = b.integer("days", 30, 1, 3650, "Days of audit log kept in logs/almighty/audit-<date>.jsonl (every GM call with effects and every refusal).");
        b.section("journal");
        JOURNAL_MAX_DAYS = b.integer("max_days", 30, 1, 3650, "Days of changes kept undoable (<world>/almighty/changes: what every GM call, rule and bot wrote, with what was there",
                        "before). Older changes are dropped, and the server log says how many.");
        JOURNAL_MAX_MB = b.integer("max_mb", 256, 8, 65536, "Megabytes of changes kept undoable on disk. Beyond it the oldest changes are dropped first, and the server log says",
                        "how many; one change records at most half of it (the rest of a larger one is not undoable, and its undo says so).",
                        "4 million changed blocks take about 48 MB.");
        b.section("scripts");
        SCRIPTS_ENABLED = b.bool("enabled", true, "Game master scripts (Groovy): the script method and rules with a script. Turn off if a rule disrupts the",
                        "server: rules with a script saved with the world then do not load but stay in the file (rules without a script still load).");
        SCRIPTS_THREADS = b.integer("threads", 2, 1, 16, "How many game master scripts may compute when another wants to start (as CC:Tweaked's",
                        "computer_threads); it waits until one is done or waits itself. A script that sleeps, waits for a call or is paused",
                        "does not count. Each runs on its own thread, never the server's. A script stuck in a Java call after its stop",
                        "counts until the call returns.");
        b.section("restart");
        RESTART_SUPERVISED = b.bool("supervised", false, "Whether something starts this server again after it stops: a start script that loops, a systemd unit",
                        "with Restart=, a Docker restart policy or a panel. The server cannot see that from inside. true: an owner's",
                        "stop through the game master ends the process with exit_code, so the supervisor starts it again. false: it",
                        "stops as vanilla's stop does, and the game master is told the server stays down until someone starts it.");
        RESTART_EXIT_CODE = b.integer("exit_code", 75, 1, 255, "The exit code of a supervised stop (75: a temporary failure, restarted by systemd's",
                        "Restart=on-failure and by loops that stop only on 0).");
        RESTART_COUNTDOWN = b.integer("countdown_seconds", 10, 0, 300, "Seconds of countdown in chat before the server stops.");
        b.section("packs");
        PACKS_HOST = b.bool("host", true, "Serve the game master's resource packs on the game port of a dedicated server (HTTP on the same port as",
                        "Minecraft; players fetch them at the address they joined with). Off: only packs.public_url.");
        PACKS_PUBLIC_URL = b.string("public_url", "", "Where players download packs when they cannot reach this server's game port over HTTP (behind",
                        "Velocity or BungeeCord, a Minecraft-only tunnel, a CDN): a base URL serving <world>/almighty/packs/<sha1>.zip, for",
                        "example \"https://packs.example.org/\". Empty: the game port.");
        b.section("clients");
        CLIENTS_ENABLED = b.bool("enabled", true, "Programs the game master runs on the clients of players who have Almighty installed. Off: every one that",
                        "is kept running ends within a second (one run once, within 30) and none starts; they are kept, and run again once this is on.");
        CLIENTS_RECORD = b.bool("record", true, "Keep a record of how smoothly each player's game runs and what of the server's their game does not show, one line a",
                        "minute in the streams (seen/<player>): so that \"it lagged\" and \"I did not see it\" can be answered afterwards. Numbers from",
                        "clients with Almighty installed, whose players can turn it off for themselves.");
        b.section("bots");
        BOTS_MAX = b.integer("max", 8, 0, 10_000, "How many bots (players controlled by the game master) can be on the server at once. A bot costs the server",
                        "as much as a player: it keeps the chunks around it loaded.");
        BOTS_MARKER = b.string("marker", "[bot]", v -> v instanceof String m && (m.isBlank() || ua.zentix.almighty.bot.BotLabels.visible(m)), "Marker shown before a bot's name in the tab list and in chat. Empty means the default \"[bot]\": an unmarked bot",
                        "is the bots.disguise row in the rights table, shown to the players it concerns.");
        BOTS_MS_PER_TICK = b.real("ms_per_tick", 10.0, 1.0, 40.0, "Time per server tick for all bots together, in ms. Past it,",
                        "the bots take turns: some skip a tick, as players on a slow connection do, so all bots hold a tick at most that long plus one bot's tick.");
        b.section("");
        ALL = b.all();
    }

    private GmConfig() {}

    private static final java.util.regex.Pattern NAME_SHAPE = java.util.regex.Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _'-]{1,23}");

    /** The default agent's built-in words in chat and its typo-tolerant ones, when policy.toml names none. */
    public static final List<String> DEFAULT_NAMES = List.of("almighty", "алмайти"), DEFAULT_TYPO_NAMES = List.of("almighty");

    /**
     * The game master's display name in the server's own voice (questions, notices, the command source): the default
     * agent's {@code display_name} in {@code policy.toml}, else {@value #DEFAULT_NAME}. Never carries a format sign
     * ({@code %}, {@code §}), brackets, a colon or an arrow ({@link #validName}), so it cannot pose as the server's marker.
     */
    public static String name() {
        return displayName(FEED_DEFAULT_AGENT.get());
    }

    /** An agent's name in its own lines: its {@code display_name}, else {@value #DEFAULT_NAME}. */
    public static String displayName(String agent) {
        var rules = agent == null ? null : ua.zentix.almighty.policy.Nodes.policy().agents().get(agent);
        return rules != null && rules.displayName() != null ? rules.displayName() : DEFAULT_NAME;
    }

    /** Every display name the agents' lines may start with (what forged text below the owner may not write as a speaker). */
    public static java.util.Set<String> displayNames() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        out.add(name());
        out.add(DEFAULT_NAME);
        ua.zentix.almighty.policy.Nodes.policy().agents().values().forEach(r -> {
            if (r.displayName() != null) out.add(r.displayName());
        });
        return out;
    }

    /**
     * Who is called by which words in public chat: each agent with names in {@code policy.toml} by its names and
     * display name; the default agent, when its table names none, by {@link #DEFAULT_NAMES} and its display name. Value:
     * {words, typo words}, lowercase.
     */
    public static java.util.Map<String, List<List<String>>> addressBook() {
        java.util.Map<String, List<List<String>>> out = new java.util.LinkedHashMap<>();
        String fallback = FEED_DEFAULT_AGENT.get();
        var agents = ua.zentix.almighty.policy.Nodes.policy().agents();
        var own = agents.get(fallback);
        boolean named = own != null && !own.names().isEmpty();
        out.put(fallback, List.of(words(named ? own.names() : DEFAULT_NAMES, displayName(fallback)),
                lower(named ? own.typoNames() : DEFAULT_TYPO_NAMES)));
        agents.forEach((agent, r) -> {
            if (agent.equals(fallback) || r.names().isEmpty() && r.displayName() == null) return;
            out.put(agent, List.of(words(r.names(), r.displayName()), lower(r.typoNames())));
        });
        return out;
    }

    private static List<String> words(List<String> names, String display) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(lower(names));
        if (display != null) out.add(display.toLowerCase(java.util.Locale.ROOT));
        return List.copyOf(out);
    }

    private static List<String> lower(List<String> names) {
        return names.stream().map(n -> n.strip().toLowerCase(java.util.Locale.ROOT)).filter(n -> !n.isBlank()).toList();
    }

    public static boolean validName(String n) {
        return NAME_SHAPE.matcher(n).matches() && n.codePoints().filter(Character::isLetter).count() >= 2;
    }

    public static long workNanosPerTick() {
        return (long) (WORK_MS_PER_TICK.get() * 1_000_000L);
    }
}
