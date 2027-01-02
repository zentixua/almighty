package ua.zentix.almighty.flow;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.query.Condition;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * One run of a {@link Flow}: {@link #tick} is called once a tick until it answers true. What it did not wait for happens within
 * the first call, in order, so a program without waits is done at once.
 *
 * <p>Its brake: at most one round of a loop ends per tick, so a tick never does more than the steps as they are written.
 * How long a run may last, what a tick of it may cost and when it is paused are its host's (no {@link #tick}: it stands
 * still, its waits too). It ends once and for all by its last step, by a leaf's exception, which {@link #tick} throws on, or by
 * {@link #stop}. One thread.
 */
public final class Run<L> {
    /** What a run stands on. */
    public interface Host<L> {
        /** The fields its conditions see now. Kept results are added to them by {@link #keep}. */
        JsonObject fields();

        /** {@link #fields} brought up to this moment: what a condition is asked about. */
        default JsonObject seen() throws Exception {
            return fields();
        }

        /** Begins a leaf; {@link Doing#DONE} for one that is done already. */
        Doing start(L leaf) throws Exception;

        /** Whether what an {@code if} asks ({@link Flow.Leaves#question}) is so now. */
        default boolean ask(L question) throws Exception {
            throw new IllegalStateException("nothing to ask here");
        }

        /** A leaf ended whose result is kept as {@code name}. */
        default void keep(String name, JsonElement result) {
            fields().add(name, result);
        }

        /** A loop is over, whether by its end or because the run was stopped or failed within it. */
        default void left(Flow.Repeat<L> loop) {}
    }

    /** A leaf under way. */
    public interface Doing {
        /** Asked at once after it began and then once a tick; true: it has ended. */
        boolean ended() throws Exception;

        /** What {@code as} keeps of it, once it has ended. */
        default JsonElement result() {
            return new JsonObject();
        }

        /** Called instead of a further {@link #ended} when the run stops before it ended: it lets go of what it holds. */
        default void cancel() {}

        Doing DONE = () -> true;

        /** Ended, with this result. */
        static Doing done(JsonElement result) {
            return new Doing() {
                @Override
                public boolean ended() {
                    return true;
                }

                @Override
                public JsonElement result() {
                    return result;
                }
            };
        }
    }

    /** A list of steps under way; {@code loop}: the repeat whose round it is, or null. */
    private static final class Frame<L> {
        final List<Flow.Step<L>> steps;
        final Flow.Repeat<L> loop;
        int at, rounds;

        Frame(List<Flow.Step<L>> steps, Flow.Repeat<L> loop) {
            this.steps = steps;
            this.loop = loop;
        }
    }

    private final Host<L> host;
    private final Deque<Frame<L>> frames = new ArrayDeque<>();
    private Doing doing;
    private String as;
    /** Ticks left of a wait, counted from the tick after it began (0: none), and what ends it early. */
    private int wait;
    private Condition until;

    public Run(Flow<L> flow, Host<L> host) {
        this.host = host;
        frames.push(new Frame<>(flow.steps(), null));
    }

    /** Whether nothing is left of it. */
    public boolean over() {
        return frames.isEmpty();
    }

    /** Goes on as far as it can now; true: it is over. A leaf's failure ends it and is thrown on. */
    public boolean tick() throws Exception {
        try {
            if (wait > 0) {
                if (--wait > 0 && !(until != null && until.holds(host.seen()))) return false;
                wait = 0;
            }
            while (!frames.isEmpty()) {
                if (doing != null) {
                    if (!doing.ended()) return false;
                    Doing ended = doing;
                    doing = null;
                    if (as != null) host.keep(as, ended.result());
                    // What it did may have stopped the run.
                    if (frames.isEmpty()) return true;
                }
                Frame<L> f = frames.peek();
                if (f.at == f.steps.size()) {
                    if (f.loop == null || ++f.rounds == f.loop.times() || f.loop.until() != null && f.loop.until().holds(host.seen())) {
                        frames.pop();
                        if (f.loop != null) host.left(f.loop);
                        continue;
                    }
                    f.at = 0;
                    return false;
                }
                switch (f.steps.get(f.at++)) {
                    case Flow.Do<L> d -> {
                        as = d.as();
                        Doing begun = host.start(d.leaf());
                        if (frames.isEmpty()) {
                            // It stopped the run that began it.
                            begun.cancel();
                            return true;
                        }
                        doing = begun;
                    }
                    case Flow.If<L> i -> {
                        List<Flow.Step<L>> way = (i.question() != null ? host.ask(i.question()) : i.when().holds(host.seen())) ? i.then() : i.otherwise();
                        if (!way.isEmpty()) frames.push(new Frame<>(way, null));
                    }
                    case Flow.Repeat<L> r -> frames.push(new Frame<>(r.steps(), r));
                    case Flow.Wait<L> w -> {
                        if (w.until() != null && w.until().holds(host.seen())) continue;
                        if (w.ticks() == 0) continue;
                        wait = w.ticks();
                        until = w.until();
                        return false;
                    }
                }
            }
            return true;
        } catch (Exception | Error e) {
            stop();
            throw e;
        }
    }

    /** Ends it now; a leaf under way is cancelled. Again, or once it is over: nothing. */
    public void stop() {
        List<Frame<L>> open = List.copyOf(frames);
        frames.clear();
        wait = 0;
        Doing d = doing;
        doing = null;
        if (d != null) d.cancel();
        for (Frame<L> f : open) if (f.loop != null) host.left(f.loop);
    }
}
