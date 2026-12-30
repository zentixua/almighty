package ua.zentix.almighty.client.program;

import ua.zentix.almighty.client.diagnose.DiagnosePart;
import ua.zentix.almighty.client.door.GamePart;
import ua.zentix.almighty.client.page.Page;

import java.util.List;
import java.util.function.Function;

/** Every ability a program has beside the box's own words, one line each. */
public final class BoxParts {
    public static final List<Function<Box, BoxPart>> ALL = List.of(
            box -> new DiagnosePart(),
            box -> new GamePart(),
            box -> new MediaPart(),
            Page::new
    );

    /** Their large JavaScript, compiled as the player joins ({@link BoxPart#scripts}). */
    static final List<String> SCRIPTS = List.of(Page.LIBRARY, Page.CHARTS);

    private BoxParts() {}
}
