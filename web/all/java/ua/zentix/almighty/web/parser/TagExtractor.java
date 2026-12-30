/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.parser;

import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.util.AuiLog;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

abstract class TagExtractor {
    protected final String contextPath;
    protected final List<String> cachedSrcs = new ArrayList<>();
    protected final List<String> cachedContents = new ArrayList<>();
    private final Pattern openMarker;
    private final Pattern closeMarker;
    private final String logPrefix; // "CSS"/"JS"
    private final String tagName;   // "style"/"script"

    TagExtractor(String contextPath, Pattern openMarker, Pattern closeMarker, String logPrefix, String tagName) {
        this.contextPath = contextPath;
        this.openMarker = openMarker;
        this.closeMarker = closeMarker;
        this.logPrefix = logPrefix;
        this.tagName = tagName;
    }

    public String handle(String html) {
        if (html == null || html.isEmpty()) return html;

        String scanned = HTML.maskForTagScan(html);
        int openCount = HTML.countMatches(openMarker, scanned);
        int closeCount = HTML.countMatches(closeMarker, scanned);
        if (openCount != closeCount) {
            ApricityUI.LOGGER.warn(
                    "[AUI {}] unmatched {} tag path={} openTags={} closeTags={}",
                    logPrefix, tagName, AuiLog.source(contextPath), openCount, closeCount
            );
        }
        return extract(html, scanned);
    }

    protected String extract(String html, String scanned) {
        return extract(html);
    }

    protected String removeTags(String html, Pattern tagPattern) {
        return removeTags(html, HTML.maskForTagScan(html), tagPattern);
    }

    protected String removeTags(String html, String scanned, Pattern tagPattern) {
        Matcher matcher = tagPattern.matcher(scanned);
        StringBuilder sb = null;
        int cursor = 0;
        while (matcher.find()) {
            onTag(
                    html.substring(matcher.start(1), matcher.end(1)),
                    html.substring(matcher.start(2), matcher.end(2))
            );
            if (sb == null) sb = new StringBuilder(html.length());
            sb.append(html, cursor, matcher.start());
            cursor = matcher.end();
        }
        if (sb == null) return html;
        sb.append(html, cursor, html.length());
        return sb.toString();
    }

    protected abstract String extract(String html);

    protected abstract void onTag(String attrText, String inner);

    public List<String> sourceSnapshot() {
        return List.copyOf(cachedSrcs);
    }

    public List<String> contentSnapshot() {
        return List.copyOf(cachedContents);
    }

    public abstract void pushToDocument(Document document);
}
