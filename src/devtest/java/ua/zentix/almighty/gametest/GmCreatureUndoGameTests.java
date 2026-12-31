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
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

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

    private static JsonObject undo(GmServer gm, Caller by, long id) throws Exception {
        return gm.dispatch().invoke(by, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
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
    @GameTest(template = "floor", batch = "gm_creature_undo_all", timeoutTicks = 100)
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
        JsonObject r = undo(gm, GM, change);
        String all = r + " " + cow.position() + Mc.tags(cow) + cow.getActiveEffects() + cow.getCustomName();
        check(cow.getX() == x, "back where it stood: " + all);
        check(Mc.tags(cow).contains("cu_had") && !Mc.tags(cow).contains("cu_new"), "its tags: " + all);
        check(cow.hasEffect(MobEffects.GLOWING) && cow.getEffect(MobEffects.GLOWING).getDuration() == 100 && !cow.hasEffect(Gt.SPEED), "its effects: " + all);
        check(cow.getAttributeBaseValue(Attributes.MAX_HEALTH) != 40 && cow.getAttribute(Attributes.MOVEMENT_SPEED).getModifiers().isEmpty()
                && cow.getAttributeBaseValue(Attributes.MOVEMENT_SPEED) == fast, "its attributes: " + all);
        check(!cow.hasCustomName() && !cow.isCustomNameVisible() && cow.getHealth() == health, "its name and health: " + cow.getHealth() + all);
        check(part(r, "restored", "creature_parts") == 8 && part(r, "kept", "creature_parts") == 0, "said so: " + r);
        undo(gm, Caller.INTERNAL, gm.journal().describe(change).get("undone_by").getAsLong());
        check(cow.blockPosition().equals(to) && Mc.tags(cow).contains("cu_new") && cow.hasCustomName() && cow.getAttributeBaseValue(Attributes.MAX_HEALTH) == 40
                && cow.getAttribute(Attributes.MOVEMENT_SPEED).hasModifier(ResourceLocation.parse("almighty:quick")) && cow.getHealth() == health - 3, "and again: " + cow.position() + Mc.tags(cow));
        cow.discard();
        h.succeed();
    }

    /** One tamed, led, or named since stays whole as it is; one that is gone is not brought back; a value changed since stays. */
    @GameTest(template = "floor", batch = "gm_creature_undo_since", timeoutTicks = 100)
    public static void neverOneThatDiedOrIsSomebodys(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "cusince", UUID.randomUUID());
        try {
            TamableAnimal tamed = still(h, "wolf", new BlockPos(2, 2, 2), "cu_since");
            Mob led = still(h, "cow", new BlockPos(4, 2, 2), "cu_since"), named = still(h, "pig", new BlockPos(6, 2, 2), "cu_since"),
                    gone = still(h, "sheep", new BlockPos(8, 2, 2), "cu_since"), other = still(h, "chicken", new BlockPos(2, 2, 6), "cu_since");
            long change = command(gm, "tag @e[tag=cu_since] add cu_mark", "effect give @e[tag=cu_since] minecraft:speed 60");
            tamed.tame(p);
            led.setLeashedTo(p, true);
            named.setCustomName(Component.literal("Napoleon"));
            UUID dead = gone.getUUID();
            gone.discard();
            other.removeAllEffects();
            other.addEffect(new MobEffectInstance(Gt.SPEED, 1200, 2));
            JsonObject r = undo(gm, GM, change);
            for (Entity e : List.of(tamed, led, named)) check(Mc.tags(e).contains("cu_mark") && ((LivingEntity) e).hasEffect(Gt.SPEED), e.getName().getString() + " is somebody's: " + r);
            check(!Mc.tags(other).contains("cu_mark") && other.getEffect(Gt.SPEED).getAmplifier() == 2, "its tag went, the effect given since stays: " + r);
            check(h.getLevel().getEntity(dead) == null, "the dead stay dead");
            check(part(r, "kept", "creatures") == 3 && part(r, "missed", "creatures") == 1 && part(r, "kept", "creature_parts") == 1 && part(r, "restored", "creature_parts") == 1, "each said: " + r);
            for (Entity e : List.of(tamed, led, named, other)) e.discard();
        } finally {
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** One command on many creatures, and its undo: what reading each costs the tick. */
    @GameTest(template = "floor", batch = "gm_creature_undo_cost", timeoutTicks = 200)
    public static void manyCreaturesCost(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<Entity> herd = new ArrayList<>();
        for (int i = 0; i < 1000; i++) herd.add(still(h, "cow", new BlockPos(1 + i % 8, 2, 1 + i / 8 % 8), "cu_many"));
        try {
            long start = System.nanoTime();
            long change = command(gm, "effect give @e[tag=cu_many] minecraft:speed 60");
            long ran = System.nanoTime();
            JsonObject r = undo(gm, GM, change);
            LogUtils.getLogger().info("Almighty: an effect on 1000 creatures {} ms, its undo {} ms", (ran - start) / 1_000_000, (System.nanoTime() - ran) / 1_000_000);
            check(part(r, "restored", "creature_parts") == 1000, "each of them: " + r);
        } finally {
            herd.forEach(Entity::discard);
        }
        h.succeed();
    }
}
