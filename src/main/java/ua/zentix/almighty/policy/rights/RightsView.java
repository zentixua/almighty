package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.effect.Effect;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The rights table as one view (principle 6): the compiled rows that apply to a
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
        if (r.until() > 0) b.append(" | until ").append(Instant.ofEpochMilli(r.until()));
        return b.toString();
    }

    /** The same row as fields, all but its kind and its end: {@code who}, {@code refused}, {@code asks}, {@code where}, {@code how_much}, {@code source}. */
    static JsonObject shape(RightsTable.Row r) {
        JsonObject o = new JsonObject();
        o.addProperty("who", who(r.who()));
        if (r.grant() == RightsTable.Grant.REFUSE) o.addProperty("refused", true);
        if (r.ask() != null) o.addProperty("asks", r.ask().whom() + " " + r.ask().when().replace('_', ' '));
        if (!(r.where() instanceof RightsTable.Anywhere)) o.addProperty("where", where(r.where()));
        if (r.howMuch() != null) {
            RightsTable.HowMuch h = r.howMuch();
            o.addProperty("how_much", h.counter() + " " + h.n() + (h.windowMs() > 0 ? " per " + h.windowMs() / 60_000 + " min" : ""));
        }
        o.addProperty("source", r.source());
        return o;
    }

    /**
     * Lifted defaults that concern every player whatever their source: chat buttons that act as whoever clicks
     * ({@code speak.clicks}) and what undo cannot restore running without the owner's word ({@code undoable.none}).
     */
    static final Set<String> ALWAYS_TOLD = Set.of(ContentLimits.CLICKS,
            Effect.UNRESTORABLE);

    /**
     * Method nodes that protect players: seeing where they are and what they see, reading their lines to the
     * game master beyond those delivered to the reader, undoing what was made for
     * them, and bots looking like them. Lowered below the mod's own default (the owner's rights files, a click grant, a
     * permission plugin's value: {@code Nodes.pluginLifts} reads this same list), they concern every player.
     */
    public static final List<Node> PROTECTING = List.of(Node.OBSERVE_PLAYERS,
            Node.OBSERVE_LINES, Node.UNDO_ANY, Node.BOTS_DISGUISE);

    /**
     * What concerns one player (principle 7: a lifted default is seen by the players it affects): every grant of
     * a kind others may use on them ({@code others.*}), whoever it is for, the disguise row, {@code speak.clicks} and
     * {@code undoable.none} lifted below the owner (a bot may look like a player), a {@link #PROTECTING} node
     * granted below its mod default, and every grant lifted for this player's own subject by a click grant
     * ({@code grant by …}); each as {class, kind, who, source}. Rows in the table's order. A permission plugin's values
     * are not rows: {@code Nodes.pluginLifts} adds them.
     */
    public static List<String[]> concerning(RightsTable t, RightsTable.Subject s, long now) {
        List<String[]> out = new ArrayList<>();
        for (RightsTable.Row r : t.rows()) {
            if (r.grant() != RightsTable.Grant.ALLOW || r.until() != 0 && now >= r.until()) continue;
            Node protecting = protecting(r);
            if (r.kind().startsWith("others.")) out.add(new String[]{"others", r.kind(), who(r.who()), r.source()});
            else if (protecting != null) out.add(new String[]{"others", protecting.id(), who(r.who()), r.source()});
            else if (ALWAYS_TOLD.contains(r.kind()) && lifted(r)) out.add(new String[]{"others", r.kind(), who(r.who()), r.source()});
            else if (r.source().startsWith(RightsCompiler.GIVEN) && r.who().matches(s)) out.add(new String[]{"lifted", r.kind(), who(r.who()), r.source()});
        }
        return out;
    }

    /**
     * What a joining player is told of (principle 7: "a lifted default can be seen by the players it affects"), of
     * {@link #concerning} and of what a permission plugin gives ({@code Nodes.pluginLifts}): the disguise, {@code
     * speak.clicks} and {@code undoable.none} rows lifted below the owner, {@code observe.players} and {@code undo.any}
     * lowered below the mod's default (a rights file or a click grant), and grants of {@code others.*} that are not a
     * shipped profile's own defaults (the owner's copy of a profile, a click grant, a zone's {@code agent_may}); each
     * as {kind, who, source}. Empty when every default holds.
     */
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
     * The {@link #PROTECTING} node an allowing row grants below the mod's own default, or null: the row's
     * {@code who} reaches a role below the mod's default (a rights file lowering it, a click grant), a single player or
     * an agent. The owner's row is no lift.
     */
    private static Node protecting(RightsTable.Row r) {
        for (Node n : PROTECTING) {
            if (!r.kind().equals(n.kind())) continue;
            Role mod = MethodDefaults.builtIn(n);
            if (r.who() instanceof RightsTable.AtLeast a) return a.role().atLeast(mod) ? null : n;
            return lifted(r) ? n : null;
        }
        return null;
    }

    /** A grant below the owner: who it reaches is not the owner alone (the owner holds every row anyway). */
    private static boolean lifted(RightsTable.Row r) {
        return !(r.who() instanceof RightsTable.AtLeast a && a.role() == Role.OWNER);
    }

    static String who(RightsTable.Who w) {
        if (w instanceof RightsTable.AtLeast a) return a.role().id() + " and up";
        if (w instanceof RightsTable.Below b) return "below " + b.role().id();
        if (w instanceof RightsTable.Unasked) return "any agent unasked";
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
