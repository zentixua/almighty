package ua.zentix.almighty.client.door;

import java.nio.file.Files;
import java.nio.file.Path;

/** Like a mod's class, for {@link HooksTest}: loaded under another name, rewritten, run on a thread with nothing of Almighty's below it. */
public class Stood implements Runnable {
    public interface Shape {
        default int sides() {
            return 3;
        }

        default Object kindOf() {
            return "the shape's";
        }

        static int kindStatic() {
            return 1;
        }

        private int kindPrivate() {
            return 2;
        }

        default int both() {
            return kindPrivate();
        }
    }

    public static class Square implements Shape {
        @Override
        public String kindOf() {
            return "own";
        }
    }

    public String way;
    public Path to;
    public Object came;
    public java.util.function.Supplier<String> asked;

    String named() {
        return name();
    }

    int twice(int n) {
        return 2 * n;
    }

    static int kindTwice(int a) {
        return a;
    }

    static int kindTwice(int a, long b) {
        return (int) (a + b);
    }

    @Override
    public void run() {
        try {
            came = switch (way) {
                case "sum" -> sum(2, 3L, 0.5);
                case "add" -> add(1, 2);
                case "down" -> down(5);
                case "through" -> {
                    int n = down(0);
                    java.util.function.IntUnaryOperator later = this::twice;
                    yield n + later.applyAsInt(4);
                }
                case "through name" -> {
                    down(0);
                    java.util.function.Supplier<String> later = this::named;
                    yield later.get();
                }
                case "kinds" -> Shape.kindStatic() + " " + new Square().both() + " " + kindTwice(3) + " " + kindTwice(1, 3L) + " " + ((Shape) new Square()).kindOf();
                case "sides" -> new Square().sides();
                case "write" -> write(name());
                case "far" -> {
                    String n = far();
                    yield write(n);
                }
                case "array" -> {
                    String[] all = {"own"};
                    filled(all);
                    yield write(all[0]);
                }
                case "ends" -> {
                    String n = name();
                    down(0);
                    yield write(n);
                }
                case "asks" -> write(asked.get());
                case "many" -> {
                    for (int i = 0; i < 3000; i++) down(1);
                    yield write(name());
                }
                case "stream" -> write(java.util.stream.Stream.of(1).map(x -> name()).findFirst().orElseThrow());
                case "loop", "loop number" -> loop(way.equals("loop number"));
                case "after" -> {
                    furthest();
                    yield later();
                }
                case "task" -> {
                    Runnable r = task(name());
                    r.run();
                    yield "ran";
                }
                case "fails" -> fails();
                default -> null;
            };
        } catch (Throwable t) {
            came = t;
        }
    }

    double sum(int a, long b, double c) {
        return a + b + c;
    }

    static int add(int a, int b) {
        return a + b;
    }

    int down(int n) {
        return n == 0 ? 0 : 1 + down(n - 1);
    }

    String name() {
        return "own";
    }

    /** Like the game's loop: it asks, and in the next frame does work of its own. */
    private Object loop(boolean number) throws Exception {
        if (number) down(0);
        else {
            name();
            Hooks.frame();
        }
        return later();
    }

    void filled(String[] all) {}

    private String further() {
        return far();
    }

    private String furthest() {
        return further();
    }

    /** A work of its own, after a method that was answered for has returned. */
    private Object later() throws Exception {
        Files.writeString(to.resolve("its own"), "");
        return "written";
    }

    private String far() {
        return name();
    }

    Object write(String name) throws Exception {
        if (!name.equals("own")) Files.writeString(to.resolve(name), "");
        return "written";
    }

    private Runnable task(String name) {
        return () -> {
            try {
                write(name);
            } catch (Exception e) {
                came = e;
            }
        };
    }

    Object fails() {
        throw new IllegalStateException("its own");
    }
}
