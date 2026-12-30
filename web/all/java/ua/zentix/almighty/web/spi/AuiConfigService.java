/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

/**
 * Loader-side configuration access.
 *
 * <p>The loader owns the config model (Forge {@code ForgeConfigSpec}) and
 * implements this interface so {@code common} DevTools, resource manager and
 * rendering code can read and update settings without referencing the loader
 * config class directly. Registered through {@link AuiServices}.</p>
 */
public interface AuiConfigService {
    boolean debugAutoReload();

    void setDebugAutoReload(boolean value);

    boolean aiAutoScreenshot();

    void setAiAutoScreenshot(boolean value);

    boolean frameTimingHud();

    void setFrameTimingHud(boolean value);

    boolean remoteDebug();

    void setRemoteDebug(boolean value);

    boolean viewportZoomPassThrough();

    void setViewportZoomPassThrough(boolean value);

    boolean blockMouseEventsWhenCursorHidden();

    void setBlockMouseEventsWhenCursorHidden(boolean value);

    float worldWindowDepthOffsetScale();

    void setWorldWindowDepthOffsetScale(double value);

    int worldWindowMaxDisplayDistance();

    void setWorldWindowMaxDisplayDistance(int value);

    boolean worldWindowLodEnabled();

    void setWorldWindowLodEnabled(boolean value);

    int worldWindowFullDetailDistance();

    void setWorldWindowFullDetailDistance(int value);

    int worldWindowReducedDetailDistance();

    void setWorldWindowReducedDetailDistance(int value);

    boolean initialCommitSliceEnabled();

    void setInitialCommitSliceEnabled(boolean value);

    float initialCommitSliceMs();

    void setInitialCommitSliceMs(double value);

    /**
     * Persists the current config values to disk.
     */
    void save();

    void markClientReloadPending();

    boolean consumeClientReloadPending();
}
