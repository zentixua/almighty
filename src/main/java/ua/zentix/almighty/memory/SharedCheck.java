package ua.zentix.almighty.memory;

/**
 * The server's check on every agreement that would reach other players, run by {@link Memory#share} and
 * {@link Memory#consolidate} before anything with scope {@code players} or {@code server} is stored. What fails is
 * stored as the requester's own agreement (scope {@code self}); nothing is dropped.
 *
 * <p>Rule 0 of the memory study's E4, and the only rule code can keep (ADR-11): a secret request's agreement is never
 * shared, not even with the players it names. The flag is the agent's ({@code keep_private}, {@link Privacy}). What
 * the agreement says (a private reason, a personal fact, a name told only to the GM, a quote) is a judgement of
 * language: the study's RU/EN stems for it are gone (E7.7), and a harness that wants a check reads it with a model
 * before writing (the shipped runner's optional agreement gate, its {@code agreement_gate} setting). In the spike's
 * replay of 283 agreements (SPIKE-words Q11) such a gate shared 10 leaks against the stems' 11 and held back 53 needed
 * agreements against 58. The guarantee is one-sided: a secret request's agreement stays its requester's; what passes
 * is not proven harmless.
 */
public final class SharedCheck {
    private SharedCheck() {}

    /** The text to store, its final scope, and why it changed (null: unchanged). */
    public record Result(String text, Memory.Scope scope, String why) {
        public boolean kept() {
            return scope == Memory.Scope.SELF;
        }
    }

    /** The check of one agreement. {@code scope} {@code self} passes unchanged; {@code secret}: its request is a secret. */
    public static Result check(String text, Memory.Scope scope, boolean secret) {
        String t = text == null ? "" : text.strip();
        if (scope != Memory.Scope.SELF && secret) return new Result(t, Memory.Scope.SELF, "secret request");
        return new Result(t, scope, null);
    }
}
