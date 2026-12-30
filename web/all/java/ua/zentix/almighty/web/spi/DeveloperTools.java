/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.Position;
import org.slf4j.Logger;

/** Client hooks shared by all loaders. Lite has no inspector, preview windows or debug server. */
public class DeveloperTools {
    public static final DeveloperTools TOOLS = new DeveloperTools();

    public boolean available() { return false; }
    public void installLogBridge(Logger logger) {}
    public void drainLogs() {}
    public void startDebugServer() {}
    public void reconcileDebugServer() {}
    public void tickDebugServer() {}
    public void refresh() {}
    public void toggleInspector() {}
    public void toggleResourceManager() {}
    public void openResourceManager() {}
    public void closeResourceManager() {}
    public boolean isResourceManagerOpen() { return false; }
    public Document getToolDocument() { return null; }
    public boolean selectDocument(Document document) { return false; }
    public boolean prepareRender(Document document) { return false; }
    public void handleInspectMouseMove(Position position) {}
    public boolean handleInspectMouseDown(Position position, int button) { return false; }
    public boolean handleInspectMouseUp(int button) { return false; }
    public void drawPreview(PoseStack pose, Document owner) {}
    public void drawWorldPreview(PoseStack pose, Document owner) {}
}
