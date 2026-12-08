package ua.zentix.almighty.documents;

import ua.zentix.almighty.platform.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The mod's settings file as a document (G63, principle 6): {@code almighty-common.toml}, read with NightConfig (the
 * format's own parser, as the loaders read it) and checked against the settings the mod declares ({@code GmConfig},
 * {@code VoiceConfig}): every key known, every value of its type and within its range. The machine's own keys
 * ({@link Portable#MACHINE_KEYS}: where the bridge listens, its certificate, the on/off switches an owner sets by hand)
 * never change through words: a written text keeps the file's current values for them.
 */
public final class Settings {
    private Settings() {}

    /** The settings file's name beside {@code config/almighty/}. */
    public static final String FILE = Portable.COMMON;

    /** Why {@code text} is not a settings file the mod would read as written, or null. */
    public static String error(String text, List<Setting<?>> declared) {
        com.electronwill.nightconfig.core.CommentedConfig c;
        try {
            c = new com.electronwill.nightconfig.toml.TomlParser().parse(text);
        } catch (RuntimeException e) {
            return "not TOML: " + e.getMessage();
        }
        List<String> errs = new ArrayList<>();
        for (Map.Entry<String, Object> section : c.valueMap().entrySet()) {
            if (!(section.getValue() instanceof com.electronwill.nightconfig.core.Config inner)) {
                errs.add(section.getKey() + ": settings live in sections ([bridge], [feed] …)");
                continue;
            }
            for (Map.Entry<String, Object> e : inner.valueMap().entrySet()) {
                Setting<?> s = find(declared, section.getKey(), e.getKey());
                if (s == null) {
                    errs.add(section.getKey() + "." + e.getKey() + ": no such setting");
                    continue;
                }
                String why = wrong(s, e.getValue());
                if (why != null) errs.add(section.getKey() + "." + e.getKey() + ": " + why);
            }
        }
        return errs.isEmpty() ? null : String.join("; ", errs);
    }

    /**
     * The file after a write in words: the keys {@code text} names set on the current file ({@code current}, or null),
     * every other key, its comments and the machine's own keys ({@link Portable#MACHINE_KEYS}) kept as they are. A short
     * text ("[journal] max_days = 60") changes that one setting, never resets the rest to defaults.
     */
    public static String applied(String text, String current) {
        var asked = new com.electronwill.nightconfig.toml.TomlParser().parse(text);
        com.electronwill.nightconfig.core.CommentedConfig now = current == null || current.isBlank()
                ? com.electronwill.nightconfig.core.CommentedConfig.inMemory()
                : new com.electronwill.nightconfig.toml.TomlParser().parse(current);
        for (Map.Entry<String, Object> section : asked.valueMap().entrySet()) {
            if (!(section.getValue() instanceof com.electronwill.nightconfig.core.Config inner)) {
                now.set(List.of(section.getKey()), section.getValue());
                continue;
            }
            for (Map.Entry<String, Object> e : inner.valueMap().entrySet()) {
                List<String> key = List.of(section.getKey(), e.getKey());
                if (Portable.MACHINE_KEYS.contains(key)) continue;
                now.set(key, e.getValue());
            }
        }
        return new com.electronwill.nightconfig.toml.TomlWriter().writeToString(now);
    }

    /**
     * What a write changed, one {@code "section.key: old -> new"} per setting whose value differs ({@code (unset)} for a
     * side without it), in the file's order. A write answers with it, so a text cut or mistyped on the way shows which
     * settings it moved, not only "applied" (game 08.12: a clipped text moved bots.max and was answered "applied").
     */
    public static List<String> changes(String before, String after) {
        Map<String, Object> was = flat(before), now = flat(after);
        List<String> out = new ArrayList<>();
        java.util.Set<String> keys = new java.util.LinkedHashSet<>(now.keySet());
        keys.addAll(was.keySet());
        for (String k : keys) {
            Object a = was.get(k), b = now.get(k);
            if (!java.util.Objects.equals(a, b)) out.add(k + ": " + shown(a) + " -> " + shown(b));
        }
        return out;
    }

    private static Map<String, Object> flat(String text) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        if (text == null || text.isBlank()) return out;
        for (Map.Entry<String, Object> section : new com.electronwill.nightconfig.toml.TomlParser().parse(text).valueMap().entrySet()) {
            if (section.getValue() instanceof com.electronwill.nightconfig.core.Config inner) {
                for (Map.Entry<String, Object> e : inner.valueMap().entrySet()) out.put(section.getKey() + "." + e.getKey(), e.getValue());
            } else {
                out.put(section.getKey(), section.getValue());
            }
        }
        return out;
    }

    private static String shown(Object v) {
        return v == null ? "(unset)" : v instanceof String s ? new com.google.gson.JsonPrimitive(s).toString() : String.valueOf(v);
    }

    /** The machine's own keys ({@link Portable#MACHINE_KEYS}) a written text names: kept, so its answer says so. */
    public static List<String> machineKeys(String text) {
        List<String> out = new ArrayList<>();
        for (String k : flat(text).keySet()) if (Portable.MACHINE_KEYS.contains(List.of(k.split("\\.", 2)))) out.add(k);
        return out;
    }

    private static Setting<?> find(List<Setting<?>> declared, String section, String key) {
        for (Setting<?> s : declared) if (s.section().equals(section) && s.key().equals(key)) return s;
        return null;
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
