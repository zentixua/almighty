package ua.zentix.almighty.scope;

import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.ChatActions;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Which artifacts a scope holds, read from the stamps they carry: rules (their creator's scope), jobs, bots and their
 * programs, prepared areas and chat buttons. Each holder lists them and removes them on a stop; minds join by
 * {@link Scopes#join} until WP3 registers their holder. Server thread.
 */
public final class ScopeHolders {
    private ScopeHolders() {}

    public static void register(GmServer gm, Scopes scopes) {
        scopes.hold(Scopes.Kind.RULE, holder(() -> gm.rules().scoped(), (in, why) -> {
            // Its open minute-change closes too, so scope undo reverts the rule's writes at once.
            List<String> removed = gm.rules().removeIn(in, why);
            gm.closeRuleChanges(in);
            return removed;
        }));
        scopes.hold(Scopes.Kind.JOB, holder(() -> gm.jobs().scoped(), (in, why) -> gm.jobs().cancelIn(in)));
        scopes.hold(Scopes.Kind.BOT, holder(() -> gm.bots().scoped(false), (in, why) -> gm.bots().removeIn(in, why)));
        scopes.hold(Scopes.Kind.PROGRAM, holder(() -> gm.bots().scoped(true), (in, why) -> gm.bots().cancelProgramsIn(in, why)));
        scopes.hold(Scopes.Kind.AREA, holder(() -> gm.areas().scoped(), (in, why) -> gm.areas().releaseIn(in)));
        scopes.hold(Scopes.Kind.BUTTON, holder(ChatActions::scoped, (in, why) -> ChatActions.expireIn(in)));
    }

    private interface Stop {
        List<String> stop(Predicate<String> in, String why);
    }

    private static Scopes.Holder holder(java.util.function.Supplier<Map<String, String>> live, Stop stop) {
        return new Scopes.Holder() {
            @Override
            public Map<String, String> live() {
                return live.get();
            }

            @Override
            public List<String> stop(Predicate<String> in, String why) {
                return stop.stop(in, why);
            }
        };
    }
}
