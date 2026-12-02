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

    private static String who(RightsTable.Who w) {
        if (w instanceof RightsTable.AtLeast a) return a.role().id() + " and up";
        if (w instanceof RightsTable.Below b) return "below " + b.role().id();
        if (w instanceof RightsTable.Player p) return "player " + p.id();
        if (w instanceof RightsTable.Unasked u) return u.agent() == null ? "any agent unasked" : "agent " + u.agent() + " unasked";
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
