package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Doer;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.rules.LineClaims;
import ua.zentix.almighty.world.Observe;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * What lies between a person and the minds: who takes their line, what a mind is told of them with it, and whose authority a
 * mind's own words carry.
 */
public final class PersonLines {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private final GmServer gm;

    public PersonLines(GmServer gm) {
        this.gm = gm;
    }

    /**
     * A person's line to the GM's host agent (server thread, just appended at {@code lineSeq}): the one rule that claims
     * it takes it ({@code LineClaims#take}: a claiming rule, else the owner's default route to the person's companion mind,
     * whose turn then acts as them). Nobody: the person is told, in their
     * language, that nobody is listening and why (never silent). Not for a GM bot's lines. Who took it.
     */
    public LineClaims.Taken heard(ServerPlayer player, JsonObject d, long lineSeq, String ticket, String via) {
        String text = d.get("text") instanceof JsonPrimitive t ? t.getAsString() : "";
        String name = Mc.name(player.getGameProfile());
        JsonObject event = gm.streams().get(lineSeq);
        LineClaims.Line line = new LineClaims.Line(player.getUUID(), name, lineSeq, ticket, text, via, d);
        LineClaims.Taken taken = event == null ? new LineClaims.Taken(null, null, null, "error", "the line is gone")
                : gm.rules().claims().take("player/" + name, event, line);
        if (taken.rule() == null) {
            gm.status().end(player.getUUID(), true);
            // Someone alone whose game has no game master installed may chat without being told of it at every line.
            boolean silent = "alone".equals(via) && "host".equals(taken.nobody()) && gm.host() != null && gm.host().absent();
            if (!silent) GmMessages.tell(player, "almighty.gm.nobody." + taken.nobody());
            LOG.info("Almighty: nobody took {}'s line ({}{})", name, taken.nobody(), taken.error() != null ? ": " + taken.error() : "");
        } else if (taken.delivery() == null) {
            gm.status().end(player.getUUID(), true);
        }
        return taken;
    }

    /**
     * What touches {@code person} now, carried on each of their lines handed to mind {@code to} ({@link
     * Touching}): the claiming rules on their lines (not the owner's default route), the
     * live scopes serving them and those their live grants reach. Server thread.
     */
    public JsonArray touching(UUID person, String name, String to) {
        List<Touching.Claim> claims = new ArrayList<>();
        for (String[] c : gm.rules().claims().claiming(person, name)) {
            if (c[4].isEmpty()) claims.add(new Touching.Claim(c[0], c[5].isEmpty() ? null : c[5], Integer.parseInt(c[3])));
        }
        List<Touching.ScopeAt> at = new ArrayList<>();
        Consumer<String> add = path -> {
            String p = gm.scopes().opened(path);
            at.add(new Touching.ScopeAt(p, gm.scopes().paused(p)));
        };
        gm.scopes().serving(person).forEach(add);
        if (gm.grants() != null) {
            for (Grants.Grant g : gm.grants().of(person)) {
                if (gm.scopes().exists(g.grantee()) && !gm.scopes().isStopped(g.grantee())) add.accept(g.grantee());
            }
        }
        return Touching.of(claims, at, to);
    }

    /** The person of a line, speaking to mind {@code to}. */
    private Doer speaker(LineClaims.Line line, String to) {
        return new Doer(gm.minds().hostAgent(), line.person(), to, Set.of());
    }

    /**
     * Where the person of a line stands and what is under their crosshair as it goes to mind {@code to} ({@code dimension},
     * {@code x}, {@code y}, {@code z}, {@code looking_at} as {@code status {player}} shows it, an entity with the
     * {@code scope} that made it when there is one); null when that mind may not look at them (its drops included), as its
     * own call would be refused; another player there needs observe.players, as in {@code see}. Server thread, in the tick the line came.
     */
    public JsonObject place(LineClaims.Line line, String to) {
        if (!gm.gate().holds(speaker(line, to), Node.OBSERVE_SELF)) return null;
        JsonObject out = new JsonObject();
        for (String k : new String[]{"dimension", "x", "y", "z"}) if (line.where().has(k)) out.add(k, line.where().get(k));
        ServerPlayer p = Logins.player(gm.server(), line.person());
        HitResult hit = p == null ? null : Observe.crosshair(p,
                gm.gate().holds(speaker(line, to), Node.OBSERVE_PLAYERS));
        if (hit == null) return out;
        JsonObject look = Observe.lookingAt(p, hit);
        // Whose work it is is a look at the world (changes, scope list), a right of its own.
        if (hit instanceof EntityHitResult e
                && gm.gate().holds(speaker(line, to), Node.OBSERVE_WORLD)) {
            String scope = scopeOf(e.getEntity());
            if (scope != null) look.addProperty("scope", scope);
        }
        out.add("looking_at", look);
        return out;
    }

    /** The most chat lines a line carries with it ({@link #chat}), and how many of the latest are looked through for them. */
    static final int CHAT_LINES = 5, CHAT_READ = 50;

    /** Whether a line came though it called nobody: the person was talking to the game master, or nobody else is here. */
    public static boolean uncalled(String via) {
        return "conversation".equals(via) || "alone".equals(via);
    }

    /**
     * What others said in the open chat between the person's line before and this one, oldest first ({@code player}, {@code uuid},
     * {@code text}, {@code time}), for a line that came without calling the game master ({@link #uncalled}): it may answer one of those instead, and
     * only what was said before it can tell. Empty for a line that called. Only from people the game master may hear, and while a
     * conversation stays open; none for a mind that may not read events.
     */
    public JsonArray chat(LineClaims.Line line, String to) {
        List<JsonObject> found = new ArrayList<>();
        if (uncalled(line.via()) && gm.gate().holds(speaker(line, to), Node.KNOWLEDGE)) {
            var agent = gm.minds().hostAgent();
            long since = System.currentTimeMillis() - ua.zentix.almighty.feed.Addressing.conversationMs();
            boolean itself = true;
            for (JsonObject e : gm.streams().latest("chat", CHAT_READ)) {
                UUID who = ua.zentix.almighty.platform.Uuids.parse(JsonFields.string(e, "uuid"));
                if (who == null || e.get("time").getAsLong() < since || found.size() == CHAT_LINES) break;
                if (who.equals(line.person())) {
                    // The newest of theirs is this line's own copy.
                    if (!itself) break;
                    itself = false;
                    continue;
                }
                String name = JsonFields.string(e, "player");
                if (gm.bots().isBotName(name) || !ua.zentix.almighty.policy.Nodes.covers(who, gm.policies().current().floor(agent))) continue;
                JsonObject o = new JsonObject();
                o.addProperty("player", name);
                o.addProperty("uuid", who.toString());
                o.addProperty("text", JsonFields.string(e, "text"));
                o.add("time", e.get("time"));
                found.addFirst(o);
            }
        }
        JsonArray out = new JsonArray();
        found.forEach(out::add);
        return out;
    }

    /** The scope whose work made this entity (a bot's own, or that of the change that summoned it), or null: none, or gone. */
    private String scopeOf(Entity e) {
        Bot bot = e instanceof ServerPlayer p ? gm.bots().of(p) : null;
        JsonObject change = bot != null ? null : gm.journal().describe(Journal.changeOf(e));
        String path = bot != null ? bot.scope : change == null ? null : JsonFields.string(change, "scope");
        return path != null && gm.scopes().exists(path) ? gm.scopes().opened(path) : null;
    }

    /**
     * Whose authority a call carries, for a note it writes to a mind: a mind's call, whose request it serves and the mind's owner; an
     * agent's, the person its ticket names, else the agent at its floor; an in-process call, nobody (the receiving mind's
     * owner).
     */
    public List<Gate.Actor> actors(Caller c) {
        // A writer's limits travel with its words: its opener agent and drops for a mind, its own agent otherwise.
        if (c.mind() != null) {
            Minds.Caps caps = gm.minds().caps(c.mind());
            List<Gate.Actor> out = new ArrayList<>();
            List<Gate.Actor> by = new ArrayList<>(c.acts() != null ? c.acts() : gm.minds().acting(c.mind()));
            if (caps != null && (by.isEmpty() || caps.owner().person() != null && !by.contains(caps.owner()))) by.addFirst(caps.owner());
            for (Gate.Actor a : by) out.add(caps == null ? a : caps.through(a));
            return out;
        }
        if (c.agent() == null) return List.of();
        List<Gate.Actor> by = c.acts() != null && !c.acts().isEmpty() ? c.acts() : List.of(c.requester() == null ? Gate.Actor.FLOOR : new Gate.Actor(c.requester(), gm.people().nameOf(c.requester())));
        return by.stream().map(a -> a.through(Set.of(c.name()), Set.of())).toList();
    }

    /**
     * The agents that bound a call, its own and those whose words it is on, for a lasting thing it makes ({@code Doer.via}): all but {@code carried}, the
     * one that thing names as its agent itself (a rule's is the opener of the mind that made it, not the host).
     */
    public Set<String> limits(Caller c, String carried) {
        Set<String> out = new java.util.TreeSet<>();
        for (Gate.Actor a : actors(c)) out.addAll(a.via());
        if (c.agent() != null) out.add(c.name());
        out.remove(carried);
        return out;
    }
}
