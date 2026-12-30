package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Confirmations at work on the server: shows the question, takes the answer ({@code /almighty confirm|deny}), runs
 * the allowed call, tells the agent (a {@code confirmation} event on {@code system}; for a mind, a note with the
 * outcome on its inbox {@code mind/<m>}; the {@code pending} method on {@code /rpc}) and the requester, expires stale
 * questions, and sends admins one quiet digest line at most every {@code [defaults] digest_minutes} (10).
 */
public final class Decisions {

    private final MinecraftServer server;
    private final Confirmations confirmations;
    private final Tickets tickets;
    private final ua.zentix.almighty.stream.Streams streams;
    private Dispatch dispatch;
    private int lastDigest = Integer.MIN_VALUE / 2;
    private boolean news;

    public Decisions(MinecraftServer server, Confirmations confirmations, Tickets tickets, ua.zentix.almighty.stream.Streams streams) {
        this.server = server;
        this.confirmations = confirmations;
        this.tickets = tickets;
        this.streams = streams;
    }

    public void dispatch(Dispatch d) {
        this.dispatch = d;
    }

    /** The minds whose calls the server asked about: each hears the outcome as a note (gm-sessions WP7). */
    private volatile ua.zentix.almighty.mind.Minds minds;

    public void minds(ua.zentix.almighty.mind.Minds minds) {
        this.minds = minds;
    }

    /**
     * A mind's call the server asked someone about (202 {@code pending}): when it ends (allowed and run, denied,
     * expired or failed), the outcome is a note on the mind's inbox {@code mind/<m>} (origin note, the server as its
     * source), so the mind learns it in its conversation instead of polling. The {@code command} tool's description
     * promises this. Merged repeats of one admin ask share the first one's outcome note.
     */
    private void watch(Confirmations.Pending p) {
        String mind = p.caller.mind();
        if (mind == null) return;
        // Off the thread that completes the question (it may hold the confirmations' lock): the note goes out on the tick.
        p.done.thenAccept(outcome -> server.execute(() -> noteOutcome(mind, p, outcome)));
    }

    private void noteOutcome(String mind, Confirmations.Pending p, JsonObject outcome) {
        ua.zentix.almighty.mind.Minds m = minds;
        if (m == null || !m.isLive(mind)) return;
        JsonObject e = new JsonObject();
        e.addProperty("type", "note");
        e.addProperty("origin", "note");
        e.addProperty("text", outcomeText(p.id, p.requesterName, outcome, p.text));
        e.add("confirmation", outcome);
        // The outcome continues the request it answers: the turn reading it acts as whom that call did (P1).
        m.note(mind, ua.zentix.almighty.stream.Streams.Source.SERVER, e, p.caller.acts() != null ? p.caller.acts() : java.util.List.of(p.requester == null ? Gate.Actor.FLOOR : new Gate.Actor(p.requester, p.requesterName)));
    }

    /**
     * The outcome note's text: who decided, and for a run that did not end done, what it ended in (06.12 session B11:
     * "failed by ZentixUA" read as a refusal of a run the owner allowed, which had only asked a second question).
     */
    static String outcomeText(String id, String requester, JsonObject outcome, String call) {
        String state = outcome.has("state") ? outcome.get("state").getAsString() : "done";
        String by = outcome.has("by") ? " by " + outcome.get("by").getAsString() : "";
        com.google.gson.JsonElement result = outcome.get("result");
        JsonObject again = result != null && result.isJsonObject() ? result.getAsJsonObject() : new JsonObject();
        String end = switch (state) {
            case "asked_again" -> "allowed" + by + ", then the run asked again"
                    + (again.has("id") ? " (" + again.get("id").getAsString() + ")" : "")
                    + (again.has("text") ? ": " + again.get("text").getAsString() : "");
            case "failed" -> "allowed" + by + ", then the run failed"
                    + (result != null && result.isJsonPrimitive() ? ": " + result.getAsString() : "");
            default -> state + by;
        };
        return "The server's question about your call" + (requester != null ? " for " + requester : "") + " (" + id + ") ended: " + end + ". " + call;
    }

    public Confirmations confirmations() {
        return confirmations;
    }

    /**
     * From the gate (any thread): requester questions now; an admin request goes straight to the admins online who
     * may decide it, as a direct chat question, within limits (no approval spam): at most {@code [defaults] direct_asks_per_admin} (3)
     * direct questions per admin every 10 minutes, one per requester (or agent) as Confirmations already limits; merged
     * identical requests are never asked again. What is over a limit, or finds nobody online, waits in the quiet
     * digest and {@code /almighty inbox} as before. An admin who joins after a direct question finds it in the inbox.
     */
    public void prompt(Confirmations.Pending p) {
        watch(p);
        server.execute(() -> {
            if (p.kind == Confirmations.Kind.REQUESTER) Prompts.ask(server, p);
            else if (!direct(p)) news = true;
            event(p);
        });
    }

    /** E2.8: the direct questions' limits are the owner's defaults ([defaults] direct_asks_per_admin, admin_ask_minutes). */
    private final java.util.Map<UUID, java.util.Deque<Long>> directByAdmin = new java.util.HashMap<>();
    private final java.util.Map<UUID, java.util.Deque<Long>> ownerAsksByDecider = new java.util.HashMap<>();
    private final java.util.Map<String, Set<UUID>> prompted = new java.util.LinkedHashMap<>();

    /** The admins a request was put to directly (tests, and the owners' notice). */
    public Set<UUID> promptedFor(String id) {
        return prompted.getOrDefault(id, Set.of());
    }

    /** Tests: forget that a digest is due (an earlier test's spill-over stays due for up to 10 minutes). */
    public void digestSeen() {
        news = false;
    }

    /** Whether waiting admin requests are due for the next digest line. */
    public boolean digestDue() {
        return news;
    }

    /** True when every admin online who may decide it got the question directly (server thread). */
    private boolean direct(Confirmations.Pending p) {
        long now = System.currentTimeMillis();
        // One per requester (or agent) every 10 minutes holds already: Confirmations refuses a second admin ask (429).
        Set<UUID> told = new HashSet<>();
        boolean all = true;
        Policy.Defaults limits = Policy.Defaults.live();
        for (ServerPlayer player : Logins.players(server)) {
            UUID id = player.getUUID();
            if (id.equals(p.requester) || !mayDecide(id, p)) continue;
            java.util.Deque<Long> recent = directByAdmin.computeIfAbsent(id, k -> new java.util.ArrayDeque<>());
            while (!recent.isEmpty() && now - recent.peekFirst() >= limits.adminAskMs()) recent.pollFirst();
            if (recent.size() >= limits.directAsksPerAdmin()) {
                all = false;
                continue;
            }
            java.util.Deque<Long> hour = null;
            if (p.ownerAsk) {
                // F10: an owner's one-line asks, at most owner_asks_per_hour per decider; the rest wait in the inbox.
                hour = ownerAsksByDecider.computeIfAbsent(id, k -> new java.util.ArrayDeque<>());
                while (!hour.isEmpty() && now - hour.peekFirst() >= 3_600_000) hour.pollFirst();
                if (hour.size() >= limits.ownerAsksPerHour()) {
                    all = false;
                    continue;
                }
                hour.addLast(now);
            }
            recent.addLast(now);
            told.add(id);
            // F10: the grant buttons only for an owner (a right given to a whole role is the owner's to give).
            player.sendSystemMessage(Prompts.adminQuestion(p, ua.zentix.almighty.feed.GmMessages.language(player), Identity.bedrock(id),
                    p.grantRole != null && Nodes.role(id) == Role.OWNER));
        }
        if (told.isEmpty()) return false;
        if (prompted.size() >= Confirmations.MAX) prompted.remove(prompted.keySet().iterator().next());
        prompted.put(p.id, Set.copyOf(told));
        return all;
    }

    /** Whether this player may decide an admin request: verified, holding its node and approve, and its role (G128). */
    public static boolean mayDecide(UUID id, Confirmations.Pending p) {
        return Identity.verified(id) && Nodes.holds(id, p.node) && (p.node == Node.POLICY_APPROVE || Nodes.holds(id, Node.APPROVE))
                && (p.needed == null || Nodes.role(id).atLeast(p.needed));
    }

    /**
     * The decider's answer: {@code line} for them, {@code log} for the audit (English), {@code decided} whether the
     * answer counted.
     */
    public record Answer(Component line, String log, boolean decided) {}

    /**
     * {@code /almighty confirm|deny <nonce>}: {@code by} null is the console. Every line is built for the one who
     * reads it, in their language (lead's P5: never {@code getString()} through the server's English table), and
     * says plainly what happened, without the server's internal words (P7: no node keys).
     */
    public Answer decide(String nonce, ServerPlayer by, boolean allow) {
        UUID id = by == null ? null : by.getUUID();
        String lang = ua.zentix.almighty.feed.GmMessages.language(by);
        if (confirmations.guessLocked(id)) return refused("almighty.decide.locked", lang, "too many wrong codes");
        Confirmations.Pending p = confirmations.byNonce(nonce, id);
        if (p == null) return refused("almighty.decide.gone", lang, "no such request");
        String name = by == null ? "the console" : Mc.name(by.getGameProfile());
        String why = confirmations.decide(p, id, name, allow, node -> Nodes.holds(id, node));
        if (why != null) {
            String key = why.startsWith("already") ? "almighty.decide.already" : why.equals("expired") ? "almighty.decide.expired"
                    : why.startsWith("only") ? "almighty.decide.not_yours" : "almighty.decide.no_right";
            return refused(key, lang, "not decided: " + why);
        }
        event(p);
        // Plan 4.8: an admin's decision is told to the owners online (the owner's own decisions need no notice), each
        // in their own language, the exact call on hover.
        if (p.kind == Confirmations.Kind.ADMIN) {
            String whose = p.requesterName != null ? p.requesterName : p.caller.name();
            for (UUID o : owners.get()) {
                ServerPlayer owner = o.equals(id) ? null : Logins.player(server, o);
                if (owner != null) owner.sendSystemMessage(Prompts.outcome(allow ? "almighty.outcome.owner_allowed" : "almighty.outcome.owner_denied",
                        new Object[]{name, whose}, p, ua.zentix.almighty.feed.GmMessages.language(owner)));
            }
        }
        // Lead's F3: whoever decided hears one line in their own language: the requester "Cancelled" or "Allowed",
        // anyone else (a partner, an admin, the console) "Denied" or "Allowed". The requester is told who said no
        // (P15): the partner by name, an admin as an admin.
        boolean self = id != null && id.equals(p.requester);
        String log = (allow ? "allowed: " : "denied: ") + Facts.english(p.facts) + " (" + p.text + ")";
        // F10: [No] to an owner's ask: that right is not asked again for this player tonight.
        if (!allow && p.ownerAsk && p.requester != null) confirmations.quiet(p.requester, p.quietKey != null ? p.quietKey : p.node.id(), tonightEnd(System.currentTimeMillis(), zone.get()));
        if (!allow) {
            if (!self && p.kind == Confirmations.Kind.REQUESTER) tell(p.requester, "almighty.outcome.declined_by", name, p);
            else if (!self) tell(p.requester, "almighty.outcome.not_allowed", p);
            return new Answer(Prompts.outcome(self ? "almighty.outcome.cancelled" : "almighty.outcome.denied", p, lang), log, true);
        }
        // The exact parameters that were shown. An admin's approval is carried by the running confirmation itself
        // (Pending.decider), never by a ticket in the parameters that could outlive this one call.
        boolean console = by == null && p.kind == Confirmations.Kind.ADMIN;
        // A long call is parsed off the server thread, as when it first came (a plan of 16 MB takes half a second).
        CompletableFuture<?> run = p.pages == 1 ? Confirmations.run(p, dispatch, p.params(), console)
                : CompletableFuture.supplyAsync(() -> Confirmations.run(p, dispatch, p.params(), console), Mc.ioPool()).thenCompose(r -> r);
        run.whenComplete((v, e) -> server.execute(() -> {
            event(p);
            // Lead's F1 and F3: a command that ran but failed (ok: false) is a failure; a success already got its
            // receipt ("Done for you", with [Undo]), so no second "Done" line.
            if ((e != null && !waitsAgain(e)) || failed(v)) tell(p.requester, "almighty.outcome.failed", p);
        }));
        // "Allowed", never "Done": the receipt says done when it is (P21: the click is answered at once).
        return new Answer(Prompts.outcome("almighty.outcome.allowed", p, lang), log, true);
    }

    /** F10: where kind grants are kept, and the policy's time zone (the evening ends at 06:00 there). */
    private volatile Roles roles;
    private volatile java.util.function.Supplier<java.time.ZoneId> zone = java.time.ZoneId::systemDefault;

    public void grants(Roles roles, java.util.function.Supplier<java.time.ZoneId> zone) {
        this.roles = roles;
        this.zone = zone;
    }

    /** The end of tonight: the next 06:00 in the policy's time zone ([Tonight] grants, [No] quiets). */
    public static long tonightEnd(long now, java.time.ZoneId zone) {
        java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(now).atZone(zone);
        java.time.ZonedDateTime six = t.toLocalDate().atTime(6, 0).atZone(zone);
        if (!t.isBefore(six)) six = t.toLocalDate().plusDays(1).atTime(6, 0).atZone(zone);
        return six.toInstant().toEpochMilli();
    }

    /**
     * F10: {@code /almighty grant <nonce> tonight|always}, an owner's answer to an ask: the requester's role gets the
     * right (until 06:00 or until cleared, {@code /almighty grants}) and this call runs once now with the owner's
     * rights. Only an owner (or the console) may give a right to a role, and only where the ask offered it.
     */
    public Answer grant(String nonce, ServerPlayer by, boolean always) {
        UUID id = by == null ? null : by.getUUID();
        String lang = ua.zentix.almighty.feed.GmMessages.language(by);
        if (confirmations.guessLocked(id)) return refused("almighty.decide.locked", lang, "too many wrong codes");
        Confirmations.Pending p = confirmations.byNonce(nonce, id);
        if (p == null) return refused("almighty.decide.gone", lang, "no such request");
        if (p.grantRole == null || roles == null) return refused("almighty.grant.not_offered", lang, "no grant offered for this request");
        if (id != null && !(Identity.verified(id) && Nodes.role(id) == Role.OWNER)) return refused("almighty.grant.owner_only", lang, "only an owner gives a right to a role");
        String name = by == null ? "the console" : Mc.name(by.getGameProfile());
        // The grant rides on the decision: only an ask still waiting that this owner may decide (review of #152: an
        // old line clicked after a [Deny] or after expiry gives nothing and says the request is gone).
        Answer run = decide(nonce, by, true);
        if (!run.decided()) return run;
        long until = always ? 0 : tonightEnd(System.currentTimeMillis(), zone.get());
        String why = null;
        if (p.grantKinds == null) why = roles.grantKind(p.node, p.grantRole, until, name);
        else why = roles.grantEffects(p.grantKinds, p.grantRole, until, name);
        if (why != null) return new Answer(run.line(), run.log() + "; not granted: " + why, true);
        String log = "granted " + (p.grantKinds == null ? p.node.key() : String.join(", ", p.grantKinds)) + " to " + p.grantRole.id() + (always ? " always" : " until 06:00") + "; " + run.log();
        return new Answer(Prompts.line(always ? "almighty.grant.always" : "almighty.grant.tonight", lang,
                ua.zentix.almighty.feed.GmMessages.raw("almighty.grant.role." + p.grantRole.id(), lang), p.what != null ? p.what : p.node.description()), log, true);
    }

    private static Answer refused(String key, String lang, String log) {
        return new Answer(Prompts.line(key, lang), log, false);
    }

    /**
     * Whether the allowed call's run only opened the next question (202 {@code pending}: the offline-identity second
     * check of a granting profile, G47). That is no failure: the next question is the outcome, and the line "It did not
     * work" between the two clicks told the owner otherwise (live proof, 03.12).
     */
    static boolean waitsAgain(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ua.zentix.almighty.bridge.RpcException r && r.status() == 202) return true;
        }
        return false;
    }

    /** Whether a call's result reports a failed command ({@code ok: false} in a command list). */
    public static boolean failed(Object result) {
        if (result instanceof com.google.gson.JsonArray list) {
            for (var r : list) if (r instanceof JsonObject o && o.has("ok") && !o.get("ok").getAsBoolean()) return true;
        }
        // A function's result is one object with ok (review of #101).
        return result instanceof JsonObject o && o.has("ok") && o.get("ok").isJsonPrimitive() && !o.get("ok").getAsBoolean();
    }

    /** Whether a call's result reports anything that ran: of a command list or a function's lines any that did ({@link #failed}: one that did not). */
    public static boolean ranAny(Object result) {
        if (result instanceof com.google.gson.JsonArray list && !list.isEmpty()) {
            for (var r : list) if (!failed(r) && !(r instanceof JsonObject o && o.has("ran"))) return true;
            return false;
        }
        return result instanceof JsonObject o && o.get("results") instanceof com.google.gson.JsonArray lines ? ranAny(lines) : !failed(result);
    }

    /** The policy's owners (UUIDs), told of every admin decision. */
    private volatile java.util.function.Supplier<java.util.Set<UUID>> owners = java.util.Set::of;

    public void owners(java.util.function.Supplier<java.util.Set<UUID>> owners) {
        this.owners = owners;
    }

    /** A notice to every owner online (any thread; sent on the server thread). */
    public void tellOwners(String text) {
        server.execute(() -> {
            for (UUID owner : owners.get()) tell(owner, text);
        });
    }

    /**
     * The receipt of a grant applied at once from someone's words (E2.14 {@code grant}; G52: a granting policy write or
     * role on a ticket): the server's own rendering of what it grants ({@code words}, never the agent's summary) and by
     * whom, with [Undo] of the call's journal change (which restores the file), to each of {@code to} online. Any thread:
     * the change is read here, the lines go out on the server thread.
     */
    public void grantReceipt(java.util.Collection<UUID> to, String words, String by) {
        ua.zentix.almighty.audit.Journal.Change change = ua.zentix.almighty.audit.Journal.current();
        java.util.List<UUID> players = java.util.List.copyOf(new java.util.LinkedHashSet<>(to));
        server.execute(() -> {
            for (UUID id : players) {
                ServerPlayer p = id == null ? null : Logins.player(server, id);
                if (p == null) continue;
                String lang = ua.zentix.almighty.feed.GmMessages.language(p);
                Component line = Prompts.line("almighty.grant.receipt", lang, words, by);
                p.sendSystemMessage(change == null ? line : line.copy().append(Prompts.undoButton(change.id, lang)));
            }
        });
    }

    /** A server line to one player (any thread; sent on the server thread). */
    public void tellPlayer(UUID player, String text) {
        server.execute(() -> tell(player, text));
    }

    private void tell(UUID player, String text) {
        if (player == null) return;
        ServerPlayer p = Logins.player(server, player);
        if (p != null) p.sendSystemMessage(Prompts.line(text));
    }

    /** A translated outcome to the requester (English or Russian by their client), naming the call as the question did. */
    private void tell(UUID player, String key, Confirmations.Pending pending) {
        if (player == null) return;
        ServerPlayer p = Logins.player(server, player);
        if (p != null) p.sendSystemMessage(Prompts.outcome(key, pending, ua.zentix.almighty.feed.GmMessages.language(p)));
    }

    /** As {@link #tell(UUID, String, Confirmations.Pending)}, naming who decided ("Bob said no: …"). */
    private void tell(UUID player, String key, String by, Confirmations.Pending pending) {
        if (player == null) return;
        ServerPlayer p = Logins.player(server, player);
        if (p != null) p.sendSystemMessage(Prompts.outcome(key, new Object[]{by}, pending, ua.zentix.almighty.feed.GmMessages.language(p)));
    }

    private void event(Confirmations.Pending p) {
        // The call as the asker's work wrote it, and what it answered: both may quote anybody.
        streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.stream.Words.unknown(
                ua.zentix.almighty.GmServer.typed("confirmation", p.describe()), "call", "shown", "summary", "result"));
    }

    /** Once a second: expiries; the digest when new admin requests wait and the last digest is old enough. */
    public void tick(int tickCount) {
        if (tickCount % 20 != 0) return;
        for (Confirmations.Pending p : confirmations.expire(System.currentTimeMillis())) {
            event(p);
            tell(p.requester, "almighty.outcome.expired", p);
        }
        if (!news || tickCount - lastDigest < Policy.Defaults.live().digestMinutes() * 1200) return;
        List<Confirmations.Pending> waiting = confirmations.waitingForAdmins();
        news = false;
        if (waiting.isEmpty()) return;
        lastDigest = tickCount;
        Set<UUID> told = new HashSet<>();
        for (ServerPlayer player : Logins.players(server)) {
            for (Confirmations.Pending p : waiting) {
                if (mayDecide(player.getUUID(), p) && told.add(player.getUUID())) {
                    player.sendSystemMessage(Prompts.digest(waiting, ua.zentix.almighty.feed.GmMessages.language(player)));
                }
            }
        }
    }

    /** {@code pending {id, wait?}}: the agent's own waiting call. */
    public CompletableFuture<JsonObject> pending(String agent, String id, int waitSeconds) throws RpcException {
        Confirmations.Pending p = confirmations.get(id);
        if (p == null || !p.caller.name().equals(agent)) throw RpcException.notFound("No pending call " + id);
        if (waitSeconds == 0 || p.done.isDone()) return CompletableFuture.completedFuture(p.done.isDone() ? p.done.join() : p.describe());
        return p.done.copy().completeOnTimeout(p.describe(), waitSeconds, TimeUnit.SECONDS);
    }
}
