package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Fingerprints;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * #575: an undo keeps a summoned entity people changed since, whatever they did to it, and still removes one that only
 * lived. Both sides go through vanilla's own click ({@code Player.interactOn}), never a list of mob types.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSummonGameTests {
    private GmSummonGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** One change that summons each named entity at {@code at}; by name, found by a tag of its own. */
    private static Map<String, Entity> summon(GameTestHelper h, GmServer gm, BlockPos at, Map<String, String> what, long[] change) throws Exception {
        String[] lines = what.entrySet().stream().map(e -> {
            String[] typeNbt = e.getValue().split(" ", 2);
            return String.format(Locale.ROOT, "summon minecraft:%s %d %d %d {Tags:[\"s575_%s\"],PersistenceRequired:1b%s}", typeNbt[0], at.getX(), at.getY(), at.getZ(),
                    e.getKey(), typeNbt.length > 1 ? "," + typeNbt[1] : "");
        }).toArray(String[]::new);
        check(GmDecideGameTests.allOk(gm.dispatch().invoke(GM, "command", GmDecideGameTests.commands(null, lines)).join()), "summoned");
        Map<String, Entity> out = new LinkedHashMap<>();
        for (String k : what.keySet()) {
            var found = h.getLevel().getEntities((Entity) null, new AABB(at).inflate(3), e -> Mc.tags(e).contains("s575_" + k));
            check(found.size() == 1, k + ": " + found);
            out.put(k, found.get(0));
        }
        change[0] = Journal.changeOf(out.values().iterator().next());
        check(change[0] > 0, "the change's tag is on them");
        return out;
    }

    private static void console(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static void hold(GameTestHelper h, ServerPlayer p, String item) {
        console(h, "item replace entity " + Mc.name(p.getGameProfile()) + " weapon.mainhand with minecraft:" + item + " 5");
    }

    private static Map<String, String> kinds(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }

    /** Named, dyed, sheared, fed, saddled, leashed, tamed: kept (a player's part, {@code /gm restore}: {@code GmRestoreGameTests}). */
    @GameTest(template = "floor", batch = "gm_summon_changed", timeoutTicks = 100)
    public static void whatPeopleChangedStays(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ServerPlayer bob = player(h, "s575-bob", UUID.randomUUID());
        Mc.teleport(bob, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        Map<String, Entity> all = Map.of();
        try {
            long[] change = {0};
            all = summon(h, gm, at, kinds("named", "cow", "dyed", "sheep", "sheared", "sheep", "fed", "cow", "saddled", "pig", "leashed", "goat",
                    "ridden", "horse", "untouched", "cow"), change);
            hold(h, bob, "name_tag");
            bob.getMainHandItem().set(DataComponents.CUSTOM_NAME, Component.literal("Bessie"));
            Gt.click(bob, all.get("named"));
            hold(h, bob, "red_dye");
            Gt.click(bob, all.get("dyed"));
            console(h, "item replace entity s575-bob weapon.mainhand with minecraft:shears");
            Gt.click(bob, all.get("sheared"));
            hold(h, bob, "wheat");
            Gt.click(bob, all.get("fed"));
            console(h, "item replace entity s575-bob weapon.mainhand with minecraft:saddle");
            Gt.click(bob, all.get("saddled"));
            hold(h, bob, "lead");
            Gt.click(bob, all.get("leashed"));
            // Tamed by riding, ticks after the click: its new owner says so.
            Gt.tame(all.get("ridden"), bob);
            for (String k : all.keySet()) {
                if (k.equals("untouched")) continue;
                check(Fingerprints.changed(all.get(k), -1) && (k.equals("ridden") || Mc.tags(all.get(k)).contains(Fingerprints.TOUCHED)), k + " is marked");
            }
            JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", change[0])).join().getAsJsonObject();
            JsonObject en = r.getAsJsonObject("entities");
            check(en.get("removed").getAsInt() == 1 && en.get("kept").getAsInt() == 7, "seven kept, the untouched one removed: " + r);
            for (var e : all.entrySet()) check(e.getValue().isRemoved() == e.getKey().equals("untouched"), e.getKey() + " removed: " + e.getValue().isRemoved());
        } finally {
            all.values().forEach(Entity::discard);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * The other side: what a mob does by living, and a click that changes nothing on it (a cow milked, a horse mounted), do
     * not keep it: hurt, burning (its helmet worn), older, its wool back, after someone, moved, and two seconds of its AI.
     */
    @GameTest(template = "floor", batch = "gm_summon_lived", timeoutTicks = 200)
    public static void whatOnlyLivedGoes(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ServerPlayer bob = player(h, "s575-ben", UUID.randomUUID());
        Mc.teleport(bob, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        long[] change = {0};
        Map<String, Entity> all = new LinkedHashMap<>();
        Runnable clean = () -> {
            all.values().forEach(Entity::discard);
            h.getLevel().getServer().getPlayerList().remove(bob);
        };
        try {
            live(h, gm, at, bob, all, change);
        } catch (Exception | Error e) {
            clean.run();
            throw e;
        }
        h.runAfterDelay(40, () -> {
            try {
                for (var e : all.entrySet()) check(!Mc.tags(e.getValue()).contains(Fingerprints.TOUCHED), e.getKey() + " is not marked");
                long gone = all.values().stream().filter(Entity::isRemoved).count();
                JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", change[0])).join().getAsJsonObject();
                JsonObject en = r.getAsJsonObject("entities");
                var left = all.entrySet().stream().filter(e -> !e.getValue().isRemoved()).map(e -> e.getKey() + " " + e.getValue()).toList();
                check(!en.has("kept") && en.get("removed").getAsInt() == all.size() - gone, "all that only lived are removed: " + r + ", left " + left);
                check(gone == 0, "none was lost before the undo: " + gone);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException("call failed: " + e.getMessage());
            } finally {
                clean.run();
            }
            h.succeed();
        });
    }

    /** Summon the mobs of {@link #whatOnlyLivedGoes} and let each live its way. */
    private static void live(GameTestHelper h, GmServer gm, BlockPos at, ServerPlayer bob, Map<String, Entity> all, long[] change) throws Exception {
        all.putAll(summon(h, gm, at, kinds("hurt", "cow", "burned", "zombie", "older", "cow Age:-6000", "wool", "sheep Sheared:1b",
                "after", "zombie", "moved", "pig", "milked", "cow", "mounted", "horse Tame:1b", "villager", "villager"), change));
        long[] helmet = {0};
        console(h, "item replace entity @e[tag=s575_burned] armor.head with minecraft:leather_helmet");
        helmet[0] = Fingerprints.held(all.get("burned"));
        ((LivingEntity) all.get("burned")).getItemBySlot(EquipmentSlot.HEAD).setDamageValue(7);
        check(Fingerprints.held(all.get("burned")) == helmet[0], "a helmet's wear is not someone's change");
        console(h, "item replace entity @e[tag=s575_burned] armor.head with minecraft:air");
        console(h, "data merge entity @e[tag=s575_hurt,limit=1] {Health:3.0f}");
        console(h, "data merge entity @e[tag=s575_burned,limit=1] {Fire:60s}");
        console(h, "data merge entity @e[tag=s575_older,limit=1] {Age:0}");
        console(h, "data merge entity @e[tag=s575_wool,limit=1] {Sheared:0b}");
        console(h, "execute as @e[tag=s575_moved] at @s run tp @s ~ ~ ~ 90 0");
        ((Mob) all.get("after")).setTarget(bob);
        console(h, "item replace entity s575-ben weapon.mainhand with minecraft:bucket");
        Gt.click(bob, all.get("milked"));
        check(bob.getInventory().contains(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.MILK_BUCKET)), "the cow gave milk");
        console(h, "item replace entity s575-ben weapon.mainhand with minecraft:air");
        Gt.click(bob, all.get("mounted"));
        check(bob.getVehicle() == all.get("mounted"), "Ben sits on the horse");
        bob.stopRiding();
    }
}
