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
import net.neoforged.neoforgespi.language.ModFileScanData;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** {@link Platform} on NeoForge. */
public final class NeoForgePlatform implements Platform {
    private final GameEvents events = new NeoForgeEvents();
    /** The {@link Node}s as NeoForge permission nodes; the default resolver is the role ladder. */
    private final Map<Node, PermissionNode<Boolean>> nodes = new EnumMap<>(Node.class);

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
                    (player, id, context) -> byDefault(Nodes.byDefault(id, n)), ZONE));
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
            kinds.put(k, new PermissionNode<>(Almighty.ID, "kind." + k, PermissionTypes.BOOLEAN, (player, id, context) -> byDefault(Nodes.kindByDefault(id, k))));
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

    /**
     * The default resolvers' own instances of yes and no. The API answers a node the plugin leaves unset with the node's
     * default and does not say so; a handler hands on the resolver's object (LuckPerms does), while a value of its own is
     * another object. One that copies the default reads as a value of its own: then a grant of the owner's does not reach
     * the player, never more than the plugin said.
     */
    @SuppressWarnings({"deprecation", "removal"})
    private static final Boolean DEFAULT_YES = new Boolean(true), DEFAULT_NO = new Boolean(false);

    private static Boolean byDefault(boolean holds) {
        return holds ? DEFAULT_YES : DEFAULT_NO;
    }

    /** What the plugin itself set; null: nothing, the default resolver answered. */
    private static Boolean own(Boolean answer) {
        return answer == DEFAULT_YES || answer == DEFAULT_NO ? null : answer;
    }

    /** The handler's answer for a player, loaded from its storage when they are offline. */
    private static <T> T ask(UUID player, ServerPlayer online, PermissionNode<T> node) {
        return online != null ? PermissionAPI.getPermission(online, node) : PermissionAPI.getOfflinePermission(player, node);
    }

    @Override
    public Integer quota(UUID player, ServerPlayer online, String counter) {
        PermissionNode<Integer> pn = quotas.get(counter);
        if (pn == null) return null;
        try {
            return ask(player, online, pn);
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return unanswered(online, e);
        } catch (LinkageError e) {
            return broken(e);
        }
    }

    /** No answer is "nothing set" for a player who is here; for one who is away it is thrown, never taken for one. */
    private static <T> T unanswered(ServerPlayer online, RuntimeException e) {
        if (online == null) throw e;
        return null;
    }

    /** NeoForge's own handler answers every node with its default: only a real plugin has anything to say here. */
    private static boolean pluginActive() {
        var active = PermissionAPI.getActivePermissionHandler(); // null before the server starts
        return active != null && !net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler.IDENTIFIER.equals(active);
    }

    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    /** The handler already reported as {@link #broken}. */
    private volatile String brokenHandler;

    /**
     * The permission plugin was built for another version of NeoForge's permission API and cannot answer (LuckPerms
     * 5.5.95 on 26.4.1: {@code AbstractMethodError}, which would stop the server). What it would have refused is unknown,
     * so its answer is the least: the role is guest ({@link #option}) and the rest is unset, which the guest's ladder
     * decides. Owners come from the policy and keep their rights. The same for a player who is away
     * (#693): leaving makes nobody more than a guest. Logged once per handler.
     */
    private <T> T broken(LinkageError e) {
        String handler = String.valueOf(PermissionAPI.getActivePermissionHandler());
        if (!handler.equals(brokenHandler)) {
            brokenHandler = handler;
            LOG.error("The permission plugin {} does not fit this NeoForge version and cannot answer: until it is updated or removed, every player who is not an owner has only a guest's rights with the game master", handler, e);
        }
        return null;
    }

    @Override
    public boolean permissionPlugin() {
        return pluginActive();
    }

    @Override
    public String option(UUID player, ServerPlayer online, String key) {
        if (!pluginActive()) return null;
        try {
            if (key.equals("role")) return ask(player, online, role);
            if (key.equals("max_level")) {
                Integer v = ask(player, online, maxLevel);
                return v == null || v < 0 ? null : Integer.toString(v);
            }
            return null;
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return unanswered(online, e);
        } catch (LinkageError e) {
            broken(e);
            return key.equals("role") ? "guest" : null;
        }
    }

    @Override
    public Boolean kind(UUID player, ServerPlayer online, String kind) {
        PermissionNode<Boolean> pn = kinds.get(kind);
        if (pn == null || !pluginActive()) return null;
        try {
            return own(ask(player, online, pn));
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            return unanswered(online, e);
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

    /** Package to mod: a package is in one mod file only (Java's modules see to it). */
    private static final class Packages {
        static final Map<String, String> MODS = new HashMap<>();

        static {
            for (ModFileScanData file : ModList.get().getAllScanData()) {
                String mod = file.getIModInfoData().stream().flatMap(i -> i.getMods().stream()).map(IModInfo::getModId).findFirst().orElse(null);
                if (mod == null || mod.equals("minecraft") || mod.equals("neoforge")) continue;
                for (ModFileScanData.ClassData c : file.getClasses()) MODS.put(packageOf(c.clazz().getClassName()), mod);
            }
        }
    }

    private static String packageOf(String className) {
        return className.substring(0, Math.max(0, className.lastIndexOf('.')));
    }

    @Override
    public String modOf(String className) {
        return Packages.MODS.get(packageOf(className));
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
    public boolean containerClick(ServerPlayer player, net.minecraft.core.BlockPos pos, net.minecraft.world.inventory.Slot slot, ua.zentix.almighty.platform.Mc.ContainerClick click) {
        return net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new ContainerClickEvent(player, pos, slot, click)).isCanceled();
    }

    @Override
    public Boolean permission(UUID player, ServerPlayer online, Node node) {
        if (!pluginActive()) return null;
        // What a plugin that cannot answer would have refused is unknown, so the ladder's answer stands for its own and no
        // grant of the owner's goes above it.
        try {
            return own(ask(player, online, nodes.get(node)));
        } catch (UnregisteredPermissionException | IllegalStateException e) {
            unanswered(online, e);
            return Nodes.byDefault(player, node);
        } catch (LinkageError e) {
            broken(e);
            return Nodes.byDefault(player, node);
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

    @Override
    public boolean isFakePlayer(net.minecraft.server.level.ServerPlayer player) {
        return player.isFakePlayer();
    }
}
