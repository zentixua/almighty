package ua.zentix.almighty.client.program;

import ua.zentix.almighty.client.diagnose.DiagnosePart;
import ua.zentix.almighty.client.door.GamePart;

import java.util.List;
import java.util.function.Function;

/** Every ability a program has beside the box's own words, one line each. */
public final class BoxParts {
    public static final List<Function<Box, BoxPart>> ALL = List.of(
            box -> new DiagnosePart(),
            box -> new GamePart()
    );

    private BoxParts() {}
}
