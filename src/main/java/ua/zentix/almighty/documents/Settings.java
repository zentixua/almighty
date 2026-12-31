package ua.zentix.almighty.documents;

import ua.zentix.almighty.platform.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The mod's settings file as a document (principle 6): {@code almighty-common.toml}, read with NightConfig (the
 * format's own parser, as the loaders read it) and checked against the settings the mod declares ({@code GmConfig},
 * {@code VoiceConfig}): every value of its type and within its range, a setting the mod does not have named and passed over. The machine's own keys
 * ({@link Portable#MACHINE_KEYS}: where the bridge listens, its certificate, the on/off switches an owner sets by hand)
 * never change through words: a written text keeps the file's current values for them.
 */
public final class Settings {
    private Settings() {}

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("almighty");

    /** The settings file's name beside {@code config/almighty/}. */
    public static final String FILE = Portable.COMMON;

    /** Settings of earlier versions with another in their place; any other that is gone needs no line here. */
    private static final Map<List<String>, String> INSTEAD = Map.of(List.of("work", "jobs_per_worker"), "work.jobs_per_scope");

    /** Why {@code text} is not a settings file the mod would read as written, or null. A setting nobody knows is no reason ({@link #unknown}). */
    public static String error(String text, List<Setting<?>> declared) {
        Map<List<String>, Object> values;
        try {
            values = flat(text);
        } catch (RuntimeException e) {
            return "not TOML: " + e.getMessage();
        }
        List<String> errs = new ArrayList<>();
        values.forEach((key, value) -> {
            Setting<?> s = known(key, declared);
            String why = s == null ? null : wrong(s, value);
            if (why != null) errs.add(String.join(".", key) + ": " + why);
        });
        return errs.isEmpty() ? null : String.join("; ", errs);
    }

    private static Setting<?> known(List<String> key, List<Setting<?>> declared) {
        for (Setting<?> d : declared) if (key.equals(d.section().isEmpty() ? List.of(d.key()) : List.of(d.section(), d.key()))) return d;
        return null;
    }

    /**
     * The settings {@code text} (TOML) names that the mod does not have, or no longer, each with what holds in its place. They
     * are said and passed over, never an error: an update that drops a setting must not keep an owner's file from being
     * read or changed.
     */
    public static List<String> unknown(String text, List<Setting<?>> declared) {
        List<String> out = new ArrayList<>();
        for (List<String> key : flat(text).keySet()) {
            if (known(key, declared) != null) continue;
            String instead = INSTEAD.get(key);
            out.add(String.join(".", key) + ": " + (instead != null ? "gone, " + instead + " holds in its place"
                    : key.size() == 1 ? "no such setting, nothing reads it (settings live in sections: [bridge], [feed] …)" : "no such setting, nothing reads it"));
        }
        return out;
    }

    /** Takes out of {@code file} each plain value that stands where a section belongs ({@code journal = 5}): nothing could be set in that section beside it. */
    public static void makeRoom(com.electronwill.nightconfig.core.Config file, List<Setting<?>> declared) {
        for (Setting<?> d : declared) {
            List<String> section = List.of(d.section());
            Object there = d.section().isEmpty() ? null : file.get(section);
            if (there != null && !(there instanceof com.electronwill.nightconfig.core.Config)) file.remove(section);
        }
    }

    /** Whether {@code text} (TOML) names any setting the mod has. */
    public static boolean anyKnown(String text, List<Setting<?>> declared) {
        return flat(text).keySet().stream().anyMatch(k -> known(k, declared) != null);
    }

    /** Names the unknown settings of {@code file} in the log as it is loaded; one that is missing or no TOML is its loader's to tell of. */
    public static void tellUnknown(java.nio.file.Path file, List<Setting<?>> declared) {
        try {
            if (!java.nio.file.Files.isRegularFile(file)) return;
            for (String u : unknown(java.nio.file.Files.readString(file), declared)) LOG.warn("config/{}: {}; its line may be deleted", file.getFileName(), u);
        } catch (java.io.IOException | RuntimeException e) {
            LOG.debug("{} not looked through for unknown settings: {}", file, e.toString());
        }
    }

    /**
     * The file after a write in words: the keys {@code text} names set on the current file ({@code current}, or null),
     * every other key, its comments and the machine's own keys ({@link Portable#MACHINE_KEYS}) kept as they are; settings
     * the mod does not have ({@link #unknown}) are not taken from {@code text}. A short
     * text ("[journal] max_days = 60") changes that one setting, never resets the rest to defaults.
     */
    public static String applied(String text, String current, List<Setting<?>> declared) {
        com.electronwill.nightconfig.core.CommentedConfig now = current == null || current.isBlank()
                ? com.electronwill.nightconfig.core.CommentedConfig.inMemory()
                : new com.electronwill.nightconfig.toml.TomlParser().parse(current);
        makeRoom(now, declared);
        flat(text).forEach((key, value) -> {
            if (known(key, declared) != null && !Portable.MACHINE_KEYS.contains(key)) now.set(key, value);
        });
        return new com.electronwill.nightconfig.toml.TomlWriter().writeToString(now);
    }

    /**
     * What a write changed, one {@code "section.key: old -> new"} per setting whose value differs ({@code (unset)} for a
     * side without it), in the file's order. A write answers with it, so a text cut or mistyped on the way shows which
     * settings it moved, not only "applied" (game 08.12: a clipped text moved bots.max and was answered "applied").
     */
    public static List<String> changes(String before, String after) {
        Map<List<String>, Object> was = flat(before), now = flat(after);
        List<String> out = new ArrayList<>();
        java.util.Set<List<String>> keys = new java.util.LinkedHashSet<>(now.keySet());
        keys.addAll(was.keySet());
        for (List<String> k : keys) {
            Object a = was.get(k), b = now.get(k);
            if (!java.util.Objects.equals(a, b)) out.add(String.join(".", k) + ": " + shown(a) + " -> " + shown(b));
        }
        return out;
    }

    /** Every value of a settings file by its path: section and key, one outside a section by its name alone, one in a table below a section by more. */
    private static Map<List<String>, Object> flat(String text) {
        Map<List<String>, Object> out = new java.util.LinkedHashMap<>();
        if (text != null && !text.isBlank()) flat(new com.electronwill.nightconfig.toml.TomlParser().parse(text), List.of(), out);
        return out;
    }

    private static void flat(com.electronwill.nightconfig.core.Config table, List<String> at, Map<List<String>, Object> out) {
        for (Map.Entry<String, Object> e : table.valueMap().entrySet()) {
            List<String> path = new ArrayList<>(at);
            path.add(e.getKey());
            if (e.getValue() instanceof com.electronwill.nightconfig.core.Config inner) flat(inner, path, out);
            else out.put(List.copyOf(path), e.getValue());
        }
    }

    private static String shown(Object v) {
        return v == null ? "(unset)" : v instanceof String s ? new com.google.gson.JsonPrimitive(s).toString() : String.valueOf(v);
    }

    /** The machine's own keys ({@link Portable#MACHINE_KEYS}) a written text names: kept, so its answer says so. */
    public static List<String> machineKeys(String text) {
        List<String> out = new ArrayList<>();
        for (List<String> k : flat(text).keySet()) if (Portable.MACHINE_KEYS.contains(k)) out.add(String.join(".", k));
        return out;
    }

    private static String wrong(Setting<?> s, Object v) {
        return switch (s.kind()) {
            case BOOLEAN -> v instanceof Boolean ? null : "true or false";
            case STRING -> !(v instanceof String) ? "a string" : s.element() != null && !s.element().test(v) ? "not an accepted value" : null;
            // An integer as TOML writes it (a 90.0 would be reset to its default by the loader's integer value).
            case INT -> v instanceof Integer || v instanceof Long ? inRange((Number) v, s) : "a whole number";
            case DOUBLE -> v instanceof Number n ? inRange(n, s) : "a number";
            case STRING_LIST -> v instanceof List<?> l && l.stream().allMatch(x -> x instanceof String && (s.element() == null || s.element().test(x)))
                    ? null : "a list of strings";
        };
    }

    private static String inRange(Number n, Setting<?> s) {
        double d = n.doubleValue();
        if (s.min() != null && d < s.min().doubleValue() || s.max() != null && d > s.max().doubleValue()) {
            return "from " + s.min() + " to " + s.max();
        }
        return null;
    }
}
