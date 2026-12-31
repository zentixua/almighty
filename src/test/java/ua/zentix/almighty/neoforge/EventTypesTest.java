package ua.zentix.almighty.neoforge;

import net.neoforged.neoforgespi.language.ModFileScanData;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Type;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Event list from scan data: a class without a parent ({@code module-info} in a mod jar) does not crash collection. */
class EventTypesTest {
    private static ModFileScanData.ClassData data(String name, String parent) {
        return new ModFileScanData.ClassData(Type.getObjectType(name), parent == null ? null : Type.getObjectType(parent), Set.of());
    }

    @Test
    void classesWithoutParentAreSkipped() {
        Map<String, String> parent = new HashMap<>(), mod = new HashMap<>();
        EventTypes.collect(List.of(
                data("module-info", null),
                data("a/MyEvent", "net/neoforged/bus/api/Event"),
                data("a/MyEvent$Inner", "a/MyEvent"),
                data("a/Plain", "java/lang/Object")), "mymod", parent, mod);
        assertEquals(Map.of("a.MyEvent", "mymod", "a.MyEvent$Inner", "mymod"), EventTypes.events(parent, mod));
    }

    /** A rule on a parent event is asked what the events below it have: those that cannot be read here (a client's, a missing mod's) are none. */
    @Test
    void eventsThatDoNotLoadHaveNothing() {
        class Below extends java.util.EventObject {
            Below() {
                super("");
            }

            @SuppressWarnings("unused")
            public String getTarget() {
                return "";
            }
        }
        assertEquals(Set.of("source", "target"), Set.copyOf(EventTypes.fieldsBelow(java.util.EventObject.class,
                List.of("java.util.EventObject", Below.class.getName(), "not.There", "java.lang.String")).stream().filter(p -> !p.equals("class")).toList()));
    }
}
