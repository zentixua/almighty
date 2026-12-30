package ua.zentix.almighty.client.program;

/** A function of the program, given to a part. */
public interface BoxFunction {
    /**
     * Calls it and waits for its answer. On the client thread only. The wait is the game's, so the box counts it: a program that
     * holds the game too long is ended. After the program's end: null. Inside the program's own call its error is thrown
     * to the caller; otherwise the error ends the program, as one in an event handler does.
     */
    Object call(Object... args);

    /** Calls it when the program is next free, without an answer. Any thread. */
    void send(Object... args);
}
