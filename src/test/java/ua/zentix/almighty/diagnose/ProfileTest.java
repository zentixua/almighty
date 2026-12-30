package ua.zentix.almighty.diagnose;

import jdk.jfr.FlightRecorder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a recording takes and what it leaves; that it names a slow mod: GameTest {@code GmProfileGameTests}. */
class ProfileTest {
    private static final String NOBODY = "no such thread";

    /** Nothing else is recorded: other events of Java's carry environment variables, arguments and paths. */
    @Test
    void recordsTheseEventsAlone() {
        try (Profile p = Profile.start(NOBODY)) {
            Set<String> on = FlightRecorder.getFlightRecorder().getRecordings().stream().flatMap(r -> r.getSettings().entrySet().stream())
                    .filter(s -> s.getKey().endsWith("#enabled") && s.getValue().equals("true"))
                    .map(s -> s.getKey().substring(0, s.getKey().indexOf('#'))).collect(Collectors.toCollection(TreeSet::new));
            // An event class goes by its number in the settings.
            on.removeIf(name -> name.chars().allMatch(Character::isDigit));
            assertEquals(new TreeSet<>(Set.of("jdk.ExecutionSample", "jdk.NativeMethodSample", "jdk.ObjectAllocationSample",
                    "jdk.GCPhasePause", "jdk.GCHeapSummary", "jdk.CPULoad")), on);
        }
        assertEquals(List.of(), FlightRecorder.getFlightRecorder().getRecordings());
    }

    @Test
    void leavesNoFile() throws Exception {
        Map<String, Object> r = Profile.record(NOBODY, 1);
        assertEquals(0, r.get("samples"));
        assertEquals(List.of(), recordings());
    }

    /** Files in this process's own recording folders, whose names end with its number; another's may not even be ours to read. */
    private static List<Path> recordings() throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> own = Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")), "*_" + ProcessHandle.current().pid())) {
            for (Path folder : own) {
                try (DirectoryStream<Path> in = Files.newDirectoryStream(folder, "*.jfr")) {
                    in.forEach(files::add);
                }
            }
        }
        return files;
    }

    @Test
    void aRecordingEndsOnceAndHasABound() {
        Profile p = Profile.start(NOBODY);
        p.stop();
        p.close();
        assertThrows(IllegalStateException.class, p::stop);
        assertThrows(IllegalArgumentException.class, () -> Profile.record(NOBODY, Profile.MAX_SECONDS + 1));
        assertThrows(IllegalArgumentException.class, () -> Profile.record(NOBODY, Double.NaN));
        assertTrue(FlightRecorder.getFlightRecorder().getRecordings().isEmpty());
    }
}
