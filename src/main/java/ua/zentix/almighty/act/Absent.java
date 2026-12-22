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
import java.util.ArrayDeque;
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

    /** What a permission plugin denied a player of the command tree when they left. */
    private record Denied(Object commands, Set<CommandNode<CommandSourceStack>> nodes) {}

    private final MinecraftServer server;
    private final Map<UUID, Player> places = kept();
    private final Map<UUID, Denied> denied = kept();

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
     * A player leaves. A permission plugin may answer a command's own requirement for a player (LuckPerms' {@code
     * command.give}), and asks nobody for a source without one: what it denies them at vanilla's highest level is kept, so
     * leaving gives nobody a command the plugin took. One walk of the tree, as vanilla does for each player who joins.
     */
    public void left(ServerPlayer player) {
        places.remove(player.getUUID());
        denied.remove(player.getUUID());
        if (!Platform.get().permissionPlugin()) return;
        CommandSourceStack source = Mc.withLevel(player.createCommandSourceStack(), 4);
        Set<CommandNode<CommandSourceStack>> nodes = Collections.newSetFromMap(new IdentityHashMap<>()), seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<CommandNode<CommandSourceStack>> next = new ArrayDeque<>(CommandTree.of(server).getRoot().getChildren());
        while (!next.isEmpty()) {
            CommandNode<CommandSourceStack> n = next.poll();
            if (!seen.add(n)) continue;
            if (n.canUse(source)) next.addAll(n.getChildren());
            else nodes.add(n);
        }
        denied.put(player.getUUID(), new Denied(server.getCommands(), nodes));
    }

    /** The absent player {@code commands} run as; a 409 where one of them would not do what it does while they are here. */
    public Player acting(UUID id, String name, List<String> commands) throws RpcException {
        if (!Nodes.known(id)) throw away(name, "the permission plugin has not answered for them yet: try again in a moment");
        Player who = place(id, name);
        CommandSourceStack source = CommandRunner.sourceFor(server, who.level(), who.pos(), new CommandRunner.As(4, null, who));
        for (String c : commands) {
            String[] wrong = {null};
            var walked = CommandWalk.walk(CommandTree.of(server), source, c, new CommandWalk.Visitor() {
                @Override
                public void argument(String argument, Object value, StringRange range, CommandWalk.Step at) {
                    if (wrong[0] == null) wrong[0] = elsewhere(who, value, range.get(CommandWalk.unslash(c)), at);
                }
            });
            // Not a whole command: refused where every command is, as for a player who is here.
            if (walked == null) continue;
            if (wrong[0] != null) throw away(name, "/" + CommandWalk.unslash(c) + ": " + wrong[0]);
            if (Platform.get().permissionPlugin()) allowed(id, name, walked.parsed().getContext());
        }
        return who;
    }

    /**
     * What an argument would do to someone or somewhere else because its player is away, or null:
     * <ul>
     * <li>{@code clear @p}: the nearest player is themself while they are here, and a bystander once they left;</li>
     * <li>{@code execute unless entity @s[tag=done] run …}: true of nobody, whatever is true of them; {@code unless
     * predicate|function} asks about them out of sight;</li>
     * <li>{@code execute anchored eyes run setblock ^ ^ ^3 …}: without an entity vanilla counts from the feet.</li>
     * </ul>
     */
    private static String elsewhere(Player who, Object value, String text, CommandWalk.Step at) {
        boolean unless = at.inExecute() && "unless".equals(at.beforeLast());
        if (at.sources().stream().anyMatch(s -> s.getEntity() == null)) {
            if (unless && ("predicate".equals(at.last()) || "function".equals(at.last()))
                    || unless && "entity".equals(at.last()) && value instanceof EntitySelector s && s.isSelfSelector()) {
                return "whether unless holds for them is known only while they are here";
            }
            if (value == EntityAnchorArgument.Anchor.EYES && "anchored".equals(at.last())) return "their eyes are where they are: use the feet";
        }
        EntitySelector s = value instanceof EntitySelector e ? e : null;
        if (text.startsWith("@") && (value instanceof GameProfileArgument.Result || value instanceof ScoreHolderArgument.Result)) {
            // These keep their selector to themselves: vanilla's parser reads it again.
            try {
                s = new EntitySelectorParser(new StringReader(text), true).parse();
            } catch (CommandSyntaxException e) {
                return null;
            }
        }
        if (s == null || s.getMaxResults() == Integer.MAX_VALUE || !EffectReader.mayHitPlayers(s)
                || ((EntitySelectorAccess) s).almighty$order() != EntitySelectorParser.ORDER_NEAREST) return null;
        var from = ((EntitySelectorAccess) s).almighty$position();
        return at.sources().stream().noneMatch(x -> x.getLevel() == who.level() && from.apply(x.getPosition()).equals(who.pos())) ? null
                : text + " is themself while they are here, and would be someone else now: name the target";
    }

    /** Refuse a command the permission plugin denies the player, by what it denied when they left. */
    private void allowed(UUID id, String name, CommandContextBuilder<CommandSourceStack> context) throws RpcException {
        Denied d = denied.get(id);
        if (d == null || d.commands() != server.getCommands()) {
            throw away(name, "which commands the permission plugin denies them is read only while they are online");
        }
        for (var c = context; c != null; c = c.getChild()) {
            for (var n : c.getNodes()) {
                if (d.nodes().contains(n.getNode())) {
                    throw new RpcException(403, "policy", "Not allowed: the server's permission plugin denies " + name + " /"
                            + n.getNode().getName() + "; whoever runs that plugin can allow it");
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
        Player p = null;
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
        if (p == null) throw away(name, "where they left is not known, so zones and claims cannot be asked about it");
        places.put(id, p);
        return p;
    }
}
