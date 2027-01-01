package ua.zentix.almighty.bot;

//? if >=26.1 {
/*import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.ButtonListDialog;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.DialogListDialog;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.ServerLinksDialog;
import net.minecraft.server.dialog.SimpleDialog;
import net.minecraft.server.dialog.action.Action;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.BooleanInput;
import net.minecraft.server.dialog.input.NumberRangeInput;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// The dialog a bot has open, as its player's screen shows and answers it (26.x; earlier games have none).
final class OpenDialog {
    // One button: what it says, its hint, what a press does with what the inputs hold.
    private record Button(Component label, Optional<Component> hint, Optional<Action> action) {}

    private final Dialog dialog;
    private final List<Button> buttons = new ArrayList<>();

    OpenDialog(Dialog dialog, ServerPlayer p) {
        this.dialog = dialog;
        switch (dialog) {
            case SimpleDialog simple -> simple.mainActions().forEach(this::add);
            case MultiActionDialog multi -> multi.actions().forEach(this::add);
            case DialogListDialog list -> list.dialogs().forEach(d -> buttons.add(new Button(d.value().common().computeExternalTitle(), Optional.empty(),
                    Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.ShowDialog(d))))));
            case ServerLinksDialog links -> Mc.server(p).serverLinks().entries().forEach(l -> buttons.add(new Button(l.displayName(), Optional.empty(),
                    Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.OpenUrl(l.link()))))));
            default -> {}
        }
        if (dialog instanceof ButtonListDialog list) list.exitAction().ifPresent(this::add);
    }

    private void add(ActionButton b) {
        buttons.add(new Button(b.button().label(), b.button().tooltip(), b.action()));
    }

    String title() {
        return dialog.common().title().getString();
    }

    JsonObject describe() {
        JsonObject o = new JsonObject();
        o.addProperty("title", title());
        JsonArray text = new JsonArray();
        for (var body : dialog.common().body()) {
            if (body instanceof PlainMessage m) text.add(m.contents().getString());
            else if (body instanceof ItemBody item) {
                text.add(item.item().create().getHoverName().getString() + item.description().map(m -> ": " + m.contents().getString()).orElse(""));
            }
        }
        if (!text.isEmpty()) o.add("text", text);
        JsonArray inputs = new JsonArray();
        for (Input in : dialog.common().inputs()) inputs.add(input(in));
        if (!inputs.isEmpty()) o.add("inputs", inputs);
        JsonArray list = new JsonArray();
        for (Button b : buttons) {
            JsonObject one = new JsonObject();
            one.addProperty("label", b.label.getString());
            b.hint.ifPresent(h -> one.addProperty("hint", h.getString()));
            list.add(one);
        }
        o.add("buttons", list);
        // Whoever opened it wrote it: a player with the command, a datapack, a mod.
        o.add("untrusted", Inbox.untrusted("title", "text", "inputs", "buttons"));
        return o;
    }

    private static JsonObject input(Input in) {
        JsonObject o = new JsonObject();
        o.addProperty("key", in.key());
        switch (in.control()) {
            case TextInput t -> {
                o.addProperty("label", t.label().getString());
                o.addProperty("holds", t.initial());
                o.addProperty("max_length", t.maxLength());
            }
            case BooleanInput b -> {
                o.addProperty("label", b.label().getString());
                o.addProperty("holds", b.initial());
            }
            case NumberRangeInput n -> {
                o.addProperty("label", n.label().getString());
                o.addProperty("holds", n.rangeInfo().computeScaledValue(n.rangeInfo().initialSliderValue()));
                o.addProperty("from", n.rangeInfo().start());
                o.addProperty("to", n.rangeInfo().end());
            }
            case SingleOptionInput s -> {
                o.addProperty("label", s.label().getString());
                o.addProperty("holds", chosen(s));
                JsonArray options = new JsonArray();
                s.entries().forEach(e -> options.add(e.id()));
                o.add("options", options);
            }
            default -> o.addProperty("label", "?");
        }
        return o;
    }

    private static String chosen(SingleOptionInput s) {
        return s.initial().orElse(s.entries().getFirst()).id();
    }

    List<String> labels() {
        return buttons.stream().map(b -> b.label.getString()).toList();
    }

    // What the button at this place does, its inputs holding "with" and else what they held at first; empty: nothing but what the dialog does itself.
    Optional<ClickEvent> press(int place, JsonObject with, Bot bot) throws Steps.Failed {
        Map<String, Action.ValueGetter> values = new LinkedHashMap<>();
        for (Input in : dialog.common().inputs()) values.put(in.key(), value(in, with.get(in.key()), bot));
        for (String key : with.keySet()) if (!values.containsKey(key)) throw new Steps.Failed("with: the dialog has no input " + key + "; it has " + values.keySet());
        return buttons.get(place).action.flatMap(a -> a.createAction(values));
    }

    // Closed by Escape: what the dialog does then. Null: Escape does not close it.
    Optional<ClickEvent> escape() {
        if (!dialog.common().canCloseWithEscape()) return null;
        Map<String, Action.ValueGetter> none = new LinkedHashMap<>();
        for (Input in : dialog.common().inputs()) none.put(in.key(), value(in, null, null));
        return dialog.onCancel().flatMap(a -> a.createAction(none));
    }

    // Whether a press leaves it open.
    boolean stays() {
        return dialog.common().afterAction() == DialogAction.NONE;
    }

    // As the client's own controls answer (InputControlHandlers): the words a command template gets and the tag a custom click does.
    private static Action.ValueGetter value(Input in, JsonElement given, Bot bot) throws Steps.Failed {
        String at = "with." + in.key() + ": ";
        return switch (in.control()) {
            case BooleanInput b -> {
                boolean on = given == null ? b.initial() : primitive(given, at + "true or false", JsonPrimitive::isBoolean).getAsBoolean();
                yield getter(on ? b.onTrue() : b.onFalse(), ByteTag.valueOf(on));
            }
            case NumberRangeInput n -> {
                var range = n.rangeInfo();
                float slider = range.initialSliderValue();
                if (given != null) {
                    float v = primitive(given, at + "a number", JsonPrimitive::isNumber).getAsFloat();
                    if (!(v >= Math.min(range.start(), range.end()) && v <= Math.max(range.start(), range.end()))) {
                        throw new Steps.Failed(at + "from " + range.start() + " to " + range.end());
                    }
                    slider = range.end() == range.start() ? 0 : (v - range.start()) / (range.end() - range.start());
                }
                float v = range.computeScaledValue(slider);
                yield getter(v == (int) v ? Integer.toString((int) v) : Float.toString(v), FloatTag.valueOf(v));
            }
            case SingleOptionInput s -> {
                String id = given == null ? chosen(s) : primitive(given, at + "one of its options", JsonPrimitive::isString).getAsString();
                if (s.entries().stream().noneMatch(e -> e.id().equals(id))) throw new Steps.Failed(at + "one of " + s.entries().stream().map(SingleOptionInput.Entry::id).toList());
                yield getter(id, StringTag.valueOf(id));
            }
            case TextInput t -> {
                String text = given == null ? t.initial() : primitive(given, at + "a text", JsonPrimitive::isString).getAsString();
                if (given != null) {
                    if (text.length() > t.maxLength()) throw new Steps.Failed(at + "at most " + t.maxLength() + " characters");
                    Steps.words(bot, at, text, t.multiline().isPresent());
                }
                yield getter(StringTag.escapeWithoutQuotes(text), StringTag.valueOf(text));
            }
            default -> throw new Steps.Failed(at + "an input of a kind a bot does not know");
        };
    }

    private static JsonPrimitive primitive(JsonElement e, String wants, java.util.function.Predicate<JsonPrimitive> is) throws Steps.Failed {
        if (e instanceof JsonPrimitive p && is.test(p)) return p;
        throw new Steps.Failed(wants);
    }

    private static Action.ValueGetter getter(String words, Tag tag) {
        return new Action.ValueGetter() {
            @Override
            public String asTemplateSubstitution() {
                return words;
            }

            @Override
            public Tag asTag() {
                return tag;
            }
        };
    }
}
*///?}
