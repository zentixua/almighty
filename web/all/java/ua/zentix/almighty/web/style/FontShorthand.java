package ua.zentix.almighty.web.style;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code font: italic bold 14px/1.4 sans-serif} as the properties it stands for. Written for Almighty: ApricityUI does not know it. */
public final class FontShorthand {
    private static final Pattern FONT = Pattern.compile("(?is)((?:(?:normal|italic|oblique|small-caps|bold|bolder|lighter|[1-9]\\d{0,2}|1000)\\s+){0,4})"
            + "([\\d.]+(?:px|em|rem|%|pt|vw|vh|vmin|vmax)|calc\\([^;]*?\\)|clamp\\([^;]*?\\)|xx-small|x-small|small|medium|large|x-large|xx-large|smaller|larger)"
            + "(?:\\s*/\\s*([\\d.]+[a-z%]*|normal))?\\s+(\\S.*)");

    private FontShorthand() {}

    /** Empty where the value is none; the property is then as if not written. */
    public static Map<String, String> expand(String value) {
        Map<String, String> all = new LinkedHashMap<>();
        Matcher m = FONT.matcher(value.trim());
        if (!m.matches()) return all;
        String style = "normal", weight = "normal";
        for (String word : m.group(1).toLowerCase(java.util.Locale.ROOT).trim().split("\\s+")) {
            if (word.equals("italic") || word.equals("oblique")) style = word;
            else if (!word.isEmpty() && !word.equals("normal") && !word.equals("small-caps")) weight = word;
        }
        all.put("font-style", style);
        all.put("font-weight", weight);
        all.put("font-size", m.group(2));
        all.put("line-height", m.group(3) == null ? "normal" : m.group(3));
        all.put("font-family", m.group(4));
        return all;
    }
}
