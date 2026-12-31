package ua.zentix.almighty.client.program;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * One ability of a program: what {@code name.fn(...)} in the box does. One instance per running program, made by its line
 * in {@link BoxParts} as the program starts and closed with it.
 *
 * <p><b>Thread.</b> The constructor, {@link #call} and {@link #close} run on the client thread: a part reads and changes the game
 * directly and needs no way onto that thread. During a call the program waits for the answer. Calls come before a frame is
 * drawn, with two exceptions: while the game itself runs a {@link BoxFunction} (in a listener, in the middle of drawing), the
 * calls that function makes come right there; and a call that runs a function of the program can so be nested in another.
 * {@link #close} comes at any moment between calls, also while the program still computes. A call must be short. The box serves a program's calls for a share of each frame and leaves the rest for the next one; a call
 * itself cannot be cut. Slow work (a file, a profile, the network) goes to a thread of the part's own: return a
 * {@link java.util.concurrent.CompletionStage}, and the program gets a promise. A part's own events, from any thread:
 * {@link Box#event}.
 *
 * <p><b>Values.</b> Arguments arrive as null, Boolean, Double (Long or BigInteger for a BigInt), String, List, Map with
 * String keys, a {@link BoxFunction} for a function of the program, {@code byte[]} for a Uint8Array (or any other view of bytes), or the very object behind a handle. The same kinds
 * may be returned (any Number; a List or a Map is copied, functions go back as themselves). Every other object, and any
 * wrapped in a {@link Handle}, stays in Java: the program holds a handle to it, the same one for the same object, and can
 * only pass it back. The box keeps the {@value Box#MAX_HANDLES} handles used last.
 *
 * <p>An exception of {@link #call} is an error the program can catch, with the exception's message.
 */
public interface BoxPart extends AutoCloseable {
    /** The global object in the box. */
    String name();

    /**
     * Its JavaScript side, run before the program: the body of a function with one parameter, {@code call}, whose result
     * becomes the global object. {@code call(op, ...args)} asks {@link #call}; {@code call.wrap = handle => object} says
     * what the program sees of this part's handles (a Proxy, say), {@code call.Handle}, their class, may be replaced by one that extends it. Empty: {@code name.fn(...args)} is {@code call('fn', ...args)}.
     * It shares the box with the program, which can change it: what must hold is checked in {@link #call}.
     */
    String js();

    /**
     * Large JavaScript this program needs of the part, as names of resources: run before {@link #js}, and compiled once a
     * session, not for every program. {@code code} is the program's, so that one without the part pays nothing.
     */
    default List<String> scripts(String code) {
        return List.of();
    }

    /** What the program asked: see the class comment for the thread and the values. */
    Object call(String op, List<Object> args) throws Exception;

    /** Whether the program's start may be told: a part whose picture comes later waits for it, a bounded time. Asked once a frame until then. */
    default boolean settled() {
        return true;
    }

    /** What the server should know of what the player has of it, or null: told once, with the program's start or after. Asked once a frame. */
    default @Nullable JsonObject news() {
        return null;
    }

    /** Puts back what the program changed. Called once, however the program ended. */
    @Override
    void close();

    /** Hands the program a handle even to what would be copied: a live List or Map. */
    record Handle(Object value) {}
}
