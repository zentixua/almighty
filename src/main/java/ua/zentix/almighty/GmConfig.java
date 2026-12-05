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
    public static final Setting<Integer> JOBS_PER_WORKER, JOBS_PER_AGENT;
    public static final Setting<Integer> MAX_OPEN_REQUESTS, REQUEST_IDLE_MINUTES;
    public static final Setting<Integer> STREAMS_MAX_EVENTS, STREAMS_DAYS, KEPT_LINES;
    public static final Setting<Integer> MEMORY_TRANSCRIPT, MEMORY_OBSERVATIONS, MEMORY_EXCHANGES, MEMORY_LOG, MEMORY_PROJECTS, MEMORY_AGREEMENTS;
    public static final Setting<Double> WORK_MS_PER_TICK;
    public static final Setting<Integer> BUILD_MAX_BLOCKS;
    public static final Setting<Integer> MAX_CHUNKS;
    public static final Setting<Integer> LAG_MS;
    public static final Setting<Integer> AUDIT_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_MB;
    public static final Setting<Integer> FEED_GM_MESSAGES;
    public static final Setting<String> FEED_DEFAULT_AGENT;
    public static final Setting<Integer> FEED_AWAY_SECONDS;
    public static final Setting<Boolean> SCRIPTS_ENABLED;
    public static final Setting<Integer> RULE_WAKES_PER_HOUR;
    /** The game master's name when policy.toml gives the default agent no {@code display_name} (E7.3). */
    public static final String DEFAULT_NAME = "Almighty";
    public static final Setting<Boolean> RESTART_SUPERVISED;
    public static final Setting<Integer> RESTART_EXIT_CODE, RESTART_COUNTDOWN;
    public static final Setting<Boolean> PACKS_HOST;
    public static final Setting<String> PACKS_PUBLIC_URL;
    public static final Setting<Integer> BOTS_MAX;
    public static final Setting<String> BOTS_MARKER;
    public static final Setting<Integer> HOLD_SECONDS;
    public static final Setting<Integer> GLOBAL_WINDOW_SECONDS;
    public static final Setting<Integer> GLOBAL_SETTLE_MS;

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
        // E8.5: no ceiling on players from our side, only the owner's defaults; every queue stays bounded.
        BRIDGE_CALL_THREADS = b.integer("call_threads", 8, 1, 1024, "Threads for ordinary calls (answered at once or after one world call). Measured: 8 serve hundreds of",
                        "workers at 275 calls a second.");
        BRIDGE_CALL_QUEUE = b.integer("call_queue", 64, 1, 65_536, "Ordinary calls that may wait for a thread; past it the bridge answers 503 busy at once.");
        BRIDGE_WAIT_THREADS = b.integer("wait_threads", 64, 1, 4096, "Threads for calls that wait for a job, a player's answer or a web page (build, map, job wait...):",
                        "one per worker waiting at once.");
        BRIDGE_WAIT_QUEUE = b.integer("wait_queue", 64, 1, 65_536, "Waiting calls that may queue for a thread; past it, 503 busy.");
        BRIDGE_POLL_THREADS = b.integer("poll_threads", 128, 1, 8192, "Threads for parked polls (events and requests.take with wait): one per standing poll.");
        BRIDGE_POLL_QUEUE = b.integer("poll_queue", 128, 1, 65_536, "Parked polls that may queue for a thread; past it, 503 busy. Keep it at least poll_threads: an",
                        "event answers every standing poll at once and each sends the next at once.");
        b.section("work");
        WORK_MS_PER_TICK = b.real("ms_per_tick", 3.0, 0.5, 20.0, "Time per server tick for builds, undos and image views, in ms.");
        BUILD_MAX_BLOCKS = b.integer("build_max_blocks", 2_000_000, 1, 16_000_000, "Maximum number of block positions in one build.");
        MAX_CHUNKS = b.integer("max_chunks", 1500, 9, 4000, "How many chunks the game master keeps loaded at once (builds and prepared areas, including",
                        "the ring of neighbouring chunks).");
        JOBS_PER_WORKER = b.integer("jobs_per_worker", 32, 1, 65_536, "Jobs (builds, undos, image views) one worker of an agent may have waiting or running; more are",
                        "answered 429 until some finish.");
        JOBS_PER_AGENT = b.integer("jobs_per_agent", 256, 1, 1_048_576, "Jobs all of one agent's workers may have waiting or running together.");
        b.section("feed");
        LAG_MS = b.integer("lag_ms", 1000, 100, 60_000, "Emit a lag event when more than this many ms pass between two server ticks.");
        FEED_GM_MESSAGES = b.integer("gm_messages", 120, 1, 10_000, "How many messages one player may address to the game master per hour; more are answered by the server",
                        "(\"slow down\") and never reach the agent. The server's owners have no limit.");
        FEED_DEFAULT_AGENT = b.string("default_agent", "gm", "Agent that receives messages addressed to the game master while it has made a call in the last minute. Otherwise they go to the most recently active agent with an owner ceiling, if it called within the last minute; if none is, they wait for this agent. /gm @<agent> <text> picks another.");
        FEED_AWAY_SECONDS = b.integer("away_seconds", 30, 5, 3600, "If the agent has not read a message this many seconds after it arrived, the server tells the player",
                        "the game master is away (the message is kept).");
        MAX_OPEN_REQUESTS = b.integer("max_open_requests", 512, 16, 8192, "Players' requests open at once (queued or being answered). Past it the oldest queued one is",
                        "dropped and its player told; with all of them being answered, the new message is. Each costs memory and a line",
                        "in <world>/almighty/requests.json.");
        REQUEST_IDLE_MINUTES = b.integer("request_idle_minutes", 60, 1, 10_080, "A queued request nobody took, with no new message for this many minutes, is dropped and its player told.",
                        "One whose every message was answered closes quietly instead.");
        // G38: what the memory keeps is the owner's; each maximum is the stability bound (the memory lives in the heap
        // and the log is read in one pass per request's context).
        b.section("memory");
        MEMORY_TRANSCRIPT = b.integer("transcript", 200, 20, 2000, "Lines kept per player of their talk with the game master (their messages and its replies),",
                        "<world>/almighty/memory/players/. The newest are kept.");
        MEMORY_OBSERVATIONS = b.integer("observations", 100, 10, 1000, "Dated observations kept per player (what the game master learned about them). The newest are kept.");
        MEMORY_EXCHANGES = b.integer("exchanges", 10, 1, 50, "Recent exchanges given verbatim to the game master with each request (more: better recall, more tokens).");
        MEMORY_LOG = b.integer("log", 2000, 100, 100_000, "What the game master did (for whom, where, the commands), kept for all players together. The oldest",
                        "go first, and the server log says so (at most hourly).");
        MEMORY_AGREEMENTS = b.integer("agreements_per_player", 30, 5, 1000, "Agreements kept per player (permissions, promises, rules about their things, made by them or the game master",
                        "for them). The newest are kept; the oldest go, the server log says so (at most hourly) and the writing call names them.");
        MEMORY_PROJECTS = b.integer("projects", 200, 10, 10_000, "Shared project notes (multi-day plans) kept on the server. The oldest go first, and the server log says",
                        "so (at most hourly).");
        b.section("consistency");
        HOLD_SECONDS = b.integer("hold_seconds", 60, 0, 3600, "Block work for one request (a build, or a command's fill, setblock or clone) holds its box while it runs and",
                        "this many seconds after: other requests' block work there is refused as busy, naming the holder, so two players'",
                        "requests never silently overwrite each other. The same player's requests never block each other. 0: off.");
        GLOBAL_WINDOW_SECONDS = b.integer("global_window_seconds", 60, 0, 3600, "When another request changes the same global setting (time, weather, a game rule, difficulty, the world",
                        "border) within this many seconds of a player's request, that player is told what holds now. 0: never told.");
        GLOBAL_SETTLE_MS = b.integer("global_settle_ms", 1000, 0, 5000, "A call that changes a global setting answers after this many ms, with the state then and any later change of",
                        "the same setting by another request, so the agent tells its player the true end state. Counted in server ticks (50 ms each).");
        // C3: the streams' retention is the owner's; each maximum is the stability bound (kept events live in the heap).
        b.section("streams");
        STREAMS_MAX_EVENTS = b.integer("max_events", ua.zentix.almighty.stream.Streams.MAX_EVENTS, 1_000, 1_000_000,
                        "Events kept in the world's streams (<world>/almighty/streams/: what players said to the game master, chat, game",
                        "events, what each player was shown...). Past it the oldest go; readers are told how many they missed.");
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
                        "4 million changed blocks take about 73 MB.");
        b.section("scripts");
        SCRIPTS_ENABLED = b.bool("enabled", true, "Game master scripts (Groovy): the script method and rules with a script. Turn off if a rule disrupts the",
                        "server: rules with a script saved with the world then do not load but stay in the file (rules without a script still load).");
        RULE_WAKES_PER_HOUR = b.integer("wakes_per_hour", 20, 0, 3600, "How many times one rule may wake the game master in an hour (a wake is a model turn, about $0.045 on a",
                        "new session); past it the rule turns off with reason wake_budget. A rule may ask for fewer (wakes_per_hour), never more; 0: rules cannot wake.");
        b.section("restart");
        RESTART_SUPERVISED = b.bool("supervised", false, "Whether something starts this server again after it stops: a start script that loops, a systemd unit",
                        "with Restart=, a Docker restart policy or a panel (E6.1). The server cannot see that from inside. true: an owner's",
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
        b.section("bots");
        BOTS_MAX = b.integer("max", 8, 0, 100, "How many bots (players controlled by the game master) can be on the server at once. A bot costs the server",
                        "as much as a player: it keeps the chunks around it loaded.");
        BOTS_MARKER = b.string("marker", "[bot]", v -> v instanceof String m && (m.isBlank() || ua.zentix.almighty.bot.Bots.visibleMarker(m)), "Marker shown before a bot's name in the tab list and in chat. Empty means the default \"[bot]\": an unmarked bot",
                        "is the bots.disguise row in the rights table, shown to the players it concerns (G60).");
        b.section("");
        ALL = b.all();
    }

    private GmConfig() {}

    private static final java.util.regex.Pattern NAME_SHAPE = java.util.regex.Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _'-]{1,23}");

    /** The default agent's built-in words in chat and its typo-tolerant ones, when policy.toml names none (E7.3). */
    public static final List<String> DEFAULT_NAMES = List.of("almighty", "алмайти"), DEFAULT_TYPO_NAMES = List.of("almighty");

    /**
     * The game master's display name in the server's own voice (questions, notices, the command source): the default
     * agent's {@code display_name} in {@code policy.toml} (E7.3), else {@value #DEFAULT_NAME}. Never carries a format sign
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
     * Who is called by which words in public chat (E7.3): each agent with names in {@code policy.toml} by its names and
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
