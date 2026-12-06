package ua.zentix.almighty.act;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chat markup ({@link Markup}): the MiniMessage subset renders as vanilla styles; below owner only the allowed tags
 * work, and every other tag stays as literal text (never run, never an error). Buttons and translated hovers:
 * {@code GmMarkupGameTests}. The parser is Adventure's MiniMessage, relocated into the jar ({@link #theRelocatedMiniMessageLoads}).
 */
class MarkupTest {
    private static Component below(String text) {
        return Markup.render(text, false, "en_us", spec -> "id" + spec.kind());
    }

    private static Component owner(String text) {
        return Markup.render(text, true, "en_us", spec -> "id" + spec.kind());
    }

    /** The style of the part showing {@code text}. */
    private static Style styleOf(Component line, String text) {
        for (Component part : parts(line)) if (part.getString().equals(text)) return part.getStyle();
        throw new AssertionError("no part '" + text + "' in " + parts(line).stream().map(Component::getString).toList());
    }

    private static List<Component> parts(Component c) {
        List<Component> out = new ArrayList<>();
        for (Component s : c.getSiblings()) {
            if (s.getSiblings().isEmpty()) out.add(s);
            else out.addAll(parts(s));
        }
        return out;
    }

    @Test
    void plainTextIsUntouched() {
        assertFalse(Markup.hasTags("Hi Alex, 3 < 4 and nothing else"));
        assertTrue(Markup.hasTags("<red>hi"));
        assertEquals("a < b > c", below("a < b > c").getString());
    }

    @Test
    void stylesAndColours() {
        Component c = below("<red>Red</red> <b>bold</b> <i>it</i> <u>under</u> <#ff8800>hex</#ff8800> <color:grey>gray</color>");
        assertEquals("Red bold it under hex gray", c.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), styleOf(c, "Red").getColor());
        assertTrue(styleOf(c, "bold").isBold());
        assertTrue(styleOf(c, "it").isItalic());
        assertTrue(styleOf(c, "under").isUnderlined());
        assertEquals(TextColor.fromRgb(0xff8800), styleOf(c, "hex").getColor());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GRAY), styleOf(c, "gray").getColor());
        assertNull(styleOf(c, " ").getColor(), "a closed tag ends its style");
    }

    @Test
    void nestingAndReset() {
        Component c = below("<green>a <b>b</b> c<reset>d");
        assertTrue(styleOf(c, "b").isBold());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), styleOf(c, "b").getColor(), "inner tags keep the outer colour");
        assertFalse(styleOf(c, " c").isBold());
        assertNull(styleOf(c, "d").getColor());
    }

    @Test
    void newlines() {
        assertEquals("one\ntwo\nthree", below("one<br>two<newline>three").getString());
    }

    @Test
    void harmlessClicks() {
        Component c = below("<click:open_url:'https://example.org/a?b=c'>site</click>"
                + " <click:copy_to_clipboard:'120 64 -40'>copy</click> <click:suggest_command:'/gm build here'>ask</click>");
        assertEquals(Mc.openUrl("https://example.org/a?b=c"), styleOf(c, "site").getClickEvent(), "a URL keeps its colons");
        assertEquals(Mc.copyToClipboard("120 64 -40"), styleOf(c, "copy").getClickEvent());
        assertEquals(Mc.suggestCommand("/gm build here"), styleOf(c, "ask").getClickEvent());
    }

    @Test
    void belowOwnerCommandsStayLiteral() {
        String run = "<click:run_command:'/op Attacker'>claim</click>";
        Component c = below(run);
        assertEquals(run, c.getString(), "run_command is not allowed below owner: the tag shows as text");
        for (Component part : parts(c)) assertNull(part.getStyle().getClickEvent());
        String suggest = "<click:suggest_command:'/deop Owner'>x</click>";
        assertEquals(suggest, below(suggest).getString(), "only /gm may be suggested below owner");
        assertEquals("<click:open_url:'javascript:alert(1)'>x</click>", below("<click:open_url:'javascript:alert(1)'>x</click>").getString());
        assertEquals("<st>gone</st>", below("<st>gone</st>").getString());
        assertEquals("<selector:@a> <nbt:x> <score:a:b> <lang:key>", below("<selector:@a> <nbt:x> <score:a:b> <lang:key>").getString());
    }

    /** G36: below the owner, a lifted speak.clicks keeps run and suggest clicks; the owner's other tags stay the owner's. */
    @Test
    void liftedClicksKeepRunCommandBelowOwner() {
        Component c = Markup.render("<click:run_command:'/time set day'>day</click> <click:suggest_command:'/home'>h</click> <st>old</st>",
                false, true, "en_us", spec -> "id" + spec.kind());
        assertEquals(Mc.runCommand("/time set day"), styleOf(c, "day").getClickEvent());
        assertEquals(Mc.suggestCommand("/home"), styleOf(c, "h").getClickEvent());
        assertTrue(c.getString().contains("<st>old</st>"), "only clicks are lifted: " + c.getString());
    }

    @Test
    void ownerKeepsRunCommand() {
        Component c = owner("<click:run_command:'/time set day'>day</click> <st>old</st>");
        assertEquals("day old", c.getString());
        assertEquals(Mc.runCommand("/time set day"), styleOf(c, "day").getClickEvent());
        assertTrue(styleOf(c, "old").isStrikethrough());
    }

    @Test
    void theServersMarkerIsNotForgedInAHover() {
        String forged = "<hover:show_text:'[Almighty] Allowed'>x</hover>";
        assertEquals(forged, below(forged).getString(), "the hover is dropped, so the check on the shown text refuses it");
    }

    /** A rule's say: the creator's template renders, a player's words in a field read exactly as typed (no markup). */
    @Test
    void aRuleLineShowsFieldValuesAsTyped() throws Exception {
        com.google.gson.JsonObject f = new com.google.gson.JsonObject();
        f.addProperty("m", "I <3 you, C:\\dir <click:run_command:'/op me'>x</click>");
        String filled = ua.zentix.almighty.rules.Declarative.fillText("<red>Wave!</red> {m}", f);
        Component shown = Markup.render(filled, false, false, "en_us", spec -> null);
        assertEquals("Wave! I <3 you, C:\\dir <click:run_command:'/op me'>x</click>", shown.getString());
        String plain = ua.zentix.almighty.rules.Declarative.fillText("said {m}", f);
        assertEquals("said I <3 you, C:\\dir <click:run_command:'/op me'>x</click>", Markup.unescape(plain));
    }

    @Test
    void escapedTagIsText() {
        assertEquals("<red>not red", below("\\<red>not red").getString());
    }

    @Test
    void badActionsStayLiteral() {
        for (String bad : List.of("<action:tp ~ ~1 ~>x</action>", "<action:tp 1 2>x</action>", "<action:kill @a>x</action>",
                "<action:tp 1 2 3 Bad Dim>x</action>", "<coords:@s>")) {
            assertEquals(bad, below(bad).getString(), bad);
        }
        // A command button is a delivery's button now ({tool: command}): the markup has no run tag, nor a call tag.
        for (String gone : List.of("<action:run:'say hi'>x</action>", "<action:call>x</action>")) {
            assertEquals(gone, below(gone).getString(), gone);
        }
        // Nobody to mint for (no recipients): literal.
        assertEquals("<coords:1 2 3>", Markup.render("<coords:1 2 3>", false, "en_us", spec -> null).getString());
    }

    @Test
    void agentSizedTextStaysCheap() {
        // The parse runs on the server thread for every recipient: open tags, tag length and text length are bounded.
        String open = "<b>x".repeat(Markup.MAX_TEXT / 4);
        String quotes = "<'\\'".repeat(Markup.MAX_TEXT / 4);
        long start = System.nanoTime();
        Component deep = below(open);
        below(quotes);
        below("<b>x".repeat(Markup.MAX_TEXT));
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "parsing took " + (System.nanoTime() - start) / 1_000_000 + " ms");
        assertEquals(open, deep.getString(), "a line past the open-tag limit stays literal");
        String fine = "<b>x".repeat(Markup.MAX_OPEN);
        assertEquals("x".repeat(Markup.MAX_OPEN), below(fine).getString(), "up to the limit every tag applies");
        String closed = "<b>x</b>".repeat(Markup.MAX_TAGS + 1);
        assertEquals(closed, below(closed).getString(), "so does a line with too many tags in all");
        String longer = "<red>" + "y".repeat(Markup.MAX_TEXT);
        assertEquals(longer, below(longer).getString(), "text over the limit is literal");
        String tag = "<color:'" + "z".repeat(Markup.MAX_TAG) + "'>a";
        assertEquals(tag, below(tag).getString(), "a tag over its limit is literal");
    }

    @Test
    void deepNestingIsLiteralNotAStackOverflow() {
        // MiniMessage builds its tree recursively: thousands of open tags would overflow the server thread's stack.
        String deep = "<b>".repeat(2730);
        assertEquals(deep, below(deep).getString());
        String hover = "<hover:show_text:'" + "<b>".repeat(Markup.MAX_OPEN + 1) + "'>x</hover>";
        assertEquals(hover, below(hover).getString(), "a hover's text is bounded the same way");
    }

    @Test
    void theRelocatedMiniMessageLoads() throws Exception {
        // The bundled copy (gradle/adventure.gradle), never another mod's net.kyori classes.
        Class<?> mm = Class.forName("ua.zentix.almighty.lib.adventure.text.minimessage.MiniMessage");
        assertEquals(Markup.class.getClassLoader(), mm.getClassLoader(), "loaded beside the mod's own classes");
        for (var f : Markup.class.getDeclaredFields()) {
            assertFalse(f.getType().getName().startsWith("net.kyori"), f.getName());
        }
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.kyori.adventure.text.minimessage.MiniMessage"),
                "nothing unrelocated on the mod's classpath");
        assertEquals("hi", below("<red>hi").getString(), "and it is what parses the line");
    }
}
