package ua.zentix.almighty.fabric;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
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
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** {@link Platform} on Fabric. */
final class FabricPlatform implements Platform {
    /** lucko's fabric-permissions-api (LuckPerms implements it); without it the role ladder answers. */
    static final String PERMISSIONS_MOD = "fabric-permissions-api-v0";
    private final GameEvents events = new FabricEvents();

    @Override
    public String loader() {
        return "fabric";
    }

    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public String modVersion() {
        return FabricLoader.getInstance().getModContainer(Almighty.ID).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
    }

    @Override
    public boolean isModLoaded(String id) {
        return FabricLoader.getInstance().isModLoaded(id);
    }

    @Override
    public List<ModInfo> mods() {
        List<ModInfo> out = new ArrayList<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            ModMetadata m = mod.getMetadata();
            out.add(new ModInfo(m.getId(), m.getName(), m.getVersion().getFriendlyString(), m.getDescription(),
                    m.getContact().get("homepage").orElse(null)));
        }
        return out;
    }

    @Override
    public String modOf(String className) {
        String file = className.replace('.', '/') + ".class";
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            // Built in: the game and Java.
            if (mod.getMetadata().getType().equals("builtin") || mod.getMetadata().getId().equals("fabricloader")) continue;
            if (mod.findPath(file).isPresent()) return mod.getMetadata().getId();
        }
        return null;
    }

    /** Fabric has no shared config system: other mods' settings are their own files, not listed; ours are (FabricConfig). */
    @Override
    public List<ConfigValue> modConfigValues() {
        List<ConfigValue> out = new ArrayList<>();
        for (ua.zentix.almighty.platform.Setting<?> s : ua.zentix.almighty.GmConfig.ALL) {
            out.add(new ConfigValue(Almighty.ID, Almighty.ID + "-common.toml", s.section().isEmpty() ? s.key() : s.section() + "." + s.key(), s.get()));
        }
        return out;
    }

    @Override
    public GameEvents events() {
        return events;
    }

    @Override
    public boolean containerClick(ServerPlayer player, net.minecraft.core.BlockPos pos, net.minecraft.world.inventory.Slot slot, ua.zentix.almighty.platform.Mc.ContainerClick click) {
        return ContainerClickCallback.EVENT.invoker().onContainerClick(player, pos, click.slot(), click.button(), click.type(),
                slot == null ? net.minecraft.world.item.ItemStack.EMPTY : slot.getItem(), player.containerMenu.getCarried()) == net.minecraft.world.InteractionResult.FAIL;
    }

    @Override
    public boolean permissionPlugin() {
        return FabricLoader.getInstance().isModLoaded(PERMISSIONS_MOD);
    }

    /** An offline player's answer, once the permission mod has loaded them; none in time is a failure, never "unset". */
    private static <T> T loaded(java.util.concurrent.CompletableFuture<T> answer) {
        try {
            return answer.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("the permission mod did not answer for an offline player", e);
        }
    }

    @Override
    public Boolean permission(UUID player, ServerPlayer online, Node node) {
        if (!permissionPlugin()) return null;
        String name = Almighty.ID + "." + node.nodeName();
        if (online == null) return explicit(loaded(me.lucko.fabric.api.permissions.v0.Permissions.getPermissionValue(player, name)));
        try {
            return explicit(me.lucko.fabric.api.permissions.v0.Permissions.getPermissionValue(online, name));
        } catch (RuntimeException | LinkageError e) {
            // What it would have refused is unknown: the ladder's answer stands for its own, and no grant goes above it.
            return Nodes.byDefault(player, node);
        }
    }

    /** LuckPerms meta {@code almighty.quota.<counter>} through the API's options (no zone contexts on Fabric). */
    @Override
    public Integer quota(UUID player, ServerPlayer online, String counter) {
        String v = option(player, online, "quota." + counter);
        try {
            return v == null ? null : Integer.valueOf(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** LuckPerms meta {@code almighty.<key>} (F15: role, max_level). */
    @Override
    public String option(UUID player, ServerPlayer online, String key) {
        if (!permissionPlugin()) return null;
        if (online == null) return loaded(me.lucko.fabric.api.permissions.v0.Options.get(player, "almighty." + key)).orElse(null);
        try {
            return me.lucko.fabric.api.permissions.v0.Options.get(online, "almighty." + key, (String) null, s -> s);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** {@code almighty.kind.<kind>}: an explicit value only (the API's DEFAULT is unset: the profile decides). */
    @Override
    public Boolean kind(UUID player, ServerPlayer online, String kind) {
        if (!permissionPlugin()) return null;
        if (online == null) return explicit(loaded(me.lucko.fabric.api.permissions.v0.Permissions.getPermissionValue(player, "almighty.kind." + kind)));
        try {
            return explicit(me.lucko.fabric.api.permissions.v0.Permissions.getPermissionValue(online, "almighty.kind." + kind));
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static Boolean explicit(net.fabricmc.fabric.api.util.TriState v) {
        return v == net.fabricmc.fabric.api.util.TriState.DEFAULT ? null : v.get();
    }

    /** Fabric negotiates mod channels per connection; a bot's in-memory connection takes only vanilla packets. */
    @Override
    public void configureMockConnection(Connection connection) {}

    @Override
    public CommonListenerCookie cookie(GameProfile profile, ClientInformation info) {
        //? if >=26.4 {
        /*return new CommonListenerCookie(profile, 0, info, false, new net.minecraft.server.network.ClientDebugInfo());
        *///?} else {
        return new CommonListenerCookie(profile, 0, info, false);
        //?}
    }

    @Override
    public java.util.concurrent.CompletableFuture<Void> preLogin(net.minecraft.server.MinecraftServer server, Connection connection, GameProfile profile, ClientInformation info) {
        return BotLogin.run(server, connection, profile);
    }

    /** Fabric has no "player data loaded" event: mods' player data (attachments) loads with the player's own data. */
    @Override
    public void playerLoaded(ServerPlayer player) {}

    @Override
    public RegistryFriendlyByteBuf registryBuffer(ByteBuf buf, RegistryAccess access) {
        return new RegistryFriendlyByteBuf(buf, access);
    }

    /** Fabric API's entity-use callback, as the server runs it for a client's "interact at". */
    @Override
    public InteractionResult interactEntityAt(Player player, Entity entity, Vec3 at, InteractionHand hand) {
        InteractionResult r = UseEntityCallback.EVENT.invoker().interact(player, player.level(), hand, entity, new EntityHitResult(entity, at));
        return r == InteractionResult.PASS ? null : r;
    }

    @Override
    public Entity whole(Entity e) {
        return e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart part ? part.parentMob : e;
    }

    /** The server's chat decorator (Fabric API's message decorator events hook into it). */
    @Override
    public Component decorateChat(ServerPlayer player, Component text) {
        return player.level().getServer().getChatDecorator().decorate(player, text);
    }

    @Override
    public boolean isFakePlayer(net.minecraft.server.level.ServerPlayer player) {
        return player instanceof net.fabricmc.fabric.api.entity.FakePlayer;
    }
}
