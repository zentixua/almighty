package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.Usage;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Human confirmation, done by the server. Two kinds:
 * <ul>
 * <li><b>Requester</b>: a player's request of a kind the owner listed in {@code confirm_first} waits until that
 * same player confirms the exact call (nothing else asks the requester; a map reset asks an owner);</li>
 * <li><b>Admin</b>: a request above the player's rights, of a kind the owner listed in {@code ask_admin}, waits for
 * an admin who holds the right. Rate-limited per player (1 per 10 minutes) and overall (20 per hour), merged with an
 * identical waiting request, and announced in one quiet digest line, never one ping per request.</li>
 * </ul>
 * The prompt is rendered by the server from the parsed call; the nonce in it is never shown to the agent, which only
 * gets an id to poll ({@code pending}). Thread-safe (bridge threads create, the server thread confirms).
 */
public final class Confirmations {
    public static final long REQUESTER_TTL_MS = 120_000;
    public static final long ADMIN_TTL_MS = 30 * 60_000;
    /** The window of wrong nonce guesses that lock a player's lookups (a guard, not a product default). */
    static final long GUESS_WINDOW_MS = 10 * 60_000;
    static final int WRONG_GUESSES = 5;
    static final int MAX = 1000;
    /** Characters all waiting calls may have together, for a long one to join them: four of the largest requests. */
    static final int MAX_HELD = 64 << 20;

    public enum Kind { REQUESTER, ADMIN }

    /** {@code ASKED_AGAIN}: allowed, and the run met another check that asks a person (its own question, {@code result}). */
    public enum State { WAITING, ALLOWED, DENIED, EXPIRED, WITHDRAWN, DONE, FAILED, ASKED_AGAIN }

    static final int PER_REQUESTER = 3;

    /** A 429 {@code ask_limit} of a stability cap (memory, a player's attention): no owner default raises it. */
    private static RpcException cap(String message) {
        return new RpcException(429, "ask_limit", message).detail("hard", new JsonPrimitive(true));
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    public static final class Pending {
        public final String id;
        /** Set as it is listed, under the lock. */
        volatile String nonce;
        public final Kind kind;
        /** What the question says of undoing it ({@link #undo}; the decision path may know more, from the effects). */
        public volatile Undo undo;
        public final Caller caller;
        public final String method;
        /** The parameters as JSON text, until it ends: a large plan's parsed tree would take twenty times that. */
        private volatile String params;
        /**
         * The exact call as shown to the person who decides (on hover, in the dialog, Bedrock inline): all of it, or the
         * first page of a longer one ({@link #page}).
         */
        public final String text;
        /** All of the exact call, until it ends; how many characters and pages it has. */
        private volatile String whole;
        public final int length, pages;
        /** The agent's own words for it ({@link Summary}, cleaned), or null: always shown beside {@link #facts}. */
        public final String summary;
        /** What runs, in plain words, made by the server from the call itself ({@link Facts}). */
        public final List<Facts.Fact> facts;
        /** Requester kind: the only player who may decide. */
        public final UUID confirmer;
        /** Admin kind: the right the deciding admin must hold. */
        public final Node node;
        public final UUID requester;
        public final String requesterName;
        /** Digest of the parameters as decided on (without the ticket), for merging identical admin requests. */
        final String same;
        /**
         * An owner's ask for a right beyond the requester's ({@code above_rights = "ask_owner_now"}): the role the
         * owner may give that right to ([Tonight], [Always]); null when no grant is offered (above a builder's rights).
         */
        public volatile Role grantRole;
        /** Set by the gate when this ask went to the owner (not an {@code ask_admin} kind). */
        public volatile boolean ownerAsk;
        /** What [Deny] quiets for the evening (a node id, or {@code effect:<kinds>}). */
        public volatile String quietKey;
        /** The right asked for, in plain words (a node's description, or the effect kinds'). */
        public volatile String what;
        /** The lowest role that holds the right asked for; a deciding admin must be at least that. */
        public volatile Role needed;
        /** Effect kinds [Members, tonight/always] give, or null: the node is given. */
        public volatile List<String> grantKinds;
        /** Admin kind: who allowed it; the call then runs with their rights, as the requester (one call). */
        public volatile UUID decider;
        public volatile String deciderName;
        /** When its call was made (epoch ms): of a second question to an allowed call, when the first was asked. */
        final long asked = madeAt();
        volatile long expires;
        volatile State state = State.WAITING;
        volatile JsonElement result;
        volatile String decidedBy;
        volatile int count = 1;
        /** Who asked for it, and who else asked the same since ({@link #count}): then it is not one asker's to take back. */
        final Set<UUID> askers, joined = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final CompletableFuture<JsonObject> done = new CompletableFuture<>();

        Pending(Kind kind, Caller caller, String method, JsonObject params, String whole, UUID confirmer, Node node,
                UUID requester, String requesterName, List<Effect> effects, boolean told) {
            this.id = hex(6);
            this.kind = kind;
            this.undo = effects != null && method.equals("build") && !"journal".equals(effects.get(0).undoable()) ? Undo.UNSTATED : Confirmations.undo(method);
            this.caller = caller;
            this.method = method;
            this.params = params.toString();
            this.whole = whole;
            this.length = whole.length();
            this.pages = Math.max(1, (length + MAX_SHOWN - 1) / MAX_SHOWN);
            this.text = pages == 1 ? whole : page(1) + PlainText.ELLIPSIS;
            this.summary = Summary.of(params);
            List<Facts.Fact> facts = Facts.of(method, params, requester != null ? requesterName : null, effects);
            // Only the start of it is shown, and the facts leave something out: the person is told to read all of it.
            if (pages > 1 && !told && !Facts.whole(method, params, requester != null ? requesterName : null, effects)) facts.add(new Facts.Fact("almighty.fact.unread"));
            this.facts = List.copyOf(facts);
            this.confirmer = confirmer;
            this.node = node;
            this.requester = requester;
            this.requesterName = requesterName;
            this.askers = Set.copyOf(caller.acts() == null && requester != null ? Set.of(requester) : caller.askers());
            this.same = digest(params);
        }

        /** The parameters to run it with (their own copy), while it has not ended. */
        public JsonObject params() {
            return JsonParser.parseString(params).getAsJsonObject();
        }

        /** Page {@code n} (from 1) of the exact call; null: no such page, or it ended. */
        public String page(int n) {
            String all = whole;
            if (all == null || n < 1 || n > pages) return null;
            return all.substring(bound(all, (n - 1) * MAX_SHOWN), bound(all, Math.min(length, n * MAX_SHOWN)));
        }

        /** Never inside a character of two units (an emoji): it stays whole on the page before. */
        private static int bound(String all, int at) {
            return at > 0 && at < all.length() && Character.isLowSurrogate(all.charAt(at)) ? at + 1 : at;
        }

        /** It ended: whoever waits hears it, and the call itself is let go of (questions stay listed after their end). */
        private void end() {
            done.complete(describe());
            params = null;
            whole = null;
        }

        /**
         * Admin kind: why {@code decider} may not decide it, or null. It runs with their rights, so they are verified, hold
         * the call's node and almighty.approve (the node alone would let any member decide "admin" requests), and are at
         * least the lowest role that holds a right by effect.
         */
        String notFor(UUID decider, Predicate<Node> holds) {
            if (!Identity.verified(decider) || !holds.test(node) || node != Node.POLICY_APPROVE && !holds.test(Node.APPROVE)) {
                return "you do not hold " + (holds.test(node) ? Node.APPROVE.key() : node.key());
            }
            return needed != null && !Nodes.role(decider).atLeast(needed) ? "this needs " + needed.id() + " or above" : null;
        }

        /** How many identical requests this one stands for (admin kind). */
        public int count() {
            return count;
        }

        public String nonce() {
            return nonce;
        }

        public State state() {
            return state;
        }

        public JsonObject describe() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("kind", kind.name().toLowerCase(Locale.ROOT));
            o.addProperty("state", state.name().toLowerCase(Locale.ROOT));
            o.addProperty("call", text);
            // What the person deciding reads (the summary as cleaned, or none when it was dropped).
            o.addProperty("shown", Facts.english(facts));
            if (summary != null) o.addProperty("summary", summary);
            o.addProperty("requester", requesterName);
            if (count > 1) o.addProperty("count", count);
            if (decidedBy != null) o.addProperty("by", decidedBy);
            if (result != null) o.add("result", result);
            return o;
        }
    }

    private final LongSupplier clockMillis;
    private final Map<String, Pending> byId = new LinkedHashMap<>();
    /** What was asked of people and guessed: admin asks per asker and of all, wrong nonces, and {@link Decisions}' direct questions. */
    private final Usage asked;

    /**
     * GameTest: the hourly cap on admin asks is server-wide and every test shares one server; an ask with
     * nobody online also counts (it waits in the inbox), so every test starts its hour, and each asker's last ask,
     * from none.
     */
    public void forgetHourForTests() {
        asked.clear();
    }

    /** The counts behind the limits on asking (the server forgets old ones). */
    public Usage asked() {
        return asked;
    }

    /** One admin request more of one asker, by the owner's defaults ({@code policy.toml [defaults]}). */
    private static List<Usage.Need> ofAsker() {
        return List.of(Usage.Need.one("admin_ask", 1, PolicyNumbers.live(PolicyNumbers.Key.ADMIN_ASK_MINUTES) * 60_000));
    }

    /** One admin request more of all askers together. */
    private static List<Usage.Need> ofAll() {
        return List.of(Usage.Need.one("admin_asks", PolicyNumbers.live(PolicyNumbers.Key.ADMIN_ASKS_PER_HOUR), RightsCompiler.HOUR));
    }

    /** One unknown nonce more typed by a player. */
    private static final List<Usage.Need> GUESS = List.of(Usage.Need.one("wrong_nonce", WRONG_GUESSES, GUESS_WINDOW_MS));

    /** A nonce is 8 hex characters: short to type, and with expiry, binding and the guess limit enough. */
    static final int NONCE_BYTES = 4;
    /** Set while a confirmed call runs again: the confirmation check lets it through. */
    private static final ThreadLocal<Pending> RUNNING = new ThreadLocal<>();

    public Confirmations(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
        this.asked = new Usage(clockMillis);
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** As {@link #within(Pending, Dispatch.ThrowingSupplier)} for work with no answer. */
    public static void within(Pending p, Runnable work) {
        within(p, () -> {
            work.run();
            return null;
        });
    }

    /** The confirmed call running on this thread, if any. */
    public static Pending running() {
        return RUNNING.get();
    }

    /** When the call running on this thread was made (epoch ms): one that was held was made as it was asked, so "an hour back" is what whoever allowed it read. */
    public static long madeAt() {
        Pending p = RUNNING.get();
        return p == null ? System.currentTimeMillis() : p.asked;
    }

    /** The commands a call runs; function lines with their macro arguments filled in (what really runs). */
    public static List<String> commands(String method, JsonObject p) {
        List<String> out = new ArrayList<>();
        JsonElement e = p.get(method.equals("command") ? "commands" : "lines");
        if (e == null) return out;
        JsonObject args = method.equals("function") && p.get("args") instanceof JsonObject o ? o : new JsonObject();
        List<String> raw = JsonFields.strings(e);
        if (method.equals("function")) raw = FunctionLines.logical(raw);
        for (String c : raw) {
            // A macro line ($…) runs with its arguments filled in and without its $.
            out.add(method.equals("function") && FunctionLines.macro(c.strip()) ? DenyList.expand(c.strip().substring(1), args) : c);
        }
        return out;
    }

    /** What a question may truthfully say of undoing a call afterwards. */
    public enum Undo {
        /** Only block writes the change journal records and the requester's [Undo] reverts: "You can undo it." */
        REVERTIBLE,
        /** Nothing is claimed: what undo covers is not known for it here. */
        UNSTATED
    }

    /**
     * What undo covers for a call before its effects are read: a {@code build} is block writes the journal reverts;
     * anything else claims nothing here (the decision path sets {@link Undo#REVERTIBLE} when every effect it read is
     * {@code blocks}, {@code EffectDecisions.decide}).
     */
    public static Undo undo(String method) {
        return method.equals("build") ? Undo.REVERTIBLE : Undo.UNSTATED;
    }

    /** The exact call as the decider sees it: commands verbatim, other calls as method and parameters. */
    public static String render(String method, JsonObject p) {
        return render(method, p, Integer.MAX_VALUE);
    }

    /** As {@link #render(String, JsonObject)}, but not rendered to its end once it is past {@code max} characters (a receipt clips it). */
    public static String render(String method, JsonObject p, int max) {
        String text;
        if (method.equals("command") || method.equals("function")) {
            StringBuilder all = new StringBuilder();
            for (String c : commands(method, p)) {
                if (all.length() > max) break;
                if (!all.isEmpty()) all.append(" ; ");
                all.append((c.startsWith("/") ? c : "/" + c).replace("§", ""));
            }
            text = all.toString();
        } else {
            text = method + " " + Dispatch.clipped(decided(p), max);
        }
        // Shown verbatim, never styled by the text itself: only the § goes, so a code's letter stays and the line shows
        // what was written (PlainText.noFormatting would hide it, as the client does).
        return PlainText.noControls(text.replace("§", ""));
    }

    /** What of the parameters is decided on: not the ticket, the scope or the agent's words. A new object, its values shared. */
    private static JsonObject decided(JsonObject p) {
        JsonObject out = new JsonObject();
        for (var e : p.entrySet()) if (!BESIDE.contains(e.getKey())) out.add(e.getKey(), e.getValue());
        return out;
    }

    private static String digest(JsonObject p) {
        return Dispatch.digest(decided(p).toString());
    }

    private static final Set<String> BESIDE = Set.of("for", "scope", Summary.PARAM);

    /**
     * Characters of the exact call shown at once: a longer one is asked for all the same, page by page ({@link
     * Pending#page}, {@code /almighty show <nonce> <page>}). What it does is told whole ({@link Facts}), so nothing the
     * decider would want to know stands only on a page they did not open; where the server cannot tell it, it says so.
     */
    public static final int MAX_SHOWN = 1000;

    /** Reads what a call will do before a person is asked about it (the server's; nothing is read in unit tests). */
    @FunctionalInterface
    public interface Reader {
        /**
         * The effects of the call as the server's parse gives them, or {@code known} (what its decision read so far, may
         * be null) where that is all of it, the method has none or they cannot be read. A plan that does not parse throws:
         * nobody is asked about a call that could not run.
         */
        List<Effect> read(Caller caller, String method, JsonObject params,
                                                           List<Effect> known) throws RpcException;
    }

    private volatile Reader reader = (c, m, p, known) -> known;

    public void reader(Reader r) {
        this.reader = r;
    }

    /** [No] to an owner's ask quiets that right from that requester until {@code until} (the evening). */
    private final Map<String, Long> quiet = new HashMap<>();

    public synchronized void quiet(UUID requester, String key, long until) {
        quiet.put(requester + "/" + key, until);
    }

    public synchronized boolean quieted(UUID requester, String key) {
        long now = clockMillis.getAsLong();
        quiet.values().removeIf(until -> until <= now);
        return quiet.containsKey(requester + "/" + key);
    }

    /** Wait for the requester: 202 {@code pending} with the id (never the nonce). */
    public Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                       UUID requester, String requesterName) throws RpcException {
        return ask(kind, caller, method, params, confirmer, node, requester, requesterName, null, null);
    }

    /**
     * {@code display}: what the decider sees instead of the rendered call, for a call too large to read in chat
     * (a whole policy file: its summary); the exact parameters still run, and identical asks still merge.
     */
    public Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                       UUID requester, String requesterName, String display) throws RpcException {
        return ask(kind, caller, method, params, confirmer, node, requester, requesterName, display, null);
    }

    /**
     * {@code effects}: what the decision of a command or function call read from vanilla's parse (server thread), so
     * the question tells what runs from the parse ({@link Facts}); null, or only a function's first line, where the
     * rest was not read yet: the {@link Reader} reads it.
     */
    public Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                       UUID requester, String requesterName, String display,
                       List<Effect> effects) throws RpcException {
        if (caller.standing()) {
            throw new RpcException(403, "policy", "This needs a yes, and a rule asks nobody: " + method + " runs by itself only for whoever may do it without being asked");
        }
        // Read and written out outside the lock, which the server thread takes too: a large call takes its time. Not for
        // one that merges or that the limits refuse.
        Pending same = waiting(kind, caller, method, digest(params), requester, requesterName, 0);
        if (same != null) return same;
        if (display == null) effects = reader.read(caller, method, params, effects);
        return ask(new Pending(kind, caller, method, params, display != null ? display : render(method, params), confirmer, node,
                requester, requesterName, effects, display != null));
    }

    /** List a question within the limits; an identical waiting admin request is returned instead. */
    private synchronized Pending ask(Pending p) throws RpcException {
        Pending same = waiting(p.kind, p.caller, p.method, p.same, p.requester, p.requesterName, p.length);
        if (same != null) return same;
        long now = clockMillis.getAsLong();
        if (p.kind == Kind.ADMIN) {
            asked.charge(asker(p.caller, p.requester), ofAsker());
            asked.charge("all", ofAll());
        }
        if (byId.size() >= MAX) byId.values().removeIf(old -> old.state != State.WAITING);
        if (byId.size() >= MAX) throw cap("Too many questions waiting");
        String nonce;
        do nonce = hex(NONCE_BYTES); while (byNonce(nonce) != null);
        p.nonce = nonce;
        p.expires = now + (p.kind == Kind.ADMIN ? ADMIN_TTL_MS : REQUESTER_TTL_MS);
        byId.put(p.id, p);
        return p;
    }

    /** Whose admin asks count together: the player's, or, unasked, the agent's own. */
    private static String asker(Caller caller, UUID requester) {
        return requester != null ? requester.toString() : "agent:" + caller.name();
    }

    /**
     * The identical admin request already waiting, counted once more, or null where a question may be put; 429 where the
     * limits refuse it. {@code length}: the characters it would keep.
     */
    private synchronized Pending waiting(Kind kind, Caller caller, String method, String same, UUID requester, String requesterName,
                                         int length) throws RpcException {
        long now = clockMillis.getAsLong();
        expire(now);
        long held = length;
        for (Pending p : byId.values()) if (p.state == State.WAITING) held += p.length;
        if (kind == Kind.REQUESTER) {
            int mine = 0;
            for (Pending p : byId.values()) {
                // One taken back keeps its place until it would have run out: asking again and again chimes nobody.
                if (p.state != State.WAITING && !(p.state == State.WITHDRAWN && now < p.expires)) continue;
                if (p.kind == Kind.REQUESTER && Objects.equals(p.requester, requester)) mine++;
            }
            // A stability cap, not an owner default: a player reads a few questions at once. Marked hard, so the
            // refusal says no right raises it. No cap per agent: many players may each wait on their own question;
            // the server-wide MAX guards memory.
            if (mine >= PER_REQUESTER) throw cap(requesterName + " already has " + mine + " questions waiting");
        }
        if (kind == Kind.ADMIN) {
            for (Pending p : byId.values()) {
                if (p.kind == Kind.ADMIN && p.state == State.WAITING && p.same.equals(same) && p.method.equals(method)
                        && p.caller.principal().equals(caller.principal())) {
                    p.count++;
                    for (UUID who : caller.acts() == null && requester != null ? Set.of(requester) : caller.askers()) if (!p.askers.contains(who)) p.joined.add(who);
                    return p;
                }
            }
            // The agent's own ask (no requester) is limited per agent, as a player's per player.
            if (asked.over(asker(caller, requester), ofAsker()) != null) {
                throw new RpcException(429, "ask_limit", (requester != null ? "This player" : "This agent")
                        + " asked the admins less than " + PolicyNumbers.live(PolicyNumbers.Key.ADMIN_ASK_MINUTES) + " minutes ago; try again later");
            }
            if (asked.over("all", ofAll()) != null) throw new RpcException(429, "ask_limit", "The admins are busy (too many requests this hour)");
        }
        if (length > MAX_SHOWN && held > MAX_HELD) throw cap("Too many long questions waiting");
        return null;
    }

    public synchronized Pending get(String id) {
        return byId.get(id);
    }

    public synchronized Pending byNonce(String nonce) {
        for (Pending p : byId.values()) if (p.nonce.equals(nonce)) return p;
        return null;
    }

    /**
     * A typed nonce from player {@code by} (null: the console, never limited): null when unknown, and after
     * {@value #WRONG_GUESSES} unknown ones in 10 minutes nothing is looked up for that player until the window passes
     * ({@link #guessLocked}). With 8 hex characters (2^32), a waiting question's few minutes and its binding to the
     * players who may decide it, guessing cannot find one in practice.
     */
    public synchronized Pending byNonce(String nonce, UUID by) {
        if (by == null) return byNonce(nonce);
        if (guessLocked(by)) return null;
        Pending p = byNonce(nonce);
        if (p == null) asked.charge(by.toString(), GUESS);
        return p;
    }

    /** Whether player {@code by} typed {@value #WRONG_GUESSES} unknown nonces in the last 10 minutes. */
    public boolean guessLocked(UUID by) {
        return by != null && asked.over(by.toString(), GUESS) != null;
    }

    /** Every waiting question. Looking ends none: the tick that expires one tells so. */
    public synchronized List<Pending> waiting() {
        long now = clockMillis.getAsLong();
        List<Pending> out = new ArrayList<>();
        for (Pending p : byId.values()) if (p.state == State.WAITING && now < p.expires) out.add(p);
        return out;
    }

    /** Waiting admin requests (for the digest and {@code /almighty inbox}). */
    public synchronized List<Pending> waitingForAdmins() {
        expire(clockMillis.getAsLong());
        List<Pending> out = new ArrayList<>();
        for (Pending p : byId.values()) if (p.kind == Kind.ADMIN && p.state == State.WAITING) out.add(p);
        return out;
    }

    /** Mark expired requests; returns them (to tell the requesters and the agent). */
    public synchronized List<Pending> expire(long now) {
        List<Pending> out = new ArrayList<>();
        for (Pending p : byId.values()) {
            if (p.state == State.WAITING && now >= p.expires) {
                p.state = State.EXPIRED;
                p.end();
                out.add(p);
            }
        }
        return out;
    }

    /**
     * A decision: {@code byUuid} null for the console. Returns null if accepted, else why not. The first valid answer
     * decides; the caller then runs the call ({@link #run}).
     */
    public synchronized String decide(Pending p, UUID byUuid, String byName, boolean allow, Predicate<Node> holds) {
        if (p.state != State.WAITING) return "already " + p.state.name().toLowerCase(Locale.ROOT);
        if (clockMillis.getAsLong() >= p.expires) {
            p.state = State.EXPIRED;
            p.end();
            return "expired";
        }
        // A requester question is that player's alone (it runs as them); the console may answer admin requests.
        if (p.kind == Kind.REQUESTER && (byUuid == null || !byUuid.equals(p.confirmer))) return p.confirmer != null && !p.confirmer.equals(p.requester) ? "only the player it concerns can answer this" : "only " + p.requesterName + " can answer this";
        if (byUuid != null) {
            String why = p.kind == Kind.ADMIN ? p.notFor(byUuid, holds) : null;
            if (why != null) return why;
        }
        p.decidedBy = byName;
        if (p.kind == Kind.ADMIN) {
            p.decider = byUuid;
            p.deciderName = byName;
        }
        p.state = allow ? State.ALLOWED : State.DENIED;
        if (!allow) p.end();
        return null;
    }

    /** Whoever asked it ({@code byName}) takes a waiting question back. Returns null if it ended so, else why not. */
    synchronized String withdraw(Pending p, String byName) {
        if (p.state != State.WAITING) return "it is " + p.state.name().toLowerCase(Locale.ROOT) + " already";
        // Its end is told by the tick that expires it.
        if (clockMillis.getAsLong() >= p.expires) return "it is expired already";
        if (!p.joined.isEmpty() || p.askers.size() > 1) return "somebody else asked the same";
        p.decidedBy = byName;
        p.state = State.WITHDRAWN;
        p.end();
        return null;
    }

    /**
     * Run an allowed call again, past this check; {@code params} may carry the decider's ticket (admin kind).
     * {@code console}: the console decided an admin request, so the call runs in-process, as the console would.
     */
    public static CompletableFuture<JsonElement> run(Pending p, Dispatch dispatch, JsonObject params, boolean console) {
        try {
            Caller as = console ? Caller.INTERNAL : p.caller.withRequester(null);
            JsonObject run = params;
            if (console && p.caller.scope() != null) {
                // The console runs it in-process, outside the asking principal's tree: where it acts goes on the
                // caller (resolved when it was asked), not as a parameter the console's own tree would refuse.
                as = as.withScope(p.caller.scope());
                run = params.deepCopy();
                run.remove("scope");
            }
            Caller caller = as;
            JsonObject given = run;
            return within(p, () -> dispatch.invoke(caller, p.method, given)).whenComplete((v, e) -> ended(p, v, e));
        } catch (RpcException e) {
            ended(p, null, e);
            return CompletableFuture.failedFuture(e);
        }
    }

    /** {@code work} as part of the confirmed call {@code p} (null: of none), on whichever thread it goes on ({@link #running}). */
    public static <T, E extends Exception> T within(Pending p, Dispatch.ThrowingSupplier<T, E> work) throws E {
        Pending outer = RUNNING.get();
        if (p == null) RUNNING.remove();
        else RUNNING.set(p);
        try {
            return work.get();
        } finally {
            if (outer == null) RUNNING.remove();
            else RUNNING.set(outer);
        }
    }

    /**
     * The allowed run's end: done with its result, asked again (another check put a new question: its id and text, so
     * the note never reads "failed by" the person who allowed it), or failed with the run's error.
     */
    static void ended(Pending p, JsonElement value, Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause == null) {
            p.result = value;
            p.state = State.DONE;
        } else if (cause instanceof RpcException r && r.status() == 202) {
            JsonObject again = new JsonObject();
            if (r.details().has("id")) again.add("id", r.details().get("id"));
            again.addProperty("text", r.getMessage());
            p.result = again;
            p.state = State.ASKED_AGAIN;
        } else {
            p.result = new JsonPrimitive(String.valueOf(cause.getMessage()));
            p.state = State.FAILED;
        }
        p.end();
    }

    /**
     * 202 for the agent: the call waits for a person. A mind hears the outcome as a note on its inbox ({@code
     * Decisions}); another agent reads the {@code confirmation} event on {@code system}, or polls {@code pending {id}}
     * on {@code /rpc}. Admin asks merge per principal ({@link Caller#principal}), so two minds of one host agent never
     * share one question and its note.
     */
    public static RpcException waiting(Pending p, String who) {
        RpcException e = new RpcException(202, "pending", "Waiting for " + who + " to confirm in game: " + p.text
                + (p.caller.mind() != null ? " (the outcome arrives as a note on mind/" + p.caller.mind() + ")"
                : " (its outcome: a confirmation event on the stream system; pending {id: \"" + p.id + "\"} on /rpc)"));
        e.detail("id", p.id);
        // Who the agent waits for, in plain words (a player's name, or "an admin"): what it tells the requester.
        e.detail("asking", who);
        JsonArray kinds = new JsonArray();
        kinds.add(p.kind.name().toLowerCase(Locale.ROOT));
        e.detail("kind", kinds.get(0));
        return e;
    }
}
