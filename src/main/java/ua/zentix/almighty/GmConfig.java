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
    public static final Setting<Double> WORK_MS_PER_TICK;
    public static final Setting<Integer> BUILD_MAX_BLOCKS;
    public static final Setting<Integer> MAX_CHUNKS;
    public static final Setting<Integer> LAG_MS;
    public static final Setting<Integer> AUDIT_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_DAYS;
    public static final Setting<Integer> JOURNAL_MAX_MB;
    public static final Setting<java.util.List<? extends String>> FEED_NAMES;
    public static final Setting<java.util.List<? extends String>> FEED_TYPO_NAMES;
    public static final Setting<Integer> FEED_GM_MESSAGES;
    public static final Setting<String> FEED_DEFAULT_AGENT;
    public static final Setting<Integer> FEED_AWAY_SECONDS;
    public static final Setting<Boolean> SCRIPTS_ENABLED;
    public static final Setting<Integer> RULE_WAKES_PER_HOUR;
    /** The game master's display name ({@link #name()}): {@code display_name}. Read it through {@link #name()}, which validates it. */
    public static final Setting<String> NAME;
    public static final String DEFAULT_NAME = "Almighty";
    /** The old {@code name} setting (before {@code display_name}): kept only as a word that still addresses the game master. */
    public static final Setting<String> LEGACY_NAME;
    public static final Setting<Boolean> PACKS_HOST;
    public static final Setting<String> PACKS_PUBLIC_URL;
    public static final Setting<Integer> BOTS_MAX;
    public static final Setting<String> BOTS_MARKER;
    public static final Setting<Boolean> BOTS_ALLOW_DISGUISE;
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
        FEED_NAMES = b.strings("names", List.of("almighty", "алмайти"), "almighty", o -> o instanceof String t && !t.isBlank(),
                        "Words that address the game master in public chat (any case; repeated letters are ignored). The game master's",
                        "display name (display_name below) always addresses it too.");
        FEED_TYPO_NAMES = b.strings("typo_names", List.of("almighty"), "almighty", o -> o instanceof String t && !t.isBlank(),
                        "Longer names also recognized with one typo (first letter exact). Use only names with no real word one letter away.");
        FEED_GM_MESSAGES = b.integer("gm_messages", 120, 1, 10_000, "How many messages one player may address to the game master per hour; more are answered by the server",
                        "(\"slow down\") and never reach the agent. The server's owners have no limit.");
        FEED_DEFAULT_AGENT = b.string("default_agent", "gm", "Agent that receives messages addressed to the game master while it has made a call in the last minute. Otherwise they go to the most recently active agent with an owner ceiling, if it called within the last minute; if none is, they wait for this agent. /gm @<agent> <text> picks another.");
        FEED_AWAY_SECONDS = b.integer("away_seconds", 30, 5, 3600, "If the agent has not read a message this many seconds after it arrived, the server tells the player",
                        "the game master is away (the message is kept).");
        MAX_OPEN_REQUESTS = b.integer("max_open_requests", 512, 16, 8192, "Players' requests open at once (queued or being answered). Past it the oldest queued one is",
                        "dropped and its player told; with all of them being answered, the new message is. Each costs memory and a line",
                        "in <world>/almighty/requests.json.");
        REQUEST_IDLE_MINUTES = b.integer("request_idle_minutes", 60, 1, 10_080, "A queued request nobody took, with no new message for this many minutes, is dropped and its player told.");
        b.section("consistency");
        HOLD_SECONDS = b.integer("hold_seconds", 60, 0, 3600, "Block work for one request (a build, or a command's fill, setblock or clone) holds its box while it runs and",
                        "this many seconds after: other requests' block work there is refused as busy, naming the holder, so two players'",
                        "requests never silently overwrite each other. The same player's requests never block each other. 0: off.");
        GLOBAL_WINDOW_SECONDS = b.integer("global_window_seconds", 60, 0, 3600, "When another request changes the same global setting (time, weather, a game rule, difficulty, the world",
                        "border) within this many seconds of a player's request, that player is told what holds now. 0: never told.");
        GLOBAL_SETTLE_MS = b.integer("global_settle_ms", 1000, 0, 5000, "A call that changes a global setting answers after this many ms, with the state then and any later change of",
                        "the same setting by another request, so the agent tells its player the true end state. Counted in server ticks (50 ms each).");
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
        b.section("packs");
        PACKS_HOST = b.bool("host", true, "Serve the game master's resource packs on the game port of a dedicated server (HTTP on the same port as",
                        "Minecraft; players fetch them at the address they joined with). Off: only packs.public_url.");
        PACKS_PUBLIC_URL = b.string("public_url", "", "Where players download packs when they cannot reach this server's game port over HTTP (behind",
                        "Velocity or BungeeCord, a Minecraft-only tunnel, a CDN): a base URL serving <world>/almighty/packs/<sha1>.zip, for",
                        "example \"https://packs.example.org/\". Empty: the game port.");
        b.section("bots");
        BOTS_MAX = b.integer("max", 8, 0, 100, "How many bots (players controlled by the game master) can be on the server at once. A bot costs the server",
                        "as much as a player: it keeps the chunks around it loaded.");
        BOTS_MARKER = b.string("marker", "[bot]", "Marker shown before a bot's name in the tab list and in chat. Empty: no marker.");
        BOTS_ALLOW_DISGUISE = b.bool("allow_disguise", false, "Allow a bot to look like a player of this server: without the marker, with the name or skin of a player the server",
                        "knows (online, whitelisted, operator, or joined before). The bot still has its own UUID: when the real player joins,",
                        "the bot gives the name up.");
        b.section("");
        NAME = b.string("display_name", DEFAULT_NAME, "The game master's name as players see it: its chat lines (\"Almighty: ...\"), the server's questions and",
                        "notices about it, and the source of its commands. 2 to 24 letters, digits, spaces, _ ' or -, starting with a letter",
                        "or digit; anything else falls back to \"" + DEFAULT_NAME + "\". Players can address it by this name in chat.");
        LEGACY_NAME = b.string("name", "", "The game master's old name (before display_name, \"Claude\" by default then): players who learned it can",
                        "still address it in chat by it. It is not shown anywhere. Empty: none.");
        ALL = b.all();
    }

    private GmConfig() {}

    private static final java.util.regex.Pattern NAME_SHAPE = java.util.regex.Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _'-]{1,23}");

    /**
     * The game master's display name, validated: a name players can read and the server's own lines can quote
     * ({@link #validName}); otherwise {@value #DEFAULT_NAME}. Never carries a format sign ({@code %}, {@code §}),
     * brackets, a colon or an arrow, so it cannot pose as the server's marker or break a translated line.
     */
    public static String name() {
        String n = NAME.get();
        return n != null && validName(n.strip()) ? n.strip() : DEFAULT_NAME;
    }

    public static boolean validName(String n) {
        return NAME_SHAPE.matcher(n).matches() && n.codePoints().filter(Character::isLetter).count() >= 2;
    }

    /**
     * The words that address the game master in chat: {@code feed.names} and the display name (lead's decision of
     * 29.11: the name players see is a name they can call; an existing config's own words, such as "claude", stay).
     */
    public static List<String> addressNames() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String n : FEED_NAMES.get()) if (n != null && !n.isBlank()) out.add(n.strip().toLowerCase(java.util.Locale.ROOT));
        out.add(name().toLowerCase(java.util.Locale.ROOT));
        // An existing install's old name ("Claude") keeps working: players address the game master by what they learned.
        String old = LEGACY_NAME.get();
        if (old != null && !old.isBlank()) out.add(old.strip().toLowerCase(java.util.Locale.ROOT));
        return List.copyOf(out);
    }

    public static long workNanosPerTick() {
        return (long) (WORK_MS_PER_TICK.get() * 1_000_000L);
    }
}
