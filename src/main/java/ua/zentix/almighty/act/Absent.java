package ua.zentix.almighty.act;

import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.effect.EffectTable;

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
 * their rights, from the dimension and place they left at (vanilla's own saved player data), so zones and claims are asked
 * about where they are. A command that needs the person themself ({@link NeedsPlayer}) is refused before anything runs.
 * Server thread.
 */
public final class Absent {
    /** Detail of a refusal that ends when the player is back: a rule then skips the fire ({@code rules/Rule}), it is no error. */
    public static final String AWAY = "away";
    /** Players kept; the one who left longest ago goes first. */
    static final int MAX = 1000;

    /** A player who is away: who they are and where they left. */
    public record Player(UUID id, String name, ServerLevel level, Vec3 pos) {}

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
        if (!ua.zentix.almighty.platform.Platform.get().permissionPlugin()) return;
        CommandSourceStack source = Mc.withLevel(player.createCommandSourceStack(), 4);
        Set<CommandNode<CommandSourceStack>> nodes = Collections.newSetFromMap(new IdentityHashMap<>()), seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<CommandNode<CommandSourceStack>> next = new ArrayDeque<>(server.getCommands().getDispatcher().getRoot().getChildren());
        while (!next.isEmpty()) {
            CommandNode<CommandSourceStack> n = next.poll();
            if (!seen.add(n)) continue;
            if (n.canUse(source)) next.addAll(n.getChildren());
            else nodes.add(n);
        }
        denied.put(player.getUUID(), new Denied(server.getCommands(), nodes));
    }

    /**
     * The absent player {@code commands} run as, once each of them can run without them; a 409 that says why otherwise.
     */
    public Player acting(UUID id, String name, List<String> commands, EffectTable table) throws RpcException {
        if (!Nodes.known(id)) throw away(name, "the permission plugin has not answered for them yet: try again in a moment");
        Player who = place(id, name);
        CommandSourceStack source = CommandRunner.sourceFor(server, who.level(), who.pos(), new CommandRunner.As(4, null, who));
        for (String c : commands) {
            var parsed = server.getCommands().getDispatcher().parse(ua.zentix.almighty.policy.CommandWalk.unslash(c), source);
            // Not a whole command: refused where every command is, as for a player who is here.
            if (!ua.zentix.almighty.policy.CommandWalk.complete(parsed)) continue;
            String needs = NeedsPlayer.why(server.getCommands().getDispatcher(), parsed, table);
            if (needs != null) {
                throw away(name, "/" + ua.zentix.almighty.policy.CommandWalk.unslash(c) + " needs them here (" + needs + "). While they are away, name"
                        + " the targets and write absolute coordinates, or wait until they are back");
            }
            if (ua.zentix.almighty.platform.Platform.get().permissionPlugin()) allowed(id, name, parsed.getContext());
        }
        return who;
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
                if (level != null && pos != null) p = new Player(id, name, level, pos);
            }
        } catch (java.io.IOException | RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Almighty: cannot read where {} left from {}: {}", name, file, e.toString());
        }
        if (p == null) throw away(name, "where they left is not known, so zones and claims cannot be asked about it");
        places.put(id, p);
        return p;
    }
}
