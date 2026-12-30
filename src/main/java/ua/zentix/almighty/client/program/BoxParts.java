package ua.zentix.almighty.client.program;

import java.util.List;
import java.util.function.Function;

/** Every ability a program has beside the box's own words, one line each. */
public final class BoxParts {
    public static final List<Function<Box, BoxPart>> ALL = List.of(
            ua.zentix.almighty.client.page.Page::new
    );

    /** Their large JavaScript, compiled as the player joins ({@link BoxPart#scripts}). */
    static final List<String> SCRIPTS = List.of(ua.zentix.almighty.client.page.Page.LIBRARY, ua.zentix.almighty.client.page.Page.CHARTS);

    private BoxParts() {}
}
