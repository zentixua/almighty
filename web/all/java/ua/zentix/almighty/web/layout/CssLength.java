/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.layout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ua.zentix.almighty.web.style.Text;

public final class CssLength {
    private static final int UNIT_PX = 0;
    private static final int UNIT_PERCENT = 1;
    private static final int UNIT_REM = 2;
    private static final int UNIT_EM = 3;
    private static final int UNIT_VW = 4;
    private static final int UNIT_VH = 5;

    private static final int KIND_INVALID = 0;
    private static final int KIND_SINGLE = 1;
    private static final int KIND_CALC = 2;
    private static final int KIND_MATH = 3;
    private static final LengthToken INVALID_TOKEN = new LengthToken(0, -1);

    private static final CssLength INVALID = new CssLength(KIND_INVALID, null, null, false, null, null, null);
    private static final int NUMBER_CACHE_LIMIT = 4096;
    private static final Map<String, Double> NUMBER_CACHE = Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
            return size() > NUMBER_CACHE_LIMIT;
        }
    });

    private static final ThreadLocal<Map<String, Double>> NUMBER_CACHE_LOCAL = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
                    return size() > 512;
                }
            }
    );
    private static final int LENGTH_TOKEN_CACHE_LIMIT = 4096;
    private static final Map<String, LengthToken> LENGTH_TOKEN_CACHE = Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, LengthToken> eldest) {
            return size() > LENGTH_TOKEN_CACHE_LIMIT;
        }
    });

    private static final ThreadLocal<Map<String, LengthToken>> LENGTH_TOKEN_CACHE_LOCAL = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LengthToken> eldest) {
                    return size() > 512;
                }
            }
    );

    private static final List<LengthToken> INVALID_CALC = List.of();
    private static final int CALC_CACHE_LIMIT = 2048;
    private static final Map<String, List<LengthToken>> CALC_CACHE = Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<LengthToken>> eldest) {
            return size() > CALC_CACHE_LIMIT;
        }
    });

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static final ThreadLocal<Map<String, List<LengthToken>>> CALC_CACHE_LOCAL = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<LengthToken>> eldest) {
                    return size() > 512;
                }
            }
    );

    private static final Double ASPECT_RATIO_NULL = Double.valueOf(Double.NaN);
    private static final int ASPECT_RATIO_CACHE_LIMIT = 256;
    private static final Map<String, Double> ASPECT_RATIO_CACHE = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
            return size() > ASPECT_RATIO_CACHE_LIMIT;
        }
    });

    private static final ThreadLocal<Map<String, Double>> ASPECT_RATIO_CACHE_LOCAL = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
                    return size() > 128;
                }
            }
    );
    private final int kind;

    private final LengthToken token;

    private final List<LengthToken> terms;

    private final String mathName;

    private final CssLength[] mathArgs;

    private final Double number;

    private final boolean percent;
    private CssLength(int kind, LengthToken token, Double number, boolean percent,
                      String mathName, CssLength[] mathArgs, List<LengthToken> terms) {
        this.kind = kind;
        this.token = token;
        this.number = number;
        this.percent = percent;
        this.mathName = mathName;
        this.mathArgs = mathArgs;
        this.terms = terms;
    }

    // Immutable compiled syntax only: resolution must still read the current basis and viewport.
    private static final ThreadLocal<Map<String, CssLength>> COMPILED_LENGTHS = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CssLength> eldest) {
                    return size() > 512;
                }
            });

    public static CssLength parse(String value) {
        if (value == null) return INVALID;
        if (value.length() > 4096) return parseUncached(value);
        Map<String, CssLength> cache = COMPILED_LENGTHS.get();
        CssLength length = cache.get(value);
        if (length == null) {
            length = parseUncached(value);
            cache.put(value, length);
        }
        return length;
    }

    private static CssLength parseUncached(String value) {
        Double number = parseNumber(value);
        String trimmed = value.trim();
        boolean percent = trimmed.endsWith("%");

        if (trimmed.isEmpty() || "unset".equalsIgnoreCase(trimmed) || "auto".equalsIgnoreCase(trimmed)) {
            return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
        }
        if (isMathFunction(trimmed)) {
            int opening = trimmed.indexOf('(');
            if (opening < 0 || trimmed.length() <= opening + 1) {
                return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
            }
            String name = trimmed.substring(0, opening).trim().toLowerCase(Locale.ROOT);
            String[] arguments = splitFunctionArguments(trimmed.substring(opening + 1, trimmed.length() - 1));
            if (arguments == null || arguments.length == 0) {
                return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
            }
            CssLength[] args = new CssLength[arguments.length];
            for (int index = 0; index < arguments.length; index++) {
                args[index] = parse(arguments[index]);
            }
            return new CssLength(KIND_MATH, null, number, percent, name, args, null);
        }
        if (trimmed.regionMatches(true, 0, "calc(", 0, 5) && trimmed.endsWith(")")) {
            String expr = trimmed.substring(5, trimmed.length() - 1).trim();
            if (expr.isEmpty()) {
                return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
            }
            List<LengthToken> terms = parseCalcTermsCached(expr);
            if (terms == null) {
                return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
            }
            return new CssLength(KIND_CALC, null, number, percent, null, null, terms);
        }
        LengthToken token = parseLengthToken(trimmed);
        if (token == INVALID_TOKEN) {
            return new CssLength(KIND_INVALID, null, number, percent, null, null, null);
        }
        return new CssLength(KIND_SINGLE, token, number, percent, null, null, null);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public static Double parseNumber(String str) {
        if (str == null) return null;
        Double localHit = NUMBER_CACHE_LOCAL.get().get(str);
        if (localHit != null) return localHit;
        Double cached = NUMBER_CACHE.get(str);
        if (cached != null) {
            NUMBER_CACHE_LOCAL.get().put(str, cached);
            return cached;
        }
        int len = str.length();
        int i = 0;
        while (i < len && Character.isWhitespace(str.charAt(i))) i++;
        if (i >= len) return null;

        int start = i;
        char first = str.charAt(i);
        if (first == '+' || first == '-') i++;

        boolean hasDigit = false;
        boolean hasDot = false;
        while (i < len) {
            char c = str.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                i++;
                continue;
            }
            if (c == '.' && !hasDot) {
                hasDot = true;
                i++;
                continue;
            }
            break;
        }
        if (!hasDigit) return null;

        try {
            Double parsed = Double.parseDouble(str.substring(start, i));
            NUMBER_CACHE.put(str, parsed);
            NUMBER_CACHE_LOCAL.get().put(str, parsed);
            return parsed;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static boolean isPercent(String value) {
        if (value == null) return false;
        return value.trim().endsWith("%");
    }

    private static boolean isMathFunction(String value) {
        return (value.regionMatches(true, 0, "min(", 0, 4)
                || value.regionMatches(true, 0, "max(", 0, 4)
                || value.regionMatches(true, 0, "clamp(", 0, 6)) && value.endsWith(")");
    }

    private static List<LengthToken> parseCalcTerms(String expr) {
        List<LengthToken> terms = new ArrayList<>();
        int sign = 1;
        int start = 0;
        for (int i = 0; i <= expr.length(); i++) {
            boolean boundary = i == expr.length();
            if (!boundary) {
                char c = expr.charAt(i);
                if ((c == '+' || c == '-') && i > start) {
                    boundary = true;
                }
            }
            if (!boundary) continue;

            String term = expr.substring(start, i).trim();
            if (!term.isEmpty()) {
                if (term.charAt(0) == '+') {
                    term = term.substring(1).trim();
                } else if (term.charAt(0) == '-') {
                    sign *= -1;
                    term = term.substring(1).trim();
                }
                LengthToken token = parseLengthToken(term);
                if (token == INVALID_TOKEN) return null;
                terms.add(new LengthToken(sign * token.value(), token.unit()));
            }

            if (i < expr.length()) {
                sign = expr.charAt(i) == '-' ? -1 : 1;
            }
            start = i + 1;
        }
        return terms;
    }

    private static List<LengthToken> parseCalcTermsCached(String expr) {
        List<LengthToken> localHit = CALC_CACHE_LOCAL.get().get(expr);
        if (localHit != null) return localHit.isEmpty() ? null : localHit;
        List<LengthToken> cached = CALC_CACHE.get(expr);
        if (cached != null) {
            CALC_CACHE_LOCAL.get().put(expr, cached);
            return cached.isEmpty() ? null : cached;
        }
        List<LengthToken> parsed = parseCalcTerms(expr);
        List<LengthToken> stored = parsed == null ? INVALID_CALC : parsed;
        CALC_CACHE.put(expr, stored);
        CALC_CACHE_LOCAL.get().put(expr, stored);
        return parsed;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static LengthToken parseLengthToken(String token) {
        LengthToken localHit = LENGTH_TOKEN_CACHE_LOCAL.get().get(token);
        if (localHit != null) return localHit;
        LengthToken cached = LENGTH_TOKEN_CACHE.get(token);
        if (cached != null) {
            LENGTH_TOKEN_CACHE_LOCAL.get().put(token, cached);
            return cached;
        }
        LengthToken parsed = parseLengthTokenUncached(token);
        LENGTH_TOKEN_CACHE.put(token, parsed);
        LENGTH_TOKEN_CACHE_LOCAL.get().put(token, parsed);
        return parsed;
    }

    private static LengthToken parseLengthTokenUncached(String token) {
        String value = token.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return INVALID_TOKEN;
        Double number = parseNumber(value);
        if (number == null) return INVALID_TOKEN;
        int unit;
        if (value.endsWith("%")) unit = UNIT_PERCENT;
        else if (value.endsWith("rem")) unit = UNIT_REM;
        else if (value.endsWith("em")) unit = UNIT_EM;
        else if (value.endsWith("vw")) unit = UNIT_VW;
        else if (value.endsWith("vh")) unit = UNIT_VH;
        else unit = UNIT_PX;
        return new LengthToken(number, unit);
    }

    private static double evalLengthToken(LengthToken token, double percentBasis, double emBasis) {
        return switch (token.unit()) {
            case UNIT_PERCENT -> percentBasis * (token.value() / 100d);
            case UNIT_REM -> token.value() * Size.getRootFontSize();
            case UNIT_EM -> token.value() * emBasis;
            case UNIT_VW -> Size.getWindowWidth() * (token.value() / 100d);
            case UNIT_VH -> Size.getWindowHeight() * (token.value() / 100d);
            default -> token.value();
        };
    }

    private static String[] splitFunctionArguments(String value) {
        ArrayList<String> arguments = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == '(') depth++;
            else if (character == ')') {
                if (depth-- == 0) return null;
            } else if (character == ',' && depth == 0) {
                String argument = value.substring(start, index).trim();
                if (argument.isEmpty()) return null;
                arguments.add(argument);
                start = index + 1;
            }
        }
        if (depth != 0) return null;
        String argument = value.substring(start).trim();
        if (argument.isEmpty()) return null;
        arguments.add(argument);
        return arguments.toArray(String[]::new);
    }

    static Double parseAspectRatio(String raw) {
        if (raw == null) return null;

        Double localHit = ASPECT_RATIO_CACHE_LOCAL.get().get(raw);
        if (localHit != null) return localHit == ASPECT_RATIO_NULL ? null : localHit;
        Double cached = ASPECT_RATIO_CACHE.get(raw);
        if (cached != null) {
            ASPECT_RATIO_CACHE_LOCAL.get().put(raw, cached);
            return cached == ASPECT_RATIO_NULL ? null : cached;
        }
        Double parsed = parseAspectRatioUncached(raw);
        Double stored = parsed == null ? ASPECT_RATIO_NULL : parsed;
        ASPECT_RATIO_CACHE.put(raw, stored);
        ASPECT_RATIO_CACHE_LOCAL.get().put(raw, stored);
        return parsed;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static Double parseAspectRatioUncached(String raw) {
        String value = raw.trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value) || "none".equalsIgnoreCase(value) || "unset".equalsIgnoreCase(value)) {
            return null;
        }

        int slash = value.indexOf('/');
        if (slash >= 0) {
            Double numerator = parseNumber(value.substring(0, slash).trim());
            Double denominator = parseNumber(value.substring(slash + 1).trim());
            if (numerator == null || denominator == null || denominator == 0) return null;
            return numerator / denominator;
        }

        Double direct = parseNumber(value);
        if (direct == null || direct <= 0) return null;
        return direct;
    }

    public boolean hasNumber() {
        return number != null;
    }

    public Double numberValue() {
        return number;
    }

    public boolean dependsOnPercentage() {
        if (token != null && token.unit == UNIT_PERCENT) return true;
        if (terms != null && terms.stream().anyMatch(t -> t.unit == UNIT_PERCENT)) return true;
        return mathArgs != null && Arrays.stream(mathArgs).anyMatch(CssLength::dependsOnPercentage);
    }

    public boolean isPercent() {
        return percent;
    }

    public Double resolve(double percentBasis) {
        return resolve(percentBasis, usesEm() ? Size.getRootFontSize() : Text.DEFAULT_FONT_SIZE);
    }

    private boolean usesEm() {
        if (token != null && token.unit == UNIT_EM) return true;
        if (terms != null) {
            for (LengthToken term : terms) if (term.unit == UNIT_EM) return true;
        }
        if (mathArgs != null) {
            for (CssLength argument : mathArgs) if (argument.usesEm()) return true;
        }
        return false;
    }

    public Double resolve(double percentBasis, double emBasis) {
        return switch (kind) {
            case KIND_SINGLE -> evalLengthToken(token, percentBasis, emBasis);
            case KIND_CALC -> {
                double result = 0;
                for (int index = 0; index < terms.size(); index++) {
                    result += evalLengthToken(terms.get(index), percentBasis, emBasis);
                }
                yield result;
            }
            case KIND_MATH -> resolveMath(percentBasis, emBasis);
            default -> null;
        };
    }

    private Double resolveMath(double percentBasis, double emBasis) {
        double[] resolved = new double[mathArgs.length];
        for (int index = 0; index < mathArgs.length; index++) {
            Double length = mathArgs[index].resolve(percentBasis, emBasis);
            if (length == null) return null;
            resolved[index] = length;
        }
        return switch (mathName) {
            case "min" -> {
                double result = resolved[0];
                for (int index = 1; index < resolved.length; index++) result = Math.min(result, resolved[index]);
                yield result;
            }
            case "max" -> {
                double result = resolved[0];
                for (int index = 1; index < resolved.length; index++) result = Math.max(result, resolved[index]);
                yield result;
            }
            case "clamp" -> resolved.length == 3
                    ? Math.max(resolved[0], Math.min(resolved[1], resolved[2])) : null;
            default -> null;
        };
    }

    public double resolveOr(double fallback, double percentBasis) {
        Double resolved = resolve(percentBasis);
        return resolved == null ? fallback : resolved;
    }

    public double resolveOr(double fallback, double percentBasis, double emBasis) {
        Double resolved = resolve(percentBasis, emBasis);
        return resolved == null ? fallback : resolved;
    }

    private record LengthToken(double value, int unit) {
    }
}
