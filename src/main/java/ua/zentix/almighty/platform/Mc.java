package ua.zentix.almighty.platform;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.UUID;

/**
 * Vanilla across game versions: small helpers for what the game renamed or reshaped between the versions this
 * mod builds for (Stonecutter conditions live here, so call sites stay the same on every version). Each helper
 * keeps the meaning of the oldest version's call it replaces.
 */
public final class Mc {
    private Mc() {}

    // Profiles (authlib's GameProfile is a record on 26.x).

    /** Ids of the server's loot tables (reloadable data; server thread). */
    public static java.util.List<ResourceLocation> lootTableIds(net.minecraft.server.MinecraftServer server) {
        //? if >=26.1 {
        /*return server.reloadableRegistries().lookup().lookupOrThrow(net.minecraft.core.registries.Registries.LOOT_TABLE).listElementIds()
                .map(Mc::id).toList();
        *///?} else {
        return java.util.List.copyOf(server.reloadableRegistries().getKeys(net.minecraft.core.registries.Registries.LOOT_TABLE));
        //?}
    }

    /**
     * The weather a level is set to ({@code thunder}, {@code rain}, {@code clear}): the target the weather command or
     * cycle set, not {@code Level.isRaining}/{@code isThundering}, which follow the rain and thunder levels as they fade
     * in over seconds (E0.12: a result right after {@code /weather thunder} said clear).
     */
    public static String weather(net.minecraft.server.level.ServerLevel level) {
        //? if >=26.1 {
        /*var w = level.getWeatherData();
        *///?} else {
        var w = level.getLevelData();
        //?}
        return w.isThundering() && w.isRaining() ? "thunder" : w.isRaining() ? "rain" : "clear";
    }

    /** An advancement's shown title. */
    public static String advancementTitle(net.minecraft.advancements.DisplayInfo d) {
        //? if >=26.3 {
        /*return d.title().getString();
        *///?} else {
        return d.getTitle().getString();
        //?}
    }

    /**
     * G133: the player of this name who is online and logged in ({@link ua.zentix.almighty.policy.Logins}): an exact match, else the only one matching in another case; null if none or
     * several. Checks that must weigh every case twin a name may mean ({@code Nodes.isSelf}, {@code Nodes.online},
     * {@code EffectReader}'s targets, {@code Bots.known}, which skips bots) loop over the players themselves.
     */
    public static ServerPlayer playerByName(MinecraftServer server, String name) {
        var here = ua.zentix.almighty.policy.Logins.players(server);
        // Beside a login mod names in another case, or even the same, are other people: only one of exactly this name.
        if (ua.zentix.almighty.policy.Logins.check() != ua.zentix.almighty.policy.Logins.Check.NONE) {
            here.removeIf(p -> !name(p.getGameProfile()).equals(name));
            return here.size() == 1 ? here.get(0) : null;
        }
        return playerByName(here, name);
    }

    public static ServerPlayer playerByName(java.util.Collection<ServerPlayer> players, String name) {
        if (name == null) return null;
        ServerPlayer folded = null;
        int foldedCount = 0;
        for (ServerPlayer p : players) {
            String n = name(p.getGameProfile());
            if (n.equals(name)) return p;
            if (n.equalsIgnoreCase(name)) {
                folded = p;
                foldedCount++;
            }
        }
        return foldedCount == 1 ? folded : null;
    }

    //? if >=26.1 {
    /*// Ledger hands a player over as the game's own pair there.
    public static String name(net.minecraft.server.players.NameAndId who) {
        return who.name();
    }

    public static UUID id(net.minecraft.server.players.NameAndId who) {
        return who.id();
    }

    *///?}
    public static String name(GameProfile profile) {
        //? if >=26.1 {
        /*return profile.name();
        *///?} else {
        return profile.getName();
        //?}
    }

    public static UUID id(GameProfile profile) {
        //? if >=26.1 {
        /*return profile.id();
        *///?} else {
        return profile.getId();
        //?}
    }

    public static PropertyMap properties(GameProfile profile) {
        //? if >=26.1 {
        /*return profile.properties();
        *///?} else {
        return profile.getProperties();
        //?}
    }

    /** A profile with an optional {@code textures} property (26.x property maps are immutable: set at creation). */
    public static GameProfile profile(UUID id, String name, Property textures) {
        //? if >=26.1 {
        /*if (textures == null) return new GameProfile(id, name);
        return new GameProfile(id, name, new PropertyMap(com.google.common.collect.ImmutableMultimap.of("textures", textures)));
        *///?} else {
        GameProfile profile = new GameProfile(id, name);
        if (textures != null) profile.getProperties().put("textures", textures);
        return profile;
        //?}
    }

    /**
     * The server's profile cache ({@code usercache.json}, name to UUID); null if it has none (26.x: the name
     * resolver, when it is the file-backed cache).
     */
    public static net.minecraft.server.players.GameProfileCache profileCache(MinecraftServer server) {
        //? if >=26.1 {
        /*return server.services().nameToIdCache() instanceof net.minecraft.server.players.GameProfileCache cache ? cache : null;
        *///?} else {
        return server.getProfileCache();
        //?}
    }

    /**
     * The profile (name and UUID, no properties) of the player the profile cache holds under this name, however long ago
     * they came; null if not there, or if the server keeps no such cache (GameTest). It is only read, never asked to look
     * further, so any thread may call it.
     */
    public static GameProfile cachedProfile(MinecraftServer server, String name) {
        var entry = profileEntry(server, name);
        if (entry == null) return null;
        //? if >=26.1 {
        /*return new GameProfile(entry.almighty$profile().id(), entry.almighty$profile().name());
        *///?} else {
        return entry.almighty$profile();
        //?}
    }

    /** As {@link #cachedProfile}, asking Mojang for a name that is not there, which takes long: on the server thread it does not ask. */
    public static GameProfile findProfile(MinecraftServer server, String name) {
        return server.isSameThread() ? cachedProfile(server, name) : askProfile(server, name);
    }

    /** Whether vanilla answers who has this name from memory: its cache holds it and the entry has not expired. */
    public static boolean knowsProfile(MinecraftServer server, String name) {
        if (profileCache(server) == null) return true;
        var entry = profileEntry(server, name);
        return entry != null && System.currentTimeMillis() < entry.almighty$expires().getTime();
    }

    private static ua.zentix.almighty.mixin.ProfileEntryAccess profileEntry(MinecraftServer server, String name) {
        var cache = profileCache(server);
        return cache == null ? null : (ua.zentix.almighty.mixin.ProfileEntryAccess) ((ua.zentix.almighty.mixin.ProfilesAccess) cache)
                .almighty$byName().get(name.toLowerCase(java.util.Locale.ROOT));
    }

    /** Vanilla's own answer: from its cache, else from Mojang on this thread (GameTest's resolver on 26.x answers from memory). */
    private static GameProfile askProfile(MinecraftServer server, String name) {
        //? if >=26.1 {
        /*return server.services().nameToIdCache().get(name).map(n -> new GameProfile(n.id(), n.name())).orElse(null);
        *///?} else {
        var cache = server.getProfileCache();
        return cache == null ? null : cache.get(name).orElse(null);
        //?}
    }

    /** A player's name from the profile cache by UUID; null if not there. */
    public static String cachedName(MinecraftServer server, UUID id) {
        //? if >=26.1 {
        /*return server.services().nameToIdCache().get(id).map(n -> n.name()).orElse(null);
        *///?} else {
        var cache = server.getProfileCache();
        return cache == null ? null : cache.get(id).map(GameProfile::getName).orElse(null);
        //?}
    }

    /** A player's full profile (with signed textures) by account name, looked up in the background. */
    public static java.util.concurrent.CompletableFuture<java.util.Optional<GameProfile>> fetchProfile(MinecraftServer server, String name) {
        //? if >=26.1 {
        /*var resolver = server.services().profileResolver();
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> resolver.fetchByName(name), net.minecraft.util.Util.nonCriticalIoPool());
        *///?} else {
        return net.minecraft.world.level.block.entity.SkullBlockEntity.fetchGameProfile(name);
        //?}
    }

    // Players.

    public static MinecraftServer server(ServerPlayer player) {
        //? if >=26.1 {
        /*return player.level().getServer();
        *///?} else {
        return player.server;
        //?}
    }

    public static ServerLevel level(ServerPlayer player) {
        //? if >=26.1 {
        /*return player.level();
        *///?} else {
        return player.serverLevel();
        //?}
    }

    /** Operator level of a profile on this server (0 to 4; the integrated server's owner gets the owner level). */
    public static int opLevel(MinecraftServer server, GameProfile profile) {
        //? if >=26.1 {
        /*return server.getProfilePermissions(new net.minecraft.server.players.NameAndId(profile)).level().id();
        *///?} else {
        return server.getProfilePermissions(profile);
        //?}
    }

    /** Every operator's level by UUID, online or not. Server thread. */
    public static java.util.Map<UUID, Integer> opLevels(MinecraftServer server) {
        java.util.Map<UUID, Integer> out = new java.util.HashMap<>();
        for (var entry : server.getPlayerList().getOps().getEntries()) {
            Object user = ((ua.zentix.almighty.mixin.StoredUserEntryAccess) entry).almighty$user();
            //? if >=26.1 {
            /*if (user instanceof net.minecraft.server.players.NameAndId u) out.put(u.id(), server.getProfilePermissions(u).level().id());
            *///?} else {
            if (user instanceof GameProfile u) out.put(u.getId(), server.getProfilePermissions(u));
            //?}
        }
        return out;
    }

    /**
     * The player whose own typing a command source is: not {@code execute as}, a function or the GM speaking as
     * them; null otherwise (1.21.1: the player is the source's output; 26.x: the player's own command source).
     */
    public static ServerPlayer typedBy(CommandSourceStack source) {
        //? if >=26.1 {
        /*return source.getEntity() instanceof ServerPlayer p && source.source == p.commandSource() ? p : null;
        *///?} else {
        return source.source instanceof ServerPlayer p ? p : null;
        //?}
    }

    /**
     * Whether the server has begun to disconnect a player: vanilla stops reading from them at once and closes the connection
     * when the reason is sent. Fabric: vanilla keeps the channel to itself; no login mod is supported there.
     */
    public static boolean closing(net.minecraft.server.network.ServerGamePacketListenerImpl listener) {
        //? if neoforge {
        return !listener.getConnection().channel().config().isAutoRead();
        //?} else {
        /*return !listener.isAcceptingMessages();
        *///?}
    }

    /** Selected hotbar slot. */
    public static int selectedSlot(net.minecraft.world.entity.player.Inventory inventory) {
        //? if >=26.1 {
        /*return inventory.getSelectedSlot();
        *///?} else {
        return inventory.selected;
        //?}
    }

    /** Take a hotbar slot in hand, as {@code selectedSlot}. */
    public static void selectSlot(net.minecraft.world.entity.player.Inventory inventory, int slot) {
        //? if >=26.1 {
        /*inventory.setSelectedSlot(slot);
        *///?} else {
        inventory.selected = slot;
        //?}
    }

    /** The player's own respawn point (bed, anchor, {@code /spawnpoint}); null if none. */
    public static BlockPos respawnPos(ServerPlayer player) {
        //? if >=26.1 {
        /*ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        return config == null ? null : config.respawnData().pos();
        *///?} else {
        return player.getRespawnPosition();
        //?}
    }

    /** Dimension of the player's own respawn point (meaningful with {@link #respawnPos}). */
    public static ResourceKey<net.minecraft.world.level.Level> respawnDimension(ServerPlayer player) {
        //? if >=26.1 {
        /*ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        return config == null ? net.minecraft.world.level.Level.OVERWORLD : config.respawnData().dimension();
        *///?} else {
        return player.getRespawnDimension();
        //?}
    }

    /** Teleport a player to a level and position with a rotation (dismounting, as {@code /tp}). */
    public static void teleport(ServerPlayer player, ServerLevel level, double x, double y, double z, float yaw, float pitch) {
        //? if >=26.1 {
        /*player.teleportTo(level, x, y, z, java.util.Set.of(), yaw, pitch, true);
        *///?} else {
        player.teleportTo(level, x, y, z, yaw, pitch);
        //?}
    }

    // Command permission levels (26.x: permission sets; a level is one of them).

    /** Whether a source has command permission level {@code level} (as 1.21.1's {@code hasPermission(level)}). */
    public static boolean has(CommandSourceStack source, int level) {
        //? if >=26.1 {
        /*return source.permissions().hasPermission(new net.minecraft.server.permissions.Permission.HasCommandLevel(
                net.minecraft.server.permissions.PermissionLevel.byId(level)));
        *///?} else {
        return source.hasPermission(level);
        //?}
    }

    /** Those of {@code values} that match what is typed so far (a command argument's suggestions). */
    public static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggest(Iterable<String> values,
                                                                                                             com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        //? if >=26.4 {
        /*return net.minecraft.commands.suggestions.SuggestionContext.suggest(values, builder);
        *///?} else {
        return net.minecraft.commands.SharedSuggestionProvider.suggest(values, builder);
        //?}
    }

    /** Whether a parsed command holds an argument the client signs ({@code msg}, {@code say}). */
    public static boolean signable(com.mojang.brigadier.ParseResults<CommandSourceStack> parsed) {
        //? if >=26.4 {
        /*return net.minecraft.network.chat.SignableCommand.requiresSignature(parsed);
        *///?} else {
        return net.minecraft.network.chat.SignableCommand.hasSignableArguments(parsed);
        //?}
    }

    /** The source at exactly command permission level {@code level}. */
    public static CommandSourceStack withLevel(CommandSourceStack source, int level) {
        //? if >=26.1 {
        /*return source.withPermission(permissions(level));
        *///?} else {
        return source.withPermission(level);
        //?}
    }

    /** A new command source at command permission level {@code level}. */
    public static CommandSourceStack source(CommandSource output, Vec3 pos, Vec2 rotation, ServerLevel level, int permission,
                                            String name, Component displayName, MinecraftServer server, Entity entity) {
        //? if >=26.3 {
        /*// 26.3: a source names itself after its entity, or after one constant component (text name = its string).
        return entity != null ? new CommandSourceStack(output, pos, rotation, level, permissions(permission), server, entity)
                : new CommandSourceStack(output, pos, rotation, level, permissions(permission), displayName, server);
        *///?} else if >=26.1 {
        /*return new CommandSourceStack(output, pos, rotation, level, permissions(permission), name, displayName, server, entity);
        *///?} else {
        return new CommandSourceStack(output, pos, rotation, level, permission, name, displayName, server, entity);
        //?}
    }

    //? if >=26.1 {
    /*private static net.minecraft.server.permissions.LevelBasedPermissionSet permissions(int level) {
        return net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.byId(level));
    }
    *///?}

    // Levels.

    /** Lowest buildable y (inclusive). */
    public static int minBuildHeight(LevelHeightAccessor level) {
        //? if >=26.1 {
        /*return level.getMinY();
        *///?} else {
        return level.getMinBuildHeight();
        //?}
    }

    /** One above the highest buildable y (exclusive), as 1.21.1's {@code getMaxBuildHeight}. */
    public static int maxBuildHeight(LevelHeightAccessor level) {
        //? if >=26.1 {
        /*return level.getMaxY() + 1;
        *///?} else {
        return level.getMaxBuildHeight();
        //?}
    }

    /** World spawn position (26.x keeps one for the server, the same in every level, as 1.21.1's derived levels did). */
    public static BlockPos spawnPos(ServerLevel level) {
        //? if >=26.1 {
        /*return level.getRespawnData().pos();
        *///?} else {
        return level.getSharedSpawnPos();
        //?}
    }

    /**
     * Time of day in ticks, as 1.21.1's {@code getDayTime} (one world time shared by every level; 26.x: the
     * Overworld clock, which is that same time).
     */
    public static long dayTime(net.minecraft.world.level.Level level) {
        //? if >=26.1 {
        /*return level.getOverworldClockTime();
        *///?} else {
        return level.getDayTime();
        //?}
    }

    /** Whether the dimension is "ultra warm" like the Nether (26.x: its water evaporates). */
    public static boolean ultraWarm(net.minecraft.world.level.Level level) {
        //? if >=26.1 {
        /*return level.environmentAttributes().getDimensionValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES);
        *///?} else {
        return level.dimensionType().ultraWarm();
        //?}
    }

    /** Whether an entity's type is in a tag. */
    public static boolean isType(Entity entity, net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> tag) {
        //? if >=26.1 {
        /*return entity.is(tag);
        *///?} else {
        return entity.getType().is(tag);
        //?}
    }

    /** Seat {@code rider} on {@code vehicle} whatever either would allow (as {@code /ride}, forced). */
    public static void ride(Entity rider, Entity vehicle) {
        //? if >=26.1 {
        /*rider.startRiding(vehicle, true, false);
        *///?} else {
        rider.startRiding(vehicle, true);
        //?}
    }

    /** Scoreboard tags of an entity ({@code /tag}). */
    public static java.util.Set<String> tags(Entity entity) {
        //? if >=26.1 {
        /*return entity.entityTags();
        *///?} else {
        return entity.getTags();
        //?}
    }

    // NBT.

    /** A string field, empty when absent (as 1.21.1's {@code getString}). */
    public static String string(net.minecraft.nbt.CompoundTag tag, String key) {
        //? if >=26.1 {
        /*return tag.getStringOr(key, "");
        *///?} else {
        return tag.getString(key);
        //?}
    }

    /** A boolean field, false when absent (as 1.21.1's {@code getBoolean}). */
    public static boolean bool(net.minecraft.nbt.CompoundTag tag, String key) {
        //? if >=26.1 {
        /*return tag.getBooleanOr(key, false);
        *///?} else {
        return tag.getBoolean(key);
        //?}
    }

    /**
     * The block id of a block state saved by {@code NbtUtils.writeBlockState} (26.3 names its fields {@code id} and
     * {@code properties}, before {@code Name} and {@code Properties}). On 26.3 a state saved by an earlier version is
     * renamed in place first, so it reads back as what it was.
     */
    public static String blockStateName(net.minecraft.nbt.CompoundTag tag) {
        //? if >=26.3 {
        /*if (!tag.contains("id") && tag.contains("Name")) {
            tag.putString("id", string(tag, "Name"));
            tag.remove("Name");
            if (tag.contains("Properties")) tag.put("properties", tag.get("Properties"));
            tag.remove("Properties");
        }
        return string(tag, "id");
        *///?} else {
        return string(tag, "Name");
        //?}
    }

    /** Load saved data (with components) into a block entity, as {@code /data merge block}. */
    public static void loadBlockEntity(net.minecraft.world.level.block.entity.BlockEntity be, net.minecraft.nbt.CompoundTag tag,
                                       net.minecraft.core.HolderLookup.Provider registries) {
        //? if >=26.1 {
        /*try (var reporter = new net.minecraft.util.ProblemReporter.ScopedCollector(be.problemPath(), com.mojang.logging.LogUtils.getLogger())) {
            be.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(reporter, registries, tag));
        }
        *///?} else {
        be.loadWithComponents(tag, registries);
        //?}
    }

    /**
     * Put back a block entity from saved data by replacing it, never by loading into the live one: loading merges, so a
     * name or item added since would survive an undo (E3.3). Its data now is kept in a running change first (an undo of
     * the undo). False when the block holds no such entity any more (another block stands there).
     */
    public static boolean replaceBlockEntity(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
                                             net.minecraft.nbt.CompoundTag tag) {
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        net.minecraft.world.level.block.entity.BlockEntity now = level.getBlockEntity(pos);
        if (now == null || !tag.contains("id")
                || !java.util.Objects.equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(now.getType()), ResourceLocation.tryParse(string(tag, "id")))) {
            return false;
        }
        ua.zentix.almighty.audit.Journal.beforeEdit(now);
        net.minecraft.world.level.block.entity.BlockEntity fresh = net.minecraft.world.level.block.entity.BlockEntity.loadStatic(pos, state, tag, level.registryAccess());
        if (fresh == null) return false;
        level.setBlockEntity(fresh);
        fresh.setChanged();
        level.sendBlockUpdated(pos, state, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        return true;
    }

    /** Where a template saved in the world lies ({@code generated/<namespace>/structures}, on 26.x {@code structure}); throws for a name no file may have. */
    public static java.nio.file.Path templateFile(MinecraftServer server, ResourceLocation id) {
        //? if >=26.1 {
        /*return templates(server).worldTemplates().createAndValidatePathToStructure(id,
                net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager.WORLD_STRUCTURE_LISTER);
        *///?} else {
        return templates(server).createAndValidatePathToGeneratedStructure(id, ".nbt");
        //?}
    }

    /** Vanilla's structure templates: the world's saved ones, datapacks' and mods'. */
    public static net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates(MinecraftServer server) {
        //? if >=26.3 {
        /*return server.getStructureTemplateManager();
        *///?} else {
        return server.getStructureManager();
        //?}
    }

    /** The game's own clock, ns, which its tick schedule goes by: a client replaces {@link System#nanoTime} with another. */
    public static long nanos() {
        //? if >=26.1 {
        /*return net.minecraft.util.Util.getNanos();
        *///?} else {
        return net.minecraft.Util.getNanos();
        //?}
    }

    /** Vanilla's threads for file work. */
    public static java.util.concurrent.Executor ioPool() {
        //? if >=26.1 {
        /*return net.minecraft.util.Util.ioPool();
        *///?} else {
        return net.minecraft.Util.ioPool();
        //?}
    }

    /** The block at {@code pos} takes its shape from {@code neighbour}, now at {@code from}, which lies {@code side} of it. */
    public static void shapeUpdate(net.minecraft.server.level.ServerLevel level, Direction side, net.minecraft.core.BlockPos pos,
                                   net.minecraft.world.level.block.state.BlockState neighbour, net.minecraft.core.BlockPos from, int flags) {
        //? if >=26.1 {
        /*level.neighborShapeChanged(side, pos, from, neighbour, flags, 512);
        *///?} else {
        level.neighborShapeChanged(side, neighbour, pos, from, flags, 512);
        //?}
    }

    /** The block at {@code pos} hears that something beside it changed. */
    public static void neighborChanged(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
                                       net.minecraft.world.level.block.Block changed) {
        //? if >=26.1 {
        /*level.neighborChanged(pos, changed, null);
        *///?} else {
        level.neighborChanged(pos, changed, pos);
        //?}
    }

    /** The keys of a compound. */
    public static java.util.Set<String> keys(net.minecraft.nbt.CompoundTag tag) {
        //? if >=26.1 {
        /*return tag.keySet();
        *///?} else {
        return tag.getAllKeys();
        //?}
    }

    /** A string tag's text; null for any other tag. */
    public static String text(net.minecraft.nbt.Tag tag) {
        if (!(tag instanceof net.minecraft.nbt.StringTag s)) return null;
        //? if >=26.1 {
        /*return s.value();
        *///?} else {
        return s.getAsString();
        //?}
    }

    /** An entity's whole saved data, as vanilla's {@code nbt} conditions read it. */
    public static net.minecraft.nbt.CompoundTag savedData(net.minecraft.world.entity.Entity e) {
        //? if >=26.3 {
        /*return net.minecraft.advancements.predicates.NbtPredicate.getEntityTagToCompare(e);
        *///?} else if >=26.1 {
        /*return net.minecraft.advancements.criterion.NbtPredicate.getEntityTagToCompare(e);
        *///?} else {
        return net.minecraft.advancements.critereon.NbtPredicate.getEntityTagToCompare(e);
        //?}
    }

    /** The UUID of a tamed animal's owner; null when nobody owns it. */
    public static UUID ownerId(net.minecraft.world.entity.OwnableEntity e) {
        //? if >=26.1 {
        /*var ref = e.getOwnerReference();
        return ref == null ? null : ref.getUUID();
        *///?} else {
        return e.getOwnerUUID();
        //?}
    }

    /** The players a game-profile argument names ({@code op}, {@code ban}, {@code whitelist}): UUID → name. */
    public static java.util.Map<UUID, String> profiles(net.minecraft.commands.arguments.GameProfileArgument.Result r, CommandSourceStack source)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        java.util.Map<UUID, String> out = new java.util.LinkedHashMap<>();
        //? if >=26.1 {
        /*for (var n : r.getNames(source)) out.put(n.id(), n.name());
        *///?} else {
        for (GameProfile g : r.getNames(source)) out.put(g.getId(), g.getName());
        //?}
        return out;
    }

    /** A numeric tag's value as an int; null for any other tag. */
    public static Integer intValue(net.minecraft.nbt.Tag tag) {
        if (!(tag instanceof net.minecraft.nbt.NumericTag n)) return null;
        //? if >=26.1 {
        /*return n.intValue();
        *///?} else {
        return n.getAsInt();
        //?}
    }

    /** One item as a command argument names it (id and components), for content checks. */
    public static net.minecraft.world.item.ItemStack stack(net.minecraft.commands.arguments.item.ItemInput input)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        //? if >=26.1 {
        /*return input.createItemStack(1);
        *///?} else {
        return input.createItemStack(1, false);
        //?}
    }

    /** An SNBT compound, the whole text (trailing data is an error). */
    public static net.minecraft.nbt.CompoundTag parseCompound(String snbt) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        //? if >=26.1 {
        /*return net.minecraft.nbt.TagParser.parseCompoundFully(snbt);
        *///?} else {
        return net.minecraft.nbt.TagParser.parseTag(snbt);
        //?}
    }

    /** A registry key's id ({@code location()} on 1.21.1, {@code identifier()} on 26.x). */
    public static ResourceLocation id(ResourceKey<?> key) {
        //? if >=26.1 {
        /*return key.identifier();
        *///?} else {
        return key.location();
        //?}
    }

    // Registries and recipes.

    /** A registry of the server's registry access (data-driven ones included); throws if absent. */
    public static <T> net.minecraft.core.Registry<T> registry(net.minecraft.core.RegistryAccess access,
                                                              ResourceKey<? extends net.minecraft.core.Registry<? extends T>> key) {
        //? if >=26.1 {
        /*return access.lookupOrThrow(key);
        *///?} else {
        return access.registryOrThrow(key);
        //?}
    }

    /** A registry's tags as (tag id, size), in the registry's order; empty if the registry is absent. */
    public static java.util.List<java.util.Map.Entry<ResourceLocation, Integer>> tagSizes(net.minecraft.core.RegistryAccess access,
                                                                                    ResourceKey<? extends net.minecraft.core.Registry<?>> key) {
        java.util.List<java.util.Map.Entry<ResourceLocation, Integer>> out = new java.util.ArrayList<>();
        //? if >=26.1 {
        /*access.lookup(key).ifPresent(r -> r.getTags().forEach(named -> out.add(java.util.Map.entry(named.key().location(), named.size()))));
        *///?} else {
        access.registry(key).ifPresent(r -> r.getTags().forEach(pair -> out.add(java.util.Map.entry(pair.getFirst().location(), pair.getSecond().size()))));
        //?}
        return out;
    }

    /** A recipe's id. */
    public static ResourceLocation recipeId(net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
        //? if >=26.1 {
        /*return holder.id().identifier();
        *///?} else {
        return holder.id();
        //?}
    }

    /** A recipe's result item (26.x: the first stack its recipe-book display shows); empty if it has none. */
    public static net.minecraft.world.item.ItemStack recipeResult(net.minecraft.world.item.crafting.Recipe<?> recipe,
                                                                  net.minecraft.core.RegistryAccess access) {
        //? if >=26.3 {
        /*var displays = recipe.display();
        if (displays.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        var context = net.minecraft.util.context.ContextMap.builder()
                .set(net.minecraft.world.item.crafting.display.SlotDisplayContext.REGISTRIES, access)
                .buildAndValidate(net.minecraft.world.item.crafting.display.SlotDisplayContext.CONTEXT);
        return displays.getFirst().result().resolveForFirstStack(context);
        *///?} else if >=26.1 {
        /*var displays = recipe.display();
        if (displays.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        var context = new net.minecraft.util.context.ContextMap.Builder()
                .withParameter(net.minecraft.world.item.crafting.display.SlotDisplayContext.REGISTRIES, access)
                .create(net.minecraft.world.item.crafting.display.SlotDisplayContext.CONTEXT);
        return displays.getFirst().result().resolveForFirstStack(context);
        *///?} else {
        return recipe.getResultItem(access);
        //?}
    }

    /** A recipe's non-empty ingredients, each as the items it accepts. */
    //? if >=26.1
    /*@SuppressWarnings("deprecation") // Ingredient.items: the one view that covers NeoForge custom ingredients too*/
    public static java.util.List<java.util.List<net.minecraft.world.item.Item>> ingredients(net.minecraft.world.item.crafting.Recipe<?> recipe) {
        java.util.List<java.util.List<net.minecraft.world.item.Item>> out = new java.util.ArrayList<>();
        //? if >=26.1 {
        /*for (net.minecraft.world.item.crafting.Ingredient ingredient : recipe.placementInfo().ingredients()) {
            if (ingredient.isEmpty()) continue;
            out.add(ingredient.items().map(net.minecraft.core.Holder::value).toList());
        }
        *///?} else {
        for (net.minecraft.world.item.crafting.Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient.isEmpty()) continue;
            out.add(java.util.Arrays.stream(ingredient.getItems()).map(net.minecraft.world.item.ItemStack::getItem).toList());
        }
        //?}
        return out;
    }

    // Chunk positions (26.x: a record with packed longs).

    /** The chunks a level force-loads ({@code /forceload}): 26.x renamed the accessor. */
    public static it.unimi.dsi.fastutil.longs.LongSet forcedChunks(net.minecraft.server.level.ServerLevel level) {
        //? if >=26.1 {
        /*return level.getForceLoadedChunks();
        *///?} else {
        return level.getForcedChunks();
        //?}
    }

    /** A chunk key's x ({@link #chunkKey}: x in the low 32 bits, z in the high, on every node). */
    public static int keyX(long key) {
        return (int) key;
    }

    /** A chunk key's z ({@link #chunkKey}). */
    public static int keyZ(long key) {
        return (int) (key >>> 32);
    }

    public static long chunkKey(int x, int z) {
        //? if >=26.1 {
        /*return ChunkPos.pack(x, z);
        *///?} else {
        return ChunkPos.asLong(x, z);
        //?}
    }

    public static ChunkPos chunkPos(long key) {
        //? if >=26.1 {
        /*return ChunkPos.unpack(key);
        *///?} else {
        return new ChunkPos(key);
        //?}
    }

    public static int chunkX(ChunkPos pos) {
        //? if >=26.1 {
        /*return pos.x();
        *///?} else {
        return pos.x;
        //?}
    }

    public static int chunkZ(ChunkPos pos) {
        //? if >=26.1 {
        /*return pos.z();
        *///?} else {
        return pos.z;
        //?}
    }

    /** The direction nearest to a vector. */
    public static Direction nearest(double x, double y, double z) {
        //? if >=26.1 {
        /*return Direction.getApproximateNearest(x, y, z);
        *///?} else {
        return Direction.getNearest(x, y, z);
        //?}
    }

    // Text events (26.x: one record per action).

    public static ClickEvent runCommand(String command) {
        //? if >=26.1 {
        /*return new ClickEvent.RunCommand(command);
        *///?} else {
        return new ClickEvent(ClickEvent.Action.RUN_COMMAND, command);
        //?}
    }

    /**
     * A confirmation dialog (26.x, vanilla dialogs since 1.21.6): the question with Allow and Deny buttons that run
     * their commands as the player. False where the game has no dialogs (1.21.1): the chat line stands alone.
     */
    public static boolean confirmDialog(net.minecraft.server.level.ServerPlayer player, Component title, Component body,
                                        String allow, String deny, Component allowLabel, Component denyLabel, Component laterLabel) {
        //? if >=26.1 {
        /*var common = new net.minecraft.server.dialog.CommonDialogData(title, java.util.Optional.empty(), true, false,
                net.minecraft.server.dialog.DialogAction.CLOSE,
                java.util.List.of(new net.minecraft.server.dialog.body.PlainMessage(body, 300)), java.util.List.of());
        var yes = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                allowLabel.copy().withStyle(net.minecraft.ChatFormatting.GREEN), 150),
                java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand(allow))));
        var no = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                denyLabel.copy().withStyle(net.minecraft.ChatFormatting.RED), 150),
                java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand(deny))));
        // Allow, Deny and Later: closing (Escape, Later) leaves the request waiting; it is answered from chat or the
        // typed command until it expires. A confirmation dialog would turn Escape into Deny.
        var later = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                laterLabel, 100), java.util.Optional.empty());
        player.openDialog(net.minecraft.core.Holder.direct(new net.minecraft.server.dialog.MultiActionDialog(common,
                java.util.List.of(yes, no), java.util.Optional.of(later), 2)));
        return true;
        *///?} else {
        return false;
        //?}
    }

    /** Whether the game has vanilla dialogs (26.x). */
    public static boolean hasDialogs() {
        //? if >=26.1 {
        /*return true;
        *///?} else {
        return false;
        //?}
    }

    /** A dialog button that runs {@code command} (without the slash) as the player who clicks it. */
    public record DialogButton(Component label, Component hint, String command) {}

    /**
     * A dialog with one multiline text input (26.x, vanilla dialogs since 1.21.6): {@code send} submits the input as a
     * custom click action ({@code dynamic/custom}: {@code action} with the payload {@code {<key>: text}}), never as a
     * command (a command string may not hold a line break); {@code buttons} run their commands; {@code close} closes.
     * False where the game has no dialogs (1.21.1).
     */
    public static boolean textDialog(net.minecraft.server.level.ServerPlayer player, Component title, Component label, int maxLength,
                                     Component send, net.minecraft.resources.ResourceLocation action, String key,
                                     java.util.List<DialogButton> buttons, Component close) {
        //? if >=26.1 {
        /*var input = new net.minecraft.server.dialog.Input(key, new net.minecraft.server.dialog.input.TextInput(300, label, true, "",
                maxLength, java.util.Optional.of(new net.minecraft.server.dialog.input.TextInput.MultilineOptions(
                        java.util.Optional.empty(), java.util.Optional.of(120)))));
        var common = new net.minecraft.server.dialog.CommonDialogData(title, java.util.Optional.empty(), true, false,
                net.minecraft.server.dialog.DialogAction.CLOSE, java.util.List.of(), java.util.List.of(input));
        java.util.List<net.minecraft.server.dialog.ActionButton> actions = new java.util.ArrayList<>();
        actions.add(new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                send.copy().withStyle(net.minecraft.ChatFormatting.GREEN), 300),
                java.util.Optional.of(new net.minecraft.server.dialog.action.CustomAll(action, java.util.Optional.empty()))));
        for (DialogButton b : buttons) {
            actions.add(new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                    b.label(), java.util.Optional.of(b.hint()), 148),
                    java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand("/" + b.command())))));
        }
        var exit = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(close, 148), java.util.Optional.empty());
        player.openDialog(net.minecraft.core.Holder.direct(new net.minecraft.server.dialog.MultiActionDialog(common, actions,
                java.util.Optional.of(exit), 2)));
        return true;
        *///?} else {
        return false;
        //?}
    }

    /** A string field of a compound tag (a dialog's custom click payload), or null when absent or not a string. */
    public static String stringField(net.minecraft.nbt.Tag tag, String key) {
        if (!(tag instanceof net.minecraft.nbt.CompoundTag c)) return null;
        //? if >=26.1 {
        /*return c.getString(key).orElse(null);
        *///?} else {
        return c.contains(key, net.minecraft.nbt.Tag.TAG_STRING) ? c.getString(key) : null;
        //?}
    }

    public static ClickEvent suggestCommand(String command) {
        //? if >=26.1 {
        /*return new ClickEvent.SuggestCommand(command);
        *///?} else {
        return new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command);
        //?}
    }

    public static ClickEvent copyToClipboard(String text) {
        //? if >=26.1 {
        /*return new ClickEvent.CopyToClipboard(text);
        *///?} else {
        return new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text);
        //?}
    }

    /** Open a link (an absolute URL this mod built itself). */
    public static ClickEvent openUrl(String url) {
        //? if >=26.1 {
        /*return new ClickEvent.OpenUrl(java.net.URI.create(url));
        *///?} else {
        return new ClickEvent(ClickEvent.Action.OPEN_URL, url);
        //?}
    }

    /**
     * The data version whose text JSON the game reads, for Adventure's JSON options (chat markup, {@code act/Markup}):
     * 1.21.1 is 3955 (camelCase events, {@code value}); 26.x reads the newest shape (snake_case events) that Adventure
     * knows. A constant, not {@code SharedConstants}: unit tests run without the game's version detected.
     */
    public static final int TEXT_DATA_VERSION =
            //? if >=26.1 {
            /*Integer.MAX_VALUE;
            *///?} else {
            3955;
            //?}

    public static HoverEvent showText(Component text) {
        //? if >=26.1 {
        /*return new HoverEvent.ShowText(text);
        *///?} else {
        return new HoverEvent(HoverEvent.Action.SHOW_TEXT, text);
        //?}
    }

    // Interaction results (26.x: a sealed interface; the swing and item use live in its Success).

    /** Whether the hand swings after this result (1.21.1: {@code shouldSwing}; 26.x: a success that swings). */
    public static boolean swings(InteractionResult r) {
        //? if >=26.1 {
        /*return r instanceof InteractionResult.Success s && s.swingSource() != InteractionResult.SwingSource.NONE;
        *///?} else {
        return r.shouldSwing();
        //?}
    }

    /** Whether the result used the item in hand (the advancement criterion gets the item). */
    public static boolean usedItem(InteractionResult r) {
        //? if >=26.1 {
        /*return r instanceof InteractionResult.Success s && s.wasItemInteraction();
        *///?} else {
        return r.indicateItemUse();
        //?}
    }

    /** The result's name in lower case ({@code success}, {@code consume}, {@code pass}, {@code fail}, …). */
    public static String resultName(InteractionResult r) {
        //? if >=26.1 {
        /*return switch (r) {
            case InteractionResult.Success s -> s.swingSource() == InteractionResult.SwingSource.NONE ? "consume" : "success";
            case InteractionResult.Fail f -> "fail";
            case InteractionResult.Pass p -> "pass";
            case InteractionResult.TryEmptyHandInteraction t -> "try_with_empty_hand";
        };
        *///?} else {
        return r.name().toLowerCase(Locale.ROOT);
        //?}
    }

    /** Swing the hand as the server does after an interaction a client asked for (seen by others and the player). */
    public static void swing(net.minecraft.server.level.ServerPlayer p, net.minecraft.world.InteractionHand hand) {
        //? if >=26.3 {
        /*// As the 26.3 server after a client's successful use: swing, and attack strength starts over.
        p.swingAndResetAttackStrength(hand, p.getItemInHand(hand).getInteractAnimation(), true);
        *///?} else {
        p.swing(hand, true);
        //?}
    }

    /** The packet a client sends when it swings the main hand at nothing or at a block it digs. */
    public static net.minecraft.network.protocol.Packet<?> swingPacket() {
        //? if >=26.3 {
        /*return net.minecraft.network.protocol.game.ServerboundPunchPacket.INSTANCE;
        *///?} else {
        return new net.minecraft.network.protocol.game.ServerboundSwingPacket(net.minecraft.world.InteractionHand.MAIN_HAND);
        //?}
    }

    /** Drop an item the player could not carry, as a client's "drop" would (thrown from the hand: no). */
    public static void drop(net.minecraft.server.level.ServerPlayer p, net.minecraft.world.item.ItemStack stack) {
        //? if >=26.3 {
        /*p.drop(stack, false, net.minecraft.util.Prediction.SERVER_ONLY);
        *///?} else {
        p.drop(stack, false);
        //?}
    }

    /** Whether an advancement's display announces it in chat, and its title. */
    public static boolean announces(net.minecraft.advancements.DisplayInfo d) {
        //? if >=26.3 {
        /*return d.announceToChat();
        *///?} else {
        return d.shouldAnnounceChat();
        //?}
    }

    public static net.minecraft.network.chat.Component title(net.minecraft.advancements.DisplayInfo d) {
        //? if >=26.3 {
        /*return d.title();
        *///?} else {
        return d.getTitle();
        //?}
    }

    // Player status UI.

    /** A progress boss bar (26.x takes its UUID explicitly). */
    public static net.minecraft.server.level.ServerBossEvent bossBar(Component name, net.minecraft.world.BossEvent.BossBarColor color,
            net.minecraft.world.BossEvent.BossBarOverlay overlay) {
        //? if >=26.1 {
        /*return new net.minecraft.server.level.ServerBossEvent(java.util.UUID.randomUUID(), name, color, overlay);
        *///?} else {
        return new net.minecraft.server.level.ServerBossEvent(name, color, overlay);
        //?}
    }

    /**
     * G111: whether using this block here explodes: a bed where beds do not work, a respawn anchor where anchors do
     * not (the Nether's beds, the Overworld's anchors). 1.21.1 reads the dimension type, 26.x its environment attributes.
     */
    public static boolean explodesWhenUsed(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
                                           net.minecraft.world.level.block.state.BlockState state) {
        boolean bed = state.getBlock() instanceof net.minecraft.world.level.block.BedBlock;
        boolean anchor = state.getBlock() instanceof net.minecraft.world.level.block.RespawnAnchorBlock;
        if (!bed && !anchor) return false;
        //? if >=26.3 {
        /*if (bed) {
            var rule = level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, pos);
            return rule.destroyOnUse() || rule.destroyOnLeave();
        }
        return !level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, pos);
        *///?} else if >=26.1 {
        /*if (bed) return level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, pos).explodes();
        return !level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, pos);
        *///?} else {
        if (bed) return !level.dimensionType().bedWorks();
        return !level.dimensionType().respawnAnchorWorks();
        //?}
    }

    /**
     * The dimension id a parsed dimension argument holds: vanilla's parse gives an id until 26.4 and a
     * {@code ResourceKey} from it on. Null when the value is no dimension.
     */
    public static net.minecraft.resources.ResourceLocation dimensionId(Object parsed) {
        if (parsed instanceof net.minecraft.resources.ResourceLocation id) return id;
        //? if >=26.4 {
        /*if (parsed instanceof net.minecraft.resources.ResourceKey<?> key && key.isFor(net.minecraft.core.registries.Registries.DIMENSION)) {
            return key.identifier();
        }
        *///?}
        return null;
    }

    /**
     * The mob effects a parsed argument names, empty when it names none: one {@code Holder} until 26.4; from it on a
     * result that is one effect or every effect of a tag ({@code effect give Bob #ns:tag}).
     */
    @SuppressWarnings("unchecked")
    public static java.util.List<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> mobEffects(Object parsed) {
        java.util.List<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> effects = new java.util.ArrayList<>();
        java.util.function.Consumer<net.minecraft.core.Holder<?>> add = h -> {
            if (h.value() instanceof net.minecraft.world.effect.MobEffect) effects.add((net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>) h);
        };
        if (parsed instanceof net.minecraft.core.Holder<?> h) add.accept(h);
        //? if >=26.4 {
        /*if (parsed instanceof net.minecraft.commands.arguments.ResourceOrTagArgument.Result<?> r) {
            r.unwrap().ifLeft(add::accept).ifRight(tag -> tag.forEach(add::accept));
        }
        *///?}
        return effects;
    }

    /**
     * Whose scores a parsed argument names for {@code source}: the online player or entity where there is one, else the bare
     * name ({@code *}: everyone with a score); empty when it is no score holder or matches nobody.
     */
    public static java.util.Collection<? extends net.minecraft.world.scores.ScoreHolder> scoreHolders(Object parsed, CommandSourceStack source) {
        if (!(parsed instanceof net.minecraft.commands.arguments.ScoreHolderArgument.Result r)) return java.util.List.of();
        try {
            //? if >=26.4 {
            /*return r.getNames(source.getServer(), source, net.minecraft.commands.arguments.ScoreHolderArgument.TRACKED_PLAYERS_WILDCARD);
            *///?} else {
            return r.getNames(source, source.getServer().getScoreboard()::getTrackedPlayers);
            //?}
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            // Matches nobody, or a selector the source may not use: the command fails the same way.
            return java.util.List.of();
        }
    }

    /**
     * Whether a parsed argument is a value written inline in the command (a loot table, predicate or item modifier as
     * SNBT), not a registered one's id: a {@code Holder} that is no reference, which 26.4 hands out wrapped.
     */
    public static boolean inlineValue(Object parsed) {
        //? if >=26.4 {
        /*if (parsed instanceof net.minecraft.commands.arguments.ValidationWrapper<?> w) return w.getRegisteredNameIfPresent().isEmpty();
        *///?}
        return parsed instanceof net.minecraft.core.Holder<?> h && !(h instanceof net.minecraft.core.Holder.Reference<?>);
    }

    /**
     * How many slots a parsed slot argument names: from 26.3 a range ({@code hotbar.*}) names several, and {@code item fill}
     * puts its stack into each. 0 for a computed slot source (inline or a datapack's): it may name the slots of whoever runs the
     * command instead of the target's, or of the containers in them without end. 1 for anything else.
     */
    public static int slots(Object parsed) {
        //? if >=26.4 {
        /*if (parsed instanceof net.minecraft.commands.arguments.SlotSourceArgument.SlotResult s) {
            return s.originalSlotRange().map(net.minecraft.world.inventory.SlotRange::size).orElse(0);
        }
        *///?} else if >=26.3 {
        /*if (parsed instanceof net.minecraft.commands.arguments.SlotSourceArgument.LiteralResult s) return s.slotRange().size();
        if (parsed instanceof net.minecraft.commands.arguments.SlotSourceArgument.Result) return 0;
        *///?}
        return 1;
    }

    /** What a client's click in an open window says: the slot, the button and the kind of click. */
    public record ContainerClick(int slot, int button, net.minecraft.world.inventory.ClickType type) {}

    public static ContainerClick containerClick(net.minecraft.network.protocol.game.ServerboundContainerClickPacket packet) {
        //? if >=26.1 {
        /*return new ContainerClick(packet.slotNum(), packet.buttonNum(), packet.containerInput());
        *///?} else {
        return new ContainerClick(packet.getSlotNum(), packet.getButtonNum(), packet.getClickType());
        //?}
    }
}
