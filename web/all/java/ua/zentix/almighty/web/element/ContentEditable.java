/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Box;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.FontDrawer;
import ua.zentix.almighty.web.render.Graph;
import ua.zentix.almighty.web.render.PoseMatrices;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.style.Text;
import ua.zentix.almighty.web.util.TextMetrics;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ContentEditable extends AbstractText {
    private boolean contentEditableEnabled;

    public ContentEditable(Document document, String tagName) {
        super(document, tagName);
    }

    @Override
    protected boolean supportsMultilineInput() {
        return true;
    }

    @Override
    protected void onInitFromDom(Element origin) {
        super.onInitFromDom(origin);

        if (!hasAttribute("value") && (value == null || value.isEmpty())) {
            String inlineText = origin == null ? "" : origin.getTextContent();
            if (inlineText == null) inlineText = "";
            value = inlineText.replace("\r\n", "\n").replace('\r', '\n');
        }
        if (!hasAttribute("maxlength")) {
            maxLength = Integer.MAX_VALUE;
        }

        contentEditableEnabled = resolveContentEditableEnabled();

        if (!childNodes.isEmpty()) {
            childNodes.clear();
            if (children == null) {
                children = new ArrayList<>();
            } else {
                children.clear();
            }
        }
        innerText = value == null ? "" : value;
        cursor = 0;
        selectionAnchor = cursor;
        clearSelection();
        getRenderer().text.clear();
    }

    @Override
    public void setAttribute(String name, String value) {
        super.setAttribute(name, value);
        syncContentEditableState(name);
    }

    @Override
    public void removeAttribute(String name) {
        super.removeAttribute(name);
        syncContentEditableState(name);
    }

    private void syncContentEditableState(String name) {
        if (!"contenteditable".equalsIgnoreCase(name)) return;
        contentEditableEnabled = resolveContentEditableEnabled();
        if (!contentEditableEnabled) {
            clearSelection();
        }
        getRenderer().text.clear();
        addDirtyFlags(Drawer.REPAINT);
    }

    private boolean resolveContentEditableEnabled() {
        if (!hasAttribute("contenteditable")) return false;
        String raw = getAttribute("contenteditable");
        return raw == null || !"false".equalsIgnoreCase(raw.trim());
    }

    public boolean isContentEditable() {
        return contentEditableEnabled;
    }

    @Override
    public boolean canEditText() {
        return contentEditableEnabled;
    }

    @Override
    public boolean canSelectText() {
        return contentEditableEnabled && super.canSelectText();
    }

    @Override
    public boolean canFocus() {
        return contentEditableEnabled;
    }

    @Override
    public void tick() {
        super.tick();
        if (value != null && !Objects.equals(innerText, value)) {
            innerText = value;
        }
    }

    @Override
    public void setTextContent(String value) {
        super.setTextContent(value);
        String current = getTextContent();
        String normalized = current == null ? "" : current.replace("\r\n", "\n").replace('\r', '\n');
        this.value = normalized;
        cursor = Math.min(cursor, normalized.length());
        selectionAnchor = cursor;
        clearSelection();
        undoStack.clear();
        getRenderer().text.clear();
    }

    @Override
    public String getInnerText() {
        // The editor value is already its rendered plaintext representation.
        // Running it through normal block layout would collapse embedded newlines.
        return value == null ? "" : value;
    }

    @Override
    public void setInnerText(String value) {
        // This element intentionally implements contenteditable="plaintext-only".
        // Keep its editing value and the rendered legacy text in one flat buffer.
        setTextContent(value == null ? "" : value.replace("\r\n", "\n").replace('\r', '\n'));
    }

    @Override
    protected void locateCursor(double mouseOffsetX, double mouseOffsetY) {
        String renderText = getRenderText();
        Text text = Text.of(this);
        text.content = renderText;
        Text.WrappedText wrapped = Text.wrap(text, Box.of(this).innerSize().width());
        List<String> lines = wrapped.lines();
        int[] starts = wrapped.starts();

        Box box = Box.of(this);
        double contentStartX = box.getBorderLeft() + box.getPaddingLeft();
        double contentStartY = box.getBorderTop() + box.getPaddingTop();
        double lineHeight = text.lineHeight;
        if (lineHeight <= 0) lineHeight = Size.DEFAULT_LINE_HEIGHT;

        double relativeY = mouseOffsetY - contentStartY + getScrollTop();
        int line = clamp((int) Math.floor(relativeY / lineHeight), 0, Math.max(0, lines.size() - 1));

        String lineText = lines.get(line);
        double alignX = textAlignX(text, lineText, line);
        double relativeX = mouseOffsetX - contentStartX + scrollLeft - alignX;
        double currentWidth = 0;
        int column = 0;
        for (int i = 0; i < lineText.length(); i++) {
            double charWidth = Size.measureText(this, String.valueOf(lineText.charAt(i)));
            if (relativeX <= currentWidth + charWidth / 2.0) break;
            currentWidth += charWidth;
            column++;
        }

        cursor = starts[line] + column;
        clampScroll();
    }

    private double textAlignX(Text text, String line, int lineIndex) {
        double lineWidth = Size.measureText(this, line);
        double contentWidth = Math.max(0, Box.of(this).innerSize().width());
        if (lineWidth > contentWidth) return 0;
        return TextMetrics.computeAlignedX(text, contentWidth, lineWidth, lineIndex == 0);
    }

    @Override
    protected void clampScroll() {
        String renderText = getRenderText();
        Text text = Text.of(this);
        text.content = renderText;
        Text.WrappedText wrapped = Text.wrap(text, Box.of(this).innerSize().width());
        List<String> lines = wrapped.lines();
        int[] starts = wrapped.starts();

        cursor = clamp(cursor, 0, renderText.length());

        double lineHeight = text.lineHeight;
        int cursorLine = resolveCursorLine(lines, starts, cursor);
        int lineStart = starts[cursorLine];
        int column = clamp(cursor - lineStart, 0, lines.get(cursorLine).length());
        double cursorX = Size.measureText(this, lines.get(cursorLine).substring(0, column));
        double cursorY = cursorLine * lineHeight;

        Size visibleSize = Box.of(this).innerSize();
        double visibleWidth = Math.max(0, visibleSize.width());
        double visibleHeight = Math.max(0, visibleSize.height());

        scrollWidth = wrapped.width();
        scrollHeight = wrapped.height(lineHeight);
        double desiredScrollLeft = scrollLeft;
        if (cursorX < desiredScrollLeft) desiredScrollLeft = cursorX;
        else if (cursorX > desiredScrollLeft + visibleWidth) desiredScrollLeft = cursorX - visibleWidth + 2;
        setTextScrollLeftImmediate(desiredScrollLeft);

        double desiredScrollTop = scrollTop;
        if (cursorY < desiredScrollTop) desiredScrollTop = cursorY;
        else if (cursorY + lineHeight > desiredScrollTop + visibleHeight) {
            desiredScrollTop = cursorY + lineHeight - visibleHeight + 2;
        }
        setTextScrollTopImmediate(desiredScrollTop);
        addDirtyFlags(Drawer.REPAINT);
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        Rect rectRenderer = Rect.of(this);
        if (phase == Base.RenderPhase.SHADOW) rectRenderer.drawShadow(poseStack);
        if (phase == Base.RenderPhase.BORDER) rectRenderer.drawBorder(poseStack);
        if (phase != Base.RenderPhase.BODY) return;

        rectRenderer.drawBody(poseStack);

        String renderText = getRenderText();
        if (renderText.isEmpty()) {
            if (canEditText() && Element.isElementFocusing(this)) {
                Text text = Text.of(this);
                Position contentPos = rectRenderer.getContentPosition();
                Graph.drawCursor(PoseMatrices.of(poseStack), (float) contentPos.x, (float) contentPos.y,
                        (float) Math.max(text.lineHeight, Size.DEFAULT_LINE_HEIGHT),
                        Text.getFontColor(this), lastBlinkTime);
            }
            return;
        }

        Text text = Text.of(this);
        double lineHeight = text.lineHeight;
        Position contentPos = rectRenderer.getContentPosition();
        double currentScrollLeft = scrollLeft;
        double currentScrollTop = getScrollTop();
        float baseX = (float) (contentPos.x - currentScrollLeft);
        float baseY = (float) (contentPos.y - currentScrollTop);

        text.content = renderText;
        Text.WrappedText wrapped = Text.wrap(text, Box.of(this).innerSize().width());
        List<String> lines = wrapped.lines();
        int[] starts = wrapped.starts();

        drawSelection(poseStack, text, lines, starts, baseX, baseY, lineHeight);

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            float y = (float) (baseY + i * lineHeight);
            float lineX = (float) (baseX + textAlignX(text, line, i));
            if (!canSelectText() || !hasSelection()) {
                text.content = line;
                text.color = new Color(Text.getFontColor(this));
                FontDrawer.drawFont(poseStack, text, new Position(lineX, y));
                continue;
            }

            int lineStart = starts[i];
            int lineEnd = lineStart + line.length();
            int min = Math.max(selMin(), lineStart);
            int max = Math.min(selMax(), lineEnd);
            if (min >= max) {
                text.content = line;
                text.color = new Color(Text.getFontColor(this));
                FontDrawer.drawFont(poseStack, text, new Position(lineX, y));
                continue;
            }

            String before = line.substring(0, min - lineStart);
            String selected = line.substring(min - lineStart, max - lineStart);
            String after = line.substring(max - lineStart);

            float segmentX = lineX;
            if (!before.isEmpty()) {
                text.content = before;
                text.color = new Color(Text.getFontColor(this));
                FontDrawer.drawFont(poseStack, text, new Position(segmentX, y));
                segmentX += (float) Size.measureText(this, before);
            }
            if (!selected.isEmpty()) {
                text.content = selected;
                text.color = new Color("#FFFFFF");
                FontDrawer.drawFont(poseStack, text, new Position(segmentX, y));
                segmentX += (float) Size.measureText(this, selected);
            }
            if (!after.isEmpty()) {
                text.content = after;
                text.color = new Color(Text.getFontColor(this));
                FontDrawer.drawFont(poseStack, text, new Position(segmentX, y));
            }
        }

        if (!canEditText() || !Element.isElementFocusing(this)) return;
        int cursorLine = resolveCursorLine(lines, starts, cursor);
        int lineStart = starts[cursorLine];
        int column = clamp(cursor - lineStart, 0, lines.get(cursorLine).length());
        double cursorOffset = Size.measureText(this, lines.get(cursorLine).substring(0, column));
        float cursorX = (float) (baseX + textAlignX(text, lines.get(cursorLine), cursorLine) + cursorOffset);
        float cursorY = (float) (baseY + cursorLine * lineHeight);
        Graph.drawCursor(PoseMatrices.of(poseStack), cursorX, cursorY, (float) lineHeight, Text.getFontColor(this), lastBlinkTime);
    }

    private void drawSelection(PoseStack poseStack, Text text, List<String> lines, int[] starts, float baseX, float baseY, double lineHeight) {
        if (!canSelectText()) return;
        if (!hasSelection()) return;

        int min = selMin();
        int max = selMax();
        if (min == max) return;

        for (int i = 0; i < lines.size(); i++) {
            String lineText = lines.get(i);
            int lineStart = starts[i];
            int lineEnd = lineStart + lineText.length();

            int drawStart = Math.max(min, lineStart);
            int drawEnd = Math.min(max, lineEnd);
            if (drawStart >= drawEnd) continue;

            double alignX = textAlignX(text, lineText, i);
            double startX = alignX + Size.measureText(this, lineText.substring(0, drawStart - lineStart));
            double endX = alignX + Size.measureText(this, lineText.substring(0, drawEnd - lineStart));
            float x0 = (float) (baseX + startX);
            float x1 = (float) (baseX + endX);
            float y0 = (float) (baseY + i * lineHeight);
            float y1 = (float) (y0 + lineHeight);
            Graph.drawFillRect(PoseMatrices.of(poseStack), x0, y0, x1, y1, Text.getSelectionColor(this));
        }
    }

    private int resolveCursorLine(List<String> lines, int[] starts, int cursorIndex) {
        int line = 0;
        while (line < lines.size() - 1 && cursorIndex > starts[line] + lines.get(line).length()) {
            line++;
        }
        return line;
    }
}
