/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.task;

import ua.zentix.almighty.web.ui.ToastManager;
import ua.zentix.almighty.web.world.WorldWindow;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.style.StyleAsyncHandler;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Window;

public final class FrameScheduler {
    public static void tick() {
        ToastManager.tick();
        WorldWindow.tick();
        Window.window.dispatchIntersectionObserverCallbacks();

        // 1) Drain async apply tasks (style/image/audio decode -> apply)
        StyleAsyncHandler.INSTANCE.tickApplyQueue();

        StyleAsyncHandler.INSTANCE.tickPendingBatches();
        ImageAsyncHandler.INSTANCE.tickApplyQueue();

        // 2) Frame-budgeted initialization and UI build tasks.
        FrameTaskScheduler.tick();

        // 3) Document commit / style flush / layout + paint-list updates
        for (Document document : Document.getAll()) {
            if (document == null) continue;
            ua.zentix.almighty.web.render.PageGuard.run(document, document::tickFrame);
        }
        Window.window.tickResizeObservers();
    }

    public static void renderBegin() {
    }
}
