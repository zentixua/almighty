package ua.zentix.almighty.gametest;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.feed.GmCommand;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The command reference names every command the server has (docs/reference/commands.md and its Russian twin,
 * docs-style.md "One fact, one page"): each literal under /almighty in the server's own command tree has a heading
 * {@code ### /almighty <literal>}, each heading's literal words are a path in that tree, /gm and each of its control
 * words ({@link GmCommand#WORDS}) have a heading, and no {@code ### /gm <word>} heading names a word /gm does not take.
 * A command's deeper literals ({@code /almighty owner add}, {@code role set}) are described under its top-level
 * heading, the page's structure, so only those with a heading of their own are required ({@link #OWN_HEADINGS}, each
 * also checked to be in the tree); a new deeper literal needs no heading, only words under its command's. The
 * settings, nodes and policy keys are checked in the unit test ReferenceCoverageTest; what each command does is the
 * review's.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmReferenceGameTests {
    private GmReferenceGameTests() {}

    /** Deeper command paths with a heading of their own (a different right or a different job from their parent's). */
    private static final List<List<String>> OWN_HEADINGS = List.of(List.of("almighty", "undo", "since"), List.of("almighty", "policy", "undo"));

    private static Path root() {
        // The GameTest server runs in run/<node>/gametest; the docs are in the repository above it.
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("docs/reference/commands.md"))) return dir;
        }
        throw new GameTestAssertException("no docs/reference/commands.md above " + Path.of("").toAbsolutePath());
    }

    /** The literal words of each {@code ### /<command> ...} heading, up to the first argument. */
    private static List<List<String>> headings(Path page) throws IOException {
        List<List<String>> out = new ArrayList<>();
        for (String line : Files.readAllLines(page)) {
            if (!line.startsWith("### /")) continue;
            List<String> words = new ArrayList<>();
            for (String w : line.substring(5).strip().split("\\s+")) {
                if (w.startsWith("<") || w.startsWith("[")) break;
                words.add(w);
            }
            out.add(words);
        }
        return out;
    }

    @GameTest(template = "floor", batch = "gm_reference_commands")
    public static void everyCommandHasItsHeading(GameTestHelper h) throws IOException {
        CommandNode<CommandSourceStack> root = ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()).getRoot();
        CommandNode<CommandSourceStack> almighty = root.getChild("almighty");
        if (almighty == null || root.getChild("gm") == null) throw new GameTestAssertException("no /almighty or /gm on the server");
        List<String> errors = new ArrayList<>();
        Path base = root();
        for (Path page : List.of(base.resolve("docs/reference/commands.md"), base.resolve("docs/ru/reference/commands.md"))) {
            List<List<String>> headings = headings(page);
            for (CommandNode<CommandSourceStack> child : almighty.getChildren()) {
                if (!(child instanceof LiteralCommandNode<CommandSourceStack> literal)) continue;
                boolean found = headings.stream().anyMatch(w -> w.size() >= 2 && w.get(0).equals("almighty") && w.get(1).equals(literal.getLiteral()));
                if (!found) errors.add(page + ": no heading for /almighty " + literal.getLiteral());
            }
            for (List<String> path : OWN_HEADINGS) {
                CommandNode<CommandSourceStack> node = root;
                for (String w : path) node = node == null ? null : node.getChild(w);
                if (!(node instanceof LiteralCommandNode<?>)) errors.add("/" + String.join(" ", path) + " is no longer a command: drop it from OWN_HEADINGS");
                if (!headings.contains(path)) errors.add(page + ": no heading for /" + String.join(" ", path));
            }
            if (!headings.contains(List.of("gm"))) errors.add(page + ": no heading for /gm");
            for (String word : GmCommand.WORDS) {
                if (!headings.contains(List.of("gm", word))) errors.add(page + ": no heading for /gm " + word);
            }
            for (List<String> words : headings) {
                if (words.isEmpty()) continue;
                if (words.get(0).equals("gm")) {
                    // /gm takes one text: its words are the controls, anything else is a message.
                    if (words.size() > 1 && (words.size() > 2 || !GmCommand.WORDS.contains(words.get(1)))) errors.add(page + ": /gm takes no " + String.join(" ", words.subList(1, words.size())));
                    continue;
                }
                CommandNode<CommandSourceStack> node = root;
                for (String w : words) {
                    node = node.getChild(w);
                    if (!(node instanceof LiteralCommandNode<?>)) {
                        errors.add(page + ": the heading /" + String.join(" ", words) + " is no command (at " + w + ")");
                        break;
                    }
                }
            }
        }
        if (!errors.isEmpty()) throw new GameTestAssertException(String.join("\n", errors));
        h.succeed();
    }
}
