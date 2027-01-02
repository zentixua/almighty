package ua.zentix.almighty.client.door;

import java.util.List;

/** A program's host where every thread is the client's; {@code ends} hears why it ended. */
record QuietHost(List<String> ends) implements Values.Host {
    @Override
    public boolean clientThread() {
        return true;
    }

    @Override
    public void later(Runnable work) {
        work.run();
    }

    @Override
    public void say(String line) {}

    @Override
    public long waited() {
        return 0;
    }

    @Override
    public void cost(long nanos) {}

    @Override
    public void end(String why) {
        ends.add(why);
    }
}
