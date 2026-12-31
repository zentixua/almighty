package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.WorldCoordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mixin.EntitySelectorAccess;
import ua.zentix.almighty.mixin.ScoreHolderSelectorAccess;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A question to the world within an event, in the game's own words: {@code {"if": {"command": "if score duel state matches 1 unless
 * entity @s[tag=referee]"}}} is what {@code execute if … unless …} says, all of it holding. It answers yes or no and hands on no
 * data (that is a {@code call}'s), and only while the event happens, where a {@code cancel} may stand.
 *
 * <p>Each condition is run by itself as the last of an {@code execute}: vanilla then says whether it did not hold or could not be
 * judged (a place not loaded, an objective that does not exist); within a chain it leaves both out in silence. What it may ask is
 * told from its text alone ({@link One}): a right that depended on whom it finds would answer by its refusal.
 */
public final class Asks {
    static final String KIND = "ask";
    /** The code of a refusal that says nobody can tell now. */
    static final String UNKNOWN = "unknown";
    /** The code of a refusal of text that is no command: once its fields are filled, whoever caused the event may have done that. */
    static final String UNREAD = "unread";
    /** The code of a refusal of a search or an area that is too large, which a field may have made so too. */
    static final String WIDE = "wide", AREA = "area";
    /** The errors that say there is nothing to look at: nobody matches, no container, no block entity. */
    private static final List<String> NOTHING = List.of("argument.entity.notfound", "commands.item.source.", "commands.data.block.invalid");
    /** What a field may become, tried in its place as a rule is made. */
    private static final List<String> SAMPLES = List.of("1", "x", "minecraft:stone", "minecraft:pig", "survival", "minecraft:overworld", "minecraft:plains", "hotbar.0");
    /** Chunks along a side of the box a selector may search: no more are loaded around a player at the longest view distance. */
    static final int MAX_CHUNKS = 65;
    private static final Set<String> FIRST = Set.of("if", "unless");
    /** What the game can say of a place or a thing named, with what it takes to know whether it is loaded. */
    private static final Set<String> KINDS = Set.of("biome", "block", "blocks", "data", "dimension", "entity", "items", "loaded", "score", "stopwatch");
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
        if (!FIRST.contains(text.split("\\s", 2)[0])) {
            throw RpcException.badRequest(at + ".command: begin with if or unless, without execute; " + FORM + ". An event's typed command is asked as {\"command\": {\"in\": [\"…\"]}}");
        }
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
        if (!(o.get("command") instanceof JsonPrimitive p) || !p.isString()) return false;
        String[] words = CommandWalk.unslash(p.getAsString().strip()).split("\\s+", 3);
        return words.length > 1 && (FIRST.contains(words[0]) || words[0].equals("execute") && FIRST.contains(words[1]));
    }

    /**
     * One condition as a command of its own ({@code execute if …}). {@code others}: it may tell of a player or what is theirs, whoever
     * is there now: a search for entities (a pet, a boat somebody sits in), a name, {@code @s} at somebody else's event. A score by its
     * holder's name is on everybody's screen. {@code self}: it says {@code @s}.
     */
    record One(String text, String kind, boolean others, boolean self) {
        String asked() {
            return text.substring("execute ".length()) + ": ";
        }
    }

    /**
     * The conditions of {@code question}. Refuses what is no chain of them, and what could not be answered whatever is there.
     * Finds nobody and reads no place. Server thread.
     */
    static List<One> conditions(CommandSourceStack source, String question) throws RpcException {
        List<One> out = new ArrayList<>();
        conditions(source, question, out);
        return out;
    }

    /** {@code out}: told each that was read, also when the whole is no command. */
    private static void conditions(CommandSourceStack source, String question, List<One> out) throws RpcException {
        String whole = "execute " + question;
        ParseResults<CommandSourceStack> p = CommandTree.of(source.getServer()).parse(whole, CommandWalk.full(source));
        for (CommandContextBuilder<CommandSourceStack> c = p.getContext(); c != null; c = c.getChild()) {
            var nodes = c.getNodes();
            // The first holds the word execute too.
            int from = out.isEmpty() ? 1 : 0;
            if (nodes.size() <= from) continue;
            String first = nodes.get(from).getNode().getName();
            if (!FIRST.contains(first)) throw RpcException.badRequest(question + ": only if and unless stand here, not " + first + "; " + FORM);
            String kind = nodes.size() > from + 1 ? nodes.get(from + 1).getNode().getName() : "";
            if (!kind.isEmpty() && !KINDS.contains(kind)) {
                throw RpcException.badRequest(question + ": " + kind + " is not asked within an event (a function may take longer than a tick has: ask it by a call after the event; a predicate may look at a place that is not loaded); there are " + String.join(", ", new java.util.TreeSet<>(KINDS)));
            }
            boolean others = false, self = false;
            for (var a : c.getArguments().values()) {
                EntitySelector s = selector(a.getResult());
                if (s == null) continue;
                others = true;
                self |= s.isSelfSelector();
                if (PREDICATE.matcher(a.getRange().get(whole)).find()) throw RpcException.badRequest(question + ": no predicate within an event: it may look at a place that is not loaded");
                if (wide(s)) {
                    throw new RpcException(400, WIDE, question + ": a search of entities everywhere finds only what is loaded, so its no means nothing: give it an end, distance=..32 or dx, dy and dz");
                }
            }
            if (kind.equals("blocks") && c.getArguments().get("start") != null && c.getArguments().get("end") != null
                    && c.getArguments().get("start").getResult() instanceof WorldCoordinates begin && c.getArguments().get("end").getResult() instanceof WorldCoordinates last
                    && begin.isXRelative() == last.isXRelative() && begin.isYRelative() == last.isYRelative() && begin.isZRelative() == last.isZRelative()
                    && !small(begin.getBlockPos(source), last.getBlockPos(source))) {
                throw new RpcException(400, AREA, question + ": an area of at most 32768 blocks");
            }
            out.add(new One("execute " + whole.substring(nodes.get(from).getRange().getStart(), nodes.getLast().getRange().getEnd()), kind, others, self));
        }
        whole(p, question + ": ");
    }

    private static final java.util.regex.Pattern PREDICATE = java.util.regex.Pattern.compile("[\\[,]\\s*[\"']?predicate[\"']?\\s*=");

    /**
     * As {@link #conditions} of a question with fields, before any is known. Each field in turn takes the sample with which the text
     * is read furthest; where that ends at a field, what it may become is not known here and the rest is read as it is asked.
     */
    static Shape shape(CommandSourceStack source, String question) throws RpcException {
        java.util.Map<String, String> given = new java.util.LinkedHashMap<>();
        Declarative.named(question).forEach(f -> given.put(f, SAMPLES.getFirst()));
        int left = MAX_SAMPLED;
        for (String f : given.keySet()) {
            if (--left < 0) break;
            int best = -1;
            String sample = null;
            for (String s : SAMPLES) {
                given.put(f, s);
                List<int[]> filledIn = new ArrayList<>();
                int end = end(source, filled(question, given, filledIn));
                if (end == SHORT) end = Integer.MAX_VALUE;
                // As far as in the question itself: a long sample is no step forward.
                for (int[] v : filledIn) end -= Math.clamp(end - v[2], 0, v[3] - v[2]);
                if (end > best) {
                    best = end;
                    sample = s;
                }
            }
            given.put(f, sample);
        }
        List<int[]> values = new ArrayList<>();
        String filled = filled(question, given, values);
        int end = end(source, filled);
        List<One> out = new ArrayList<>();
        try {
            conditions(source, filled, out);
        } catch (RpcException e) {
            // Corners a field gives are known at the fire.
            if (!e.code().equals(UNREAD) && !e.code().equals(AREA)) throw e;
            if (e.code().equals(UNREAD) && (end == SHORT || values.stream().noneMatch(v -> v[0] <= end && end <= v[1] + 1))) {
                throw RpcException.badRequest(question + ": no command, whatever its fields are: " + e.getMessage());
            }
            return new Shape(out, "if " + question + ": what its fields become decides whether it is a command, so not all of it was checked; one that is none stops the act. Try it once");
        }
        return new Shape(out, null);
    }

    /** What could be read of a question with fields; {@code note}: what to tell whoever makes the rule when that was not all. */
    record Shape(List<One> conditions, String note) {}

    /** Fields of one question that are given samples; each takes some parses on the server thread. */
    static final int MAX_SAMPLED = 8;
    /** {@link #end} of a text that is right as far as it goes and stops too early. */
    private static final int SHORT = -1;

    /** {@code question} with its fields given; {@code values}: told where the word each stands in is, and where it is itself. */
    private static String filled(String question, java.util.Map<String, String> given, List<int[]> values) {
        var m = java.util.regex.Pattern.compile("\\{([A-Za-z0-9_.]+)}").matcher(question);
        StringBuilder out = new StringBuilder();
        List<int[]> at = new ArrayList<>();
        while (m.find()) {
            if (!given.containsKey(m.group(1))) continue;
            m.appendReplacement(out, "");
            int from = out.length();
            out.append(given.get(m.group(1)));
            at.add(new int[] {from, out.length(), from, out.length()});
        }
        String text = m.appendTail(out).toString();
        if (values != null) {
            for (int[] v : at) {
                while (v[0] > 0 && " [,={".indexOf(text.charAt(v[0] - 1)) < 0) v[0]--;
                while (v[1] < text.length() && " ],}".indexOf(text.charAt(v[1])) < 0) v[1]++;
                values.add(v);
            }
        }
        return text;
    }

    /** How far {@code question} is read as a command: its length when it is one. */
    private static int end(CommandSourceStack source, String question) {
        String whole = "execute " + question;
        ParseResults<CommandSourceStack> p = CommandTree.of(source.getServer()).parse(whole, CommandWalk.full(source));
        if (CommandWalk.complete(p)) return question.length();
        if (p.getExceptions().isEmpty() && !p.getReader().canRead()) return SHORT;
        int at = p.getExceptions().values().stream().mapToInt(CommandSyntaxException::getCursor).max().orElse(p.getReader().getCursor());
        return Math.max(at, 8) - 8;
    }

    private static void whole(ParseResults<CommandSourceStack> p, String asked) throws RpcException {
        if (CommandWalk.complete(p)) return;
        String why = p.getExceptions().values().stream().findFirst().map(CommandSyntaxException::getMessage).orElse("not whole, or not allowed at this permission level");
        throw new RpcException(400, UNREAD, asked + why);
    }

    /** The selector an argument holds, a score holder's too. */
    private static EntitySelector selector(Object argument) {
        if (argument instanceof EntitySelector s) return s;
        return argument instanceof ScoreHolderArgument.SelectorResult r ? ((ScoreHolderSelectorAccess) r).almighty$selector() : null;
    }

    /** Whether it searches entities with no end or a further one than is ever loaded; a name and the players online are found wherever they are. */
    private static boolean wide(EntitySelector s) {
        if (!searches(s)) return false;
        AABB box = ((EntitySelectorAccess) s).almighty$aabb();
        return box == null || Math.max(box.getXsize(), box.getZsize()) > (MAX_CHUNKS - 1) * 16;
    }

    private static boolean searches(EntitySelector s) {
        return s.includesEntities() && s.usesSelector() && !s.isSelfSelector();
    }

    /** A condition read, to be asked of any source. */
    record Ready(One one, ParseResults<CommandSourceStack> parsed, com.mojang.brigadier.context.CommandContext<CommandSourceStack> last) {}

    /**
     * {@code conditions} read with {@code reader}, a source without a player: a permission plugin answers for a player whether they
     * may use execute, and it is not they who ask.
     */
    static List<Ready> ready(CommandSourceStack reader, List<One> conditions) throws RpcException {
        List<Ready> out = new ArrayList<>();
        for (One one : conditions) {
            ParseResults<CommandSourceStack> p = CommandTree.of(reader.getServer()).parse(one.text(), reader);
            whole(p, one.asked());
            var context = p.getContext().build(one.text());
            for (var c = context; c != null; c = c.getChild()) context = c;
            out.add(new Ready(one, p, context));
        }
        return out;
    }

    /** Whether all of {@code conditions} hold for {@code source}. Server thread. */
    static boolean hold(CommandSourceStack source, List<Ready> conditions) throws RpcException {
        for (Ready ready : conditions) {
            One one = ready.one();
            var p = ready.parsed();
            var context = ready.last().copyFor(source);
            if (!one.kind().equals("loaded")) loaded(source, p, one);
            try {
                if (context.getCommand().run(context) <= 0) return false;
            } catch (CommandSyntaxException e) {
                if (says(e, List.of("commands.execute.conditional.fail"))) return false;
                if (!says(e, NOTHING)) throw unknown(one, e.getMessage());
                // What is not there has nothing: if it had is no, unless it had is yes.
                if (one.text().startsWith("execute if ")) return false;
            }
        }
        return true;
    }

    private static RpcException unknown(One one, String why) {
        return new RpcException(409, UNKNOWN, one.asked() + why);
    }

    /** What it looks at is there: vanilla waits for a chunk that is on its way, and finds no entity where none are loaded. */
    private static void loaded(CommandSourceStack source, ParseResults<CommandSourceStack> p, One one) throws RpcException {
        ServerLevel level = source.getLevel();
        List<BlockPos> places = new ArrayList<>();
        for (CommandContextBuilder<CommandSourceStack> c = p.getContext(); c != null; c = c.getChild()) {
            for (var a : c.getArguments().values()) {
                if (a.getResult() instanceof Coordinates at) {
                    places.add(at.getBlockPos(source));
                    continue;
                }
                EntitySelector s = selector(a.getResult());
                if (s != null && s.includesEntities() && !s.usesSelector() && !found(s, source)) throw unknown(one, "no entity of that UUID is loaded, so nobody knows");
                if (s == null || !searches(s)) continue;
                var access = (EntitySelectorAccess) s;
                AABB box = access.almighty$aabb().move(access.almighty$position().apply(source.getPosition()));
                for (int x = (int) Math.floor(box.minX) >> 4; x <= (int) Math.floor(box.maxX) >> 4; x++) {
                    for (int z = (int) Math.floor(box.minZ) >> 4; z <= (int) Math.floor(box.maxZ) >> 4; z++) {
                        if (!level.areEntitiesLoaded(Mc.chunkKey(x, z))) throw unknown(one, "around " + (x << 4) + ", " + (z << 4) + " the entities are not loaded, so nobody knows");
                    }
                }
            }
        }
        if (one.kind().equals("blocks") && places.size() == 3) {
            BlockPos from = places.get(0), to = places.get(1), size = to.subtract(from);
            if (!small(from, to)) throw new RpcException(400, AREA, one.asked() + "an area of at most 32768 blocks");
            ready(level, from, to, one);
            ready(level, places.get(2), places.get(2).offset(Math.abs(size.getX()), 0, Math.abs(size.getZ())), one);
            return;
        }
        for (BlockPos at : places) ready(level, at, at, one);
    }

    /** The game's own limit (about 2 ms), asked here: 1.21.1 counts in an int, which a vast area turns negative. */
    private static boolean small(BlockPos a, BlockPos b) {
        return (Math.abs((long) a.getX() - b.getX()) + 1) * (Math.abs((long) a.getY() - b.getY()) + 1) * (Math.abs((long) a.getZ() - b.getZ()) + 1) <= 32_768;
    }

    /** The blocks between {@code a} and {@code b}. */
    private static void ready(ServerLevel level, BlockPos a, BlockPos b, One one) throws RpcException {
        for (int x = Math.min(a.getX(), b.getX()) >> 4; x <= Math.max(a.getX(), b.getX()) >> 4; x++) {
            for (int z = Math.min(a.getZ(), b.getZ()) >> 4; z <= Math.max(a.getZ(), b.getZ()) >> 4; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) throw unknown(one, (x << 4) + ", " + (z << 4) + " is not loaded, so nobody knows");
            }
        }
    }

    private static boolean found(EntitySelector s, CommandSourceStack source) {
        try {
            return !s.findEntities(source).isEmpty();
        } catch (CommandSyntaxException e) {
            return false;
        }
    }

    private static boolean says(CommandSyntaxException e, List<String> keys) {
        return e.getRawMessage() instanceof Component c && c.getContents() instanceof TranslatableContents t && keys.stream().anyMatch(t.getKey()::startsWith);
    }
}
