package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.AngleArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.MessageArgument;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.LocalCoordinates;
import net.minecraft.commands.arguments.coordinates.RotationArgument;
import net.minecraft.commands.arguments.coordinates.Vec2Argument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.mixin.EntitySelectorAccess;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Whether a command needs the person who runs it, themself: their entity ({@code @s}, a target left out) or where they
 * stand and look ({@code ~}, {@code ^}, {@code @p}, a distance). Vanilla does not fail such a command without them: it
 * selects nobody, or counts from another place, silently (#693). So it is read on vanilla's parse before anything runs:
 * every argument by its parsed value, what is left out by the arguments the command's node still offers, and what
 * {@code execute} supplies on the way ({@code as Bob at @s} needs nobody else). A command whose parse does not show whom it
 * acts for (a mod's, a function) counts as needing them. Resolves nothing.
 */
final class NeedsPlayer {
    private static final String ENTITY = "@s or a target left out means them", POSITION = "~, ^, @p, a distance or a place left out counts from where they stand",
            ROTATION = "^ or a relative turn counts from where they look", UNSEEN = "what it does with whoever runs it cannot be read";
    /** Vanilla commands that read whoever runs them without an argument for it: loot tables, a search or a roll in their name. */
    private static final Set<String> RUNNER = Set.of("loot", "locate", "random.roll", "test");
    /** Vanilla commands where a target or place left out means everyone or none, not whoever runs them. */
    private static final Set<String> OPTIONAL = Set.of("bossbar.set.players", "scoreboard.players.list", "forceload.query", "particle");
    /** The conditions of {@code execute if|unless} that show in their arguments what they look at. */
    private static final Set<String> CONDITIONS = Set.of("biome", "block", "blocks", "data", "dimension", "entity", "items", "loaded", "score", "stopwatch");

    private boolean entity, position, rotation;
    private String needs;

    private final HolderLookup.Provider registries;

    private NeedsPlayer(HolderLookup.Provider registries) {
        this.registries = registries;
    }

    /** Why {@code parsed} (a whole command) needs whoever runs it, or null. */
    static String why(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed, EffectTable table) {
        NeedsPlayer n = new NeedsPlayer(parsed.getContext().getSource().registryAccess());
        String text = parsed.getReader().getString();
        boolean executing = false;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            List<String> literals = new ArrayList<>();
            for (var node : c.getNodes()) {
                if (node.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    // execute and run open what follows; the subcommand is what is read here.
                    if (l.getLiteral().equals("execute") && literals.isEmpty() && !executing) executing = true;
                    else literals.add(l.getLiteral());
                } else if (c.getArguments().get(node.getNode().getName()) instanceof com.mojang.brigadier.context.ParsedArgument<?, ?> a
                        && node.getNode() instanceof ArgumentCommandNode<?, ?> arg) {
                    n.argument(arg.getType(), a.getResult(), node.getRange().get(text));
                }
            }
            if (executing && !literals.isEmpty()) {
                if (literals.get(0).equals("run")) executing = false;
                else n.modifier(literals);
            }
        }
        if (!executing) n.command(CommandWalk.path(dispatcher, parsed), parsed, table);
        return n.needs;
    }

    private void entity() {
        if (!entity && needs == null) needs = ENTITY;
    }

    private void position() {
        if (!position && needs == null) needs = POSITION;
    }

    private void rotation() {
        if (!rotation && needs == null) needs = ROTATION;
    }

    private void unseen() {
        if (!(entity && position && rotation) && needs == null) needs = UNSEEN;
    }

    /** One {@code execute} subcommand, its arguments already read: what it takes from the source and what it gives. */
    private void modifier(List<String> literals) {
        switch (literals.get(0)) {
            case "as" -> entity = true;
            case "at" -> position = rotation = true;
            case "positioned" -> {
                if (literals.contains("over")) position();
                position = true;
            }
            case "rotated" -> rotation = true;
            case "facing" -> {
                position();
                rotation = true;
            }
            case "align" -> position();
            case "anchored", "on" -> entity();
            case "summon" -> {
                position();
                entity = true;
            }
            case "if", "unless" -> {
                if (literals.size() < 2 || !CONDITIONS.contains(literals.get(1))) unseen();
            }
            case "in", "store" -> {}
            default -> unseen();
        }
    }

    /** The command that finally runs. */
    private void command(List<String> path, ParseResults<CommandSourceStack> parsed, EffectTable table) {
        EffectTable.Match match = table.lookup(path);
        String dotted = String.join(".", path);
        // A command in someone's name (say, me, msg): the entry's as_others is what it is in another's.
        if (match == null || !table.vanilla(match) || Effect.MODS.equals(match.entry().kind(EffectTable.Target.NONE)) || match.entry().asOthers() != null
                || RUNNER.stream().anyMatch(r -> dotted.equals(r) || dotted.startsWith(r + "."))) {
            unseen();
            return;
        }
        CommandContextBuilder<CommandSourceStack> last = parsed.getContext();
        while (last.getChild() != null) last = last.getChild();
        // An item modifier's functions roll with whoever runs it at their place.
        if (last.getArguments().containsKey("modifier")) unseen();
        boolean placed = last.getNodes().stream().anyMatch(n -> place(n.getNode()));
        boolean named = last.getNodes().stream().anyMatch(n -> whom(n.getNode()));
        // What is left out: every argument the command would still take. A literal opens another form of it (tp Bob <place>
        // facing …), read only while nobody is named (playsound <sound> [master [targets]]).
        java.util.ArrayDeque<CommandNode<CommandSourceStack>> open = new java.util.ArrayDeque<>(last.getNodes().get(last.getNodes().size() - 1).getNode().getChildren());
        boolean everyone = OPTIONAL.stream().anyMatch(o -> dotted.equals(o) || dotted.startsWith(o + "."));
        while (!open.isEmpty()) {
            CommandNode<CommandSourceStack> left = open.poll();
            if (named && left instanceof LiteralCommandNode<?>) continue;
            if (!everyone && whom(left)) entity();
            // Once a place is written, a further one is a second corner or a spread, never where they stand.
            if (!placed && !dotted.equals("forceload.query") && place(left)) position();
            open.addAll(left.getChildren());
        }
        // tp <place>: whoever runs it goes there, though its node offers no target after it.
        if (dotted.equals("teleport") && !last.getArguments().containsKey("targets")) entity();
    }

    private static boolean whom(CommandNode<CommandSourceStack> n) {
        return n instanceof ArgumentCommandNode<?, ?> a && (a.getType() instanceof EntityArgument || a.getType() instanceof GameProfileArgument
                || a.getType() instanceof ScoreHolderArgument);
    }

    private static boolean place(CommandNode<CommandSourceStack> n) {
        return n instanceof ArgumentCommandNode<?, ?> a && (a.getType() instanceof BlockPosArgument || a.getType() instanceof Vec3Argument
                || a.getType() instanceof Vec2Argument || a.getType() instanceof ColumnPosArgument);
    }

    /** One argument's parsed value, whatever command it belongs to. */
    private void argument(ArgumentType<?> type, Object value, String text) {
        if (value instanceof Coordinates c) {
            if (type instanceof RotationArgument) {
                if (c.isXRelative() || c.isYRelative()) rotation();
            } else if (c.isXRelative() || c.isZRelative() || c.isYRelative() && !(type instanceof Vec2Argument || type instanceof ColumnPosArgument)) {
                position();
                if (c instanceof LocalCoordinates) rotation();
            }
        } else if (type instanceof AngleArgument) {
            if (text.startsWith("~")) rotation();
        } else if (value instanceof EntitySelector s) {
            selector(s);
        } else if (value instanceof MessageArgument.Message m) {
            for (var part : m.parts()) selector(part.selector());
        } else if (type instanceof GameProfileArgument || type instanceof ScoreHolderArgument) {
            // Their parsed values keep the selector to themselves: the same parser reads it again.
            selector(text);
        } else if (value instanceof Component c) {
            ComponentSerialization.CODEC.encodeStart(registries.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), c).result().ifPresentOrElse(this::shown, this::unseen);
        }
    }

    private void selector(EntitySelector s) {
        if (s.isSelfSelector()) entity();
        var order = ((EntitySelectorAccess) s).almighty$order();
        if (!s.isWorldLimited() && order != EntitySelectorParser.ORDER_NEAREST && order != EntitySelectorParser.ORDER_FURTHEST) return;
        // Counted from x=, y=, z= where they are all written, else from the source on the axis left out.
        var from = ((EntitySelectorAccess) s).almighty$position();
        if (!from.apply(Vec3.ZERO).equals(from.apply(new Vec3(1, 1, 1)))) position();
    }

    private void selector(String text) {
        if (!text.startsWith("@")) return;
        try {
            selector(new EntitySelectorParser(new StringReader(text), true).parse());
        } catch (CommandSyntaxException e) {
            unseen();
        }
    }

    /** Text parts that show what a selector, a score or an entity's data gives, resolved for whoever runs the command. */
    private void shown(JsonElement e) {
        if (e instanceof JsonArray list) {
            list.forEach(this::shown);
        } else if (e instanceof JsonObject o) {
            for (String key : new String[] {"selector", "entity"}) if (o.get(key) instanceof JsonPrimitive p) selector(p.getAsString());
            if (o.get("score") instanceof JsonObject score && score.get("name") instanceof JsonPrimitive p) selector(p.getAsString());
            if (o.has("nbt") && o.get("block") instanceof JsonPrimitive p && (p.getAsString().contains("~") || p.getAsString().contains("^"))) {
                position();
                if (p.getAsString().contains("^")) rotation();
            }
            o.entrySet().forEach(x -> shown(x.getValue()));
        }
    }
}
