package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The {@code rights} method: every right somebody has, in one form wherever it was written: {@code who}, {@code what} (kinds, or a
 * role), {@code where}, {@code how_much}, {@code until}, {@code by} and {@code source}, and {@code end}: the path of {@code file}
 * that ends it sooner, for whoever could have given it. The five places it is read from (the defaults with the profile and
 * the policy, a role given to a player, a right lifted for a role, a person's consent, a permission plugin) stay apart:
 * they differ in who may write them and where they live.
 */
public final class HeldRights {
    public static final String ROLES = "rights/roles/", LIFTS = "rights/lifts/";
    /** {@link Nodes#roleSource} of a role given with {@code role}. */
    private static final String GIVEN_ROLE = "role given to a player";
    private final GmServer gm;

    public HeldRights(GmServer gm) {
        this.gm = gm;
    }

    /**
     * {@code rights {player}}: what that player has, for themselves, and for whoever may see players; a consent only for its two sides
     * and the owner. {@code rights {given}}: what was given and still holds ({@code roles}, {@code lifts}, or all with the consents), for
     * whoever may see players. {@code looked}: the profile found for {@code player} off the server thread, or null.
     */
    public JsonObject read(Args a, GameProfile looked) throws RpcException {
        UUID player = null;
        String name = null;
        if (a.has("player")) {
            GameProfile p = gm.people().person(a.string("player"));
            if (p == null && Logins.check() == Logins.Check.NONE) p = looked;
            if (p == null) throw RpcException.notFound(gm.people().nobody(a.string("player")));
            player = Mc.id(p);
            name = Mc.name(p);
        }
        boolean owner = a.caller().agent() == null || gm.gate().rights(a.caller(), a.raw()).owner();
        JsonObject out = new JsonObject();
        JsonArray rights = new JsonArray();
        if (player == null) {
            gm.gate().require(a.caller(), a.raw(), Node.OBSERVE_PLAYERS, "the rights given to others");
            String form = a.string("given", "all");
            if (!List.of("roles", "lifts", "all").contains(form)) throw RpcException.badRequest("given: roles, lifts or all");
            if (!form.equals("lifts")) gm.roles().given().forEach((id, g) -> rights.add(role(g, id)));
            String kind = a.string("kind", null);
            if (!form.equals("roles")) for (Roles.KindGrant g : gm.roles().kindGrants()) if (kind == null || kind.equals(bare(g))) rights.add(lift(g));
            if (form.equals("all")) for (Grants.Grant g : gm.grants().all().values()) if (g.live(now()) && side(a, g, owner)) rights.add(consent(g));
        } else {
            if (!player.equals(a.caller().requester())) gm.gate().require(a.caller(), a.raw(), Node.OBSERVE_PLAYERS, "the rights of another player");
            out.addProperty("player", name);
            Role role = Nodes.role(player);
            Roles.Grant given = gm.roles().grant(player);
            // The role they act with, unless it is the given one below, which holds also while another stands above it.
            if (given == null || !Nodes.roleSource(player).equals(GIVEN_ROLE)) {
                JsonObject held = new JsonObject();
                held.addProperty("who", name);
                held.addProperty("what", "role " + role.id());
                held.addProperty("source", Nodes.roleSource(player));
                rights.add(held);
            }
            if (given != null) rights.add(role(given, player));
            if (role == Role.OWNER) out.addProperty("note", "an owner holds every right: no row takes one from them");
            else rows(rights, a, player, role);
            for (Grants.Grant g : gm.grants().of(player)) if (side(a, g, owner)) rights.add(consent(g));
        }
        out.add("rights", rights);
        return out;
    }

    private long now() {
        return gm.rights().now();
    }

    private static boolean side(Args a, Grants.Grant g, boolean owner) {
        String mind = a.caller().mind();
        return owner || g.grantorId().equals(a.caller().requester()) || mind != null && ua.zentix.almighty.scope.ScopePaths.within("mind:" + mind, g.grantee());
    }

    /** Whether they hold a kind of the table by another way still, whatever agent they ask. */
    boolean holds(UUID player, Role role, String key) {
        var s = new RightsTable.Subject(role, player, Identity.verified(player), ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get(), Role.OWNER, 0);
        return gm.rights().table().own(s, key, null, now());
    }

    /** The table's rows for them, those that differ in nothing but the kind as one, then what a permission plugin says of them. */
    private void rows(JsonArray out, Args a, UUID player, Role role) {
        String agent = a.caller().name();
        Role ceiling = a.caller().agent() == null ? Role.OWNER : gm.policies().current().ceiling(agent);
        var s = new RightsTable.Subject(Role.min(role, ceiling), player, Identity.verified(player), agent, ceiling, 0);
        Map<JsonObject, JsonArray> kinds = new LinkedHashMap<>();
        RightsTable table = gm.rights().table();
        for (RightsTable.Row r : table.applying(s, null, now())) {
            String by = r.source().startsWith(RightsCompiler.GIVEN) ? r.source().substring(RightsCompiler.GIVEN.length()) : null;
            JsonObject o = RightsView.shape(r);
            if (by != null) {
                o.addProperty("by", by);
                o.addProperty("source", "lifted for a role");
                o.addProperty("end", LIFTS + kind(r.kind()));
            }
            if (r.until() > 0) o.addProperty("until", at(r.until()));
            kinds.computeIfAbsent(o, k -> new JsonArray()).add(kind(r.kind()));
        }
        for (String kind : table.pluginKinds(s)) {
            JsonObject o = new JsonObject();
            o.addProperty("who", Nodes.nameOf(player) == null ? player.toString() : Nodes.nameOf(player));
            if (!table.pluginAllows(s, kind)) o.addProperty("refused", true);
            o.addProperty("source", RightsTable.PLUGIN);
            kinds.computeIfAbsent(o, k -> new JsonArray()).add(kind(kind));
        }
        kinds.forEach((o, what) -> {
            JsonObject right = new JsonObject();
            right.add("who", o.get("who"));
            right.add("what", what.size() == 1 ? what.get(0) : what);
            for (Map.Entry<String, JsonElement> e : o.entrySet()) if (!e.getKey().equals("who")) right.add(e.getKey(), e.getValue());
            out.add(right);
        });
    }

    JsonObject role(Roles.Grant g, UUID player) {
        String name = Nodes.nameOf(player) != null ? Nodes.nameOf(player) : g.name().isEmpty() ? player.toString() : g.name();
        return given(name, "role " + g.role().id(), null, g.until(), g.by(), GIVEN_ROLE, ROLES + name);
    }

    JsonObject lift(Roles.KindGrant g) {
        return given(g.role().id() + " and up", bare(g), null, g.until(), g.by(), "lifted for a role", LIFTS + bare(g));
    }

    /** What a consent lets its grantee do to the person, where, until when. */
    JsonObject consent(Grants.Grant g) {
        JsonArray what = new JsonArray();
        g.kinds().stream().sorted().forEach(what::add);
        String where = "on " + g.grantor() + (g.zone() != null ? ", inside zone " + g.zone() : g.box() != null ? ", inside a box of their own" : "");
        return given(g.grantee(), what, where, g.until(), g.grantor(), "consent", g.path());
    }

    private JsonObject given(String who, Object what, String where, long until, String by, String source, String end) {
        JsonObject o = new JsonObject();
        o.addProperty("who", who);
        if (what instanceof JsonElement e) o.add("what", e);
        else o.addProperty("what", (String) what);
        if (where != null) o.addProperty("where", where);
        if (until > 0) o.addProperty("until", at(until));
        if (!by.isEmpty()) o.addProperty("by", by);
        o.addProperty("source", source);
        o.addProperty("end", end);
        return o;
    }

    /** What a lift is of: an effect kind, or a method node's id. */
    public static String bare(Roles.KindGrant g) {
        return g.node().startsWith(Roles.EFFECT) ? g.node().substring(Roles.EFFECT.length()) : g.node();
    }

    private static String kind(String key) {
        return key.startsWith(Node.KIND) ? key.substring(Node.KIND.length()) : key;
    }

    private String at(long millis) {
        return Instant.ofEpochMilli(millis).atZone(gm.policies().current().timezone()).toOffsetDateTime().withNano(0).toString();
    }
}
