package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The rights table as one view (E2.13, ADR-1 "one view shows it"; principle 6): the compiled rows that apply to a
 * subject (a player, a role, an agent unasked), optionally for one kind, each with what it does, where, how much, its
 * {@code source} and {@code until}. {@code /almighty rights} prints it; {@code status {rows: true}} returns it in
 * {@code rights.rows}. A permission plugin's per-player values are read at evaluation, not compiled, so they are not
 * rows here ({@code /almighty check} shows the decision with them).
 */
public final class RightsView {
    private RightsView() {}

    /** One row in words: {@code grant|refuse|ask <whom>|amount} kind, who, where, how much, source, until. */
    public static String line(RightsTable.Row r) {
        StringBuilder b = new StringBuilder();
        if (r.grant() != null) b.append(r.grant() == RightsTable.Grant.ALLOW ? "grant " : "refuse ");
        else if (r.ask() != null) b.append("ask ").append(r.ask().whom()).append(' ').append(r.ask().when().replace('_', ' ')).append(' ');
        else if (r.howMuch() != null) b.append("amount ");
        b.append(r.kind());
        b.append(" | who ").append(who(r.who()));
        b.append(" | where ").append(where(r.where()));
        if (r.howMuch() != null) {
            RightsTable.HowMuch h = r.howMuch();
            b.append(" | ").append(h.type()).append(' ').append(h.counter()).append(' ').append(h.n());
            if (h.windowMs() > 0) b.append(" per ").append(h.windowMs() / 60_000).append(" min");
        }
        b.append(" | source ").append(r.source());
        if (r.until() > 0) b.append(" | until ").append(java.time.Instant.ofEpochMilli(r.until()));
        return b.toString();
    }

    /**
     * Lifted defaults that concern every player whatever their source (G35): chat buttons that act as whoever clicks
     * ({@code speak.clicks}) and what undo cannot restore running without the owner's word ({@code undoable.none}).
     */
    static final java.util.Set<String> ALWAYS_TOLD = java.util.Set.of(ua.zentix.almighty.policy.ContentLimits.CLICKS,
            ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE);

    /**
     * Method nodes that protect players (G55, G83): seeing where they are and what they see, reading their lines to the
     * game master beyond those delivered to the reader (C3), undoing what was made for
     * them, and bots looking like them. Lowered below the mod's own default (the owner's rights files, a click grant, a
     * permission plugin's value: {@code Nodes.pluginLifts} reads this same list), they concern every player.
     */
    public static final List<ua.zentix.almighty.policy.Node> PROTECTING = List.of(ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS,
            ua.zentix.almighty.policy.Node.OBSERVE_LINES, ua.zentix.almighty.policy.Node.UNDO_ANY, ua.zentix.almighty.policy.Node.BOTS_DISGUISE);

    /**
     * What concerns one player (E10.1, principle 7: a lifted default is seen by the players it affects): every grant of
     * a kind others may use on them ({@code others.*}), whoever it is for, the disguise row, {@code speak.clicks} and
     * {@code undoable.none} lifted below the owner (E10.2: a bot may look like a player; G35), a {@link #PROTECTING} node
     * granted below its mod default (G55), and every grant lifted for this player's own subject by a click grant
     * ({@code grant by …}); each as {class, kind, who, source}. Rows in the table's order. A permission plugin's values
     * are not rows: {@code Nodes.pluginLifts} adds them.
     */
    public static List<String[]> concerning(RightsTable t, RightsTable.Subject s, long now) {
        List<String[]> out = new ArrayList<>();
        for (RightsTable.Row r : t.rows()) {
            if (r.grant() != RightsTable.Grant.ALLOW || r.until() != 0 && now >= r.until()) continue;
            ua.zentix.almighty.policy.Node protecting = protecting(r);
            if (r.kind().startsWith("others.")) out.add(new String[]{"others", r.kind(), who(r.who()), r.source()});
            else if (protecting != null) out.add(new String[]{"others", protecting.id(), who(r.who()), r.source()});
            else if (ALWAYS_TOLD.contains(r.kind()) && lifted(r)) out.add(new String[]{"others", r.kind(), who(r.who()), r.source()});
            else if (r.source().startsWith("grant by ") && r.who().matches(s)) out.add(new String[]{"lifted", r.kind(), who(r.who()), r.source()});
        }
        return out;
    }

    /**
     * The rows a joining player is told of (E10.2, principle 7: "a lifted default can be seen by the players it
     * affects"): of {@link #concerning}, the disguise, {@code speak.clicks} and {@code undoable.none} rows lifted below
     * the owner, {@code observe.players} and {@code undo.any} lowered below the mod's default (G55: a rights file or a
     * click grant), and grants of {@code others.*} that are not a shipped profile's own defaults (the owner's copy of a
     * profile, a click grant, a zone's {@code agent_may}; G35); each as {kind, who, source}. A permission plugin's
     * {@code others.*} kinds and protecting nodes given to players online are added by {@code Gate.liftedForJoin}
     * ({@code Nodes.pluginLifts}, G55). Empty when every default holds.
     */
    public static List<String[]> liftedForJoin(RightsTable t, RightsTable.Subject s, long now) {
        return toldAtJoin(concerning(t, s, now));
    }

    /** Of {@code concerning} rows ({class, kind, who, source}), those told at join, as {kind, who, source}. */
    public static List<String[]> toldAtJoin(List<String[]> concerning) {
        List<String[]> out = new ArrayList<>();
        for (String[] r : concerning) {
            if (!r[0].equals("others")) continue;
            boolean shipped = r[3].startsWith("profile ") && !r[3].endsWith(RightsCompiler.OWNER_COPY);
            if (r[1].equals("bots.disguise") || ALWAYS_TOLD.contains(r[1]) || !shipped) out.add(new String[]{r[1], r[2], r[3]});
        }
        return out;
    }

    /**
     * The {@link #PROTECTING} node an allowing row grants below the mod's own default (G55), or null: the row's
     * {@code who} reaches a role below the mod's default (a rights file lowering it, a click grant), a single player or
     * an agent. The owner's row is no lift.
     */
    private static ua.zentix.almighty.policy.Node protecting(RightsTable.Row r) {
        for (ua.zentix.almighty.policy.Node n : PROTECTING) {
            if (!r.kind().equals(RightsCompiler.node(n))) continue;
            ua.zentix.almighty.policy.Role mod = MethodDefaults.builtIn(n);
            if (r.who() instanceof RightsTable.AtLeast a) return a.role().atLeast(mod) ? null : n;
            return lifted(r) ? n : null;
        }
        return null;
    }

    /** A grant below the owner: who it reaches is not the owner alone (the owner holds every row anyway). */
    private static boolean lifted(RightsTable.Row r) {
        return !(r.who() instanceof RightsTable.AtLeast a && a.role() == ua.zentix.almighty.policy.Role.OWNER);
    }

    static String who(RightsTable.Who w) {
        if (w instanceof RightsTable.AtLeast a) return a.role().id() + " and up";
        if (w instanceof RightsTable.Below b) return "below " + b.role().id();
        if (w instanceof RightsTable.Player p) return "player " + p.id();
        if (w instanceof RightsTable.Unasked u) return u.agent() == null ? "any agent unasked" : "agent " + u.agent() + " unasked";
        if (w instanceof RightsTable.ForAgent f) return f.role().id() + " and up through agent " + f.agent();
        if (w instanceof RightsTable.ForMind m) return m.role().id() + " and up through mind " + m.mind() + " of agent " + m.agent();
        return String.valueOf(w);
    }

    private static String where(RightsTable.Where w) {
        if (w instanceof RightsTable.Anywhere) return "anywhere";
        if (w instanceof RightsTable.Meets m) return "meeting zone " + m.z().name();
        if (w instanceof RightsTable.Inside i) return "inside zone " + i.z().name();
        return String.valueOf(w);
    }

    /** The lines of every row that applies to {@code s} (for {@code kind}, or all when null), in the table's order. */
    public static List<String> lines(RightsTable t, RightsTable.Subject s, String kind, long now) {
        List<String> out = new ArrayList<>();
        for (RightsTable.Row r : t.applying(s, kind, now)) out.add(line(r));
        return out;
    }

    /** The same rows as JSON objects: {@code row} (the line), {@code kind}, {@code source}, {@code until} when set. */
    public static JsonArray json(RightsTable t, RightsTable.Subject s, String kind, long now) {
        JsonArray out = new JsonArray();
        for (RightsTable.Row r : t.applying(s, kind, now)) {
            JsonObject o = new JsonObject();
            o.addProperty("row", line(r));
            o.addProperty("kind", r.kind());
            o.addProperty("source", r.source());
            if (r.until() > 0) o.addProperty("until", r.until());
            out.add(o);
        }
        return out;
    }
}
