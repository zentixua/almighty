package ua.zentix.almighty.neoforge;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.exceptions.UnregisteredPermissionException;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;
import net.neoforged.neoforgespi.language.IModInfo;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** {@link Platform} on NeoForge. */
public final class NeoForgePlatform implements Platform {
    private final GameEvents events = new NeoForgeEvents();
    /** The {@link Node}s as NeoForge permission nodes; the default resolver is the role ladder. */
    private final Map<Node, PermissionNode<Boolean>> nodes = new EnumMap<>(Node.class);
    private final ua.zentix.almighty.policy.OfflineAnswers offline = ua.zentix.almighty.policy.OfflineAnswers.background();

    /** The dynamic context {@code almighty:zone}: a grant scoped to one policy zone (plan 4.3). */
    static final net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContextKey<String> ZONE =
            new net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContextKey<>(String.class, "almighty:zone", z -> z);
    /** Per-player hourly limits as integer nodes {@code almighty.quota.<counter>}; the default is the policy's. */
    static final List<String> QUOTAS = List.of("build_blocks", "give_items", "summons");
    private final Map<String, PermissionNode<Integer>> quotas = new java.util.HashMap<>();
    /** F15: {@code almighty.role} (STRING; LuckPerms reads it from meta), unset = empty. */
    private final PermissionNode<String> role = new PermissionNode<>(Almighty.ID, "role", PermissionTypes.STRING, (player, id, context) -> "");
    /** F15: {@code almighty.max_level} (INTEGER, meta), unset = -1. */
    private final PermissionNode<Integer> maxLevel = new PermissionNode<>(Almighty.ID, "max_level", PermissionTypes.INTEGER, (player, id, context) -> -1);
    /** F15: each effect kind as {@code almighty.kind.<kind>}; the default is the world's profile at the player's role. */
    private final Map<String, PermissionNode<Boolean>> kinds = new java.util.LinkedHashMap<>();

    NeoForgePlatform() {
        for (Node n : Node.values()) {
            nodes.put(n, new PermissionNode<>(Almighty.ID, n.nodeName(), PermissionTypes.BOOLEAN,
                    (player, id, context) -> Nodes.byDefault(id, n), ZONE));
        }
        for (String q : QUOTAS) {
            quotas.put(q, new PermissionNode<>(Almighty.ID, "quota." + q, PermissionTypes.INTEGER, (player, id, context) -> {
                var limits = Nodes.policy().limits();
                return (int) Math.min(Integer.MAX_VALUE, switch (q) {
                    case "build_blocks" -> limits.buildBlocks();
                    case "summons" -> limits.summons();
                    default -> limits.giveItems();
                });
            }));
        }
        for (String k : Nodes.KIND_NODES) {
            kinds.put(k, new PermissionNode<>(Almighty.ID, "kind." + k, PermissionTypes.BOOLEAN, (player, id, context) -> Nodes.kindByDefault(id, k)));
        }
    }

    Collection<PermissionNode<?>> nodes() {
        List<PermissionNode<?>> all = new ArrayList<>(nodes.values());
        all.addAll(quotas.values());
        all.add(role);
        all.add(maxLevel);
        all.addAll(kinds.values());
        return all;
    }

    @Override
    public Boolean permissionIn(UUID player, ServerPlayer online, Node node, String zone) {
        // Only a real permission plugin scopes grants; NeoForge's own handler is the ladder, which has no zones.
        if (net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler.IDENTIFIER.equals(PermissionAPI.getActivePermissionHandler())) {
            return null;
        }
        try {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(online, nodes.get(node), ZONE.createContext(zone)));
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return null;
        } catch (LinkageError e) {
            return broken(e);
        }
    }

    @Override
    public Integer quota(ServerPlayer online, String counter) {
        PermissionNode<Integer> pn = quotas.get(counter);
        if (pn == null) return null;
        try {
            return PermissionAPI.getPermission(online, pn);
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return null;
        } catch (LinkageError e) {
            return broken(e);
        }
    }

    /** NeoForge's own handler answers every node with its default: only a real plugin has anything to say here. */
    private static boolean pluginActive() {
        return !net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler.IDENTIFIER.equals(PermissionAPI.getActivePermissionHandler());
    }

    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    /** The handler already reported as {@link #broken}. */
    private volatile String brokenHandler;

    /**
     * The permission plugin was built for another version of NeoForge's permission API and cannot answer (LuckPerms
     * 5.5.95 on 26.4.1: {@code AbstractMethodError}, which would stop the server). What it would have refused is unknown,
     * so its answer is the least: the role is guest ({@link #option}) and the rest is unset, which the guest's ladder
     * decides. Owners come from the policy and keep their rights. Only for a player online: the role of an offline one
     * is never asked of a plugin and stays the ladder's. Logged once per handler.
     */
    private <T> T broken(LinkageError e) {
        String handler = String.valueOf(PermissionAPI.getActivePermissionHandler());
        if (!handler.equals(brokenHandler)) {
            brokenHandler = handler;
            LOG.error("The permission plugin {} does not fit this NeoForge version and cannot answer: until it is updated or removed, every online player who is not an owner has only a guest's rights with the game master", handler, e);
        }
        return null;
    }

    @Override
    public String option(ServerPlayer online, String key) {
        if (!pluginActive()) return null;
        try {
            if (key.equals("role")) return PermissionAPI.getPermission(online, role);
            if (key.equals("max_level")) {
                Integer v = PermissionAPI.getPermission(online, maxLevel);
                return v == null || v < 0 ? null : Integer.toString(v);
            }
            return null;
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return null;
        } catch (LinkageError e) {
            broken(e);
            return key.equals("role") ? "guest" : null;
        }
    }

    @Override
    public Boolean kind(ServerPlayer online, String kind) {
        PermissionNode<Boolean> pn = kinds.get(kind);
        if (pn == null || !pluginActive()) return null;
        try {
            // Unset in the plugin, the node's default resolver answers: the profile's default, the same as no answer.
            return PermissionAPI.getPermission(online, pn);
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return null;
        } catch (LinkageError e) {
            return broken(e);
        }
    }

    @Override
    public String loader() {
        return "neoforge";
    }

    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public String modVersion() {
        return ModList.get().getModContainerById(Almighty.ID).map(c -> c.getModInfo().getVersion().toString()).orElse("dev");
    }

    @Override
    public boolean isModLoaded(String id) {
        return ModList.get().isLoaded(id);
    }

    @Override
    public List<ModInfo> mods() {
        List<ModInfo> out = new ArrayList<>();
        for (IModInfo mod : ModList.get().getMods()) {
            out.add(new ModInfo(mod.getModId(), mod.getDisplayName(), mod.getVersion().toString(), mod.getDescription(),
                    mod.getModURL().map(Object::toString).orElse(null)));
        }
        return out;
    }

    @Override
    public List<ConfigValue> modConfigValues() {
        List<ConfigValue> out = new ArrayList<>();
        for (IModInfo mod : ModList.get().getMods()) {
            for (ModConfig config : ModConfigs.getModConfigs(mod.getModId())) {
                if (config.getType() == ModConfig.Type.CLIENT) continue;
                IConfigSpec.ILoadedConfig loaded = config.getLoadedConfig();
                if (loaded == null) continue;
                flatten(mod.getModId(), config.getFileName(), "", loaded.config(), out);
            }
        }
        return out;
    }

    /** A NightConfig tree as dotted keys. */
    public static void flatten(String mod, String file, String prefix, UnmodifiableConfig config, List<ConfigValue> out) {
        for (UnmodifiableConfig.Entry e : config.entrySet()) {
            String key = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            Object value = e.getValue();
            if (value instanceof UnmodifiableConfig sub) flatten(mod, file, key, sub, out);
            else out.add(new ConfigValue(mod, file, key, value));
        }
    }

    @Override
    public GameEvents events() {
        return events;
    }

    @Override
    public Boolean permission(UUID player, ServerPlayer online, Node node) {
        PermissionNode<Boolean> pn = nodes.get(node);
        // An offline player's answer never waits on the server thread (stability audit M10): a handler may load the
        // user from storage first (LuckPerms does). There it is asked in the background and cached (OfflineAnswers).
        // NeoForge's own handler answers from the default resolver (the ladder) at once and stays direct.
        try {
            // Only the server thread uses the cache: bridge threads (the gate) may wait for the handler as before.
            net.minecraft.server.MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            if (online == null && server != null && server.isSameThread()
                    && !net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler.IDENTIFIER.equals(PermissionAPI.getActivePermissionHandler())) {
                return offline.get(player, pn.getNodeName(), ua.zentix.almighty.policy.Policies.CHANGES.get(),
                        () -> Boolean.TRUE.equals(PermissionAPI.getOfflinePermission(player, pn)));
            }
            return Boolean.TRUE.equals(online != null ? PermissionAPI.getPermission(online, pn) : PermissionAPI.getOfflinePermission(player, pn));
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            // No handler yet or nodes not gathered: the ladder answers.
            return null;
        } catch (LinkageError e) {
            return broken(e);
        }
    }

    @Override
    public void configureMockConnection(Connection connection) {
        NetworkRegistry.configureMockConnection(connection);
    }

    @Override
    public CommonListenerCookie cookie(GameProfile profile, ClientInformation info) {
        //? if >=26.4 {
        /*return new CommonListenerCookie(profile, 0, info, false, new net.minecraft.server.network.ClientDebugInfo(), ConnectionType.NEOFORGE);
        *///?} else {
        return new CommonListenerCookie(profile, 0, info, false, ConnectionType.NEOFORGE);
        //?}
    }

    @Override
    public java.util.concurrent.CompletableFuture<Void> preLogin(net.minecraft.server.MinecraftServer server, Connection connection, GameProfile profile, ClientInformation info) {
        return BotConfiguration.run(server, connection, cookie(profile, info));
    }

    @Override
    public void playerLoaded(ServerPlayer player) {
        //? if >=26.1 {
        /*net.neoforged.neoforge.event.EventHooks.firePlayerLoadingEvent(player, player.level().getServer().getPlayerList(), player.getStringUUID());
        *///?} else {
        net.neoforged.neoforge.event.EventHooks.firePlayerLoadingEvent(player,
                player.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_DATA_DIR).toFile(), player.getStringUUID());
        //?}
    }

    @Override
    public RegistryFriendlyByteBuf registryBuffer(ByteBuf buf, RegistryAccess access) {
        return new RegistryFriendlyByteBuf(buf, access, ConnectionType.NEOFORGE);
    }

    @Override
    public InteractionResult interactEntityAt(Player player, Entity entity, Vec3 at, InteractionHand hand) {
        //? if >=26.3 {
        /*// 26.3: Player.interactOn posts EntityInteract itself (the caller's next step); posting it here too fired it twice.
        return null;
        *///?} else
        return CommonHooks.onInteractEntityAt(player, entity, at, hand);
    }

    @Override
    public Entity whole(Entity e) {
        return e instanceof net.neoforged.neoforge.entity.PartEntity<?> part ? part.getParent() : e;
    }

    @Override
    public Component decorateChat(ServerPlayer player, Component text) {
        return CommonHooks.getServerChatSubmittedDecorator().decorate(player, text);
    }
}
