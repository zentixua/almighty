package ua.zentix.almighty.neoforge;

import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.IModBusEvent;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.language.ModFileScanData;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.GameEvents.Found;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * All NeoForge and mod game-bus events: {@link Event} subclasses from FML scan data (classes in each mod file
 * and their ancestors), without loading classes. Event names may be short ({@code BlockEvent.BreakEvent}) or
 * fully qualified; {@code tick} means {@code ServerTickEvent.Post}, the end of each server tick.
 */
final class EventTypes {
    static final String TICK = "net.neoforged.neoforge.event.tick.ServerTickEvent$Post";
    private static final String EVENT = "net.neoforged.bus.api.Event";
    private static volatile Map<String, String> index;

    private EventTypes() {}

    /** Class name (using {@code $}) to mod; only {@link Event} subclasses. */
    static Map<String, String> index() {
        Map<String, String> built = index;
        if (built != null) return built;
        Map<String, String> parent = new HashMap<>(), mod = new HashMap<>();
        for (ModFileScanData data : ModList.get().getAllScanData()) {
            String owner = data.getIModInfoData().stream().flatMap(i -> i.getMods().stream()).map(IModInfo::getModId)
                    .findFirst().orElse("?");
            collect(data.getClasses(), owner, parent, mod);
        }
        index = built = events(parent, mod);
        return built;
    }

    /**
     * Classes in one mod file: name to parent and mod. {@code module-info} (present in many modpack mods) and
     * {@code java.lang.Object} have no parent; such a class cannot be an event.
     */
    static void collect(Iterable<ModFileScanData.ClassData> classes, String owner, Map<String, String> parent, Map<String, String> mod) {
        for (ModFileScanData.ClassData c : classes) {
            if (c.clazz() == null || c.parent() == null) continue;
            parent.put(c.clazz().getClassName(), c.parent().getClassName());
            mod.put(c.clazz().getClassName(), owner);
        }
    }

    /** {@link Event} subclasses among the collected classes: name to mod. */
    static Map<String, String> events(Map<String, String> parent, Map<String, String> mod) {
        Map<String, Boolean> isEvent = new HashMap<>();
        Map<String, String> out = new TreeMap<>();
        for (String name : parent.keySet()) {
            if (event(name, parent, isEvent)) out.put(name, mod.get(name));
        }
        return Map.copyOf(out);
    }

    private static boolean event(String name, Map<String, String> parent, Map<String, Boolean> memo) {
        Boolean known = memo.get(name);
        if (known != null) return known;
        // Walk the ancestor chain without recursion: event hierarchies can be deep.
        List<String> chain = new ArrayList<>();
        String at = name;
        Boolean result = null;
        while (result == null) {
            if (EVENT.equals(at)) result = true;
            else if (memo.containsKey(at)) result = memo.get(at);
            else if (!parent.containsKey(at) || chain.size() > 64) result = false;
            else {
                chain.add(at);
                at = parent.get(at);
            }
        }
        for (String c : chain) memo.put(c, result);
        return result;
    }

    /** All game-bus events: class name (with {@code $}) to mod id, sorted. */
    public static Map<String, String> all() {
        return new TreeMap<>(index());
    }

    static String shortName(String className) {
        return ua.zentix.almighty.platform.GameEvents.shortName(className);
    }

    /** Event by name; missing or ambiguous means an error with similar names. */
    public static Found resolve(String name) throws RpcException {
        String query = name.strip();
        if (query.equalsIgnoreCase("tick")) query = TICK;
        String dotted = query.replace('$', '.');
        Map<String, String> all = index();
        List<String> hits = new ArrayList<>();
        for (String c : all.keySet()) {
            String d = c.replace('$', '.');
            if (d.equals(dotted)) {
                hits.clear();
                hits.add(c);
                break;
            }
            if (d.endsWith("." + dotted)) hits.add(c);
        }
        if (hits.isEmpty()) {
            throw RpcException.notFound("No event \"" + name + "\"" + similar(dotted, all) + "; search with event.types");
        }
        if (hits.size() > 1) {
            List<String> names = hits.stream().map(c -> c.replace('$', '.')).limit(10).toList();
            throw RpcException.badRequest("Event \"" + name + "\" is ambiguous: " + String.join(", ", names));
        }
        String className = hits.get(0);
        Class<?> type;
        try {
            type = Class.forName(className, false, EventTypes.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
            // A client's event asked for on a server is a plain RuntimeException of the loader's.
            throw RpcException.notFound("Event class " + className + " failed to load: " + e);
        }
        if (!Event.class.isAssignableFrom(type)) throw RpcException.badRequest(className + " is not an event");
        if (IModBusEvent.class.isAssignableFrom(type)) {
            throw RpcException.badRequest(shortName(className) + " is a mod loading event (mod bus); it does not fire after startup");
        }
        return new Found(type, shortName(className), all.get(className));
    }

    /** Events whose names contain {@code query} (case-insensitive): name, full class, mod, cancelable status. */
    public static List<Map<String, Object>> search(String query, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> e : index().entrySet()) {
            if (!GameEvents.matches(e.getKey(), query)) continue;
            if (out.size() == limit) break;
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("event", shortName(e.getKey()));
            row.put("class", e.getKey());
            row.put("mod", e.getValue());
            try {
                Class<?> type = Class.forName(e.getKey(), false, EventTypes.class.getClassLoader());
                row.put("cancellable", ICancellableEvent.class.isAssignableFrom(type));
                if (IModBusEvent.class.isAssignableFrom(type)) row.put("mod_bus", true);
                if (java.lang.reflect.Modifier.isAbstract(type.getModifiers())) row.put("abstract", true);
            } catch (ClassNotFoundException | LinkageError | RuntimeException ex) {
                // A client's event on a dedicated server too: the loader refuses it with a RuntimeException.
                row.put("error", "failed to load");
            }
            out.add(row);
        }
        return out;
    }

    /** By event type; the index they are made from never changes. */
    private static final Map<Class<?>, java.util.Set<String>> BELOW = new java.util.concurrent.ConcurrentHashMap<>();

    /** The properties of the event types below {@code type} that can be read here. */
    static java.util.Set<String> fieldsBelow(Class<?> type) {
        return BELOW.computeIfAbsent(type, t -> fieldsBelow(t, index().keySet()));
    }

    static java.util.Set<String> fieldsBelow(Class<?> type, java.util.Collection<String> among) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String name : among) {
            try {
                Class<?> t = Class.forName(name, false, EventTypes.class.getClassLoader());
                if (t != type && type.isAssignableFrom(t)) out.addAll(ua.zentix.almighty.script.Json.properties(t));
            } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
                // A client's event, or one of a mod that is not here (its getters may name what is missing): none of it comes.
            }
        }
        return java.util.Set.copyOf(out);
    }

    private static String similar(String dotted, Map<String, String> all) {
        String tail = dotted.substring(dotted.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        List<String> like = all.keySet().stream().filter(c -> c.toLowerCase(Locale.ROOT).contains(tail))
                .map(EventTypes::shortName).limit(8).toList();
        return like.isEmpty() ? "" : " (similar: " + String.join(", ", like) + ")";
    }
}
