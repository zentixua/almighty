package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.TamableAnimal;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Areas;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/** What an undo gives back of a creature a command changed ({@code audit/CreatureState}): by the fields of a player, and never one that died or is somebody's since. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmCreatureUndoGameTests {
    private GmCreatureUndoGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static long command(GmServer gm, String... commands) throws Exception {
        JsonArray a = new JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        JsonArray r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray();
        for (JsonElement e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return gm.journal().list(1, e -> e.get("agent").getAsString().equals("gm") && e.get("method").getAsString().equals("command"))
                .get(0).getAsJsonObject().get("id").getAsLong();
    }

    private static CompletableFuture<JsonElement> undo(GmServer gm, Caller by, long id) {
        try {
            return gm.dispatch().invoke(by, "undo", params("{\"change\":%d,\"wait\":50}", id));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static JsonObject undone(AtomicReference<CompletableFuture<JsonElement>> f) {
        return f.get().join().getAsJsonObject();
    }

    /** By name: 26.4 keeps the types elsewhere. */
    @SuppressWarnings("unchecked")
    private static <T extends Mob> T still(GameTestHelper h, String type, BlockPos at, String tag) {
        T e = h.spawn((EntityType<T>) Mc.holder(BuiltInRegistries.ENTITY_TYPE, ResourceLocation.withDefaultNamespace(type)).value(), at);
        e.setNoAi(true);
        e.addTag(tag);
        return e;
    }

    private static String xyz(BlockPos b) {
        return String.format(Locale.ROOT, "%d %d %d", b.getX(), b.getY(), b.getZ());
    }

    private static long part(JsonObject undone, String list, String what) {
        JsonObject of = undone.getAsJsonObject("report").getAsJsonObject(list);
        return of.has(what) ? of.get(what).getAsLong() : 0;
    }

    /** One change that moves a creature, tags, names, hurts and strengthens it is undone as one, and undoing the undo does it again. */
    @GameTest(template = "floor", batch = "gm_creature_undo_all", timeoutTicks = 60_000)
    public static void aCreatureIsAsItWas(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Mob cow = still(h, "cow", new BlockPos(2, 2, 2), "cu_all");
        cow.addTag("cu_had");
        cow.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0));
        double x = cow.getX();
        float health = cow.getHealth();
        String who = "@e[tag=cu_all]", id = cow.getUUID().toString(), most = Attributes.MAX_HEALTH.getRegisteredName(), speed = Attributes.MOVEMENT_SPEED.getRegisteredName();
        double fast = cow.getAttributeBaseValue(Attributes.MOVEMENT_SPEED);
        BlockPos to = h.absolutePos(new BlockPos(9, 2, 9));
        long change = command(gm, "tp " + who + " " + xyz(to), "execute as " + who + " run tag @s add cu_new", "tag " + who + " remove cu_had", "effect clear " + who + " minecraft:glowing",
                "effect give " + who + " minecraft:speed 60", "attribute " + id + " " + most + " base set 40", "attribute " + id + " " + speed + " modifier add almighty:quick 0.5 add_value",
                "data merge entity " + id + " {CustomName:'\"Bess\"',CustomNameVisible:1b}", "damage " + id + " 3 minecraft:out_of_world");
        check(cow.blockPosition().equals(to) && cow.getAttributeBaseValue(Attributes.MAX_HEALTH) == 40 && cow.hasCustomName() && cow.getHealth() == health - 3 && cow.hasEffect(Gt.SPEED), "all of it was done");
        AtomicReference<CompletableFuture<JsonElement>> back = new AtomicReference<>(undo(gm, GM, change)), again = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(back.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject r = undone(back);
                    String all = r + " " + cow.position() + Mc.tags(cow) + cow.getActiveEffects() + cow.getCustomName();
                    check(cow.getX() == x, "back where it stood: " + all);
                    check(Mc.tags(cow).contains("cu_had") && !Mc.tags(cow).contains("cu_new"), "its tags: " + all);
                    check(cow.hasEffect(MobEffects.GLOWING) && !cow.hasEffect(Gt.SPEED), "its effects: " + all);
                    check(cow.getAttributeBaseValue(Attributes.MAX_HEALTH) != 40 && cow.getAttribute(Attributes.MOVEMENT_SPEED).getModifiers().isEmpty()
                            && cow.getAttributeBaseValue(Attributes.MOVEMENT_SPEED) == fast, "its attributes: " + all);
                    check(!cow.hasCustomName() && !cow.isCustomNameVisible() && cow.getHealth() == health, "its name and health: " + cow.getHealth() + all);
                    check(part(r, "restored", "creature_parts") == 9 && part(r, "kept", "creature_parts") == 0, "said so: " + r);
                })
                .thenWaitUntil(() -> check(gm.journal().describe(change).has("undone_by"), "marked undone"))
                .thenExecute(() -> again.set(undo(gm, Caller.INTERNAL, gm.journal().describe(change).get("undone_by").getAsLong())))
                .thenWaitUntil(() -> GmGameTests.inRealTime(again.get().isDone(), "done again"))
                .thenExecute(() -> {
                    String now = cow.position() + "" + Mc.tags(cow) + undone(again);
                    boolean as = cow.blockPosition().equals(to) && Mc.tags(cow).contains("cu_new") && cow.hasCustomName() && cow.getAttributeBaseValue(Attributes.MAX_HEALTH) == 40
                            && cow.getAttribute(Attributes.MOVEMENT_SPEED).hasModifier(ResourceLocation.parse("almighty:quick")) && cow.getHealth() == health - 3;
                    cow.discard();
                    check(as, "and again: " + now);
                })
                .thenSucceed();
    }

    /**
     * A later hand wins: one tamed, led, mounted or named since stays whole as it is, one led away stays where it is now; one that is gone is not
     * brought back; a value changed since stays.
     */
    @GameTest(template = "field", batch = "gm_creature_undo_since", timeoutTicks = 60_000)
    public static void neverOneThatDiedOrIsSomebodys(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "cusince", UUID.randomUUID()), rider = player(h, "curides", UUID.randomUUID());
        TamableAnimal tamed = still(h, "wolf", new BlockPos(2, 2, 2), "cu_since");
        Mob led = still(h, "cow", new BlockPos(4, 2, 2), "cu_since"), named = still(h, "pig", new BlockPos(6, 2, 2), "cu_since"), ridden = still(h, "horse", new BlockPos(10, 2, 2), "cu_since"),
                gone = still(h, "sheep", new BlockPos(8, 2, 2), "cu_since"), other = still(h, "chicken", new BlockPos(2, 2, 6), "cu_since"), away = still(h, "goat", new BlockPos(4, 2, 6), "cu_since");
        List<Entity> theirs = List.of(tamed, led, named, ridden);
        BlockPos to = h.absolutePos(new BlockPos(6, 2, 6)), far = h.absolutePos(new BlockPos(50, 2, 6));
        long change = command(gm, "tag @e[tag=cu_since] add cu_mark", "effect give @e[tag=cu_since] minecraft:speed 60", "tp " + away.getUUID() + " " + xyz(to));
        tamed.tame(p);
        led.setLeashedTo(p, true);
        named.setCustomName(Component.literal("Napoleon"));
        Gt.ride(rider, ridden);
        Mc.snapTo(away, net.minecraft.world.phys.Vec3.atBottomCenterOf(far), 0, 0);
        UUID dead = gone.getUUID();
        gone.discard();
        other.removeAllEffects();
        other.addEffect(new MobEffectInstance(Gt.SPEED, 1_000_000, 2));
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(undo(gm, GM, change));
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject r = undone(f);
                    List<String> lost = theirs.stream().filter(e -> !Mc.tags(e).contains("cu_mark") || !((LivingEntity) e).hasEffect(Gt.SPEED)).map(e -> e.getName().getString()).toList();
                    boolean others = !Mc.tags(other).contains("cu_mark") && other.getEffect(Gt.SPEED).getAmplifier() == 2, stays = away.blockPosition().equals(far) && !Mc.tags(away).contains("cu_mark");
                    boolean stillDead = h.getLevel().getEntity(dead) == null;
                    rider.stopRiding();
                    for (Entity e : List.of(tamed, led, named, ridden, other, away)) e.discard();
                    for (ServerPlayer who : List.of(p, rider)) h.getLevel().getServer().getPlayerList().remove(who);
                    check(lost.isEmpty(), "somebody's, and changed all the same: " + lost + r);
                    check(others, "its tag went, the effect given since stays: " + r);
                    check(stays, "led away, it stays there; its tag went: " + away.position() + r);
                    check(stillDead, "the dead stay dead");
                    check(part(r, "kept", "creatures") == 4 && part(r, "missed", "creatures") == 1 && part(r, "kept", "creature_parts") == 2 && part(r, "restored", "creature_parts") == 3, "each said: " + r);
                })
                .thenSucceed();
    }

    /** Where it was is not loaded by then: the undo loads it, and the creature goes there with the rest of its state. */
    @GameTest(template = "floor", batch = "gm_creature_undo_far", timeoutTicks = 120_000)
    public static void oneGoesBackToAPlaceThatIsNotLoaded(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos home = h.absolutePos(new BlockPos(2, 2, 2)), far = home.offset(2000, 20, 0);
        Areas.Lease lease = gm.areas().acquire(h.getLevel(), "test", far.getX(), far.getZ(), far.getX(), far.getZ(), 0);
        Mob[] body = new Mob[1];
        long[] made = new long[1];
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(lease.isReady() && lease.hasEntities(), "its old place is loaded"))
                .thenIdle(5)
                .thenExecute(() -> {
                    body[0] = still(h, "cow", new BlockPos(2, 2, 2).offset(2000, 20, 0), "cu_far");
                    body[0].setNoGravity(true);
                    try {
                        made[0] = command(gm, "tp @e[tag=cu_far] " + xyz(home), "tag @e[tag=cu_far] add cu_mark");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    lease.release();
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(h.getLevel().getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null, "its old place is not loaded"))
                .thenExecute(() -> f.set(undo(gm, GM, made[0])))
                .thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject r = undone(f);
                    Mob now = body[0];
                    boolean there = now.blockPosition().equals(far) && !Mc.tags(now).contains("cu_mark");
                    now.discard();
                    check(there && part(r, "restored", "creature_parts") == 2 && part(r, "missed", "creatures") == 0, "back there: " + now.position() + r);
                })
                .thenSucceed();
    }

    /** One command on a herd, and its undo: what recording costs the tick is logged; the undo goes on over ticks within the jobs' budget. */
    @GameTest(template = "field", batch = "gm_creature_undo_cost", timeoutTicks = 120_000)
    public static void aHerdIsUndoneOverTicks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        int many = 5000;
        List<Entity> herd = new ArrayList<>();
        for (int i = 0; i < many; i++) {
            Mob cow = still(h, "cow", new BlockPos(1 + i % 60, 2, 1 + i / 60 % 60), i < 1000 ? "cu_many" : "cu_more");
            cow.addTag("cu_all_many");
            herd.add(cow);
        }
        BlockPos to = h.absolutePos(new BlockPos(30, 2, 30));
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>();
        for (String c : List.of("effect give @e[tag=cu_many] minecraft:speed 60", "tag @e[tag=cu_many] add cu_mark", "tp @e[tag=cu_many] " + xyz(to), "effect give @e[tag=cu_all_many] minecraft:strength 60")) {
            long start = System.nanoTime();
            command(gm, c);
            LogUtils.getLogger().info("COST whole call {} us: {}", (System.nanoTime() - start) / 1000, c);
        }
        long change = command(gm, "effect give @e[tag=cu_all_many] minecraft:haste 60");
        long[] at = {System.nanoTime(), h.getLevel().getServer().getTickCount()};
        f.set(undo(gm, GM, change));
        LogUtils.getLogger().info("COST undo asked {} us", (System.nanoTime() - at[0]) / 1000);
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject r = undone(f);
                    LogUtils.getLogger().info("COST undo of {} took {} ms over {} ticks", many, (System.nanoTime() - at[0]) / 1_000_000, h.getLevel().getServer().getTickCount() - at[1]);
                    herd.forEach(Entity::discard);
                    check(part(r, "restored", "creature_parts") == many, "each of them: " + r);
                })
                .thenSucceed();
    }
}
