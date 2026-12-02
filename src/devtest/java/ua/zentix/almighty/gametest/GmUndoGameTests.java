package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.PlayerSnapshot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Undo made true (feedback F6): a change records what its call did to players (slots, effects, experience, game
 * mode, place) and the entities it summoned (tagged {@code almighty.c<change>}); undo puts players back where nothing
 * changed since and discards the summoned entities that are loaded.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmUndoGameTests {
    private GmUndoGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    /** A GM command, run at once (the server thread calls it); its change id. */
    private static long command(GmServer gm, String... commands) throws Exception {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        com.google.gson.JsonArray r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray();
        for (var e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return newest(gm);
    }

    private static JsonObject undo(GmServer gm, long id) throws Exception {
        return gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
    }

    private static int count(ServerPlayer p, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            if (p.getInventory().getItem(i).is(item)) n += p.getInventory().getItem(i).getCount();
        }
        return n;
    }

    private static void leave(GameTestHelper h, ServerPlayer... players) {
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    /** R62: villagers the GM summoned leave with one undo; one that was there before stays. */
    @UndoCase(kind = "spawn", command = "summon minecraft:villager ~ ~ ~ {NoAI:1b}")
    @GameTest(template = "floor", batch = "gm_undo_summon", timeoutTicks = 100)
    public static void summonUndoRemovesTaggedEntities(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        Entity own = h.spawn(Gt.PIG, new BlockPos(2, 2, 2));
        List<String> cmds = new ArrayList<>();
        for (int i = 0; i < 5; i++) cmds.add(String.format(Locale.ROOT, "summon minecraft:villager %d %d %d {NoAI:1b}", at.getX(), at.getY(), at.getZ()));
        // A summon under execute, as agents write them.
        cmds.add(String.format(Locale.ROOT, "execute positioned %d %d %d run summon minecraft:pig", at.getX(), at.getY(), at.getZ()));
        long id = command(gm, cmds.toArray(String[]::new));
        JsonObject meta = gm.journal().describe(id);
        check(meta.get("entities").getAsInt() == 6, "six summons recorded: " + meta);
        String tag = Journal.summonTag(id);
        AABB box = new AABB(h.absolutePos(new BlockPos(0, 0, 0))).inflate(16);
        List<Entity> tagged = h.getLevel().getEntities((Entity) null, box, e -> Mc.tags(e).contains(tag));
        check(tagged.size() == 6, "each carries the change's tag: " + tagged.size());
        check(!Mc.tags(own).contains(tag), "the pig that was there is not tagged");
        JsonObject r = undo(gm, id);
        check(r.getAsJsonObject("entities").get("removed").getAsInt() == 6, "six removed: " + r);
        check(h.getLevel().getEntities((Entity) null, box, e -> Mc.tags(e).contains(tag) && !e.isRemoved()).isEmpty(), "none left");
        check(!own.isRemoved(), "the pig that was there stays");
        check(gm.journal().describe(id).has("undone_by"), "marked undone");
        h.succeed();
    }

    /** A gift goes back: the slot holds what it held before. */
    @UndoCase(kind = "others.give", command = "give {p} minecraft:diamond 5")
    @GameTest(template = "floor", batch = "gm_undo_give", timeoutTicks = 100)
    public static void giveUndoRestoresSlots(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6give", UUID.randomUUID());
        try {
            alex.getInventory().setItem(3, new ItemStack(Items.BREAD, 2));
            long id = command(gm, "give f6give minecraft:diamond 5", "give f6give minecraft:bread 3");
            JsonObject meta = gm.journal().describe(id);
            check(meta.getAsJsonArray("players").get(0).getAsString().equals(alex.getUUID().toString()), "the player is listed: " + meta);
            check(count(alex, Items.DIAMOND) == 5 && count(alex, Items.BREAD) == 5, "given");
            JsonObject r = undo(gm, id);
            check(count(alex, Items.DIAMOND) == 0, "the diamonds went back: " + r);
            check(count(alex, Items.BREAD) == 2 && alex.getInventory().getItem(3).getCount() == 2, "own bread kept: " + r);
            check(!r.getAsJsonArray("players").get(0).getAsJsonObject().has("conflicts"), "no conflict: " + r);
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** Items the player got since stay: only the gift's own count is taken back. */
    @GameTest(template = "floor", batch = "gm_undo_give_later", timeoutTicks = 100)
    public static void giveUndoKeepsLaterItems(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6later", UUID.randomUUID());
        try {
            long id = command(gm, "give f6later minecraft:diamond 5", "give f6later minecraft:emerald 1");
            // Later: four more diamonds mined into the same stack; the emerald is moved to another slot.
            alex.getInventory().add(new ItemStack(Items.DIAMOND, 4));
            int emerald = alex.getInventory().findSlotMatchingItem(new ItemStack(Items.EMERALD));
            alex.getInventory().setItem(20, alex.getInventory().getItem(emerald).copy());
            alex.getInventory().setItem(emerald, ItemStack.EMPTY);
            JsonObject r = undo(gm, id);
            check(count(alex, Items.DIAMOND) == 4, "the four later diamonds stay: " + count(alex, Items.DIAMOND));
            check(count(alex, Items.EMERALD) == 1, "a moved gift is left (a conflict), never duplicated or lost");
            check(r.getAsJsonArray("players").get(0).getAsJsonObject().get("conflicts").getAsInt() == 1, "one conflict reported: " + r);
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** A teleport is undone: the player is back where they stood. */
    @UndoCase(kind = "others.move", command = "tp {p} ~ ~ ~")
    @GameTest(template = "floor", batch = "gm_undo_tp", timeoutTicks = 100)
    public static void tpUndoReturnsPlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6tp", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(1, 2, 1)), to = h.absolutePos(new BlockPos(7, 2, 7));
            Mc.teleport(alex, h.getLevel(), from.getX() + 0.5, from.getY(), from.getZ() + 0.5, 90, 0);
            long id = command(gm, String.format(Locale.ROOT, "tp f6tp %d %d %d", to.getX(), to.getY(), to.getZ()));
            check(alex.blockPosition().equals(to), "teleported: " + alex.blockPosition());
            // A step after landing is expected; the undo still takes them back.
            Mc.teleport(alex, h.getLevel(), to.getX() + 1.5, to.getY(), to.getZ() + 0.5, 0, 0);
            JsonObject r = undo(gm, id);
            check(alex.blockPosition().equals(from) && Math.abs(alex.getYRot() - 90) < 0.01, "back where they stood: " + alex.blockPosition() + " " + r);
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** Effects the GM gave go; the player's own effect from before comes back; game mode and experience too. */
    @UndoCase(kind = "others.harm", command = "gamemode creative {p}")
    @GameTest(template = "floor", batch = "gm_undo_effect", timeoutTicks = 100)
    public static void effectUndoClears(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6effect", UUID.randomUUID());
        try {
            alex.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 2000, 0));
            alex.setGameMode(GameType.SURVIVAL);
            long id = command(gm, "effect give f6effect minecraft:glowing 60", "effect give f6effect minecraft:night_vision 30 3",
                    "gamemode creative f6effect", "xp add f6effect 7 levels");
            check(alex.hasEffect(MobEffects.GLOWING) && alex.getEffect(MobEffects.NIGHT_VISION).getAmplifier() == 3, "given");
            check(alex.gameMode.getGameModeForPlayer() == GameType.CREATIVE && alex.experienceLevel == 7, "mode and levels");
            JsonObject r = undo(gm, id);
            check(!alex.hasEffect(MobEffects.GLOWING), "glowing cleared: " + r);
            MobEffectInstance speed = alex.getEffect(MobEffects.NIGHT_VISION);
            check(speed != null && speed.getAmplifier() == 0, "own night vision back: " + speed);
            check(alex.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "survival again");
            check(alex.experienceLevel == 0, "levels taken back: " + alex.experienceLevel);
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** Undo twice: the second is refused, and a slot's count is never taken back twice. */
    @GameTest(template = "floor", batch = "gm_undo_twice", timeoutTicks = 100)
    public static void playerPartRevertsOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6twice", UUID.randomUUID());
        try {
            alex.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 10));
            long id = command(gm, "give f6twice minecraft:diamond 5");
            undo(gm, id);
            check(count(alex, Items.DIAMOND) == 10, "ten again");
            try {
                undo(gm, id);
                throw new GameTestAssertException("a second undo ran");
            } catch (java.util.concurrent.CompletionException | ua.zentix.almighty.bridge.RpcException expected) {
                // Already undone.
            }
            check(count(alex, Items.DIAMOND) == 10, "still ten");
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** Half a trade is never undone: the diamonds the change took stay taken while its elytra cannot be taken back. */
    @GameTest(template = "floor", batch = "gm_undo_trade", timeoutTicks = 100)
    public static void halfATradeNeverDuplicates(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer steve = player(h, "f6trade", UUID.randomUUID());
        try {
            steve.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 10));
            long id = command(gm, "clear f6trade minecraft:diamond 10", "give f6trade minecraft:elytra");
            int elytra = steve.getInventory().findSlotMatchingItem(new ItemStack(Items.ELYTRA));
            // Stashed in a chest: gone from the inventory.
            steve.getInventory().setItem(elytra, ItemStack.EMPTY);
            JsonObject r = undo(gm, id);
            check(count(steve, Items.DIAMOND) == 0, "no diamonds come back while the elytra stays out: " + count(steve, Items.DIAMOND) + " " + r);
            check(r.getAsJsonArray("players").get(0).getAsJsonObject().get("conflicts").getAsInt() >= 1, "reported as a conflict: " + r);
        } finally {
            leave(h, steve);
        }
        h.succeed();
    }

    /** A summoned armour stand a player dressed since stays (its armour would be destroyed); an untouched one goes. */
    @GameTest(template = "floor", batch = "gm_undo_dressed", timeoutTicks = 100)
    public static void dressedSummonStays(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        String summon = String.format(Locale.ROOT, "summon minecraft:armor_stand %d %d %d", at.getX(), at.getY(), at.getZ());
        long id = command(gm, summon, summon);
        String tag = Journal.summonTag(id);
        List<Entity> stands = h.getLevel().getEntities((Entity) null, new AABB(at).inflate(2), e -> Mc.tags(e).contains(tag));
        check(stands.size() == 2, "two stands: " + stands.size());
        ((net.minecraft.world.entity.LivingEntity) stands.get(0)).setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,
                new ItemStack(Items.DIAMOND_HELMET));
        JsonObject r = undo(gm, id);
        JsonObject en = r.getAsJsonObject("entities");
        check(en.get("removed").getAsInt() == 1 && en.get("kept").getAsInt() == 1, "one removed, the dressed one kept: " + r);
        check(!stands.get(0).isRemoved() && stands.get(1).isRemoved(), "the dressed stand stays");
        stands.get(0).discard();
        h.succeed();
    }

    /** A player offline at the undo is put back by undoing again once they are online. */
    @GameTest(template = "floor", batch = "gm_undo_offline", timeoutTicks = 100)
    public static void offlinePlayerUndoneLater(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID id0 = UUID.randomUUID();
        ServerPlayer bob = player(h, "f6offline", id0);
        long id;
        try {
            id = command(gm, "give f6offline minecraft:diamond 3");
        } finally {
            leave(h, bob);
        }
        JsonObject r = undo(gm, id);
        check(r.has("incomplete") && r.getAsJsonArray("incomplete").get(0).getAsString().equals("f6offline"), "reported incomplete: " + r);
        check(!gm.journal().describe(id).has("undone_by"), "not marked undone while Bob's part waits");
        ServerPlayer again = player(h, "f6offline", id0);
        try {
            // As the change left him (mock players keep no saved data on every node).
            again.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
            JsonObject r2 = undo(gm, id);
            check(count(again, Items.DIAMOND) == 0, "taken back once he is online: " + r2);
            check(gm.journal().describe(id).has("undone_by"), "now undone");
        } finally {
            leave(h, again);
        }
        h.succeed();
    }

    /**
     * Cost of watching players: 20 players with 36 full stacks each, watched around one call that changes nothing.
     * Logged for the PR; bounded loosely here (CI machines vary).
     */
    @GameTest(template = "floor", batch = "gm_undo_cost", timeoutTicks = 100)
    public static void snapshotCostPerPlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<ServerPlayer> ps = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                ServerPlayer p = player(h, "f6cost" + i, UUID.randomUUID());
                for (int s = 0; s < 36; s++) p.getInventory().setItem(s, new ItemStack(s % 2 == 0 ? Items.DIAMOND_SWORD : Items.COBBLESTONE, s % 2 == 0 ? 1 : 64));
                ps.add(p);
            }
            Journal.Change c = gm.journal().begin("gm", "command", null);
            long best = Long.MAX_VALUE;
            try {
                for (int run = 0; run < 20; run++) {
                    long t0 = System.nanoTime();
                    PlayerSnapshot.around(h.getLevel().getServer(), c, () -> 0);
                    best = Math.min(best, System.nanoTime() - t0);
                }
            } finally {
                c.release();
            }
            check(c.count() == 0, "nothing changed, nothing recorded");
            double perPlayerUs = best / 1000.0 / ps.size();
            LogUtils.getLogger().info("Almighty F6: watching {} players around one call took {} us ({} us per player)", ps.size(),
                    String.format(Locale.ROOT, "%.0f", best / 1000.0), String.format(Locale.ROOT, "%.1f", perPlayerUs));
            check(perPlayerUs < 500, "watching costs " + perPlayerUs + " us per player");
        } finally {
            leave(h, ps.toArray(ServerPlayer[]::new));
        }
        h.succeed();
    }
}
