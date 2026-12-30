package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Whose rule takes a person's line: the one router of people's lines ({@link #take}). For a line on {@code player/<p>} the
 * claiming rules that match ({@code claim}, ordered by {@code priority}, ties to the newest) are tried in turn, and the first
 * whose {@code when} holds and whose actions succeed takes it; other rules get a copy, as any stream event ({@link Rules#tick}).
 * The owner's default route is a claiming rule shipped as a file ({@link RuleFiles}: {@code default-route.json},
 * priority -1000). Nobody taking a line is the caller's to tell the person (never silent, never double). Server thread.
 */
public final class LineClaims {
    private final Rules rules;

    LineClaims(Rules rules) {
        this.rules = rules;
    }

    /**
     * A person's line as a claiming rule hands it on: who, the line's seq on {@code player/<p>}, its ticket, text,
     * how it came ({@code via}) and where they stood.
     */
    public record Line(UUID person, String name, long seq, String ticket, String text, String via, JsonObject where) {}

    /**
     * Who took a line: the rule (its name or {@code #id}) and the delivery its deliver made (null: it took the line
     * without handing it to a mind); or nobody ({@code rule} null), with why ({@code nobody}: {@code route} when no
     * claiming rule matched, {@code host}, {@code mind}, else {@code error}) and the last error.
     */
    public record Taken(String rule, String delivery, String mind, String nobody, String error) {}

    /** The claiming rules that may take a line on {@code stream}, in order: highest priority first, ties to the newest. */
    private List<Rule> claimers(String stream, UUID person) {
        List<Rule> out = new ArrayList<>();
        String lower = stream.toLowerCase(Locale.ROOT);
        for (Rule r : rules.ordered()) {
            if (!r.spec.claim() || r.off != null || !(r.spec.trigger() instanceof Trigger.Stream s)) continue;
            if (Trigger.bind(s.pattern(), lower) == null) continue;
            // The owner's rule files are never released (a release kept under the name of an earlier rule does not count).
            if (person != null && r.spec.file() == null && rules.released(r.label()).contains(person)) continue;
            // A claim that stands on the person's join holds only while their lines grant lives.
            if (!r.claimHeld()) continue;
            out.add(r);
        }
        return out;
    }

    /**
     * A person joined again (a new {@code lines} grant, their own click): the claims on their lines that this grant
     * reaches ({@code covers}: its creator acts where the new grant's grantee is) take them again if they had taken
     * their lines back from them ({@link #release}, {@link #left}), so a leave and a new join of the same game hears them
     * again; a join of another game never undoes a take-back from this one. Returns how many. Server thread.
     */
    public int joined(UUID person, String name, Predicate<Declarative.Creator> covers) {
        if (person == null || name == null) return 0;
        String stream = "player/" + name.toLowerCase(Locale.ROOT);
        int n = 0;
        for (Rule r : rules.ordered()) {
            if (!r.spec.claim() || r.off != null || r.spec.file() != null || !(r.spec.trigger() instanceof Trigger.Stream s)) continue;
            if (Trigger.bind(s.pattern(), stream) == null || !rules.released(r.label()).contains(person)) continue;
            if (!r.byGrant || !covers.test(r.spec.creator())) continue;
            rules.unrelease(r.label(), person);
            n++;
        }
        return n;
    }

    /**
     * The mind the line on {@code stream} would go to (the first claiming rule whose {@code when} holds: its first
     * deliver, filled), or null: named on the line before it is appended, so the stream's reader knows whose it is.
     * {@code event}: the line's fields with {@code stream}. Server thread.
     */
    public String target(String stream, JsonObject event, UUID person) {
        for (Rule r : claimers(stream, person)) {
            Trigger.Stream s = (Trigger.Stream) r.spec.trigger();
            JsonObject f = Rules.fields(event, Trigger.bind(s.pattern(), stream.toLowerCase(Locale.ROOT)));
            try {
                if (!r.sees(f)) continue;
            } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
                // It will fail the same way when it is asked to take the line, which then goes to the next.
                continue;
            }
            for (Declarative.Action a : r.spec.decl().actions("deliver")) {
                try {
                    String mind = Declarative.fill(a.target(), f, true).substring(5).toLowerCase(Locale.ROOT);
                    return person == null ? mind : rules.guard.taker(mind, person, stream.substring("player/".length()));
                } catch (Declarative.Unsafe e) {
                    return null;
                }
            }
            return null;
        }
        return null;
    }

    /**
     * The one taker of a person's line (exactly one): the claiming rules matching
     * {@code stream} in order ({@link #claimers}); the first whose {@code when} holds and whose actions all succeed
     * takes it, its deliver handing the line on with the person's ticket. A claimer whose actions fail passes it to the
     * next, also when it first had to wait for a name. Nobody: {@link Taken#rule} null, and the caller tells the person.
     * {@code event}: the line as appended; {@code taken}: told once, at once unless a claimer waits. Server thread.
     */
    public void take(String stream, JsonObject event, Line line, Consumer<Taken> taken) {
        take(stream, event, line, new HashSet<>(), "route", null, taken);
    }

    private void take(String stream, JsonObject event, Line line, Set<Long> tried, String nobody, String error,
                      Consumer<Taken> taken) {
        for (Rule r : claimers(stream, line.person())) {
            if (!tried.add(r.id)) continue;
            Trigger.Stream s = (Trigger.Stream) r.spec.trigger();
            JsonObject f = Rules.fields(event, Trigger.bind(s.pattern(), stream.toLowerCase(Locale.ROOT)));
            Rule.Fired fired = r.fire(null, f, line, late -> {
                if (late.done()) taken.accept(new Taken(r.label(), late.delivery(), late.mind(), null, null));
                else take(stream, event, line, tried, late.nobody() != null ? late.nobody() : "error", late.error(), taken);
            });
            if (fired.waits()) return;
            if (fired.done()) {
                taken.accept(new Taken(r.label(), fired.delivery(), fired.mind(), null, null));
                return;
            }
            if (fired.matched()) {
                nobody = fired.nobody() != null ? fired.nobody() : "error";
                error = fired.error();
            }
        }
        taken.accept(new Taken(null, null, null, nobody, error));
    }

    /**
     * The rules that claim a person's lines ({@code /gm who}, a line's {@code touching}), each {@code [rule, on, creator,
     * priority, "owner" for the owner's rule files else "", the creator's mind or ""]}, highest first;
     * those the person took their lines back from are left out.
     */
    public List<String[]> claiming(UUID person, String name) {
        List<String[]> out = new ArrayList<>();
        for (Rule r : claimers("player/" + name, person)) {
            out.add(new String[] {r.label(), r.spec.on(), r.spec.creator().describe(), String.valueOf(r.spec.priority()),
                    r.spec.file() != null ? "owner" : "", r.spec.creator().mind() != null ? r.spec.creator().mind() : ""});
        }
        return out;
    }

    /**
     * A person takes their lines back from a claiming rule (their consent: always allowed, {@code /gm who}): the rule
     * no longer claims this person's lines; others' stay as they were. False when no such rule claims them, or it is
     * the owner's own rule file (the default route): taking a line away from every mind would leave the person unheard,
     * with nothing to give it back.
     */
    public boolean release(String rule, UUID person, String name) {
        for (Rule r : claimers("player/" + name, person)) {
            if (!r.label().equals(rule) || r.spec.file() != null) continue;
            rules.state(r.spec).release(r.label(), person);
            return true;
        }
        return false;
    }

    /**
     * A person left a game or mind ({@code /gm leave}, {@code Grants.onLeave}): every claiming rule made in
     * {@code target} (a scope path) or below it no longer takes their lines, as if they had taken them back
     * ({@link #release}); rules made elsewhere and other people's lines stay. Repeated calls change nothing more.
     * Returns how many rules let go. Server thread.
     */
    public int left(UUID person, String name, String target) {
        if (person == null || name == null || target == null) return 0;
        int n = 0;
        for (Rule r : claimers("player/" + name, person)) {
            String scope = r.spec.creator().scope();
            if (scope == null || !(scope.equals(target) || scope.startsWith(target + "/"))) continue;
            rules.state(r.spec).release(r.label(), person);
            n++;
        }
        return n;
    }
}
