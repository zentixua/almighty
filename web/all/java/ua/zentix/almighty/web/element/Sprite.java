/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.image.ImageHandle;
import ua.zentix.almighty.web.style.Style;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.style.Animation;

import java.util.*;
import java.util.regex.Pattern;

import ua.zentix.almighty.web.task.AbstractAsyncHandler;

public class Sprite extends Div {
    public static final String TAG_NAME = "SPRITE";
    private static final Set<String> MANAGED_STYLE_KEYS = Set.of(
            "background-image", "background-repeat", "background-position", "background-size",
            "animation", "animation-name", "animation-duration", "animation-delay",
            "animation-iteration-count", "animation-direction", "animation-fill-mode",
            "animation-timing-function", "animation-play-state"
    );
    private static final Set<String> SPRITE_ATTRS = Set.of(
            "src", "steps", "direction", "duration", "loop", "steps-mode", "autoplay",
            "initialframe", "fit"
    );
    private static final Pattern TIME_PATTERN = Pattern.compile("^\\+?([0-9]*\\.?[0-9]+)(s|ms)$");
    private static final String DEFAULT_DURATION = "1s";

    static {
        Element.register(TAG_NAME, (document, string) -> new Sprite(document));
    }

    private final Set<String> invalidMetricsWarnings = new HashSet<>();
    private boolean internalStyleSync = false;
    private String userInlineStyle = "";
    private String managedInlineStyle = "";

    private boolean frameMetricsPending = false;
    private String pendingFrameMetricsSrc = "";

    public Sprite(Document document) {
        super(document);
    }

    private static boolean isHandleReady(ImageHandle handle) {
        return handle != null
                && handle.state() == AbstractAsyncHandler.AsyncState.READY
                && handle.texture() != null;
    }

    private static boolean valid(String value) {
        return value != null && !value.isBlank() && !"unset".equals(value);
    }

    private static String parseDuration(String raw) {
        if (!valid(raw)) return DEFAULT_DURATION;
        String duration = raw.trim().toLowerCase(Locale.ROOT);
        if (TIME_PATTERN.matcher(duration).matches()) return duration;
        return DEFAULT_DURATION;
    }

    private static String parseLoop(String raw) {
        if (!valid(raw)) return "infinite";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if ("infinite".equals(value)) return "infinite";
        int count = parsePositiveInt(value, -1);
        return count > 0 ? String.valueOf(count) : "infinite";
    }

    private static SpriteSpec.Direction parseDirection(String raw) {
        if (!valid(raw)) return SpriteSpec.Direction.RIGHT;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "left" -> SpriteSpec.Direction.LEFT;
            case "up" -> SpriteSpec.Direction.UP;
            case "down" -> SpriteSpec.Direction.DOWN;
            default -> SpriteSpec.Direction.RIGHT;
        };
    }

    private static SpriteSpec.StepsMode parseStepsMode(String raw) {
        if (!valid(raw)) return SpriteSpec.StepsMode.END;
        return "start".equalsIgnoreCase(raw.trim())
                ? SpriteSpec.StepsMode.START
                : SpriteSpec.StepsMode.END;
    }

    private static boolean parseAutoplay(String raw) {
        if (!valid(raw)) return true;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return !("false".equals(value) || "0".equals(value) || "no".equals(value) || "off".equals(value));
    }

    private static SpriteSpec.FitMode parseFitMode(String raw) {
        if (!valid(raw)) return SpriteSpec.FitMode.NONE;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "contain" -> SpriteSpec.FitMode.CONTAIN;
            case "cover" -> SpriteSpec.FitMode.COVER;
            case "stretch" -> SpriteSpec.FitMode.STRETCH;
            default -> SpriteSpec.FitMode.NONE;
        };
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static int parseNonNegativeInt(String raw, int fallback) {
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(parsed, 0);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String frameOffset(SpriteSpec.Direction direction, int frameIndex, int frameW, int frameH) {
        int x = 0;
        int y = 0;
        int safeIndex = Math.max(frameIndex, 0);

        switch (direction) {
            case RIGHT -> x = -safeIndex * frameW;
            case LEFT -> x = safeIndex * frameW;
            case DOWN -> y = -safeIndex * frameH;
            case UP -> y = safeIndex * frameH;
        }
        return x + "px " + y + "px";
    }

    private static String toBackgroundSize(SpriteSpec.FitMode fit) {
        return switch (fit) {
            case CONTAIN -> "contain";
            case COVER -> "cover";
            case STRETCH -> "100% 100%";
            case NONE -> "auto";
        };
    }

    private static String toCssUrl(String resolvedSrc) {
        if (Loader.isRemotePath(resolvedSrc)) return "url(\"" + resolvedSrc + "\")";
        return "url(\"/" + resolvedSrc + "\")";
    }

    private static String sanitizeUserStyle(String rawStyle) {
        LinkedHashMap<String, String> declarations = parseStyle(rawStyle);
        for (String key : MANAGED_STYLE_KEYS) {
            declarations.remove(key);
        }
        return toStyleString(declarations);
    }

    private static String mergeStyle(String userStyle, String managedStyle) {
        LinkedHashMap<String, String> result = parseStyle(userStyle);
        result.putAll(parseStyle(managedStyle));
        return toStyleString(result);
    }

    private static LinkedHashMap<String, String> parseStyle(String rawStyle) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        if (rawStyle == null || rawStyle.isBlank()) return result;

        String[] entries = rawStyle.split(";");
        for (String entry : entries) {
            String part = entry.trim();
            if (part.isEmpty()) continue;

            int colonIndex = part.indexOf(':');
            if (colonIndex <= 0 || colonIndex >= part.length() - 1) continue;
            String key = part.substring(0, colonIndex).trim().toLowerCase(Locale.ROOT);
            String value = part.substring(colonIndex + 1).trim();
            if (key.isEmpty() || value.isEmpty()) continue;
            result.put(key, value);
        }
        return result;
    }

    private static String toStyleString(Map<String, String> declarations) {
        if (declarations == null || declarations.isEmpty()) return "";
        StringBuilder style = new StringBuilder();
        for (Map.Entry<String, String> entry : declarations.entrySet()) {
            style.append(entry.getKey()).append(":").append(entry.getValue()).append(";");
        }
        return style.toString();
    }

    private static String normalizeAttr(String name) {
        if (name == null) return "";
        return name.replace("-", "").toLowerCase(Locale.ROOT);
    }

    @Override
    protected void onInitFromDom(Element origin) {
        userInlineStyle = sanitizeUserStyle(getAttribute("style"));
        rebuildSpriteRuntime();
        applyManagedStyle();
    }

    @Override
    public void setAttribute(String name, String value) {
        if (internalStyleSync) {
            super.setAttribute(name, value);
            return;
        }

        String key = normalizeAttr(name);
        if ("style".equals(key)) {
            userInlineStyle = sanitizeUserStyle(value);
            rebuildSpriteRuntime();
            applyManagedStyle();
            return;
        }

        super.setAttribute(name, value);
        if (shouldRebuildForAttr(key)) {
            rebuildSpriteRuntime();
            applyManagedStyle();
        }
    }

    @Override
    public void removeAttribute(String name) {
        if (internalStyleSync) {
            super.removeAttribute(name);
            return;
        }

        String key = normalizeAttr(name);
        if ("style".equals(key)) {
            userInlineStyle = "";
            rebuildSpriteRuntime();
            applyManagedStyle();
            return;
        }

        super.removeAttribute(name);
        if (shouldRebuildForAttr(key)) {
            rebuildSpriteRuntime();
            applyManagedStyle();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (!frameMetricsPending || pendingFrameMetricsSrc.isBlank()) return;

        ImageHandle handle =
                ImageAsyncHandler.INSTANCE
                        .request(pendingFrameMetricsSrc, this, false);
        if (!isHandleReady(handle)) return;

        clearPendingFrameMetrics();
        rebuildSpriteRuntime();
        applyManagedStyle();
    }

    private boolean shouldRebuildForAttr(String key) {
        return "class".equals(key) || SPRITE_ATTRS.contains(key);
    }

    private void rebuildSpriteRuntime() {
        String resolvedSrc = resolveSpriteSource();
        if (resolvedSrc.isEmpty()) {
            clearPendingFrameMetrics();
            managedInlineStyle = "";
            return;
        }

        SpriteSpec.Direction direction = parseDirection(getAttr("direction"));
        int initialFrame = parseNonNegativeInt(getAttr("initialFrame"), 0);
        SpriteSpec.FitMode fitMode = parseFitMode(getAttr("fit"));

        int steps = parsePositiveInt(getAttr("steps"), -1);
        if (steps <= 0) {
            clearPendingFrameMetrics();
            managedInlineStyle = buildStaticManagedStyle(resolvedSrc, fitMode, direction, initialFrame, null);
            return;
        }

        FrameMetrics frameMetrics = resolveFrameMetrics(resolvedSrc, steps, direction);
        if (frameMetrics == null) {
            managedInlineStyle = buildStaticManagedStyle(resolvedSrc, fitMode, direction, initialFrame, null);
            return;
        }

        int clampedInitial = Math.min(initialFrame, Math.max(steps - 1, 0));
        SpriteSpec spec = new SpriteSpec(
                resolvedSrc,
                steps,
                direction,
                parseDuration(getAttr("duration")),
                parseLoop(getAttr("loop")),
                parseStepsMode(getAttr("steps-mode")),
                parseAutoplay(getAttr("autoplay")),
                frameMetrics.frameW(),
                frameMetrics.frameH(),
                clampedInitial,
                fitMode
        );

        Style baseStyle = buildBaseStyleWithoutManaged();
        managedInlineStyle = buildManagedStyle(spec, baseStyle);
    }

    private void applyManagedStyle() {
        String mergedStyle = mergeStyle(userInlineStyle, managedInlineStyle);
        String currentStyle = getAttribute("style");
        if (Objects.equals(currentStyle, mergedStyle)) return;

        internalStyleSync = true;
        try {
            super.setAttribute("style", mergedStyle);
        } finally {
            internalStyleSync = false;
        }
    }

    private Style buildBaseStyleWithoutManaged() {
        Style base = new Style();
        base.mergeCascade(cssCache, userInlineStyle);
        return base;
    }

    private String buildManagedStyle(SpriteSpec spec, Style baseStyle) {
        LinkedHashMap<String, String> managed = new LinkedHashMap<>();
        managed.put("background-image", toCssUrl(spec.src()));
        managed.put("background-repeat", "no-repeat");
        managed.put("background-position", frameOffset(spec.direction(), spec.initialFrame(), spec.frameW(), spec.frameH()));
        managed.put("background-size", toBackgroundSize(spec.fit()));

        if (!spec.autoplay()) {
            return toStyleString(managed);
        }

        String spriteName = SpriteKeyframesRegistrar.ensureRegistered(document, spec);
        String spriteTiming = "steps(" + spec.steps() + ", " + spec.stepsMode().cssValue() + ")";
        String spriteAnimationSegment = spriteName + " " + spec.duration() + " " + spriteTiming + " " + spec.loop();
        String externalAnimation = valid(baseStyle.animation) ? baseStyle.animation.trim() : "";
        managed.put("animation", externalAnimation.isEmpty()
                ? spriteAnimationSegment
                : spriteAnimationSegment + ", " + externalAnimation);
        return toStyleString(managed);
    }

    private String buildStaticManagedStyle(String resolvedSrc, SpriteSpec.FitMode fitMode, SpriteSpec.Direction direction,
                                           int initialFrame, FrameMetrics frameMetrics) {
        LinkedHashMap<String, String> managed = new LinkedHashMap<>();
        managed.put("background-image", toCssUrl(resolvedSrc));
        managed.put("background-repeat", "no-repeat");
        managed.put("background-size", toBackgroundSize(fitMode));

        if (frameMetrics != null && initialFrame > 0) {
            managed.put("background-position", frameOffset(direction, initialFrame, frameMetrics.frameW(), frameMetrics.frameH()));
        } else {
            managed.put("background-position", "0px 0px");
        }
        return toStyleString(managed);
    }

    private FrameMetrics resolveFrameMetrics(String resolvedSrc, int steps, SpriteSpec.Direction direction) {
        ImageHandle handle =
                ImageAsyncHandler.INSTANCE
                        .request(resolvedSrc, this, false);
        if (!isHandleReady(handle)) {
            markPendingFrameMetrics(resolvedSrc);
            return null;
        }

        clearPendingFrameMetrics();
        int textureW = handle.texture().getWidth();
        int textureH = handle.texture().getHeight();
        if (textureW <= 0 || textureH <= 0) {
            warnInvalidFrameMetrics("not a size of a picture", resolvedSrc, steps, direction, textureW, textureH);
            return null;
        }

        int frameW;
        int frameH;
        switch (direction) {
            case DOWN, UP -> {
                frameW = textureW;
                frameH = textureH / steps;
            }
            default -> {
                frameW = textureW / steps;
                frameH = textureH;
            }
        }

        if (frameW <= 0 || frameH <= 0) {
            warnInvalidFrameMetrics("not a size of a frame", resolvedSrc, steps, direction, textureW, textureH);
            return null;
        }
        return new FrameMetrics(frameW, frameH);
    }

    private void markPendingFrameMetrics(String resolvedSrc) {
        frameMetricsPending = true;
        pendingFrameMetricsSrc = resolvedSrc;
    }

    private void clearPendingFrameMetrics() {
        frameMetricsPending = false;
        pendingFrameMetricsSrc = "";
    }

    private void warnInvalidFrameMetrics(String reason, String resolvedSrc, int steps,
                                         SpriteSpec.Direction direction, int textureW, int textureH) {
        String key = resolvedSrc + "|" + steps + "|" + direction + "|" + textureW + "x" + textureH + "|" + reason;
        if (!invalidMetricsWarnings.add(key)) return;
        ApricityUI.LOGGER.warn(
                "a sprite's frame has no size: {}, src={}, steps={}, direction={}, texture={}x{}",
                reason, resolvedSrc, steps, direction, textureW, textureH
        );
    }

    private String resolveSpriteSource() {
        String src = getAttr("src");
        if (src.isBlank()) return "";
        return Loader.resolve(document.getPath(), src);
    }

    private String getAttr(String name) {
        Map<String, String> attrs = getAttributes();
        String direct = attrs.getOrDefault(name, "");
        if (!direct.isBlank()) return direct.trim();

        for (Map.Entry<String, String> entry : attrs.entrySet()) {
            if (normalizeAttr(entry.getKey()).equals(normalizeAttr(name))) {
                return entry.getValue() == null ? "" : entry.getValue().trim();
            }
        }
        return "";
    }

    private record FrameMetrics(int frameW, int frameH) {
    }

    private record SpriteSpec(
            String src,
            int steps,
            Direction direction,
            String duration,
            String loop,
            StepsMode stepsMode,
            boolean autoplay,
            int frameW,
            int frameH,
            int initialFrame,
            FitMode fit
    ) {
        private enum Direction {
            RIGHT,
            LEFT,
            UP,
            DOWN
        }

        private enum StepsMode {
            START,
            END;

            String cssValue() {
                return this == START ? "start" : "end";
            }
        }

        private enum FitMode {
            NONE,
            CONTAIN,
            COVER,
            STRETCH
        }
    }

    private record SpriteKey(
            String src,
            int steps,
            SpriteSpec.Direction direction,
            int frameW,
            int frameH
    ) {
    }

    private static class SpriteKeyframesCache {
        private static final Map<Document, SpriteKeyframesCache> DOCUMENT_CACHES =
                Collections.synchronizedMap(new WeakHashMap<>());

        private final Map<SpriteKey, String> keyToName = new HashMap<>();
        private final Map<SpriteKey, Boolean> injected = new HashMap<>();

        static SpriteKeyframesCache of(Document document) {
            return DOCUMENT_CACHES.computeIfAbsent(document, ignored -> new SpriteKeyframesCache());
        }

        private static String buildName(SpriteKey key) {
            String raw = key.src() + "|" + key.steps() + "|" + key.direction() + "|" + key.frameW() + "|" + key.frameH();
            return "aui_sprite_" + Integer.toUnsignedString(raw.hashCode(), 16);
        }

        synchronized String resolveName(SpriteKey key) {
            return keyToName.computeIfAbsent(key, SpriteKeyframesCache::buildName);
        }

        synchronized boolean markInjectedIfNeeded(SpriteKey key) {
            if (Boolean.TRUE.equals(injected.get(key))) return false;
            injected.put(key, true);
            return true;
        }
    }

    private static final class SpriteKeyframesRegistrar {
        private static String ensureRegistered(Document document, SpriteSpec spec) {
            SpriteKey key = new SpriteKey(spec.src(), spec.steps(), spec.direction(), spec.frameW(), spec.frameH());
            SpriteKeyframesCache cache = SpriteKeyframesCache.of(document);
            String name = cache.resolveName(key);
            if (cache.markInjectedIfNeeded(key)) {
                register(name, spec);
            }
            return name;
        }

        private static void register(String animationName, SpriteSpec spec) {
            int dx = 0;
            int dy = 0;
            int travelX = spec.steps() * spec.frameW();
            int travelY = spec.steps() * spec.frameH();

            switch (spec.direction()) {
                case RIGHT -> dx = -travelX;
                case LEFT -> dx = travelX;
                case DOWN -> dy = -travelY;
                case UP -> dy = travelY;
            }

            Map<String, String> start = new HashMap<>();
            start.put("background-position", "0px 0px");
            Map<String, String> end = new HashMap<>();
            end.put("background-position", dx + "px " + dy + "px");

            Animation.registerKeyframe(animationName, 0.0, start);
            Animation.registerKeyframe(animationName, 100.0, end);
        }
    }
}
