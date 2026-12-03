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

    /** {@code text} with the file's current values for the machine's own keys ({@code current}: the file now, or null). */
    public static String withMachineKeys(String text, String current) {
        return Portable.merged(text, current);
    }

    private static Setting<?> find(List<Setting<?>> declared, String section, String key) {
        for (Setting<?> s : declared) if (s.section().equals(section) && s.key().equals(key)) return s;
        return null;
    }

    private static String wrong(Setting<?> s, Object v) {
        return switch (s.kind()) {
            case BOOLEAN -> v instanceof Boolean ? null : "true or false";
            case STRING -> v instanceof String ? null : "a string";
            case INT -> v instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())
                    ? inRange(n, s) : "a whole number";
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
