package ua.zentix.almighty.script;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scripts read what can be read of a class that names one missing on a server, and hear their own mistake. */
class ScriptMetaClassesTest {
    private static final String MOD = """
            public class Mod {
                public interface ClientOnly {}

                public interface Named {
                    String label();
                }

                /** Stands for an interface a mixin adds: a lookup of its BeanInfo is an error, not "not found". */
                public interface Mixed {
                    default int mixed() {
                        return 4;
                    }
                }

                public interface ClientFacing {
                    void draw(ClientOnly screen);
                }

                public static class Base {
                    private final float yaw = 1;
                    private int level = 1;

                    public float getYaw() {
                        return yaw;
                    }

                    public int getLevel() {
                        return level;
                    }

                    public void setLevel(int level) {
                        this.level = level;
                    }

                    public boolean isReady() {
                        return true;
                    }

                    public String send(String text) {
                        return "sent " + text;
                    }

                    public String fail() {
                        throw new IllegalArgumentException("its own");
                    }
                }

                public static class Mob extends Base implements Mixed {}

                /** Java cannot list its methods without ClientOnly. */
                public static class Gun extends Base implements Named {
                    public int ammo = 7;
                    public static int made = 3;

                    @Override
                    public String label() {
                        return "gun";
                    }

                    public String own(String text) {
                        return "own " + text;
                    }

                    public void render(ClientOnly screen) {}
                }

                /** Reads itself; its superclass does not. */
                public static class Rifle extends Gun {
                    public String scope() {
                        return "x4";
                    }
                }

                public static class Panel extends Base implements ClientFacing, Named {
                    @Override
                    public void draw(ClientOnly screen) {}

                    @Override
                    public String label() {
                        return "panel";
                    }
                }

                /** An abstract class, which Groovy lists already to know it. */
                public abstract static class Connection extends Base implements Named {
                    public static int open = 2;

                    @Override
                    public String label() {
                        return "connection";
                    }

                    public abstract void show(ClientOnly screen);
                }

                public static class PlayerConnection extends Connection {
                    @Override
                    public void show(ClientOnly screen) {}
                }

                public static class ClientMade extends Base {
                    public ClientMade() {}

                    public ClientMade(ClientOnly screen) {}
                }
            }
            """;
    @TempDir
    static Path compiled;

    /**
     * Compiled here and not with the tests: FML 26 blanks a mod's own class (the tests' too) that another class loader
     * defines.
     */
    @BeforeAll
    static void compile() throws Exception {
        Path source = Files.writeString(compiled.resolve("Mod.java"), MOD);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", compiled.toString(), source.toString()));
        Files.delete(compiled.resolve("Mod$ClientOnly.class"));
    }

    /** A dedicated server's loader: a client-only class is missing, or refused with an error of the loader's own. */
    private static final class Server extends URLClassLoader {
        private final String way;

        Server(String way) throws Exception {
            super(new URL[] {compiled.toUri().toURL()}, ScriptMetaClassesTest.class.getClassLoader());
            this.way = way;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.endsWith("MixedBeanInfo")) throw new Error(name + " is in a defined mixin package");
            if (name.endsWith("ClientOnly") && way.equals("refused")) throw new RuntimeException("Attempted to load class " + name + " for invalid dist");
            return super.findClass(name);
        }

        Class<?> type(String simple) throws ClassNotFoundException {
            return loadClass("Mod$" + simple);
        }
    }

    /** Reflection would list the constructors, one of which may name a missing class. */
    private static Object made(Class<?> type) throws Exception {
        try {
            return MethodHandles.publicLookup().findConstructor(type, MethodType.methodType(void.class)).invoke();
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    private static Scripts.Result run(Class<?> type, String code) throws Exception {
        try (Scripts.Compiled script = Scripts.compile("test", code, 10_000)) {
            return Scripts.run(script, Map.of("e", made(type), "T", type));
        }
    }

    private static void value(Object expected, Class<?> type, String code) throws Exception {
        Scripts.Result r = run(type, code);
        assertTrue(r.ok(), type.getSimpleName() + ": " + code + " → " + r.message());
        assertEquals(expected, r.value(), type.getSimpleName() + ": " + code);
    }

    @Test
    void aMistakeOnAMixedInClassIsSaid() throws Exception {
        Class<?> mob = new Server("missing").type("Mob");
        Scripts.Result r = run(mob, "e.yRot");
        assertTrue(r.message().contains("No such property: yRot") && !r.message().contains("mixin"), r.message());
        value(1f, mob, "e.yaw");
        value(4, mob, "e.mixed()");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "refused"})
    void whatCanBeReadWorks(String way) throws Exception {
        Server server = new Server(way);
        for (String name : new String[] {"Gun", "Rifle", "Panel", "PlayerConnection", "ClientMade"}) {
            Class<?> type = server.type(name);
            value("sent x", type, "e.send('x')");
            value("sent x", type, "e.with { send('x') }");
            value(1f, type, "e.yaw");
            value(true, type, "e.ready");
            value(true, type, "e.hasProperty('level') != null && e.hasProperty('nope') == null");
            value(5, type, "e.level = 5; e.level");
            value(type.getName(), type, "e.class.name");
            value(type.getName(), type, "T.name");
            value(1, type, "[e].collect { it.level }.sum()");
            Scripts.Result own = run(type, "e.fail()");
            assertTrue(own.message().contains("its own"), "what a found method throws stays: " + own.message());
        }
        for (String name : new String[] {"Gun", "Rifle"}) {
            Class<?> type = server.type(name);
            value("gun", type, "e.label()");
            value(7, type, "e.ammo");
            value(8, type, "e.ammo = 8; e.ammo");
            value(3, type, "T.made");
            value(true, type, "T.newInstance().class == T");
        }
        value("x4", server.type("Rifle"), "e.scope()");
        value("panel", server.type("Panel"), "e.label()");
        value("connection", server.type("PlayerConnection"), "e.label()");
        value(2, server.type("PlayerConnection"), "T.open");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "refused"})
    void whatCannotSaysWhyAndTheWay(String way) throws Exception {
        Server server = new Server(way);
        for (String name : new String[] {"Gun", "PlayerConnection"}) {
            for (String code : new String[] {"e.own('x', 1)", "e.nope", "e.nope = 1", "T.own('x')", "T.nope"}) {
                Scripts.Result r = run(server.type(name), code);
                assertFalse(r.ok(), code);
                assertTrue(r.message().contains("No s") && r.message().contains(server.type(name).getName())
                        && r.message().contains("Java cannot list the methods of")
                        && r.message().contains("ClientOnly") && r.message().contains("findVirtual"), name + ": " + code + " → " + r.message());
            }
        }
        Class<?> gun = server.type("Gun");
        value("own x", gun, "java.lang.invoke.MethodHandles.publicLookup().findVirtual(T, 'own',"
                + " java.lang.invoke.MethodType.methodType(String, String)).invokeWithArguments(e, 'x')");
    }
}
