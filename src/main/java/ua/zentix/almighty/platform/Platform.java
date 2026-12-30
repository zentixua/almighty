package ua.zentix.almighty.platform;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.policy.Node;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * What the common core needs from the mod loader (NeoForge, Fabric): paths, the mod list, the event bus for rules,
 * permission nodes and the few loader hooks bots replay. One implementation per loader, set once by its entry point
 * before anything else runs ({@link #set}). Everything else in the mod is vanilla Minecraft and plain Java.
 */
public interface Platform {
    /** Loader id: {@code neoforge} or {@code fabric}. */
    String loader();

    /** The server's {@code config} directory. */
    Path configDir();

    /** This mod's version, as in its jar. */
    String modVersion();

    boolean isModLoaded(String id);

    /** A mod as the loader lists it. */
    record ModInfo(String id, String name, String version, String description, String url) {}

    List<ModInfo> mods();

    /** The id of the mod whose file holds this class (a mixin's too, which never loads), or null: the game, the loader or a library. */
    String modOf(String className);

    /** One value of a mod's loaded common or server config (secret-looking keys are filtered by the caller). */
    record ConfigValue(String mod, String file, String key, Object value) {}

    List<ConfigValue> modConfigValues();

    /** The game event bus that rules subscribe to. */
    GameEvents events();

    /** Fires the loader's event for a click in an open window ({@code mixin/ContainerClickMixin}); true when a rule cancelled it. */
    boolean containerClick(ServerPlayer player, net.minecraft.core.BlockPos pos, net.minecraft.world.inventory.Slot slot, Mc.ContainerClick click);

    /**
     * A permission plugin's own value for a player and node; null when it has none or there is no plugin:
     * the rights table's rows then decide, and a value of its own stands above them. One that cannot answer counts as saying what
     * the role ladder does. {@code online}
     * null, here and below: the player is offline, and a plugin may load them from its storage first, so this waits (never
     * call it so on the server thread) and throws when no answer comes in time.
     */
    Boolean permission(UUID player, ServerPlayer online, Node node);

    /** As {@link #permission} with the dynamic context {@code almighty:zone=<zone>}; null where the loader has none. */
    default Boolean permissionIn(UUID player, ServerPlayer online, Node node, String zone) {
        return null;
    }

    /** Whether a permission plugin may know more of a player than the role ladder does. */
    default boolean permissionPlugin() {
        return false;
    }

    /** The integer node {@code almighty.quota.<counter>}; null: no handler answers. */
    default Integer quota(UUID player, ServerPlayer online, String counter) {
        return null;
    }

    /**
     * A permission plugin's option {@code almighty.<key>} ({@code role}, {@code max_level}; LuckPerms meta); null when
     * unset or no plugin answers.
     */
    default String option(UUID player, ServerPlayer online, String key) {
        return null;
    }

    /**
     * As {@link #permission} for the node {@code almighty.kind.<kind>} of an effect kind, but null also when the plugin cannot
     * answer.
     */
    default Boolean kind(UUID player, ServerPlayer online, String kind) {
        return null;
    }

    // --- Bots: the loader's parts of a connection and of the server's packet handling ---

    /** Give a bot's in-memory connection every channel a real client of this loader negotiates. */
    void configureMockConnection(Connection connection);

    /** A login cookie as for a client of this loader. */
    CommonListenerCookie cookie(GameProfile profile, ClientInformation info);

    /** Whether a mod plays this player itself, without a client (a machine that breaks blocks as somebody). */
    boolean isFakePlayer(net.minecraft.server.level.ServerPlayer player);

    /**
     * The loader's step between a player's connection and their place in the world, for a bot: mods load the player's
     * data there, off the server thread, or refuse them (NeoForge: the tasks of {@code RegisterConfigurationTasksEvent};
     * Fabric: {@code ServerLoginConnectionEvents.QUERY_START}). Server thread, never blocking it; completes on any thread
     * once what mods attached is done, exceptionally when it failed. A refusal is the connection closed with its reason.
     */
    CompletableFuture<Void> preLogin(MinecraftServer server, Connection connection, GameProfile profile, ClientInformation info);

    /**
     * The loader's "player data loaded" event for a player about to log in (NeoForge: {@code PlayerEvent.LoadFromFile}).
     * 1.21.1's login fires it itself; 26.x fires it in vanilla's {@code PrepareSpawnTask}, which bots skip ({@code BotLogin.place}).
     */
    void playerLoaded(ServerPlayer player);

    /** A registry-aware buffer as the loader's network layer creates it. */
    RegistryFriendlyByteBuf registryBuffer(ByteBuf buf, RegistryAccess access);

    /** The loader's entity-interaction hook, as the server runs it for a client's "interact at"; null = not handled. */
    InteractionResult interactEntityAt(Player player, Entity entity, Vec3 at, InteractionHand hand);

    /** The entity {@code e} is a part of (an ender dragon's; on NeoForge also a mod's {@code PartEntity}), else {@code e} itself. */
    Entity whole(Entity e);

    /** Chat text after the loader's chat decorator (as for a player's chat message); null if a listener canceled it. */
    Component decorateChat(ServerPlayer player, Component text);

    // --- The one instance ---

    static Platform get() {
        Platform p = Holder.instance;
        if (p == null) throw new IllegalStateException("No mod loader platform (the loader's entry point sets it)");
        return p;
    }

    static boolean present() {
        return Holder.instance != null;
    }

    static void set(Platform platform) {
        Holder.instance = platform;
    }

    final class Holder {
        private static volatile Platform instance;

        private Holder() {}
    }
}
