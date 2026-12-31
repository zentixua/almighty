package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mixin.EntitySelectorAccess;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.effect.EffectReader;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A question to the world within an event, in the game's own words: {@code {"if": {"command": "if score duel state matches 1 unless
 * entity @s[tag=referee]"}}} is what {@code execute if … unless …} says, all of it holding. It answers yes or no and hands on no
 * data (that is a {@code call}'s), and only while the event happens, where a {@code cancel} may stand.
 *
 * <p>Each condition is run by itself as the last of an {@code execute}: vanilla then says whether it did not hold or could not be
 * judged (a place not loaded, a score nobody made); within a chain it leaves both out in silence. Refused: a {@code function}
 * (of any length), {@code blocks} and a selector that searches further than {@link #MAX_REACH} (what they cost a tick is not measured).
 */
public final class Asks {
    static final String KIND = "ask";
    /** Blocks along a side of the box a selector of entities may search. */
    static final int MAX_REACH = 66;
    private static final Set<String> FIRST = Set.of("if", "unless");
    private static final String FORM = "{\"if\": {\"command\": \"if … unless …\"}}: conditions of the game's execute, such as if score duel state matches 1 unless entity @s[tag=referee]";

    private Asks() {}

    /** The question {@code condition} asks, or null when it is one on fields (a field {@code command} that is some other text, too). */
    static String text(JsonElement condition, String at) throws RpcException {
        if (!(condition instanceof JsonObject o) || !question(o)) {
            plain(condition, at);
            return null;
        }
        if (o.size() > 1) throw RpcException.badRequest(at + ": a command stands alone in its if; put one if in the other");
        String text = o.get("command").getAsString().strip();
        if (text.length() > 1000) throw RpcException.badRequest(at + ".command: at most 1000 characters");
        return text;
    }

    /** Refuses a question where only fields are asked, which would be a comparison that never holds. */
    static void plain(JsonElement condition, String at) throws RpcException {
        if (condition instanceof JsonArray a) {
            for (JsonElement e : a) plain(e, at);
        } else if (condition instanceof JsonObject o) {
            if (question(o)) throw RpcException.badRequest(at + ": a command is asked by an if of its own in then: " + FORM);
            for (JsonElement e : o.asMap().values()) plain(e, at);
        }
    }

    private static boolean question(JsonObject o) {
        return o.get("command") instanceof JsonPrimitive p && p.isString() && FIRST.contains(p.getAsString().strip().split("\\s", 2)[0]) && p.getAsString().strip().contains(" ");
    }

    /** One condition: parsed with the source it is asked with, or read for {@link #others}. */
    private static ParseResults<CommandSourceStack> parsed(CommandSourceStack source, String one) throws RpcException {
        ParseResults<CommandSourceStack> p = CommandTree.of(source.getServer()).parse(one, source);
        if (CommandWalk.complete(p)) return p;
        String why = p.getExceptions().values().stream().findFirst().map(CommandSyntaxException::getMessage).orElse("not whole, or not allowed at this permission level");
        throw RpcException.badRequest("if " + one.substring("execute ".length()) + ": " + why);
    }

    /**
     * The conditions of {@code question}, each a command of its own ({@code execute if …}). Refuses what is no chain of them and
     * what may cost more than a tick has. Resolves nothing. Server thread.
     */
    static List<String> conditions(CommandSourceStack source, String question) throws RpcException {
        String whole = "execute " + question;
        ParseResults<CommandSourceStack> p = parsed(CommandWalk.full(source), whole);
        List<String> out = new ArrayList<>();
        for (CommandContextBuilder<CommandSourceStack> c = p.getContext(); c != null; c = c.getChild()) {
            var nodes = c.getNodes();
            if (nodes.isEmpty()) continue;
            // The first holds the word execute too.
            int from = out.isEmpty() ? 1 : 0;
            String first = nodes.size() > from ? nodes.get(from).getNode().getName() : "";
            if (!FIRST.contains(first)) throw RpcException.badRequest("if " + question + ": only if and unless stand here, not " + first + "; " + FORM);
            String kind = nodes.size() > from + 1 ? nodes.get(from + 1).getNode().getName() : "";
            if (kind.equals("function") || kind.equals("blocks")) {
                throw RpcException.badRequest("if " + question + ": " + kind + " may take longer than a tick has; ask for a score, a block, an entity or a predicate");
            }
            for (var a : c.getArguments().values()) {
                if (a.getResult() instanceof EntitySelector s && wide(s)) {
                    throw RpcException.badRequest("if " + question + ": a search of entities within an event needs an end: distance=..32, or dx, dy and dz of at most 64");
                }
            }
            out.add("execute " + whole.substring(nodes.get(from).getRange().getStart(), nodes.getLast().getRange().getEnd()));
        }
        return out;
    }

    /** A name, a UUID and the players online are few; other entities are searched where a box says, else in whole worlds. */
    private static boolean wide(EntitySelector s) {
        if (!s.includesEntities() || !s.usesSelector() || s.isSelfSelector()) return false;
        AABB box = ((EntitySelectorAccess) s).almighty$aabb();
        return box == null || Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) > MAX_REACH;
    }

    /** Whether the answer would tell of a player other than the one {@code self} says {@code @s} is. */
    static boolean others(CommandSourceStack source, List<String> conditions, boolean self) throws RpcException {
        for (String one : conditions) {
            for (CommandWalk.Part part : CommandWalk.parts(parsed(CommandWalk.full(source), one))) {
                if (part.value() instanceof EntitySelector s && EffectReader.mayHitPlayers(s) && !(self && s.isSelfSelector())) return true;
                // A predicate looks at whoever asks.
                if (part.literal() && part.name().equals("predicate") && !self) return true;
            }
        }
        return false;
    }

    /** Whether all of {@code conditions} hold for {@code source}. Server thread. */
    static boolean hold(CommandSourceStack source, List<String> conditions) throws RpcException {
        for (String one : conditions) {
            ParseResults<CommandSourceStack> p = parsed(source, one);
            for (CommandContextBuilder<CommandSourceStack> c = p.getContext(); c != null; c = c.getChild()) {
                for (var a : c.getArguments().values()) if (a.getResult() instanceof Coordinates at) loaded(source, at.getBlockPos(source), one);
            }
            var context = p.getContext().build(one);
            while (context.getChild() != null) context = context.getChild();
            try {
                if (context.getCommand().run(context) <= 0) return false;
            } catch (CommandSyntaxException e) {
                if (no(e)) return false;
                throw new RpcException(409, "unknown", "if " + one.substring("execute ".length()) + ": " + e.getMessage());
            }
        }
        return true;
    }

    /** Vanilla would load a chunk that is on its way, and wait for it. */
    private static void loaded(CommandSourceStack source, BlockPos at, String one) throws RpcException {
        if (one.contains(" loaded ")) return;
        if (source.getLevel().getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) == null) {
            throw new RpcException(409, "unknown", "if " + one.substring("execute ".length()) + ": " + at.toShortString() + " is not loaded, so nobody knows");
        }
    }

    /** "Test failed", in its two forms: it does not hold. Any other error is no answer. */
    private static boolean no(CommandSyntaxException e) {
        return e.getRawMessage() instanceof Component c && c.getContents() instanceof TranslatableContents t && t.getKey().startsWith("commands.execute.conditional.fail");
    }
}
