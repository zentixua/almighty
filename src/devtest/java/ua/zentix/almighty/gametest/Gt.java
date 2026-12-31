package ua.zentix.almighty.gametest;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
//? if >=26.1 {
/*import net.minecraft.world.entity.vehicle.boat.Boat;
*///?} else {
import net.minecraft.world.entity.vehicle.Boat;
//?}

import java.util.List;

/**
 * GameTest helpers for what the game reshaped between versions (the tests' own needs; the mod's are in
 * {@code platform/Mc}). Each keeps the meaning of the 1.21.1 call it replaces.
 */
final class Gt {
    private Gt() {}

    /** A test mod's command on a running server (26.4: the server's own parse tree and the copy the mod reads). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void command(MinecraftServer server, com.mojang.brigadier.builder.LiteralArgumentBuilder<net.minecraft.commands.CommandSourceStack> root) {
        //? if >=26.4 {
        /*var built = new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
        ua.zentix.almighty.platform.CommandTree.register(built, root);
        com.mojang.brigadier.tree.CommandNode node = built.getRoot().getChild(root.getLiteral());
        ua.zentix.almighty.platform.CommandTree.of(server).getRoot().addChild(node);
        ((ua.zentix.almighty.mixin.CommandBoxAccess) server.getCommands().parseBox()).almighty$dispatcher().getRoot().addChild(node);
        *///?} else {
        server.getCommands().getDispatcher().register(root);
        //?}
    }

    /** Another name for the command {@code root}, as mods make them: a literal that redirects to it. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void alias(MinecraftServer server, String name, String root) {
        List<com.mojang.brigadier.CommandDispatcher> trees = new java.util.ArrayList<>(List.of(ua.zentix.almighty.platform.CommandTree.of(server)));
        //? if >=26.4
        /*trees.add(((ua.zentix.almighty.mixin.CommandBoxAccess) server.getCommands().parseBox()).almighty$dispatcher());*/
        for (var tree : trees) {
            tree.getRoot().addChild(com.mojang.brigadier.builder.LiteralArgumentBuilder.literal(name).redirect(tree.getRoot().getChild(root)).build());
        }
    }

    /** Entity types the tests spawn: an oak boat (26.x: one entity type per wood); 26.3 keeps the constants in EntityTypes. */
    //? if >=26.3 {
    /*static final EntityType<Boat> BOAT = net.minecraft.world.entity.EntityTypes.OAK_BOAT;
    static final EntityType<net.minecraft.world.entity.animal.equine.Horse> HORSE = net.minecraft.world.entity.EntityTypes.HORSE;
    static final EntityType<net.minecraft.world.entity.animal.pig.Pig> PIG = net.minecraft.world.entity.EntityTypes.PIG;
    static final EntityType<net.minecraft.world.entity.decoration.ArmorStand> ARMOR_STAND = net.minecraft.world.entity.EntityTypes.ARMOR_STAND;
    static final EntityType<net.minecraft.world.entity.monster.zombie.Zombie> ZOMBIE = net.minecraft.world.entity.EntityTypes.ZOMBIE;
    static final EntityType<net.minecraft.world.entity.Marker> MARKER = net.minecraft.world.entity.EntityTypes.MARKER;
    static final EntityType<? extends net.minecraft.world.entity.Entity> MINECART = net.minecraft.world.entity.EntityTypes.MINECART, COMMAND_MINECART = net.minecraft.world.entity.EntityTypes.COMMAND_BLOCK_MINECART;
    static final EntityType<net.minecraft.world.entity.boss.enderdragon.EnderDragon> DRAGON = net.minecraft.world.entity.EntityTypes.ENDER_DRAGON;
    *///?} else if >=26.1 {
    /*static final EntityType<Boat> BOAT = EntityType.OAK_BOAT;
    static final EntityType<net.minecraft.world.entity.animal.equine.Horse> HORSE = EntityType.HORSE;
    static final EntityType<net.minecraft.world.entity.animal.pig.Pig> PIG = EntityType.PIG;
    static final EntityType<net.minecraft.world.entity.decoration.ArmorStand> ARMOR_STAND = EntityType.ARMOR_STAND;
    static final EntityType<net.minecraft.world.entity.monster.zombie.Zombie> ZOMBIE = EntityType.ZOMBIE;
    static final EntityType<net.minecraft.world.entity.Marker> MARKER = EntityType.MARKER;
    static final EntityType<? extends net.minecraft.world.entity.Entity> MINECART = EntityType.MINECART, COMMAND_MINECART = EntityType.COMMAND_BLOCK_MINECART;
    static final EntityType<net.minecraft.world.entity.boss.enderdragon.EnderDragon> DRAGON = EntityType.ENDER_DRAGON;
    *///?} else {
    static final EntityType<Boat> BOAT = EntityType.BOAT;
    static final EntityType<net.minecraft.world.entity.animal.horse.Horse> HORSE = EntityType.HORSE;
    static final EntityType<net.minecraft.world.entity.animal.Pig> PIG = EntityType.PIG;
    static final EntityType<net.minecraft.world.entity.decoration.ArmorStand> ARMOR_STAND = EntityType.ARMOR_STAND;
    static final EntityType<net.minecraft.world.entity.monster.Zombie> ZOMBIE = EntityType.ZOMBIE;
    static final EntityType<net.minecraft.world.entity.Marker> MARKER = EntityType.MARKER;
    static final EntityType<? extends net.minecraft.world.entity.Entity> MINECART = EntityType.MINECART, COMMAND_MINECART = EntityType.COMMAND_BLOCK_MINECART;
    static final EntityType<net.minecraft.world.entity.boss.enderdragon.EnderDragon> DRAGON = EntityType.ENDER_DRAGON;
    //?}

    /** Effects 26.x renamed. */
    //? if >=26.1 {
    /*static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> SPEED = net.minecraft.world.effect.MobEffects.SPEED;
    static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> JUMP = net.minecraft.world.effect.MobEffects.JUMP_BOOST;
    static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> HEAL = net.minecraft.world.effect.MobEffects.INSTANT_HEALTH;
    *///?} else {
    static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> SPEED = net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED;
    static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> JUMP = net.minecraft.world.effect.MobEffects.JUMP;
    static final net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> HEAL = net.minecraft.world.effect.MobEffects.HEAL;
    //?}

    /** Three game rules by their command names, a boolean and two integers (26.x renamed them). */
    //? if >=26.1 {
    /*static final String[] RULES = {"keep_inventory", "random_tick_speed", "max_entity_cramming"};
    *///?} else {
    static final String[] RULES = {"keepInventory", "randomTickSpeed", "maxEntityCramming"};
    //?}

    /** An entity's scoreboard tags as a Groovy script reads them ({@code entity.tags}; 26.x: {@code entityTags()}). */
    //? if >=26.1 {
    /*static final String SCRIPT_TAGS = "entityTags()";
    *///?} else {
    static final String SCRIPT_TAGS = "tags";
    //?}

    /**
     * A rule action that marks each fire (the declarative emit is gone): a line to the outside stream
     * {@code out/gm-test}, counted by {@link #fires}. Raw JSON for a rule's {@code then}.
     */
    static final String EMIT = "{\"say\":[{\"to\":\"out/gm-test\",\"text\":\"fired\"}]}";

    /** How many times rules marked a fire ({@link #EMIT}) after {@code after}. */
    static int fires(ua.zentix.almighty.GmServer gm, long after) {
        int n = 0;
        for (com.google.gson.JsonObject e : gm.streams().stream("out/gm-test", after)) n++;
        return n;
    }

    // Rule events by the names the bridge gives them (rule.add, event.types). NeoForge: any event on its bus; Fabric:
    // Fabric API callbacks (FabricEvents), cancelled by returning their "stop" value.

    /** The cancellable event a player's block break fires, and the mod that declares it. */
    //? if fabric {
    /*static final String BREAK_EVENT = "PlayerBlockBreakEvents.BEFORE";
    static final String BREAK_EVENT_MOD = "fabric-events-interaction-v0";
    *///?} else if >=26.1 {
    /*static final String BREAK_EVENT = "BreakBlockEvent";
    static final String BREAK_EVENT_MOD = "neoforge";
    *///?} else {
    static final String BREAK_EVENT = "BlockEvent.BreakEvent";
    static final String BREAK_EVENT_MOD = "neoforge";
    //?}

    /** A dialog's custom button and a click in an open window, as a rule names them. */
    //? if fabric {
    /*static final String CUSTOM_CLICK_EVENT = "CustomClickCallback", CONTAINER_CLICK_EVENT = "ContainerClickCallback";
    *///?} else
    static final String CUSTOM_CLICK_EVENT = "CustomClickActionEvent", CONTAINER_CLICK_EVENT = "ContainerClickEvent";

    /** A left or shift click on a slot, as the player's client sends it. */
    static void clickSlot(ServerPlayer p, int slot, net.minecraft.world.inventory.ClickType type) {
        //? if >=26.1 {
        /*p.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(p.containerMenu.containerId,
                p.containerMenu.getStateId(), (short) slot, (byte) 0, type, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
        *///?} else {
        p.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(p.containerMenu.containerId,
                p.containerMenu.getStateId(), slot, 0, type, net.minecraft.world.item.ItemStack.EMPTY, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>()));
        //?}
    }

    /** An entity joining a level, as a rule names it. */
    //? if fabric {
    /*static final String JOIN_EVENT = "ServerEntityEvents.ENTITY_LOAD";
    *///?} else
    static final String JOIN_EVENT = "EntityJoinLevelEvent";

    /**
     * The event a guard rule cancels to keep a zombie unharmed by its arrival: NeoForge cancels its joining the level;
     * Fabric API has no cancellable entity-join callback, so the Fabric guard cancels damage to it ({@link #guarded}).
     */
    //? if fabric {
    /*static final String GUARD_EVENT = "ServerLivingEntityEvents.ALLOW_DAMAGE";
    *///?} else
    static final String GUARD_EVENT = JOIN_EVENT;

    /**
     * Wait until the rights of a player who was never online can be read: where a permission API is installed (Ledger
     * brings one on Fabric), their first call is refused until it has answered in the background (#693).
     */
    static void answered(java.util.UUID player) throws InterruptedException {
        for (int i = 0; i < 500 && !ua.zentix.almighty.policy.Nodes.known(player); i++) Thread.sleep(10);
        if (!ua.zentix.almighty.policy.Nodes.known(player)) throw new IllegalStateException("the permission API never answered for " + player);
    }

    /** A living thing took damage, with its {@code source}. */
    //? if fabric {
    /*static final String DAMAGE_EVENT = "ServerLivingEntityEvents.AFTER_DAMAGE";
    *///?} else
    static final String DAMAGE_EVENT = "LivingDamageEvent.Post";

    /** A player right-clicked with an item, with its {@code itemStack}. */
    //? if fabric {
    /*static final String USE_EVENT = "UseItemCallback.EVENT";
    *///?} else
    static final String USE_EVENT = "PlayerInteractEvent.RightClickItem";

    /** Spawn a zombie at a relative position under a guard rule on {@link #GUARD_EVENT}; fail unless the guard held. */
    static void guarded(GameTestHelper h, int x, int y, int z) {
        //? if fabric {
        /*Entity zombie = h.spawn(ZOMBIE, x, y, z);
        float health = ((net.minecraft.world.entity.LivingEntity) zombie).getHealth();
        hurt(zombie, zombie.damageSources().generic(), 5);
        if (((net.minecraft.world.entity.LivingEntity) zombie).getHealth() != health) throw new ua.zentix.almighty.gametest.v26.Failure("guard did not cancel the zombie's damage");
        zombie.discard();
        *///?} else {
        h.spawn(ZOMBIE, x, y, z);
        h.assertEntityNotPresent(ZOMBIE);
        //?}
    }

    /** A chat message event (short and fully qualified name, declaring mod). */
    //? if fabric {
    /*static final String CHAT_EVENT = "ServerMessageEvents.CHAT_MESSAGE";
    static final String CHAT_EVENT_FULL = "net.fabricmc.fabric.api.message.v1.ServerMessageEvents.CHAT_MESSAGE";
    static final String CHAT_EVENT_MOD = "fabric-message-api-v1";
    *///?} else {
    static final String CHAT_EVENT = "ServerChatEvent";
    static final String CHAT_EVENT_FULL = "net.neoforged.neoforge.event.ServerChatEvent";
    static final String CHAT_EVENT_MOD = "neoforge";
    //?}

    /** A cancellable server-wide event with no place in the world: chat (on Fabric the sender is the one who acts, not a place). */
    //? if fabric {
    /*static final String UNPLACED_EVENT = "ServerMessageEvents.ALLOW_CHAT_MESSAGE";
    *///?} else
    static final String UNPLACED_EVENT = "ServerChatEvent";

    /** A player's login. */
    //? if fabric {
    /*static final String LOGIN_EVENT = "ServerPlayerEvents.JOIN";
    *///?} else
    static final String LOGIN_EVENT = "PlayerEvent.PlayerLoggedInEvent";

    /** Fire the block-break event as a player breaking {@code state} at {@code pos} would; true if nobody cancelled it. */
    static boolean breaks(ServerLevel level, BlockPos pos, BlockState state, Player by) {
        //? if fabric {
        /*return net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, by, pos, state, level.getBlockEntity(pos));
        *///?} else if >=26.1 {
        /*var e = new net.neoforged.neoforge.event.level.block.BreakBlockEvent(level, pos, state, by);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(e);
        return !e.isCanceled();
        *///?} else {
        var e = new net.neoforged.neoforge.event.level.BlockEvent.BreakEvent(level, pos, state, by);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(e);
        return !e.isCanceled();
        //?}
    }

    /** Saddle a horse (or another saddleable mount). */
    static void saddle(net.minecraft.world.entity.LivingEntity mount) {
        //? if >=26.1 {
        /*mount.setItemSlot(net.minecraft.world.entity.EquipmentSlot.SADDLE, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SADDLE));
        *///?} else {
        ((net.minecraft.world.entity.animal.horse.AbstractHorse) mount).equipSaddle(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SADDLE), null);
        //?}
    }

    /** Damage an entity on the server. */
    static void hurt(Entity e, net.minecraft.world.damagesource.DamageSource source, float amount) {
        //? if >=26.1 {
        /*e.hurtServer((ServerLevel) e.level(), source, amount);
        *///?} else {
        e.hurt(source, amount);
        //?}
    }

    /** Ride a vehicle, forced (as {@code /ride}). */
    static boolean ride(Entity rider, Entity vehicle) {
        //? if >=26.1 {
        /*return rider.startRiding(vehicle, true, true);
        *///?} else {
        return rider.startRiding(vehicle, true);
        //?}
    }

    /** A block entity of a type at a relative position (a test failure if absent). */
    static <T extends BlockEntity> T blockEntity(GameTestHelper h, BlockPos pos, Class<T> type) {
        //? if >=26.1 {
        /*return h.getBlockEntity(pos, type);
        *///?} else {
        return type.cast(h.getBlockEntity(pos));
        //?}
    }

    /** Food exhaustion accumulated since it last cost food. */
    static float exhaustion(ServerPlayer p) {
        //? if >=26.1 {
        /*try {
            return ua.zentix.almighty.platform.Reflect.field(net.minecraft.world.food.FoodData.class, "exhaustionLevel").getFloat(p.getFoodData());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        *///?} else {
        return p.getFoodData().getExhaustionLevel();
        //?}
    }

    /** The chunk containing a block. */
    static ChunkPos chunk(BlockPos pos) {
        //? if >=26.1 {
        /*return ChunkPos.containing(pos);
        *///?} else {
        return new ChunkPos(pos);
        //?}
    }

    /** Whether a chunk is force-loaded ({@code /forceload} and mod forced chunks). */
    static boolean forced(ServerLevel level, ChunkPos pos) {
        //? if >=26.1 {
        /*return level.getChunkSource().getForceLoadedChunks().contains(pos.pack());
        *///?} else {
        return level.getForcedChunks().contains(pos.toLong());
        //?}
    }

    /** A horse tamed as riding it does in the end ({@code RunAroundLikeCrazyGoal}): it has an owner. */
    static void tame(Entity horse, ServerPlayer by) {
        //? if >=26.1 {
        /*((net.minecraft.world.entity.animal.equine.AbstractHorse) horse).tameWithName(by);
        *///?} else {
        ((net.minecraft.world.entity.animal.horse.AbstractHorse) horse).tameWithName(by);
        //?}
    }

    /** A player's click on an entity, as their client's packet runs it (26.x: with the point clicked). */
    static void click(ServerPlayer player, Entity entity) {
        //? if >=26.1 {
        /*player.interactOn(entity, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.phys.Vec3.ZERO);
        *///?} else {
        player.interactOn(entity, net.minecraft.world.InteractionHand.MAIN_HAND);
        //?}
    }

    /** Make a profile an operator at a level. */
    static void op(MinecraftServer server, GameProfile profile, int level) {
        //? if >=26.1 {
        /*server.getPlayerList().getOps().add(new net.minecraft.server.players.ServerOpListEntry(new net.minecraft.server.players.NameAndId(profile),
                net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.byId(level)), false));
        *///?} else {
        server.getPlayerList().getOps().add(new net.minecraft.server.players.ServerOpListEntry(profile, level, false));
        //?}
    }

    static void deop(MinecraftServer server, GameProfile profile) {
        //? if >=26.1 {
        /*server.getPlayerList().getOps().remove(new net.minecraft.server.players.NameAndId(profile));
        *///?} else {
        server.getPlayerList().getOps().remove(profile);
        //?}
    }

    static void whitelist(MinecraftServer server, GameProfile profile, boolean add) {
        //? if >=26.1 {
        /*var user = new net.minecraft.server.players.NameAndId(profile);
        if (add) server.getPlayerList().getWhiteList().add(new net.minecraft.server.players.UserWhiteListEntry(user));
        else server.getPlayerList().getWhiteList().remove(user);
        *///?} else {
        if (add) server.getPlayerList().getWhiteList().add(new net.minecraft.server.players.UserWhiteListEntry(profile));
        else server.getPlayerList().getWhiteList().remove(profile);
        //?}
    }

    /** The whitelist enforced (as {@code enforce-whitelist}) or off. */
    static void enforceWhitelist(MinecraftServer server, boolean on) {
        server.setEnforceWhitelist(on);
        //? if >=26.1 {
        /*server.setUsingWhitelist(on);
        *///?} else {
        server.getPlayerList().setUsingWhiteList(on);
        //?}
    }

    /** The game's worker threads: chunk generation, and the queue of the players' chunk tickets. */
    static java.util.concurrent.Executor workers() {
        //? if >=26.1 {
        /*return net.minecraft.util.Util.backgroundExecutor();
        *///?} else {
        return net.minecraft.Util.backgroundExecutor();
        //?}
    }

    /** What {@code /whitelist reload} does once the list is read. */
    static void kickUnlisted(MinecraftServer server) {
        //? if >=26.1 {
        /*server.kickUnlistedPlayers();
        *///?} else {
        server.kickUnlistedPlayers(server.createCommandSourceStack());
        //?}
    }

    /** Vanilla's answer to a newcomer's login: null when they may join, else the refusal. */
    static net.minecraft.network.chat.Component loginRefusal(MinecraftServer server, GameProfile profile) {
        java.net.SocketAddress address = new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 1);
        //? if >=26.1 {
        /*return server.getPlayerList().canPlayerLogin(address, new net.minecraft.server.players.NameAndId(profile));
        *///?} else {
        return server.getPlayerList().canPlayerLogin(address, profile);
        //?}
    }

    /** What the server list shows now (vanilla builds it every 5 s). */
    static net.minecraft.network.protocol.status.ServerStatus.Players listed(MinecraftServer server) throws ReflectiveOperationException {
        java.lang.reflect.Method build = MinecraftServer.class.getDeclaredMethod("buildPlayerStatus");
        build.setAccessible(true);
        return (net.minecraft.network.protocol.status.ServerStatus.Players) build.invoke(server);
    }

    /**
     * The rules 1.21.1's GameTest server starts with, on every version (26.x starts with the ordinary ones): no mob comes
     * by itself, no weather, no random ticks, no fire spreading. Nothing happens but what a test does.
     */
    static void quietWorld(MinecraftServer server) {
        //? if >=26.1 {
        /*var rules = server.overworld().getGameRules();
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_WEATHER, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.RANDOM_TICK_SPEED, 0, server);
        *///?} else {
        var rules = server.getGameRules();
        rules.getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(false, server);
        rules.getRule(net.minecraft.world.level.GameRules.RULE_WEATHER_CYCLE).set(false, server);
        rules.getRule(net.minecraft.world.level.GameRules.RULE_RANDOMTICKING).set(0, server);
        //?}
        // Rain a test left would never end by itself now.
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "weather clear");
        fireTick(server.overworld(), false);
    }

    /** Fire ticking (GameTest turns it off): 1.21.1 {@code doFireTick}; 26.x the spread radius, -1 meaning everywhere. */
    static void fireTick(ServerLevel level, boolean on) {
        //? if >=26.1 {
        /*level.getGameRules().set(net.minecraft.world.level.gamerules.GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, on ? -1 : 0, level.getServer());
        *///?} else {
        level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_DOFIRETICK).set(on, level.getServer());
        //?}
    }

    /** A text's runs in order, each with the style it is shown in (26.4 has no {@code toFlatList}). */
    static java.util.List<net.minecraft.network.chat.Component> runs(net.minecraft.network.chat.Component text) {
        java.util.List<net.minecraft.network.chat.Component> out = new java.util.ArrayList<>();
        //? if >=26.4 {
        /*text.visitWithoutResult((style, run) -> {
            if (!run.isEmpty()) out.add(net.minecraft.network.chat.Component.literal(run).setStyle(style));
            return java.util.Optional.empty();
        }, net.minecraft.network.chat.Style.EMPTY);
        *///?} else {
        out.addAll(text.toFlatList());
        //?}
        return out;
    }

    // Another mod at a player's login (GmBotLoginGameTests).

    /** Work a mod attaches to the loader's pre-login step for the player {@code id}; {@code refuse} disconnects them. */
    interface PreLogin {
        java.util.concurrent.CompletableFuture<?> on(java.util.UUID id, java.util.function.Consumer<net.minecraft.network.chat.Component> refuse);
    }

    /** By player name: pre-login work, and a reason to disconnect them as they join. Names of one test only. */
    static final java.util.Map<String, PreLogin> PRE_LOGIN = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.util.Map<String, String> JOIN_REFUSAL = new java.util.concurrent.ConcurrentHashMap<>();
    /** Pre-login work that is a question to the client: it ends with the answer (NeoForge tasks). */
    static final PreLogin ASKS_CLIENT = (id, refuse) -> new java.util.concurrent.CompletableFuture<>();
    private static boolean listening;

    /** Register the listeners behind {@link #PRE_LOGIN} and {@link #JOIN_REFUSAL}, once (Fabric's stay for good). */
    static void listenToLogins() {
        if (listening) return;
        listening = true;
        //? if fabric {
        /*net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents.QUERY_START.register((login, server, sender, sync) -> {
            // The profile as a permission mod reads it: from the listener's own field (its name differs by version).
            GameProfile profile = null;
            for (java.lang.reflect.Field f : login.getClass().getDeclaredFields()) {
                if (f.getType() != GameProfile.class) continue;
                f.setAccessible(true);
                try {
                    profile = (GameProfile) f.get(login);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
            PreLogin work = PRE_LOGIN.get(profile.name());
            if (work != null) sync.waitFor(work.on(profile.id(), login::disconnect));
        });
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((game, sender, server) -> {
            String reason = JOIN_REFUSAL.get(game.player.getScoreboardName());
            if (reason != null) game.disconnect(net.minecraft.network.chat.Component.literal(reason));
        });
        *///?} else {
        net.neoforged.fml.ModList.get().getModContainerById(ua.zentix.almighty.Almighty.ID).orElseThrow().getEventBus()
                .addListener(net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent.class, e -> {
            GameProfile profile = ((net.minecraft.server.network.ServerConfigurationPacketListenerImpl) e.getListener()).getOwner();
            PreLogin work = PRE_LOGIN.get(ua.zentix.almighty.platform.Mc.name(profile));
            if (work == null) return;
            var type = new net.minecraft.server.network.ConfigurationTask.Type(net.minecraft.resources.ResourceLocation.parse("almighty_test:login"));
            e.register(new net.minecraft.server.network.ConfigurationTask() {
                @Override
                public void start(java.util.function.Consumer<net.minecraft.network.protocol.Packet<?>> send) {
                    if (work == ASKS_CLIENT) send.accept(new net.minecraft.network.protocol.common.ClientboundPingPacket(760));
                    var pending = work.on(ua.zentix.almighty.platform.Mc.id(profile), e.getListener()::disconnect);
                    // A task has no way to fail but to throw as it starts.
                    if (pending.isCompletedExceptionally()) pending.join();
                    pending.whenComplete((ok, x) -> e.getListener().finishCurrentTask(type));
                }

                @Override
                public Type type() {
                    return type;
                }
            });
        });
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent.class, e -> {
            String reason = JOIN_REFUSAL.get(e.getEntity().getScoreboardName());
            if (reason != null && (Player) e.getEntity() instanceof ServerPlayer p) p.connection.disconnect(net.minecraft.network.chat.Component.literal(reason));
        });
        //?}
    }

    /** A login mod of the tests' own: whom it still waits for, and by whose name the server vouched for a bot. */
    static final java.util.Set<java.util.UUID> LOGIN_PENDING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final java.util.Map<String, java.util.UUID> LOGIN_VOUCHED = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean loginMod;

    /** At work from the first test that needs it: tests run side by side on 26.x, and it lets everyone else in. */
    static void loginMod() {
        if (loginMod) return;
        loginMod = true;
        ua.zentix.almighty.policy.Logins.use(new ua.zentix.almighty.policy.Logins.Mod() {
            @Override
            public void vouch(net.minecraft.network.Connection connection, GameProfile profile) {
                LOGIN_VOUCHED.put(ua.zentix.almighty.platform.Mc.name(profile), ua.zentix.almighty.platform.Mc.id(profile));
            }

            @Override
            public boolean pending(ServerPlayer player) {
                return LOGIN_PENDING.contains(player.getUUID());
            }
        });
    }

    /** The dimension searches look in: with biomes and structures as in any world, unlike the flat ones. */
    //? if >=26.3 {
    /*static final String SEARCHED = "almighty_test:searches";
    *///?} else
    static final String SEARCHED = "minecraft:the_nether";

    /**
     * From 26.3 vanilla looks for no structure in a world made without them, as the test world is: from here on it counts as
     * one with them. Only {@link #SEARCHED} gets any (the test data's {@code flat_all_dimensions} preset).
     */
    static void structures(net.minecraft.server.MinecraftServer server) {
        //? if >=26.3 {
        /*try {
            ua.zentix.almighty.platform.Reflect.field(net.minecraft.world.level.levelgen.WorldOptions.class, "generateStructures")
                    .set(server.getWorldGenSettings().options(), true);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        *///?}
    }

    static java.util.Set<String> teams(net.minecraft.server.MinecraftServer server) {
        return new java.util.TreeSet<>(server.getScoreboard().getTeamNames());
    }

    static java.util.Set<String> objectives(net.minecraft.server.MinecraftServer server) {
        return new java.util.TreeSet<>(server.getScoreboard().getObjectiveNames());
    }

    /** Custom boss bars, by id. */
    static java.util.Set<String> bossbars(net.minecraft.server.MinecraftServer server) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (var id : server.getCustomBossEvents().getIds()) out.add(id.toString());
        return out;
    }
}
