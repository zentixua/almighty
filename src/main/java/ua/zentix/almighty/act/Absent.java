package ua.zentix.almighty.act;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mixin.EntitySelectorAccess;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.effect.EffectReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Players who left while work they asked for goes on (#693): their commands run without their entity, as them and with
 * their rights, from the place they left at (vanilla's own saved player data): {@code ~}, {@code ^} and distances count from
 * there, and zones and claims are asked about it. {@code @s} and a target left out are nobody, as vanilla answers
 * itself; only what would do something else than while they were here is refused before anything runs ({@link
 * #elsewhere}). Server thread.
 */
public final class Absent {
    /** Detail of a refusal that ends when the player is back: a rule then skips the fire ({@code rules/Rule}), it is no error. */
    public static final String AWAY = "away";
    /** Players kept; the one who left longest ago goes first. */
    static final int MAX = 1000;

    /** A player who is away: who they are, where they left and which way they looked. */
    public record Player(UUID id, String name, ServerLevel level, Vec3 pos, Vec2 rotation) {}

    private final MinecraftServer server;
    private final Map<UUID, Player> places = kept();
    /** The command nodes a permission plugin or a mod denied each player as they left, by path: a reload builds a new tree. */
    private final Map<UUID, List<List<String>>> denied = kept();

    public Absent(MinecraftServer server) {
        this.server = server;
    }

    private static <V> Map<UUID, V> kept() {
        return new LinkedHashMap<>() {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, V> eldest) {
                return size() > MAX;
            }
        };
    }

    /**
     * A player leaves. A permission plugin, or a mod, may answer a command's own requirement for a player (LuckPerms' {@code
     * command.give}), and asks nobody for a source without one: what they are denied at vanilla's highest level is kept, so
     * leaving gives nobody a command. One walk of the tree, as vanilla does for each player who joins.
     */
    public void left(ServerPlayer player) {
        places.remove(player.getUUID());
        CommandSourceStack source = Mc.withLevel(player.createCommandSourceStack(), 4);
        Set<CommandNode<CommandSourceStack>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<List<String>> out = new ArrayList<>();
        denied(CommandTree.of(server).getRoot(), source, List.of(), seen, out);
        denied.put(player.getUUID(), out);
    }

    private static void denied(CommandNode<CommandSourceStack> node, CommandSourceStack source, List<String> path,
            Set<CommandNode<CommandSourceStack>> seen, List<List<String>> out) {
        for (var n : node.getChildren()) {
            if (!seen.add(n)) continue;
            List<String> at = new ArrayList<>(path);
            at.add(n.getName());
            if (answersYes(n, source)) denied(n, source, at, seen, out);
            else out.add(at);
        }
    }

    /**
     * A mod's requirement that fails is a no: thrown on, it would break off the player's leaving before vanilla has saved
     * them (Ledger's asks a permission plugin, which may not fit this NeoForge version).
     */
    private static boolean answersYes(CommandNode<CommandSourceStack> node, CommandSourceStack source) {
        try {
            return CommandTree.mayUse(node, source);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** The absent player {@code commands} run as; a 409 where one of them would not do what it does while they are here. */
    public Player acting(UUID id, String name, List<String> commands) throws RpcException {
        if (!Nodes.known(id)) throw away(name, "the permission plugin has not answered for them yet: try again in a moment");
        Player who = place(id, name);
        CommandSourceStack source = CommandRunner.sourceFor(server, who.level(), who.pos(), new CommandRunner.As(4, null, who));
        for (String c : commands) {
            String[] wrong = {null};
            var parsed = CommandWalk.parse(CommandTree.of(server), source, c);
            var walked = CommandWalk.walk(CommandTree.of(server), parsed, new CommandWalk.Visitor() {
                @Override
                public void argument(String argument, Object value, StringRange range, CommandWalk.Step at) {
                    if (wrong[0] == null) wrong[0] = elsewhere(who, value, range.get(parsed.getReader()), at);
                }
            });
            // Not a whole command: refused where every command is, as for a player who is here.
            if (walked == null) continue;
            if (wrong[0] != null) throw away(name, "/" + CommandWalk.unslash(c) + ": " + wrong[0]);
            allowed(id, name, parsed.getContext());
        }
        return who;
    }

    /**
     * What an argument would do to someone or somewhere else because its player is away, or null:
     * <ul>
     * <li>{@code clear @p}: the nearest player is themself while they are here, and a bystander once they left;</li>
     * <li>{@code execute unless entity @s[tag=done] run …}: true of nobody, whatever is true of them; a predicate or
     * function asks about them out of sight, and may turn the answer round;</li>
     * <li>{@code execute store result score Bank money run clear @s diamond 0}: of nobody, vanilla stores 0;</li>
     * <li>{@code execute anchored eyes run setblock ^ ^ ^3 …}: without an entity vanilla counts from the feet.</li>
     * </ul>
     */
    private static String elsewhere(Player who, Object value, String text, CommandWalk.Step at) {
        EntitySelector s = value instanceof EntitySelector e ? e : null;
        if (at.sources().stream().anyMatch(x -> x.getEntity() == null)) {
            boolean unless = "unless".equals(at.beforeLast()), condition = at.inExecute() && (unless || "if".equals(at.beforeLast()));
            boolean self = s != null && s.isSelfSelector();
            if (condition && ("predicate".equals(at.last()) || "function".equals(at.last())) || condition && unless && self && "entity".equals(at.last())) {
                return "whether the condition holds for them is known only while they are here";
            }
            if (self && at.literals().contains("store") && (condition || !at.inExecute())) return "@s is nobody now, and 0 would be stored";
            if (value == EntityAnchorArgument.Anchor.EYES && "anchored".equals(at.last())) return "their eyes are where they are: use the feet";
        }
        if (text.startsWith("@") && (value instanceof GameProfileArgument.Result || value instanceof ScoreHolderArgument.Result)) {
            // These keep their selector to themselves: vanilla's parser reads it again.
            try {
                s = new EntitySelectorParser(new StringReader(text), true).parse();
            } catch (CommandSyntaxException e) {
                return null;
            }
        }
        if (s == null || !EffectReader.mayHitPlayers(s)) return null;
        for (CommandSourceStack src : at.sources()) {
            if (instead(who, s, src)) return text + " could be themself while they are here, and is someone else now: name the target";
        }
        return null;
    }

    /** Whether a limited {@code @p} or {@code @e[sort=nearest|furthest]} finds someone it would not if its player stood where they left. */
    private static boolean instead(Player who, EntitySelector s, CommandSourceStack src) {
        var order = ((EntitySelectorAccess) s).almighty$order();
        boolean nearest = order == EntitySelectorParser.ORDER_NEAREST;
        if (!nearest && order != EntitySelectorParser.ORDER_FURTHEST || s.isWorldLimited() && src.getLevel() != who.level()) return false;
        List<? extends Entity> found;
        try {
            found = s.findEntities(src);
        } catch (CommandSyntaxException e) {
            return false;
        }
        // Fewer than it may pick: they would only have been one more.
        if (found.size() < s.getMaxResults()) return false;
        Vec3 from = ((EntitySelectorAccess) s).almighty$position().apply(src.getPosition());
        double theirs = who.pos().distanceToSqr(from);
        return found.stream().anyMatch(e -> nearest ? theirs <= e.distanceToSqr(from) : theirs >= e.distanceToSqr(from));
    }

    /** Refuse a command the player was denied as they left; with a permission plugin, one known only while they are online. */
    private void allowed(UUID id, String name, CommandContextBuilder<CommandSourceStack> context) throws RpcException {
        List<List<String>> paths = denied.get(id);
        if (paths == null) {
            if (!Platform.get().permissionPlugin()) return;
            throw away(name, "which commands the permission plugin denies them is read only while they are online");
        }
        Set<CommandNode<CommandSourceStack>> nodes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (List<String> path : paths) nodes.add(CommandTree.of(server).findNode(path));
        for (var c = context; c != null; c = c.getChild()) {
            for (var n : c.getNodes()) {
                if (nodes.contains(n.getNode())) {
                    throw new RpcException(403, "policy", "Not allowed: the server denied " + name + " /" + n.getNode().getName()
                            + " when they left (its permission plugin, or the command's own mod); whoever runs the server can allow it");
                }
            }
        }
    }

    /** A 409 about a player who is away, which ends when they are back. */
    public static RpcException away(String name, String why) {
        return RpcException.conflict(name + " is offline: " + why).detail(AWAY, new com.google.gson.JsonPrimitive(name));
    }

    /** Where a player left, from vanilla's saved player data (written as they leave); read once while they are away. */
    private Player place(UUID id, String name) throws RpcException {
        Player known = places.get(id);
        if (known != null && known.level() == server.getLevel(known.level().dimension())) return known;
        Path file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat");
        // Never on this map (a rule kept for the server may be theirs): where vanilla would put them, its spawn.
        Player p = Files.exists(file) ? null : new Player(id, name, server.overworld(), Vec3.atBottomCenterOf(Mc.spawnPos(server.overworld())), Vec2.ZERO);
        try {
            if (Files.isRegularFile(file)) {
                CompoundTag data = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                ServerLevel level = Level.RESOURCE_KEY_CODEC.parse(NbtOps.INSTANCE, data.get("Dimension")).result().map(server::getLevel).orElse(null);
                Vec3 pos = Vec3.CODEC.parse(NbtOps.INSTANCE, data.get("Pos")).result().orElse(null);
                // Yaw and pitch as saved; a command source takes pitch, yaw.
                List<Float> look = com.mojang.serialization.Codec.FLOAT.listOf().parse(NbtOps.INSTANCE, data.get("Rotation")).result().orElse(null);
                if (level != null && pos != null && look != null && look.size() == 2) p = new Player(id, name, level, pos, new Vec2(look.get(1), look.get(0)));
            }
        } catch (java.io.IOException | RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Almighty: cannot read where {} left from {}: {}", name, file, e.toString());
        }
        if (p == null) throw away(name, "where they left cannot be read, so zones and claims cannot be asked about it");
        places.put(id, p);
        return p;
    }
}
