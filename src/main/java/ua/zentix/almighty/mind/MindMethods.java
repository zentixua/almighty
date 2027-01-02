package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.scope.ScopePaths;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The bridge methods of the minds: {@code mind.open}, {@code mind.set}, {@code mind.close} and {@code minds} (the
 * list), behind the {@code mind} tool; and the host protocol ({@code host.poll}, {@code host.minds},
 * {@code host.session}, {@code host.ack}, {@code host.report}, {@code host.stopped}, {@code host.limit}), for the host
 * agent only and never an MCP tool ({@code mcp/Tools} refuses them through {@code call}).
 */
public final class MindMethods {
    private MindMethods() {}

    /** The longest {@code host.poll} wait, in seconds (the host's HTTP timeout is its wait plus 15 s). */
    static final int MAX_WAIT_S = 55;

    public static void add(GmServer gm, Map<String, Method> m) {
        Minds minds = gm.minds();
        m.put("mind.open", a -> open(gm, a));
        m.put("mind.set", a -> {
            String name = name(a);
            mayChange(gm, a, name, false);
            instructs(gm, a, name);
            Minds.Change c = new Minds.Change(brief(a, false), model(a), effort(a), a.has("drop") ? drop(a) : null,
                    a.has("budget_usd") ? a.number("budget_usd", 0, 0, 1_000_000) : null,
                    a.has("ttl_hours") ? (long) (a.number("ttl_hours", 0, 0, 720) * 3_600_000L) : null,
                    a.has("delivery") ? batch(a) : null, a.has("batch_s") ? a.integer("batch_s", 5, 3600) : null);
            return CompletableFuture.completedFuture(minds.set(name, c));
        });
        m.put("mind.close", a -> {
            String name = name(a);
            Caller c = a.caller();
            String opener = minds.opener(name);
            // A helper the calling mind opened is its own work. Itself is not: with it go other people's unread lines, so
            // that needs the right to open and close minds, as anybody else's mind does.
            gm.gate().requireEnds(c, "mind.close", a.raw(), c.principal().equals(opener) ? opener : null);
            if (!("mind:" + name).equals(c.principal())) mayChange(gm, a, name, true);
            String by = c.principal();
            // Its scope's work ends with it: the root stops on the server thread (Scopes: rules, jobs, bots, minds it opened).
            return gm.onMain(() -> {
                boolean was = minds.close(name, "closed by " + by);
                if (!was) throw RpcException.notFound("No live mind " + name);
                String root = "mind:" + name;
                JsonObject out = new JsonObject();
                out.addProperty("closed", name);
                if (gm.scopes().exists(root)) out.add("stopped", gm.scopes().stop(root, null, by, false));
                return out;
            });
        });
        m.put("minds", a -> {
            Caller c = a.caller();
            boolean all = c.agent() == null || gm.gate().holds(a.caller(), a.raw(), Node.UNDO_ANY);
            String me = c.principal();
            java.util.function.Predicate<String> visible = all ? n -> true
                    : n -> me.equals("mind:" + n) || me.equals(minds.opener(n));
            JsonObject out = new JsonObject();
            out.add("minds", minds.list(visible));
            return CompletableFuture.completedFuture(out);
        });

        // ---- the host protocol ----
        Host host = minds.host();
        m.put("host.poll", a -> {
            hostOnly(gm, a);
            Long after = a.has("after") ? a.longValue("after", 0, 0, Long.MAX_VALUE) : null;
            int wait = a.integer("wait", 25, 0, MAX_WAIT_S);
            try {
                return CompletableFuture.completedFuture(host.poll(after, wait * 1000L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RpcException.unavailable("The bridge is stopping");
            }
        });
        m.put("host.minds", a -> {
            hostOnly(gm, a);
            JsonObject out = new JsonObject();
            out.add("minds", host.minds());
            return CompletableFuture.completedFuture(out);
        });
        m.put("host.session", a -> {
            hostOnly(gm, a);
            String id = a.string("session_id");
            if (id.length() > 200) throw RpcException.badRequest("session_id: at most 200 characters");
            host.session(a.string("mind"), id);
            return ok();
        });
        m.put("host.ack", a -> {
            hostOnly(gm, a);
            String mind = a.string("mind");
            String reply = a.string("reply", null);
            List<String> deliveries = new ArrayList<>();
            deliveries.add(a.string("delivery"));
            if (a.has("also")) {
                JsonArray also = a.array("also");
                if (also.size() > MAX_ALSO) throw RpcException.badRequest("also: at most " + MAX_ALSO + " deliveries");
                for (JsonElement e : also) {
                    if (!(e instanceof com.google.gson.JsonPrimitive p) || !p.isString()) throw RpcException.badRequest("also: delivery ids");
                    deliveries.add(p.getAsString());
                }
            }
            Host.Unanswered silent = host.ack(mind, deliveries);
            if (silent != null) reply(gm, a.caller().withMind(mind), silent, reply);
            return ok();
        });
        m.put("host.report", a -> {
            hostOnly(gm, a);
            JsonArray tasks = a.has("tasks") ? a.array("tasks") : new JsonArray();
            if (tasks.size() > 256) throw RpcException.badRequest("tasks: at most 256");
            JsonArray kept = new JsonArray();
            for (JsonElement t : tasks) {
                if (!(t instanceof JsonObject o) || !o.has("id")) throw RpcException.badRequest("tasks: [{id, description}]");
                JsonObject k = new JsonObject();
                k.addProperty("id", ua.zentix.almighty.platform.PlainText.clip(o.get("id").getAsString(), 200));
                if (o.has("description")) k.addProperty("description", ua.zentix.almighty.platform.PlainText.clip(o.get("description").getAsString(), 500));
                kept.add(k);
            }
            // A difference since the last report the host made, never a total.
            double spend = a.number("spend_usd", 0, 0, 10_000);
            String mind = a.string("mind");
            // Busy (a turn runs or a background task lives) keeps the work's authority until the host says it is idle.
            host.report(mind, kept, spend, a.bool("busy", !kept.isEmpty()));
            // Tasks and spend land first: the audit field never sinks a report (a refused report would leave every
            // budget cap unheld while the host retries the same counts).
            JsonArray egress = egress(a.raw().get("egress"));
            if (!egress.isEmpty()) gm.audit().egress(a.caller().name(), mind, egress);
            return ok();
        });
        m.put("host.stopped", a -> {
            hostOnly(gm, a);
            String path = host.stopped(a.string("mind"), a.string("stop"));
            if (path != null) gm.scopes().lift(path);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            if (path != null) out.addProperty("lifted", path);
            return CompletableFuture.completedFuture(out);
        });
        m.put("host.limit", a -> {
            hostOnly(gm, a);
            String detail = a.string("detail", null);
            host.limit(a.string("reason"), a.string("mind", null),
                    detail == null ? null : ua.zentix.almighty.platform.PlainText.clip(detail, 1000),
                    a.longValue("until", 0, 0, Long.MAX_VALUE));
            return ok();
        });
    }

    /** The most destinations one report lists (the host aggregates per destination host). */
    static final int MAX_EGRESS = 64;
    /** A destination as the box's proxy saw it: a host name or address literal, maybe with a port. */
    private static final java.util.regex.Pattern EGRESS_HOST = java.util.regex.Pattern.compile("[A-Za-z0-9._:\\[\\]-]{1,255}");

    /** The entry the destinations that cannot be shown one by one are folded into. */
    static final String OTHER = "other";

    /**
     * {@code host.report egress} (#618): {@code [{host, allowed, denied}]} since the last report, what the mind's box
     * reached outside (requests allowed and denied per destination host), as the audit keeps it: at most
     * {@value #MAX_EGRESS} entries, a host of at most 255 characters, counts from 0. Never refused: an entry whose host
     * cannot be shown, and every entry past the bound, is folded into one {@value #OTHER} entry with the counts summed,
     * so nothing reached outside goes uncounted; a count that is no whole number from 0 counts as 0.
     */
    static JsonArray egress(JsonElement in) {
        JsonArray out = new JsonArray();
        if (!(in instanceof JsonArray list)) return out;
        long otherAllowed = 0, otherDenied = 0;
        boolean other = false;
        for (JsonElement e : list) {
            JsonObject o = e instanceof JsonObject x ? x : new JsonObject();
            long allowed = count(o.get("allowed")), denied = count(o.get("denied"));
            String h = o.get("host") instanceof com.google.gson.JsonPrimitive p && p.isString() ? p.getAsString() : null;
            if (h != null && !h.equals(OTHER) && EGRESS_HOST.matcher(h).matches() && out.size() < MAX_EGRESS - 1) {
                JsonObject k = new JsonObject();
                k.addProperty("host", h);
                k.addProperty("allowed", allowed);
                k.addProperty("denied", denied);
                out.add(k);
            } else {
                other = true;
                otherAllowed = Math.min(Integer.MAX_VALUE, otherAllowed + allowed);
                otherDenied = Math.min(Integer.MAX_VALUE, otherDenied + denied);
            }
        }
        if (other) {
            JsonObject k = new JsonObject();
            k.addProperty("host", OTHER);
            k.addProperty("allowed", otherAllowed);
            k.addProperty("denied", otherDenied);
            out.add(k);
        }
        return out;
    }

    private static long count(JsonElement e) {
        if (!(e instanceof com.google.gson.JsonPrimitive p) || !p.isNumber()) return 0;
        double d = p.getAsDouble();
        return d >= 0 && d == Math.rint(d) ? (long) Math.min(d, Integer.MAX_VALUE) : 0;
    }

    private static CompletableFuture<JsonElement> ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return CompletableFuture.completedFuture(o);
    }

    /** The most lines one {@code host.ack} ends beside its delivery (the lines the host handed over as one turn). */
    static final int MAX_ALSO = 64;

    /** The longest reply {@code host.ack} passes on (characters; a longer one is cut with an ellipsis). */
    static final int MAX_REPLY = 2000;

    /**
     * A person's line its turn left with nothing said or done for them: the turn's last text (the host's {@code reply})
     * goes to that person as the mind's own {@code say} {@code for} them, through {@code Dispatch.invoke} like any call
     * of the mind (rights, deny list, pause, journal, audit), as plain text (a component: no markup is read). With no
     * reply, or one the gate refuses, the person is told the mind finished without answering: never silent.
     */
    static void reply(GmServer gm, Caller mind, Host.Unanswered to, String reply) {
        Host host = gm.minds().host();
        if (reply == null || reply.isBlank()) {
            host.answered(to.person(), false);
            return;
        }
        String text = reply.strip();
        if (text.codePointCount(0, text.length()) > MAX_REPLY) text = text.substring(0, text.offsetByCodePoints(0, MAX_REPLY - 1)) + "…";
        JsonObject component = new JsonObject();
        component.addProperty("text", text);
        JsonObject line = new JsonObject();
        line.addProperty("to", "to/" + to.name());
        line.add("component", component);
        JsonArray deliveries = new JsonArray();
        deliveries.add(line);
        JsonObject params = new JsonObject();
        params.addProperty("for", to.name());
        params.add("deliveries", deliveries);
        try {
            gm.dispatch().invoke(mind, "say", params).whenComplete((v, e) -> host.answered(to.person(), e == null));
        } catch (RpcException e) {
            host.answered(to.person(), false);
        }
    }

    /** The host protocol is the host agent's: a mind's token or any other agent is refused (in-process calls pass). */
    static void hostOnly(GmServer gm, Args a) throws RpcException {
        Caller c = a.caller();
        if (c.agent() == null) return;
        String host = gm.minds().hostAgent();
        if (c.mind() != null || !c.agent().name().equals(host)) {
            throw new RpcException(403, "host", "Only the GM host calls host.* (agent " + host + ", the owner's [minds] host_agent setting)");
        }
    }

    private static String name(Args a) throws RpcException {
        String name = a.string("name");
        if (!Minds.NAME.matcher(name).matches()) throw RpcException.badRequest("name: 1-48 lowercase letters, digits, - and _");
        return name;
    }

    private static String brief(Args a, boolean need) throws RpcException {
        if (!a.has("brief")) {
            if (need) throw RpcException.badRequest("brief: who the mind is, what it does, how it talks, what it must not do");
            return null;
        }
        String b = a.string("brief").strip();
        if (b.isEmpty() || b.length() > Minds.MAX_BRIEF) throw RpcException.badRequest("brief: 1 to " + Minds.MAX_BRIEF + " characters");
        return b;
    }

    private static String model(Args a) throws RpcException {
        String m = a.string("model", null);
        if (m == null) return null;
        m = m.strip();
        if (!Minds.MODEL.matcher(m).matches()) {
            throw RpcException.badRequest("model: a Claude Code model alias (opus, sonnet, haiku) or a full model id, 1 to 128 characters");
        }
        return m;
    }

    private static String effort(Args a) throws RpcException {
        String e = a.string("effort", null);
        if (e != null && !Minds.EFFORTS.contains(e)) throw RpcException.badRequest("effort: low, medium, high, xhigh or max");
        return e;
    }

    private static boolean batch(Args a) throws RpcException {
        String d = a.string("delivery", "live");
        if (!d.equals("live") && !d.equals("batch")) throw RpcException.badRequest("delivery: live or batch");
        return d.equals("batch");
    }

    /**
     * {@code drop}: node ids ({@code observe.players}, the rights table's nodes), effect kinds ({@code world.explosive}) and {@code file:<path>} (a file or a
     * folder of the file tree). Anything else is refused, so a drop never silently fails to keep a secret.
     */
    static List<String> drop(Args a) throws RpcException {
        List<String> given = a.strings("drop");
        if (given.size() > Minds.MAX_DROP) throw RpcException.badRequest("drop: at most " + Minds.MAX_DROP + " entries");
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String d : given) {
            String s = d.strip();
            if (s.startsWith("almighty.")) s = s.substring("almighty.".length());
            if (s.startsWith("file:")) {
                String path = ua.zentix.almighty.documents.FileTree.clean(s.substring(5), true);
                if ((path + "/").startsWith(ua.zentix.almighty.documents.FileTree.CATALOG)) {
                    throw RpcException.badRequest("drop: " + d + " hides nothing: the catalog is what this server has, the same for everyone");
                }
                out.add("file:" + path);
                continue;
            }
            String id = s;
            if (ua.zentix.almighty.policy.effect.Kinds.DROPPABLE.contains(id)) {
                keptFrom(out, id);
                continue;
            }
            if (java.util.Arrays.stream(Node.values()).noneMatch(n -> n.id().equals(id) && !n.playerOnly())) {
                throw RpcException.badRequest("drop: " + d + " is no right; a node (" + java.util.Arrays.stream(Node.values())
                        .filter(n -> !n.playerOnly()).map(Node::id).collect(java.util.stream.Collectors.joining(", "))
                        + "), an effect kind (" + ua.zentix.almighty.policy.effect.Kinds.DROPPABLE.stream().sorted().collect(java.util.stream.Collectors.joining(", "))
                        + ") or file:<path>");
            }
            out.add(id);
            // Whoever may arm no rule arms none for itself either.
            if (id.equals(Node.RULES.id())) out.add(Node.RULES_TIMER.id());
        }
        return new ArrayList<>(out);
    }

    /** Drops effect kind {@code kind}. Code, a pack's function and a mod's unknown command do any kind of thing, unread: they go with it. */
    private static void keptFrom(Set<String> drop, String kind) {
        drop.add(kind);
        for (Node code : List.of(Node.ENGINE, Node.SCRIPTS_RUN, Node.PACKS_WRITE)) drop.add(code.id());
        drop.add(ua.zentix.almighty.policy.effect.Effect.MODS);
    }

    /**
     * {@code mind.open}: a mind with its opener's rights (a mind's own with its drops, an agent's, the person whose call
     * opened it) minus {@code drop}; an item of the scope the call acts in (stopping that scope closes it). How many a
     * person (or an agent unasked) may have open is the {@code minds.open} row of the rights table.
     */
    private static CompletableFuture<JsonElement> open(GmServer gm, Args a) throws RpcException {
        Minds minds = gm.minds();
        Caller c = a.caller();
        String name = name(a);
        // A person's companion is the default route's alone: a mind of that name would take their lines and act for them.
        if (name.startsWith("companion-")) {
            throw RpcException.badRequest("name: companion-<person> is the default route's own mind for that person; pick another name");
        }
        String brief = brief(a, true);
        List<String> drop = a.has("drop") ? drop(a) : List.of();
        double budget = a.number("budget_usd", 0, 0, 1_000_000);
        long ttl = (long) (a.number("ttl_hours", 0, 0, 720) * 3_600_000L);
        boolean batch = batch(a);
        int batchS = a.integer("batch_s", 60, 5, 3600);
        String model = model(a), effort = effort(a);
        // Its owner: whom the opening call acts as, whose request this work is; its own turns act as them.
        UUID person = null;
        String personName = null;
        String capAgent = null;
        Set<String> via = Set.of();
        Set<String> dropAll = new LinkedHashSet<>(drop);
        if (c.agent() != null) {
            Gate.Rights r = gm.gate().rights(c, a.raw());
            if (r.ticket() != null) {
                person = r.ticket().player();
                personName = r.ticket().name();
            }
            // An admin's yes lends their rights to this one call; the mind is still whoever's who asked for it.
            var approved = ua.zentix.almighty.policy.Confirmations.running();
            if (approved != null && approved.kind == ua.zentix.almighty.policy.Confirmations.Kind.ADMIN) {
                person = approved.requester;
                personName = approved.requesterName;
            }
            long may = gm.gate().mindsOpen(r);
            int open = minds.openedBy(c.principal(), person);
            if (open >= may) {
                String who = personName != null ? personName : c.principal();
                throw new RpcException(429, "limit", who + " has " + open + " live mind" + (open == 1 ? "" : "s") + " open, as many as"
                        + " their role may (the rights table's minds.open row: the owner's [minds] open_<role> settings): close one first");
            }
            if (c.mind() != null) {
                Minds.Caps parent = minds.caps(c.mind());
                if (parent == null) throw new RpcException(403, "mind", "Mind " + c.mind() + " is closed: it acts no more");
                capAgent = parent.capAgent();
                dropAll.addAll(parent.drop());
                // And what a mind whose words this is on is kept from.
                for (String k : gm.gate().rights(c, a.raw()).dropped()) if (ua.zentix.almighty.policy.effect.Kinds.DROPPABLE.contains(k)) keptFrom(dropAll, k);
                // The agents whose words this is on bound it as they bound this call.
                via = gm.lines().limits(c, c.name());
                if (model == null) model = parent.model();
            } else if (!c.agent().name().equals(minds.hostAgent())) {
                capAgent = c.agent().name();
            }
        }
        String scope = gm.scopes().here();
        // A mind is never an item of its own tree (it would close itself when that tree stops).
        if (scope != null && ScopePaths.within(scope, "mind:" + name)) scope = null;
        JsonObject opened = minds.open(new Minds.Opening(name, c.principal(), person, personName, capAgent,
                drop, dropAll, brief, model, effort, budget, ttl, batch, batchS, scope, via));
        // What its own turns may do (they act as its owner): the opener sees a missing right before the brief relies on it.
        Gate.Actor owner = new Gate.Actor(person, personName, via, Set.of());
        opened.add("own_turns", gm.gate().ownTurns(minds.hostAgent(), new Gate.MindCap(capAgent, owner, Set.copyOf(dropAll), name)));
        return CompletableFuture.completedFuture(opened);
    }

    /** A new brief is words the mind goes by from then on, as itself: written only by a call that may all it may and is kept from nothing it is not. */
    private static void instructs(GmServer gm, Args a, String name) throws RpcException {
        if (a.caller().agent() == null || !a.has("brief")) return;
        Gate.Rights own = gm.gate().own(gm.minds().hostAgent(), name), call = gm.gate().rights(a.caller(), a.raw());
        if (own == null) return;
        Set<String> kept = new java.util.TreeSet<>(call.dropped());
        kept.removeAll(own.dropped());
        if (call.effective().atLeast(own.effective()) && kept.isEmpty()) return;
        throw new RpcException(403, "policy", "Not allowed: mind " + name + " may do more than this call (" + (kept.isEmpty() ? own.effective().id() + ", this call " + call.effective().id()
                : "this call is kept from " + String.join(", ", kept)) + "), and its brief would not say whose words it is on. Send it as a note (say to mind/" + name + "), which does");
    }

    /**
     * Only the mind's opener changes or closes it, or someone who may act on others' work ({@code undo.any}). A change
     * says what the mind does with its owner's rights, so the opener makes it only for that same person ({@code for}),
     * never on the words of another it serves (#793). A close stops the mind's tree, so it asks whose that is as {@code
     * scope.stop} does (#755): a mind closes any helper of its own; an agent without one, unasked or for its person.
     */
    private static void mayChange(GmServer gm, Args a, String name, boolean close) throws RpcException {
        Caller c = a.caller();
        if (c.agent() == null) return;
        String opener = gm.minds().opener(name);
        if (opener == null) throw RpcException.notFound("No mind " + name);
        String why = "mind " + name + " was opened by " + opener;
        if (opener.equals(c.principal())) {
            if (close && (c.mind() != null || c.requester() == null || c.requester().equals(gm.minds().person(name)))) return;
            // Everyone who asked, not whom the call is recorded as (the weakest of them): a stronger one's words are not its owner's.
            UUID owner = gm.minds().person(name);
            List<Gate.Actor> asked = c.acts();
            if (c.mind() != null && (asked == null || asked.isEmpty())) {
                Minds.Caps own = gm.minds().caps(c.mind());
                if (own == null) throw new RpcException(403, "mind", "Mind " + c.mind() + " is closed: it acts no more");
                asked = List.of(own.owner());
            }
            var ticket = asked == null ? gm.gate().rights(c, a.raw()).ticket() : null;
            if (asked == null ? java.util.Objects.equals(ticket == null ? null : ticket.player(), owner)
                    : asked.stream().allMatch(x -> java.util.Objects.equals(x.person(), owner))) return;
            why = "mind " + name + " works for someone else, and this call acts as " + gm.gate().as(c, a.raw())
                    + ": for names the person it was opened for, when they asked";
        }
        gm.gate().require(c, a.raw(), Node.UNDO_ANY, why);
    }
}
