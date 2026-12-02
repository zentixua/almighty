package ua.zentix.almighty.act;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Artem's decision of 29.11: the game master speaks in two shapes, apart from the server's marked lines. To everyone
 * "Almighty: text" (the name in its accent colour, the text plain); to listed players "Almighty → you: text", gray
 * italic as a vanilla whisper. Nothing bold, and the name's colour never runs into the text.
 */
class ChatShapeTest {
    private static List<Style> styles(Component c) {
        List<Style> out = new ArrayList<>();
        c.visit((style, text) -> {
            if (!text.isEmpty()) out.add(style);
            return Optional.empty();
        }, Style.EMPTY);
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

    @Test
    void aPrivateAnswerReadsAsAWhisper() {
        Component en = Chat.whisper(Component.literal("only for you"), "en_us");
        assertEquals("Almighty → you: only for you", en.getString());
        assertEquals("Almighty → вам: только вам", Chat.whisper(Component.literal("только вам"), "ru_ru").getString());
        for (Style s : styles(en)) {
            assertEquals(color(ChatFormatting.GRAY), s.getColor());
            assertTrue(s.isItalic());
            assertFalse(s.isBold());
        }
        // The agent's own colour inside a whisper stays its own.
        Component coloured = Chat.whisper(Component.literal("gold").withStyle(ChatFormatting.GOLD), "en_us");
        List<Style> s = styles(coloured);
        assertEquals(color(ChatFormatting.GOLD), s.get(s.size() - 1).getColor());
    }
}
