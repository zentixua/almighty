package ua.zentix.almighty.documents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 06.12 session B15: the shipped note's example wrote skills/raid.md without front matter, which the file tree refuses,
 * and minds copying it were refused twice. Every skill write a shipped note or the base shows passes the file tree's own
 * check ({@link FileTree#check}).
 */
class ShippedSkillExamplesTest {
    private static final Pattern WRITE = Pattern.compile("file (\\{\"action\": \"write\", \"path\": \"skills/[^\"]+\\.md\".*})");

    @Test
    void everyShippedSkillExamplePassesTheFileTree() throws IOException {
        Path root = null;
        for (Path dir = Path.of("").toAbsolutePath(); dir != null && root == null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("src/main/resources/data/almighty/almighty"))) root = dir;
        }
        assertTrue(root != null, "run from the project directory");
        int examples = 0;
        try (var files = Files.walk(root.resolve("src/main/resources/data/almighty/almighty"))) {
            for (Path f : files.filter(f -> f.toString().endsWith(".md")).toList()) {
                Matcher m = WRITE.matcher(Files.readString(f));
                while (m.find()) {
                    JsonObject call = JsonParser.parseString(m.group(1)).getAsJsonObject();
                    String path = call.get("path").getAsString();
                    assertNull(FileTree.check(path, call.get("text").getAsString()), f + ": " + path);
                    examples++;
                }
            }
        }
        assertTrue(examples >= 1, "the raid example is found");
    }
}
