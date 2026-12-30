package ua.zentix.almighty.act;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Artem's decision of 29.11: the game master speaks in two shapes, apart from the server's marked lines. To everyone
 * "Almighty: text" (the name in its accent colour, the text plain); to listed players "Almighty → you: text", the same
 * with a gray "→ you" (08.12: not vanilla's gray italic whisper). Nothing bold, and the name's colour never runs into
 * the text.
 */
class ChatShapeTest {
    private static List<Style> styles(Component c) {
        List<Style> out = new ArrayList<>();
        //? if >=26.4 {
        /*c.visitWithoutResult((style, text) -> {
            if (!text.isEmpty()) out.add(style);
            return java.util.Optional.empty();
        }, Style.EMPTY);
        *///?} else {
        for (Component part : c.toFlatList()) if (!part.getString().isEmpty()) out.add(part.getStyle());
        //?}
        return out;
    }

    private static net.minecraft.network.chat.TextColor color(ChatFormatting f) {
        return Style.EMPTY.withColor(f).getColor();
    }

    @Test
    void publicSpeechNamesTheGameMasterOnce() {
        Component line = Chat.speech("Almighty", Component.literal("Welcome!"));
        assertEquals("Almighty: Welcome!", line.getString());
        List<Style> s = styles(line);
        assertEquals(color(Chat.NAME_COLOR), s.get(0).getColor(), "the name in its accent colour");
        assertEquals(null, s.get(s.size() - 1).getColor(), "the text keeps the chat's own white");
        assertTrue(s.stream().noneMatch(Style::isBold), "nothing bold");
    }

    /**
     * Artem 08.12: a private answer reads as plainly as a public one: the name in its accent colour, a gray "→ you"
     * that marks it private, the text the chat's own white; nothing italic (vanilla's all-gray-italic whisper read
     * badly for whole conversations). The player's own echo stays gray, so answers stand out from it.
     */
    @Test
    void aPrivateAnswerReadsAsPlainlyAsAPublicOne() {
        Component en = Chat.whisper(Component.literal("only for you"), "en_us", "Almighty", null);
        assertEquals("Almighty → you: only for you", en.getString());
        assertEquals("Almighty → вам: только вам", Chat.whisper(Component.literal("только вам"), "ru_ru", "Almighty", null).getString());
        List<Style> s = styles(en);
        assertEquals(color(Chat.NAME_COLOR), s.get(0).getColor(), "the name in its accent colour");
        assertEquals(color(ChatFormatting.GRAY), s.get(1).getColor(), "the private mark gray");
        assertEquals(null, s.get(s.size() - 1).getColor(), "the text keeps the chat's own white");
        assertTrue(s.stream().noneMatch(st -> st.isItalic() || st.isBold()), "nothing italic or bold");
        // A character's line: its own name colour, never the game master's.
        Component as = Chat.whisper(Component.literal("hi"), "en_us", "Almighty", "Merlin");
        assertEquals("Merlin → you: hi", as.getString());
        assertEquals(color(Chat.CHARACTER_COLOR), styles(as).get(0).getColor());
        // The agent's own colour inside a whisper stays its own.
        Component coloured = Chat.whisper(Component.literal("gold").withStyle(ChatFormatting.GOLD), "en_us", "Almighty", null);
        List<Style> c = styles(coloured);
        assertEquals(color(ChatFormatting.GOLD), c.get(c.size() - 1).getColor());
        // The player's own line is gray and upright.
        for (Style e : styles(ua.zentix.almighty.feed.GmCommand.echo("hello", "en_us"))) {
            assertEquals(color(ChatFormatting.GRAY), e.getColor());
            assertFalse(e.isItalic());
        }
    }
}
