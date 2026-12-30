package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * Human confirmation, done by the server (plan 4.8). Two kinds:
 * <ul>
 * <li><b>Requester</b>: a player's request of a kind the owner listed in {@code confirm_first} waits until that
 * same player confirms the exact call (ADR-4, E1.5: nothing else asks the requester; a map reset asks an owner);</li>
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
    static final int MAX = 1000;

    public enum Kind { REQUESTER, ADMIN }

    /** {@code ASKED_AGAIN}: allowed, and the run met another check that asks a person (its own question, {@code result}). */
    public enum State { WAITING, ALLOWED, DENIED, EXPIRED, DONE, FAILED, ASKED_AGAIN }

    static final int PER_REQUESTER = 3;

    /** A 429 {@code ask_limit} of a stability cap (memory, a player's attention): no owner default raises it (G56). */
    private static RpcException cap(String message) {
        return new RpcException(429, "ask_limit", message).detail("hard", new com.google.gson.JsonPrimitive(true));
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    public static final class Pending {
        public final String id;
        final String nonce;
        public final Kind kind;
        /** What the question says of undoing it ({@link #undo}; the decision path may know more, from the effects). */
        public volatile Undo undo;
        public final Caller caller;
        public final String method;
        public final JsonObject params;
        /** The exact call as shown to the person who decides (on hover, {@code /almighty show}, Bedrock inline). */
        public final String text;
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
        /** The parameters as decided on (without the ticket), for merging identical admin requests. */
        final JsonObject shown;
        /**
         * F10: an owner's ask for a right beyond the requester's ({@code above_rights = "ask_owner_now"}): the role the
         * owner may give that right to ([Tonight], [Always]); null when no grant is offered (above a builder's rights).
         */
        public volatile Role grantRole;
        /** F10: set by the gate when this ask went to the owner (not an {@code ask_admin} kind). */
        public volatile boolean ownerAsk;
        /** F10: what [Deny] quiets for the evening (a node id, or {@code effect:<kinds>}). */
        public volatile String quietKey;
        /** F10: the right asked for, in plain words (a node's description, or the effect kinds'). */
        public volatile String what;
        /** F10: the lowest role that holds the right asked for; a deciding admin must be at least that. */
        public volatile Role needed;
        /** F10: effect kinds [Members, tonight/always] give (F5), or null: the node is given. */
        public volatile java.util.List<String> grantKinds;
        /** Admin kind: who allowed it; the call then runs with their rights, as the requester (one call). */
        public volatile UUID decider;
        public volatile String deciderName;
        final long expires;
        volatile State state = State.WAITING;
        volatile JsonElement result;
        volatile String decidedBy;
        volatile int count = 1;
        final CompletableFuture<JsonObject> done = new CompletableFuture<>();

        Pending(Kind kind, Caller caller, String method, JsonObject params, String text, UUID confirmer, Node node,
                UUID requester, String requesterName, long expires) {
            this(kind, caller, method, params, text, confirmer, node, requester, requesterName, expires, hex(NONCE_BYTES), null);
        }

        Pending(Kind kind, Caller caller, String method, JsonObject params, String text, UUID confirmer, Node node,
                UUID requester, String requesterName, long expires, String nonce, List<ua.zentix.almighty.policy.effect.Effect> effects) {
            this.id = hex(6);
            this.nonce = nonce;
            this.kind = kind;
            this.undo = Confirmations.undo(method);
            this.caller = caller;
            this.method = method;
            this.params = params.deepCopy();
            this.text = text;
            this.summary = Summary.of(params);
            this.facts = Facts.of(method, params, requester != null ? requesterName : null, effects);
            this.confirmer = confirmer;
            this.node = node;
            this.requester = requester;
            this.requesterName = requesterName;
            this.shown = params.deepCopy();
            this.shown.remove("for");
            this.shown.remove("scope");
            this.shown.remove(Summary.PARAM);
            this.expires = expires;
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
    private final Map<UUID, Long> lastAsk = new LinkedHashMap<>();
    private final Deque<Long> asks = new ArrayDeque<>();

    /**
     * GameTest: the hourly cap on admin asks is server-wide and every test shares one server; since E2.7 an ask with
     * nobody online also counts (it waits in the inbox), so a test of asks starts its hour, and each asker's last ask,
     * from none.
     */
    public synchronized void forgetHourForTests() {
        asks.clear();
        lastAsk.clear();
    }
    /** Unknown nonces typed per player (wrong guesses), for {@link #guessLocked}. */
    private final Map<UUID, Deque<Long>> wrong = new LinkedHashMap<>();
    /** A nonce is 8 hex characters: short to type, and with expiry, binding and the guess limit enough. */
    static final int NONCE_BYTES = 4;
    static final int WRONG_GUESSES = 5;
    /** Set while a confirmed call runs again: the confirmation check lets it through. */
    private static final ThreadLocal<Pending> RUNNING = new ThreadLocal<>();

    public Confirmations(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** The confirmed call running on this thread, if any. */
    public static Pending running() {
        return RUNNING.get();
    }

    /** The commands a call runs; function lines with their macro arguments filled in (what really runs). */
    public static List<String> commands(String method, JsonObject p) {
        List<String> out = new ArrayList<>();
        JsonElement e = p.get(method.equals("command") ? "commands" : "lines");
        if (e == null) return out;
        JsonObject args = method.equals("function") && p.get("args") instanceof JsonObject o ? o : new JsonObject();
        List<String> raw = ua.zentix.almighty.platform.JsonFields.strings(e);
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
        /** Nothing is claimed: what undo covers is not known for it here (E3.8 makes it data per effect kind). */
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

    /**
     * The exact call as the decider sees it: commands verbatim, other calls as method and clipped parameters. A call
     * longer than {@link #MAX_SHOWN} is not rendered to its end, only past that length.
     */
    public static String render(String method, JsonObject p) {
        String text;
        if (method.equals("command") || method.equals("function")) {
            StringBuilder all = new StringBuilder();
            for (String c : commands(method, p)) {
                // Too long already: a question is refused, a receipt clips it; the rest of a long function is not joined.
                if (all.length() > MAX_SHOWN) break;
                if (!all.isEmpty()) all.append(" ; ");
                all.append((c.startsWith("/") ? c : "/" + c).replace("§", ""));
            }
            text = all.toString();
        } else {
            JsonObject shown = p.deepCopy();
            shown.remove("for");
            shown.remove(Summary.PARAM);
            // Clipped only past what a question may show once the § are gone, so a clipped call is always refused as too long.
            int max = MAX_SHOWN + 1;
            String json = Dispatch.clipped(shown, max);
            while (json.length() > max && json.replace("§", "").length() <= MAX_SHOWN + 1) json = Dispatch.clipped(shown, max *= 2);
            text = method + " " + json;
        }
        // Shown verbatim, never styled by the text itself: only the § goes, so a code's letter stays and the line shows
        // what was written (PlainText.noFormatting would hide it, as the client does).
        return ua.zentix.almighty.platform.PlainText.noControls(text.replace("§", ""));
    }

    /** A call too long to show in full is refused rather than shown clipped (the decider must see all of it). */
    public static final int MAX_SHOWN = 1000;

    /** F10: [No] to an owner's ask quiets that right from that requester until {@code until} (the evening). */
    private final Map<String, Long> quiet = new java.util.HashMap<>();

    public synchronized void quiet(UUID requester, String key, long until) {
        quiet.put(requester + "/" + key, until);
    }

    public synchronized boolean quieted(UUID requester, String key) {
        long now = clockMillis.getAsLong();
        quiet.values().removeIf(until -> until <= now);
        return quiet.containsKey(requester + "/" + key);
    }

    /** Wait for the requester: 202 {@code pending} with the id (never the nonce). */
    public synchronized Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                                    UUID requester, String requesterName) throws RpcException {
        return ask(kind, caller, method, params, confirmer, node, requester, requesterName, null, null);
    }

    /**
     * {@code display}: what the decider sees instead of the rendered call, for a call too large to read in chat
     * (a whole policy file: its summary); the exact parameters still run, and identical asks still merge.
     */
    public synchronized Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                                    UUID requester, String requesterName, String display) throws RpcException {
        return ask(kind, caller, method, params, confirmer, node, requester, requesterName, display, null);
    }

    /**
     * {@code effects}: what the decision of a command or function call read from vanilla's parse (server thread), so
     * the question tells what runs from the parse ({@link Facts}); null where none was read (an ask before the call is
     * decided, off the server thread): the question then counts the commands, the exact call beside it.
     */
    public synchronized Pending ask(Kind kind, Caller caller, String method, JsonObject params, UUID confirmer, Node node,
                                    UUID requester, String requesterName, String display,
                                    List<ua.zentix.almighty.policy.effect.Effect> effects) throws RpcException {
        long now = clockMillis.getAsLong();
        expire(now);
        String text = display != null ? display : render(method, params);
        if (text.length() > MAX_SHOWN) throw RpcException.badRequest("This call is too long to show a person for confirmation; split it");
        JsonObject shown = params.deepCopy();
        shown.remove("for");
        shown.remove(Summary.PARAM);
        if (kind == Kind.REQUESTER) {
            int mine = 0;
            for (Pending p : byId.values()) {
                if (p.state != State.WAITING) continue;
                if (p.kind == Kind.REQUESTER && java.util.Objects.equals(p.requester, requester)) mine++;
            }
            // A stability cap, not an owner default (G56): a player reads a few questions at once. Marked hard, so the
            // refusal says no right raises it. No cap per agent (G81): many players may each wait on their own question;
            // the server-wide MAX guards memory.
            if (mine >= PER_REQUESTER) throw cap(requesterName + " already has " + mine + " questions waiting");
        }
        if (kind == Kind.ADMIN) {
            for (Pending p : byId.values()) {
                if (p.kind == Kind.ADMIN && p.state == State.WAITING && p.shown.equals(shown) && p.method.equals(method)
                        && p.caller.principal().equals(caller.principal())) {
                    p.count++;
                    return p;
                }
            }
            // The agent's own ask (no requester) is limited per agent, as a player's per player.
            UUID asker = requester != null ? requester
                    : UUID.nameUUIDFromBytes(("agent:" + caller.name()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Long last = lastAsk.get(asker);
            // E2.8: the owner's defaults (policy.toml [defaults] admin_ask_minutes, admin_asks_per_hour).
            Policy.Defaults limits = Policy.Defaults.live();
            if (last != null && now - last < limits.adminAskMs()) {
                throw new RpcException(429, "ask_limit", (requester != null ? "This player" : "This agent")
                        + " asked the admins less than " + limits.adminAskMinutes() + " minutes ago; try again later");
            }
            while (!asks.isEmpty() && now - asks.peekFirst() >= 3_600_000) asks.pollFirst();
            if (asks.size() >= limits.adminAsksPerHour()) throw new RpcException(429, "ask_limit", "The admins are busy (too many requests this hour)");
            lastAsk.put(asker, now);
            asks.addLast(now);
        }
        if (byId.size() >= MAX) byId.values().removeIf(p -> p.state != State.WAITING);
        if (byId.size() >= MAX) throw cap("Too many questions waiting");
        String nonce;
        do nonce = hex(NONCE_BYTES); while (byNonce(nonce) != null);
        Pending p = new Pending(kind, caller, method, params, text, confirmer, node, requester, requesterName,
                now + (kind == Kind.ADMIN ? ADMIN_TTL_MS : REQUESTER_TTL_MS), nonce, effects);
        byId.put(p.id, p);
        return p;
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
        if (p == null) wrong.computeIfAbsent(by, k -> new ArrayDeque<>()).addLast(clockMillis.getAsLong());
        return p;
    }

    /** Whether player {@code by} typed {@value #WRONG_GUESSES} unknown nonces in the last 10 minutes. */
    public synchronized boolean guessLocked(UUID by) {
        Deque<Long> d = by == null ? null : wrong.get(by);
        if (d == null) return false;
        long now = clockMillis.getAsLong();
        while (!d.isEmpty() && now - d.peekFirst() >= GUESS_WINDOW_MS) d.pollFirst();
        if (d.isEmpty()) wrong.remove(by);
        return d.size() >= WRONG_GUESSES;
    }

    /** Every waiting question (tests, setup's second check). */
    public synchronized List<Pending> waiting() {
        expire(clockMillis.getAsLong());
        List<Pending> out = new ArrayList<>();
        for (Pending p : byId.values()) if (p.state == State.WAITING) out.add(p);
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
                p.done.complete(p.describe());
                out.add(p);
            }
        }
        return out;
    }

    /**
     * A decision: {@code byUuid} null for the console. Returns null if accepted, else why not. The first valid answer
     * decides (plan 4.8); the caller then runs the call ({@link #run}).
     */
    public synchronized String decide(Pending p, UUID byUuid, String byName, boolean allow, java.util.function.Predicate<Node> holds) {
        if (p.state != State.WAITING) return "already " + p.state.name().toLowerCase(Locale.ROOT);
        if (clockMillis.getAsLong() >= p.expires) {
            p.state = State.EXPIRED;
            p.done.complete(p.describe());
            return "expired";
        }
        // A requester question is that player's alone (it runs as them); the console may answer admin requests.
        if (p.kind == Kind.REQUESTER && (byUuid == null || !byUuid.equals(p.confirmer))) return p.confirmer != null && !p.confirmer.equals(p.requester) ? "only the player it concerns can answer this" : "only " + p.requesterName + " can answer this";
        if (byUuid != null) {
            // An admin decision runs with the decider's rights: they hold the call's node, and almighty.approve
            // (final audit m2: holding the call's node alone let any member decide "admin" requests).
            if (p.kind == Kind.ADMIN && !(Identity.verified(byUuid) && holds.test(p.node) && (p.node == Node.POLICY_APPROVE || holds.test(Node.APPROVE)))) {
                return "you do not hold " + (holds.test(p.node) ? Node.APPROVE.key() : p.node.key());
            }
            // F10: a right by effect whose lowest holder here is above the decider's role.
            if (p.kind == Kind.ADMIN && p.needed != null && !Nodes.role(byUuid).atLeast(p.needed)) return "this needs " + p.needed.id() + " or above";
        }
        p.decidedBy = byName;
        if (p.kind == Kind.ADMIN) {
            p.decider = byUuid;
            p.deciderName = byName;
        }
        p.state = allow ? State.ALLOWED : State.DENIED;
        if (!allow) p.done.complete(p.describe());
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
    public static <T, E extends Exception> T within(Pending p, ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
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
     * the note never reads "failed by" the person who allowed it, 06.12 session B11), or failed with the run's error.
     */
    static void ended(Pending p, JsonElement value, Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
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
        p.done.complete(p.describe());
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
