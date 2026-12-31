package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** What a player can click in a line of text: each stretch of it that has a click of its own, as its reader sees it. */
final class Buttons {
    private Buttons() {}

    record Button(String label, ClickEvent click) {}

    static List<Button> of(Component text) {
        List<Button> out = new ArrayList<>();
        ClickEvent[] before = {null};
        text.visit((style, part) -> {
            ClickEvent click = style.getClickEvent();
            if (click != null && !part.isEmpty() && !name(click)) {
                // One button may be written in several parts, each in its own colour.
                if (click.equals(before[0])) out.set(out.size() - 1, new Button(out.getLast().label + part, click));
                else out.add(new Button(part, click));
                before[0] = click;
            } else if (!part.isEmpty()) before[0] = null;
            return Optional.empty();
        }, Style.EMPTY);
        return out;
    }

    /** The click every player's name has: it writes {@code /tell <name>} into the chat box, and would stand under nearly every line. */
    private static boolean name(ClickEvent click) {
        return kind(click).equals("suggest_command") && value(click).startsWith("/tell ");
    }

    /** The game's name for what a click does ({@code run_command}). */
    static String kind(ClickEvent click) {
        //? if >=26.1 {
        /*return click.action().getSerializedName();
        *///?} else
        return click.getAction().getSerializedName();
    }

    /** What it does it with: the command, the address, the text; empty where that is no text. */
    static String value(ClickEvent click) {
        //? if >=26.1 {
        /*return switch (click) {
            case ClickEvent.RunCommand c -> c.command();
            case ClickEvent.SuggestCommand c -> c.command();
            case ClickEvent.CopyToClipboard c -> c.value();
            case ClickEvent.OpenUrl c -> c.uri().toString();
            case ClickEvent.ChangePage c -> String.valueOf(c.page());
            case ClickEvent.Custom c -> c.id().toString();
            case ClickEvent.ShowDialog c -> c.dialog().value().common().title().getString();
            default -> "";
        };
        *///?} else
        return click.getValue();
    }

    static JsonArray describe(List<Button> buttons) {
        JsonArray out = new JsonArray();
        for (Button b : buttons) {
            JsonObject o = new JsonObject();
            o.addProperty("label", b.label.strip());
            o.addProperty("does", kind(b.click));
            o.addProperty("value", value(b.click));
            out.add(o);
        }
        return out;
    }

    /**
     * The place of the button {@code wanted} names among {@code labels}: by its words, letters' case aside, or by its number from 0;
     * -1: none. Two with the same words are told apart only by number.
     */
    static int find(List<String> labels, JsonElement wanted) throws Steps.Failed {
        if (wanted.getAsJsonPrimitive().isNumber()) {
            int n = wanted.getAsInt();
            return n >= 0 && n < labels.size() ? n : -1;
        }
        int found = -1;
        for (int i = 0; i < labels.size(); i++) {
            if (!labels.get(i).strip().equalsIgnoreCase(wanted.getAsString().strip())) continue;
            if (found >= 0) throw new Steps.Failed("two buttons say \"" + wanted.getAsString() + "\": name it by its number, " + found + " or " + i);
            found = i;
        }
        return found;
    }
}
