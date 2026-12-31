package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.count;

/**
 * Undo made true: a change records what its call did to players (slots, effects, experience, game
 * mode, place) and the entities it summoned (tagged {@code almighty.c<change>}); undo puts players back where nothing
 * changed since and discards the summoned entities that are loaded.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmUndoGameTests {
    private GmUndoGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The newest change id now (0: none); a call's own change comes after it. */
    private static long mark(GmServer gm) {
        com.google.gson.JsonArray last = gm.journal().list(1);
        return last.isEmpty() ? 0 : last.get(0).getAsJsonObject().get("id").getAsLong();
    }

    /**
     * The change of this class's GM {@code command} call made after {@code mark}. Not simply the newest change: a rule
     * firing on what the command did (an entity's arrival, a block placed) opens its own rule change after the call's (#682:
     * a rule another test left behind took the newest id, so the summons were looked up under the wrong tag).
     */
    private static long commandChange(GmServer gm, long mark) {
        return commandChange(gm, GM, mark);
    }

    private static long commandChange(GmServer gm, Caller by, long mark) {
        return change(gm, by, mark, "command");
    }

    private static long change(GmServer gm, Caller by, long mark, String method) {
        com.google.gson.JsonArray own = gm.journal().list(Integer.MAX_VALUE, e -> e.get("id").getAsLong() > mark
                && e.get("method").getAsString().equals(method) && e.get("agent").getAsString().equals(by.name()));
        check(own.size() == 1, "the command opened one change of its own: " + own);
        return own.get(0).getAsJsonObject().get("id").getAsLong();
    }

    /** A GM command, run at once (the server thread calls it); its change id. */
    private static long command(GmServer gm, String... commands) throws Exception {
        return commandAs(gm, GM, commands);
    }

    private static long commandAs(GmServer gm, Caller by, String... commands) throws Exception {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        long mark = mark(gm);
        com.google.gson.JsonArray r = gm.dispatch().invoke(by, "command", p).join().getAsJsonArray();
        for (var e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return commandChange(gm, by, mark);
    }

    private static JsonObject undo(GmServer gm, long id) throws Exception {
        return undoAs(gm, GM, id);
    }

    private static JsonObject undoAs(GmServer gm, Caller by, long id) throws Exception {
        return gm.dispatch().invoke(by, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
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

    /**
     * Only items are the GM's to give back: one change that teleports a player, gives them an effect and diamonds is
     * undone as far as the diamonds; the player stays where they were sent with the effect, and the change says it is
     * partial (their commands are undoable none). Below the owner, a member's teleport of another player asks the owner
     * (undoable.none landing on others, Effect.unrestorable), and nothing moves; their own teleport and a visit to
     * another player (tp @s Bob, Effect.visit) run at once.
     */
    @GameTest(template = "floor", batch = "gm_undo_players", timeoutTicks = 200)
    public static void onlyItemsComeBackAndMovingOthersAsksTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer alex = player(h, "f6tp", UUID.randomUUID());
        ServerPlayer artem = player(h, "f6owner", owner);
        ServerPlayer bob = player(h, "f6bob", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(1, 2, 1)), to = h.absolutePos(new BlockPos(7, 2, 7));
            Mc.teleport(alex, h.getLevel(), from.getX() + 0.5, from.getY(), from.getZ() + 0.5, 90, 0);
            long id = command(gm, String.format(Locale.ROOT, "tp f6tp %d %d %d", to.getX(), to.getY(), to.getZ()),
                    "effect give f6tp minecraft:glowing 60", "give f6tp minecraft:diamond 5");
            check(alex.blockPosition().equals(to) && alex.hasEffect(MobEffects.GLOWING) && count(alex, Items.DIAMOND) == 5, "sent, glowing, given");
            JsonObject meta = gm.journal().describe(id);
            check(meta.has("unrestorable") && "partial".equals(meta.has("undo") ? meta.get("undo").getAsString() : null),
                    "the change is partial: " + meta);
            JsonObject r = undo(gm, id);
            check(count(alex, Items.DIAMOND) == 0, "the diamonds went back: " + r);
            check(alex.blockPosition().equals(to) && alex.hasEffect(MobEffects.GLOWING), "place and effect stay: " + alex.blockPosition() + " " + r);

            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            // Bob stands on the test floor: a visit to a place that kills (the world spawn in the air on 26.x) is harm.
            BlockPos safe = h.absolutePos(new BlockPos(4, 2, 4));
            Mc.teleport(bob, h.getLevel(), safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5, 0, 0);
            BlockPos bobAt = bob.blockPosition();
            ua.zentix.almighty.bridge.RpcException asked = GmDecideGameTests.refused(gm, "command",
                    GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "bring bob to me"), "tp f6bob f6tp"));
            check(asked.status() == 202 && asked.getMessage().contains("f6owner"), "the owner online is asked: " + asked.getMessage());
            check(bob.blockPosition().equals(bobAt), "Bob did not move: " + bob.blockPosition());
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "take me back"),
                    String.format(Locale.ROOT, "tp @s %d %d %d", from.getX(), from.getY(), from.getZ())))) && alex.blockPosition().equals(from),
                    "their own teleport runs at once: " + alex.blockPosition());
            // Going to Bob (Bob only the destination) is a visit: it changes nothing of his, so it does not ask either.
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "take me to bob"),
                    "tp @s f6bob"))) && alex.blockPosition().equals(bob.blockPosition()), "a visit runs at once: " + alex.blockPosition());
        } finally {
            GmDecideGameTests.restore(h, gm, before);
            leave(h, alex, artem, bob);
        }
        h.succeed();
    }

    /**
     * A slot a change wrote twice is restored to its first state only when nothing changed it between the writes: a long
     * rule's two clears with the player's dirt put in between go back to the dirt, never to the diamonds it replaced.
     */
    @GameTest(template = "floor", batch = "gm_undo_merge", timeoutTicks = 20)
    public static void aSlotChangedBetweenTwoWritesGoesBackToThePlayersItem(GameTestHelper h) {
        UUID p = UUID.randomUUID();
        ItemStack diamonds = new ItemStack(Items.DIAMOND, 3), dirt = new ItemStack(Items.DIRT, 5);
        var first = new ua.zentix.almighty.audit.PlayerSnapshot.Delta(p, "m", java.util.List.of(
                new ua.zentix.almighty.audit.PlayerSnapshot.Slot(0, diamonds, ItemStack.EMPTY)));
        var second = new ua.zentix.almighty.audit.PlayerSnapshot.Delta(p, "m", java.util.List.of(
                new ua.zentix.almighty.audit.PlayerSnapshot.Slot(0, dirt, ItemStack.EMPTY)));
        var merged = ua.zentix.almighty.audit.PlayerSnapshot.merge(java.util.List.of(first, second));
        check(merged.slots().size() == 1 && ItemStack.matches(merged.slots().get(0).before(), dirt), "back to the dirt: " + merged);
        var chained = ua.zentix.almighty.audit.PlayerSnapshot.merge(java.util.List.of(first,
                new ua.zentix.almighty.audit.PlayerSnapshot.Delta(p, "m", java.util.List.of(
                        new ua.zentix.almighty.audit.PlayerSnapshot.Slot(0, ItemStack.EMPTY, dirt)))));
        check(chained.slots().size() == 1 && ItemStack.matches(chained.slots().get(0).before(), diamonds), "back to the diamonds: " + chained);
        h.succeed();
    }

    /** A bare clear acts on whoever runs it: run as a player, it is recorded and undo gives the items back. */
    @GameTest(template = "floor", batch = "gm_undo_bare_clear", timeoutTicks = 100)
    public static void aBareClearAsAPlayerComesBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6bare", UUID.randomUUID());
        try {
            alex.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 4));
            long id = command(gm, "execute as f6bare run clear");
            check(count(alex, Items.DIAMOND) == 0, "cleared");
            check(!gm.journal().describe(id).has("unrestorable"), "fully undoable: " + gm.journal().describe(id));
            undo(gm, id);
            check(count(alex, Items.DIAMOND) == 4, "the diamonds came back");
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /**
     * {@code clear} empties the cursor and the crafting grid beside the inventory: an undo gives those items back too, into
     * the inventory, since what is held with no screen open is out of reach.
     */
    @GameTest(template = "floor", batch = "gm_undo_hands", timeoutTicks = 100)
    public static void whatAClearTookFromTheCursorAndTheCraftingGridComesBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6hands", UUID.randomUUID());
        try {
            alex.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 4));
            alex.containerMenu.setCarried(new ItemStack(Items.DIAMOND, 3));
            alex.inventoryMenu.getCraftSlots().setItem(1, new ItemStack(Items.DIAMOND, 2));
            long id = command(gm, "clear f6hands minecraft:diamond");
            check(count(alex, Items.DIAMOND) == 0 && alex.containerMenu.getCarried().isEmpty()
                    && alex.inventoryMenu.getCraftSlots().getItem(1).isEmpty(), "all three cleared");
            JsonObject r = undo(gm, id);
            check(count(alex, Items.DIAMOND) == 9, "nine diamonds again: " + count(alex, Items.DIAMOND) + " " + r);
            check(alex.containerMenu.getCarried().isEmpty(), "none of them out of reach on the cursor");
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /**
     * A gift without room falls beside its player: an undo takes it from there. Once somebody has it, it stays theirs and is
     * said, and what the same change took stays away, as with any half of a trade.
     */
    @GameTest(template = "floor", batch = "gm_undo_fallen_gift", timeoutTicks = 100)
    public static void aGiftThatFellIsTakenBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6full", UUID.randomUUID());
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            Mc.teleport(alex, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            // In creative what does not fit is simply gone.
            alex.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            for (int i = 0; i < 36; i++) alex.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            long id = command(gm, "give f6full minecraft:diamond 3", "give f6full minecraft:emerald 2");
            check(lying(h, at, Items.DIAMOND) == 3 && lying(h, at, Items.EMERALD) == 2, "both gifts lie there");
            JsonObject r = undo(gm, id);
            check(lying(h, at, Items.DIAMOND) == 0 && lying(h, at, Items.EMERALD) == 0, "both are gone: " + r);
            check(!r.getAsJsonArray("players").get(0).getAsJsonObject().has("conflicts"), "nothing stayed: " + r);

            // One function that gives and then sends them off: the gift lies where they stood.
            long mark = mark(gm);
            gm.dispatch().invoke(GM, "function", params("{\"pos\":[%d,%d,%d],\"lines\":[\"give f6full minecraft:gold_ingot 4\",\"tp f6full ~6 ~ ~\"]}", at.getX(), at.getY(), at.getZ())).join();
            check(lying(h, at, Items.GOLD_INGOT) == 4, "the ingots lie where they stood");
            r = undo(gm, change(gm, GM, mark, "function"));
            check(lying(h, at, Items.GOLD_INGOT) == 0, "taken from there: " + r);
            Mc.teleport(alex, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);

            // A trade: the slot the cobblestone left is filled before the gift comes.
            long trade = command(gm, "clear f6full minecraft:cobblestone 64", "item replace entity f6full container.0 with minecraft:dirt 64",
                    "give f6full minecraft:elytra");
            for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(at).inflate(3))) e.discard();
            r = undo(gm, trade);
            check(r.getAsJsonArray("players").get(0).getAsJsonObject().get("conflicts").getAsInt() >= 1, "somebody has the elytra, and it is said: " + r);
            check(count(alex, Items.COBBLESTONE) == 35 * 64, "no cobblestone back for an elytra kept: " + r);
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /**
     * Each fallen gift is its receiver's alone: beside a neighbour who was given the same, two of one item that merged on the
     * ground, and an item summoned there by the same function. Undoing the undo gives it back.
     */
    @GameTest(template = "floor", batch = "gm_undo_fallen_neighbours", timeoutTicks = 200)
    public static void fallenGiftsAreEachTheirReceivers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6alex", UUID.randomUUID()), bob = player(h, "f6bobn", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        for (ServerPlayer p : List.of(alex, bob)) {
            Mc.teleport(p, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            p.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            for (int i = 0; i < 36; i++) p.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        }
        bob.getInventory().setItem(3, ItemStack.EMPTY);
        alex.getInventory().setItem(40, new ItemStack(Items.BREAD, 5));
        // Bob has room; Alex's two gifts fall, and an item of nobody's is summoned beside them.
        long mark = mark(gm);
        gm.dispatch().invoke(GM, "function", params("{\"pos\":[%d,%d,%d],\"lines\":[\"clear f6alex bread\",\"give @a[distance=..3] diamond 3\",\"give f6alex diamond 2\","
                + "\"summon item ~ ~ ~ {Item:{id:\\\"minecraft:emerald\\\",count:1}}\"]}", at.getX(), at.getY(), at.getZ())).join();
        long id = change(gm, GM, mark, "function");
        check(lying(h, at, Items.DIAMOND) == 5 && count(bob, Items.DIAMOND) == 3, "Alex's five lie there: " + lying(h, at, Items.DIAMOND));
        JsonObject[] r = {null};
        long[] undone = {0};
        // Two of one item become one entity within a second or two.
        h.succeedWhen(() -> {
            try {
                if (r[0] == null) {
                    check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(at).inflate(3), e -> e.getItem().is(Items.DIAMOND)).size() == 1,
                            "not merged yet");
                    r[0] = undo(gm, id);
                    undone[0] = change(gm, GM, id, "undo");
                }
                check(lying(h, at, Items.DIAMOND) == 0 && lying(h, at, Items.EMERALD) == 0 && count(bob, Items.DIAMOND) == 0, "all taken back: " + r[0]);
                check(alex.getInventory().getItem(40).getCount() == 5, "the bread is back: " + r[0]);
                check(!r[0].toString().contains("conflicts\":"), "nothing stayed: " + r[0]);
                JsonObject again = undoAs(gm, Caller.INTERNAL, undone[0]);
                check(count(alex, Items.DIAMOND) + lying(h, at, Items.DIAMOND) == 5 && count(bob, Items.DIAMOND) == 3 && alex.getInventory().getItem(40).isEmpty(),
                        "undoing the undo: the gifts again, the bread gone: " + again);
            } catch (GameTestAssertException e) {
                throw e;
            } catch (Exception e) {
                throw new GameTestAssertException(e.toString());
            }
            leave(h, alex, bob);
        });
    }

    /**
     * A price and a gift that falls beside an item the same function summons, undone at once: the bread is back and the gift gone.
     * Undone, redone and undone again with no room at any time, nothing is lost or doubled.
     */
    @GameTest(template = "floor", batch = "gm_undo_fallen_again", timeoutTicks = 100)
    public static void aFallenGiftGoesAndComesWithItsPrice(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6again", UUID.randomUUID());
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            Mc.teleport(alex, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            alex.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            for (int i = 0; i < 36; i++) alex.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            alex.getInventory().setItem(40, new ItemStack(Items.BREAD, 5));
            alex.containerMenu.setCarried(new ItemStack(Items.BREAD, 2));
            long mark = mark(gm);
            gm.dispatch().invoke(GM, "function", params("{\"pos\":[%d,%d,%d],\"lines\":[\"clear f6again bread\",\"give f6again elytra\",\"summon item ~ ~ ~ {Item:{id:\\\"minecraft:emerald\\\",count:1}}\"]}",
                    at.getX(), at.getY(), at.getZ())).join();
            long change = change(gm, GM, mark, "function");
            check(lying(h, at, Items.ELYTRA) == 1 && lying(h, at, Items.EMERALD) == 1 && bread(h, alex, at) == 0, "paid, and the elytra lies there");
            for (int round = 0; round < 2; round++) {
                JsonObject undone = undoAs(gm, Caller.INTERNAL, change);
                check(lying(h, at, Items.ELYTRA) == 0 && bread(h, alex, at) == 7, "undone, round " + round + ": " + bread(h, alex, at) + " bread " + undone);
                long undo = change(gm, Caller.INTERNAL, change, "undo");
                JsonObject redone = undoAs(gm, Caller.INTERNAL, undo);
                check(lying(h, at, Items.ELYTRA) == 1 && bread(h, alex, at) == 0, "redone, round " + round + ": " + bread(h, alex, at) + " bread " + redone);
                change = change(gm, Caller.INTERNAL, undo, "undo");
            }
        } finally {
            leave(h, alex);
        }
        h.succeed();
    }

    /** A player's bread, wherever it is: on them or fallen beside them. */
    private static int bread(GameTestHelper h, ServerPlayer p, BlockPos at) {
        return count(p, Items.BREAD) + p.containerMenu.getCarried().getCount() + lying(h, at, Items.BREAD);
    }

    /** How many lie there, but what vanilla only shows being picked up for a tick (its age is at its end). */
    private static int lying(GameTestHelper h, BlockPos at, net.minecraft.world.item.Item item) {
        return h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(at).inflate(3),
                e -> e.getAge() < 5000 && e.getItem().is(item)).stream().mapToInt(e -> e.getItem().getCount()).sum();
    }

    /** The ender chest is a player's as their inventory is: an undo puts its slots back. */
    @GameTest(template = "floor", batch = "gm_undo_ender_chest", timeoutTicks = 100)
    public static void theEnderChestComesBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "f6ender", UUID.randomUUID());
        try {
            alex.getEnderChestInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
            long id = command(gm, "item replace entity f6ender enderchest.3 with minecraft:stone 2");
            check(alex.getEnderChestInventory().getItem(3).is(Items.STONE), "replaced");
            JsonObject r = undo(gm, id);
            check(alex.getEnderChestInventory().getItem(3).is(Items.DIAMOND) && alex.getEnderChestInventory().getItem(3).getCount() == 5,
                    "the diamonds are back: " + r);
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
     * Cost of an item command's capture (the only part of a player recorded, PlayerSnapshot): 20 targeted players with
     * 36 full stacks each, captured around one command that changes nothing.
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
                    PlayerSnapshot.around(h.getLevel().getServer(), c, ps, () -> 0);
                    best = Math.min(best, System.nanoTime() - t0);
                }
            } finally {
                c.release();
            }
            check(c.count() == 0, "nothing changed, nothing recorded");
            double perPlayerUs = best / 1000.0 / ps.size();
            LogUtils.getLogger().info("Almighty F6: capturing {} players around one item command took {} us ({} us per player)", ps.size(),
                    String.format(Locale.ROOT, "%.0f", best / 1000.0), String.format(Locale.ROOT, "%.1f", perPlayerUs));
            check(perPlayerUs < 500, "capturing costs " + perPlayerUs + " us per player");
        } finally {
            leave(h, ps.toArray(ServerPlayer[]::new));
        }
        h.succeed();
    }

    /** Run {@code then} once every job of an undo's result finished. */
    private static void whenReverted(GameTestHelper h, GmServer gm, JsonObject undone, Runnable then) {
        h.succeedWhen(() -> {
            for (var j : undone.getAsJsonArray("jobs")) {
                check(gm.jobs().get(j.getAsLong()).state().finished(), "the revert still runs");
            }
            then.run();
        });
    }

    /**
     * {@code clone} records its destination (the table's third box element) and, in move mode, its source: the undo puts
     * the copied box back as it was and the moved block back where it stood.
     */
    @GameTest(template = "floor", batch = "gm_undo_clone", timeoutTicks = 200)
    public static void cloneUndoRestoresDestinationAndMovedSource(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1)), to = h.absolutePos(new BlockPos(4, 2, 1)), moved = h.absolutePos(new BlockPos(1, 2, 4));
        h.getLevel().setBlockAndUpdate(a, net.minecraft.world.level.block.Blocks.GOLD_BLOCK.defaultBlockState());
        h.getLevel().setBlockAndUpdate(to, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        long id = command(gm, String.format(Locale.ROOT, "clone %d %d %d %d %d %d %d %d %d", a.getX(), a.getY(), a.getZ(), a.getX(), a.getY(), a.getZ(),
                to.getX(), to.getY(), to.getZ()), String.format(Locale.ROOT, "clone %d %d %d %d %d %d %d %d %d replace move", a.getX(), a.getY(), a.getZ(),
                a.getX(), a.getY(), a.getZ(), moved.getX(), moved.getY(), moved.getZ()));
        check(h.getLevel().getBlockState(to).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK) && h.getLevel().getBlockState(a).isAir()
                && h.getLevel().getBlockState(moved).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), "cloned and moved");
        check(gm.journal().describe(id).get("positions").getAsLong() == 3, "three writes recorded: " + gm.journal().describe(id));
        JsonObject r = undo(gm, id);
        whenReverted(h, gm, r, () -> {
            check(h.getLevel().getBlockState(to).is(net.minecraft.world.level.block.Blocks.STONE), "the destination is stone again");
            check(h.getLevel().getBlockState(a).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), "the moved block is back");
            check(h.getLevel().getBlockState(moved).isAir(), "its new place is empty again");
            h.getLevel().setBlockAndUpdate(a, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            h.getLevel().setBlockAndUpdate(to, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        });
    }

    /**
     * A {@code setblock} over a full chest: the box copy keeps the chest's data from before the write (on 1.21.1 the
     * command empties it first; 26.x does not drop it), so the undo brings the chest back full, and nothing dropped.
     */
    @UndoCase(kind = "blocks", command = "setblock ~ ~ ~ minecraft:stone")
    @GameTest(template = "floor", batch = "gm_undo_full_chest", timeoutTicks = 200)
    public static void setblockOverAFullChestBringsItBackFull(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        h.getLevel().setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
        ((net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at)).setItem(0, new ItemStack(Items.DIAMOND, 4));
        long id = command(gm, String.format(Locale.ROOT, "setblock %d %d %d minecraft:stone", at.getX(), at.getY(), at.getZ()));
        check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.STONE), "written");
        AABB area = new AABB(at).inflate(4);
        check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area).isEmpty(), "nothing dropped");
        JsonObject r = undo(gm, id);
        whenReverted(h, gm, r, () -> {
            check(h.getLevel().getBlockEntity(at) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity c
                    && c.getItem(0).is(Items.DIAMOND) && c.getItem(0).getCount() == 4, "the chest is back full");
            check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area).isEmpty(), "no diamond lies beside it");
            h.getLevel().setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        });
    }

    /**
     * A summon under {@code execute as … at @s} runs once per fork: each fork's spawn place is watched (the table's
     * {@code at}), so every entity it made carries the change's tag and the undo removes them all.
     */
    @UndoCase(kind = "spawn", command = "summon minecraft:pig ~ ~ ~ {NoAI:1b}")
    @GameTest(template = "floor", batch = "gm_undo_summon_forks", timeoutTicks = 100)
    public static void summonUnderExecuteAsAtIsUndoneForEveryFork(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "u5fork-a", UUID.randomUUID()), b = player(h, "u5fork-b", UUID.randomUUID());
        try {
            BlockPos pa = h.absolutePos(new BlockPos(1, 2, 1)), pb = h.absolutePos(new BlockPos(7, 2, 7));
            a.setPos(pa.getX() + 0.5, pa.getY(), pa.getZ() + 0.5);
            b.setPos(pb.getX() + 0.5, pb.getY(), pb.getZ() + 0.5);
            a.addTag("u5fork");
            b.addTag("u5fork");
            long id = command(gm, "execute as @a[tag=u5fork] at @s run summon minecraft:pig ~ ~ ~ {NoAI:1b,Tags:[\"u5pig\"]}");
            String tag = Journal.summonTag(id);
            AABB box = new AABB(h.absolutePos(new BlockPos(0, 0, 0))).inflate(16);
            check(h.getLevel().getEntities((Entity) null, box, e -> Mc.tags(e).contains("u5pig") && Mc.tags(e).contains(tag)).size() == 2,
                    "both forks' pigs carry the tag: " + gm.journal().describe(id));
            JsonObject r = undo(gm, id);
            check(r.getAsJsonObject("entities").get("removed").getAsInt() == 2, "both removed: " + r);
            check(h.getLevel().getEntities((Entity) null, box, e -> Mc.tags(e).contains("u5pig") && !e.isRemoved()).isEmpty(), "none left");
        } finally {
            leave(h, a, b);
        }
        h.succeed();
    }

    /**
     * {@code place template} (#563): the box of the template, turned and mirrored as the command says, is recorded, so an undo
     * puts back what stood there, a chest with what it held. The change stays partial: a template's entities are not recorded.
     */
    @GameTest(template = "floor", batch = "gm_undo_template", timeoutTicks = 200)
    public static void aPlacedTemplateIsUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        var id = net.minecraft.resources.ResourceLocation.parse("almighty_test:undo_" + h.absolutePos(BlockPos.ZERO).asLong());
        var file = Mc.templateFile(level.getServer(), id);
        java.nio.file.Files.createDirectories(file.getParent());
        // Longer one way than the other and higher than one: a box turned the wrong way misses some of it.
        net.minecraft.nbt.NbtIo.writeCompressed(net.minecraft.nbt.NbtUtils.addCurrentDataVersion(Mc.parseCompound(
                "{size:[3,2,1],entities:[],palette:[{Name:\"minecraft:gold_block\",id:\"minecraft:gold_block\"}],blocks:["
                        + "{pos:[0,0,0],state:0},{pos:[1,0,0],state:0},{pos:[2,0,0],state:0},{pos:[2,1,0],state:0}]}")), file);
        BlockPos lo = h.absolutePos(new BlockPos(0, 2, 0)), hi = h.absolutePos(new BlockPos(8, 5, 8)), pos = h.absolutePos(new BlockPos(4, 2, 4));
        var steps = h.startSequence();
        Map<BlockPos, String> before = new java.util.HashMap<>();
        long[] change = {0};
        for (String turned : List.of("", " clockwise_90", " 180 left_right", " counterclockwise_90 front_back")) {
            steps = steps.thenExecute(() -> {
                for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 0, 2))) {
                    level.setBlock(p, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState(), 2);
                    int own = (p.getX() - pos.getX() + 2) * 5 + p.getZ() - pos.getZ() + 3;
                    ((net.minecraft.world.Container) level.getBlockEntity(p)).setItem(4, new ItemStack(Items.EMERALD, own));
                }
                before.clear();
                before.putAll(look(level, lo, hi));
                JsonObject r;
                try {
                    change[0] = command(gm, String.format(Locale.ROOT, "place template %s %d %d %d%s", id, pos.getX(), pos.getY(), pos.getZ(), turned));
                    check(look(level, lo, hi).values().stream().filter(b -> b.contains("gold_block")).count() == 4, "placed" + turned);
                    check("partial".equals(gm.journal().describe(change[0]).get("undo").getAsString()), "its entities would stay: " + gm.journal().describe(change[0]));
                    r = undo(gm, change[0]);
                } catch (Exception e) {
                    throw new GameTestAssertException("place template" + turned + ": " + e);
                }
                check(spilled(level, lo, hi) == 0, "a chest under the template spills nothing the undo gives back" + turned);
                check(r.get("positions").getAsInt() == 4, "its own writes are recorded" + turned + ": " + r);
            }).thenWaitUntil(() -> check(look(level, lo, hi).equals(before) && spilled(level, lo, hi) == 0, "as before" + turned));
        }
        steps.thenExecute(() -> Mc.templates(level.getServer()).remove(id)).thenSucceed();
    }

    private static int spilled(net.minecraft.server.level.ServerLevel level, BlockPos lo, BlockPos hi) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ()).inflate(2)).size();
    }

    /** Every block of a box with its block entity's data. */
    private static Map<BlockPos, String> look(net.minecraft.server.level.ServerLevel level, BlockPos lo, BlockPos hi) {
        Map<BlockPos, String> out = new java.util.HashMap<>();
        for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
            var be = level.getBlockEntity(p);
            out.put(p.immutable(), level.getBlockState(p) + (be == null ? "" : String.valueOf(be.saveWithFullMetadata(level.registryAccess()))));
        }
        return out;
    }

    /**
     * Scores (#576): what a command does to them comes back, whoever they are of and however it names them, each only while it
     * is as the change left it; a score counts once, however many steps it took. An objective's removal is not recorded.
     */
    @UndoCase(kind = "world.rules", command = "scoreboard players set #u576 u576 0")
    @GameTest(template = "floor", batch = "gm_undo_scores", timeoutTicks = 100)
    public static void scoresComeBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer bob = player(h, "u576bob", UUID.randomUUID());
        bob.addTag("u576");
        java.util.function.Consumer<String> console = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
        java.util.function.Function<String, String> now = who -> ua.zentix.almighty.world.Globals.fingerprint(server, "score u576 " + who);
        console.accept("scoreboard objectives add u576 dummy");
        try {
            for (String c : List.of("scoreboard players set u576bob u576 0", "scoreboard players remove @a[tag=u576] u576 20", "scoreboard players reset u576bob",
                    "scoreboard players reset * u576", "scoreboard players operation u576bob u576 >< #u576bank u576", "scoreboard players add #u576new u576 1",
                    "execute as u576bob run scoreboard players set @s u576 7", "execute store result score u576bob u576 run time query gametime",
                    "execute as u576bob store success score @s u576 if entity @s")) {
                console.accept("scoreboard players set u576bob u576 50");
                console.accept("scoreboard players set #u576bank u576 900");
                long id = commandAs(gm, Caller.INTERNAL, c);
                check(!now.apply("u576bob").equals("50") || !now.apply("#u576new").equals("absent"), "it changed a score: " + c);
                check(!gm.journal().describe(id).has("undo"), "wholly recorded: " + c + ": " + gm.journal().describe(id));
                JsonObject r = undoAs(gm, Caller.INTERNAL, id);
                check(now.apply("u576bob").equals("50") && now.apply("#u576bank").equals("900") && now.apply("#u576new").equals("absent"),
                        "as before " + c + ": " + now.apply("u576bob") + ", " + now.apply("#u576bank") + ", " + now.apply("#u576new") + ": " + r);
            }
            long many = commandAs(gm, Caller.INTERNAL, java.util.Collections.nCopies(40, "scoreboard players add u576bob u576 1").toArray(String[]::new));
            JsonObject r = undoAs(gm, Caller.INTERNAL, many);
            check(now.apply("u576bob").equals("50") && r.getAsJsonObject("globals").getAsJsonArray("restored").size() == 1, "forty steps of one score count once: " + r);
            long since = commandAs(gm, Caller.INTERNAL, "scoreboard players set u576bob u576 0", "scoreboard players set #u576bank u576 0");
            console.accept("scoreboard players set u576bob u576 3");
            r = undoAs(gm, Caller.INTERNAL, since);
            check(now.apply("u576bob").equals("3") && now.apply("#u576bank").equals("900"), "what was earned since stays: " + r);
            check(r.getAsJsonObject("report").getAsJsonObject("kept").get("globals").getAsInt() == 1, "and is said: " + r);
            // Steps with somebody else's between: the later step conflicts, so the older one is left too, though it would fit.
            long steps = commandAs(gm, Caller.INTERNAL, "scoreboard players set u576bob u576 1", "scoreboard players set u576bob u576 2");
            console.accept("scoreboard players set u576bob u576 1");
            r = undoAs(gm, Caller.INTERNAL, steps);
            check(now.apply("u576bob").equals("1") && r.getAsJsonObject("report").getAsJsonObject("kept").get("globals").getAsInt() == 1, "one score, kept: " + r);
            // An objective and its scores made by one function in one go go together, and nothing is called changed.
            long mark = mark(gm);
            gm.dispatch().invoke(Caller.INTERNAL, "function", params("{\"lines\":[\"scoreboard objectives add u576new dummy\",\"scoreboard players set #x u576new 5\"]}")).join();
            long made = gm.journal().list(Integer.MAX_VALUE, e -> e.get("id").getAsLong() > mark && e.get("method").getAsString().equals("function"))
                    .get(0).getAsJsonObject().get("id").getAsLong();
            r = undoAs(gm, Caller.INTERNAL, made);
            check(server.getScoreboard().getObjective("u576new") == null && !r.getAsJsonObject("globals").has("conflicts"), "both gone, no conflict: " + r);
            // A trigger open to a player is open again; a score's own name is lost with it, and that is said.
            console.accept("scoreboard objectives add u576quiz trigger");
            console.accept("scoreboard players enable u576bob u576quiz");
            var quiz = server.getScoreboard().getObjective("u576quiz");
            long reset = commandAs(gm, Caller.INTERNAL, "scoreboard players add u576bob u576quiz 3", "scoreboard players reset u576bob u576quiz");
            check(!gm.journal().describe(reset).has("undo"), "whole: " + gm.journal().describe(reset));
            r = undoAs(gm, Caller.INTERNAL, reset);
            var info = server.getScoreboard().getPlayerScoreInfo(bob, quiz);
            check(info != null && info.value() == 0 && !info.isLocked() && !r.getAsJsonObject("globals").has("conflicts"), "the trigger is open again: " + r);
            console.accept("scoreboard players display name u576bob u576 \"Bobby\"");
            reset = commandAs(gm, Caller.INTERNAL, "scoreboard players reset u576bob");
            check(gm.journal().describe(reset).has("undo"), "the name does not come back: " + gm.journal().describe(reset));
            undoAs(gm, Caller.INTERNAL, reset);
            check(now.apply("u576bob").equals("1"), "the score does");
            // The same where a function took the score away and set it anew in one go: the lock is seen, the lost name is said.
            console.accept("scoreboard players display name #u576bank u576 \"Bank\"");
            long again = mark(gm);
            gm.dispatch().invoke(Caller.INTERNAL, "function", params("{\"lines\":[\"scoreboard players reset u576bob u576quiz\",\"scoreboard players set u576bob u576quiz 0\","
                    + "\"scoreboard players reset #u576bank u576\",\"scoreboard players set #u576bank u576 7\"]}")).join();
            var anew = gm.journal().list(Integer.MAX_VALUE, e -> e.get("id").getAsLong() > again && e.get("method").getAsString().equals("function")).get(0).getAsJsonObject();
            check(anew.has("unrecorded"), "the name is lost: " + anew);
            r = undoAs(gm, Caller.INTERNAL, anew.get("id").getAsLong());
            check(!server.getScoreboard().getPlayerScoreInfo(bob, quiz).isLocked() && now.apply("#u576bank").equals("900"), "open again, the score back: " + r);
            // Set anew by the change and taken away by somebody since: it stays away, and that is said.
            console.accept("scoreboard players set #u576bank u576 3");
            long taken = commandAs(gm, Caller.INTERNAL, "scoreboard players reset #u576bank u576", "scoreboard players set #u576bank u576 5");
            console.accept("scoreboard players reset #u576bank u576");
            r = undoAs(gm, Caller.INTERNAL, taken);
            check(now.apply("#u576bank").equals("absent") && r.getAsJsonObject("globals").getAsJsonArray("conflicts").size() == 1, "taken away since: " + r);
            // A store writes 0 for a command that failed.
            console.accept("scoreboard players set #u576bank u576 50");
            long mark2 = mark(gm);
            gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"execute store success score #u576bank u576 if entity @e[tag=u576nobody]\"]}")).join();
            check(now.apply("#u576bank").equals("0"), "the store wrote");
            undoAs(gm, Caller.INTERNAL, commandChange(gm, Caller.INTERNAL, mark2));
            check(now.apply("#u576bank").equals("50"), "and is undone: " + now.apply("#u576bank"));
            // One that nothing records is said too, though the command failed; one that never ran wrote nothing.
            for (String c : List.of("execute as @r[tag=u576] store success score @s u576 if entity @e[tag=u576nobody]", "execute store success score @r[tag=u576] u576 if entity @e[tag=u576nobody]", "execute store success storage almighty_test:u576 x int 1 if entity @e[tag=u576nobody]",
                    "execute store success storage almighty_test:u576 x int 1 run nosuchcommand",
                    "execute store success storage almighty_test:u576 x int 1 as @e[tag=u576nobody] run seed",
                    "execute store success score #u576bank u576 as @r[tag=u576] run scoreboard objectives add u576 dummy")) {
                long failing = mark(gm);
                gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"scoreboard players set #u576bank u576 8\",\"%s\"]}", c)).join();
                var said = gm.journal().describe(commandChange(gm, Caller.INTERNAL, failing));
                // Into a storage it is read before and after, as any write there.
                check(said.has("unrecorded") == (c.contains("if entity") && !c.contains("storage")), c + ": " + said);
                console.accept("scoreboard players set #u576bank u576 50");
            }
            // An objective made and taken away again in one change: nobody changed anything, nothing is left to do.
            long brief = commandAs(gm, Caller.INTERNAL, "scoreboard objectives add u576new dummy", "scoreboard players set #x u576new 5", "scoreboard objectives remove u576new");
            r = undoAs(gm, Caller.INTERNAL, brief);
            check(!r.getAsJsonObject("globals").has("conflicts") && !r.getAsJsonObject("globals").has("missing"), "no conflict: " + r);
            // The bound: more scores than one change records are left alone, and the change says so. The costs are logged.
            for (int k = 0; k < 990; k++) console.accept("scoreboard players set #u576n" + k + " u576 1");
            long start = System.nanoTime();
            long all = commandAs(gm, Caller.INTERNAL, "scoreboard players add * u576 1");
            double ran = (System.nanoTime() - start) / 1_000_000.0;
            check(!gm.journal().describe(all).has("undo"), "whole: " + gm.journal().describe(all));
            start = System.nanoTime();
            r = undoAs(gm, Caller.INTERNAL, all);
            com.mojang.logging.LogUtils.getLogger().info("undo of about 1000 scores: {} ms, the command with its record: {} ms", (System.nanoTime() - start) / 1_000_000.0, ran);
            check(!r.getAsJsonObject("globals").has("conflicts") && now.apply("#u576n0").equals("1"), "all come back");
            for (int k = 990; k < 1010; k++) console.accept("scoreboard players set #u576n" + k + " u576 1");
            all = commandAs(gm, Caller.INTERNAL, "scoreboard players add * u576 1", "scoreboard players set u576bob u576 9");
            check(gm.journal().describe(all).has("unrecorded"), "more than a change records: " + gm.journal().describe(all));
            long gone = commandAs(gm, Caller.INTERNAL, "scoreboard players set u576bob u576 1", "scoreboard players display name u576bob u576 \"Money\"");
            check(gm.journal().describe(gone).has("undo"), "what no record holds is said: " + gm.journal().describe(gone));
            // Each player's own, read from the parse: named where the command is asked about and in the audit.
            var read = gm.effects().read(server.createCommandSourceStack(), List.of("scoreboard players set u576bob u576 0"), UUID.randomUUID()).get(0);
            check(read.kind().equals("world.rules") && "journal".equals(read.undoable()) && read.others().containsKey(bob.getUUID()), "whose it is: " + read.plain());
            read = gm.effects().read(server.createCommandSourceStack(), List.of("scoreboard players set #u576bank u576 0"), UUID.randomUUID()).get(0);
            check(read.others().isEmpty(), "nobody's: " + read.plain());
        } finally {
            for (String o : List.of("u576", "u576new", "u576quiz")) console.accept("scoreboard objectives remove " + o);
            leave(h, bob);
        }
        h.succeed();
    }

    /**
     * A large change is made ready to go back off the server thread ({@code RevertPlan}): what is left for the tick
     * that starts the job is the lease of its chunks, not a walk over its positions.
     */
    @GameTest(template = "floor", batch = "gm_undo_ready", timeoutTicks = 100)
    public static void aLargeUndoIsMadeReadyOffTheTick(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos o = h.absolutePos(new BlockPos(0, 2, 0));
        int n = 128 * 128 * 61, i = 0;
        long[] pos = new long[n];
        var before = new net.minecraft.world.level.block.state.BlockState[n];
        var after = new net.minecraft.world.level.block.state.BlockState[n];
        for (int y = 0; y < 61; y++) for (int z = 0; z < 128; z++) for (int x = 0; x < 128; x++, i++) {
            pos[i] = BlockPos.asLong(o.getX() + x, o.getY() + y, o.getZ() + z);
            before[i] = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            after[i] = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        }
        long start = System.nanoTime();
        var ready = java.util.concurrent.CompletableFuture.supplyAsync(() -> new ua.zentix.almighty.building.RevertPlan(pos, before, after,
                new net.minecraft.nbt.CompoundTag[n], n, null)).join();
        long made = System.nanoTime();
        var job = gm.jobs().submit(ua.zentix.almighty.building.BuildJob.revert(h.getLevel(), gm.areas(), 0, ready));
        long submitted = System.nanoTime();
        gm.jobs().cancel(job.id());
        LogUtils.getLogger().info("Almighty: {} positions made ready in {} ms off the tick, started in {} ms on it", n, (made - start) / 1_000_000, (submitted - made) / 1_000_000);
        check((submitted - made) * 4 < made - start, "started in " + (submitted - made) / 1000 + " us, made ready in " + (made - start) / 1000 + " us");
        h.succeed();
    }

    /** The same for a build, which writes by itself and not through a command. */
    @GameTest(template = "floor", batch = "gm_undo_loot_build", timeoutTicks = 30_000)
    public static void aBuildOverAnUnopenedChestSpillsNoLoot(GameTestHelper h) {
        var level = h.getLevel();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        level.setBlock(at, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState(), 2);
        level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(),
                "data merge block " + at.getX() + " " + at.getY() + " " + at.getZ() + " {LootTable:\"minecraft:chests/simple_dungeon\",LootTableSeed:5L}");
        var build = GmGameTests.call(h, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":50}", at.getX(), at.getY(), at.getZ()));
        var undo = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(build.isDone(), "the build is still running"))
                .thenExecute(() -> {
                    JsonObject r = build.join().getAsJsonObject();
                    check(r.get("state").getAsString().equals("done"), "built: " + r);
                    check(spilled(level, at, at) == 0, "loot on the ground after the build: " + spilled(level, at, at));
                    undo.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get() != null && undo.get().isDone(), "the undo is still running"))
                .thenExecute(() -> {
                    check(level.getBlockEntity(at) instanceof net.minecraft.world.Container chest && !chest.isEmpty(), "the chest is back with its loot");
                    check(spilled(level, at, at) == 0, "loot on the ground after the undo");
                    level.removeBlockEntity(at);
                    level.setBlock(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                })
                .thenSucceed();
    }

    /** What a container that nobody opened keeps of its loot: the table and the seed as they are saved; "rolled" once it has none. */
    private static String loot(net.minecraft.server.level.ServerLevel level, BlockPos at) {
        var be = level.getBlockEntity(at);
        if (be == null) return "no container";
        var tag = be.saveWithFullMetadata(level.registryAccess());
        return tag.contains("LootTable") ? tag.get("LootTable") + " " + tag.get("LootTableSeed") : "rolled";
    }

    private static void unopened(net.minecraft.server.level.ServerLevel level, BlockPos at, net.minecraft.world.level.block.Block block, long seed) {
        level.setBlock(at, block.defaultBlockState(), 2);
        level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(),
                "data merge block " + at.getX() + " " + at.getY() + " " + at.getZ() + " {LootTable:\"minecraft:chests/simple_dungeon\"" + (seed == 0 ? "" : ",LootTableSeed:" + seed + "L") + "}");
    }

    /**
     * A container nobody opened comes back from an undo as it was, its loot still to roll: rolled by the undo, it would hold what
     * no player's luck or advancement had a part in. So by every road that writes blocks, and by the undo of an undo.
     */
    @GameTest(template = "floor", batch = "gm_undo_unrolled", timeoutTicks = 30_000)
    public static void anUnopenedContainerComesBackUnrolled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4)), from = at.east(3);
        String xyz = at.getX() + " " + at.getY() + " " + at.getZ(), src = from.getX() + " " + from.getY() + " " + from.getZ();
        String set = String.format(Locale.ROOT, "{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0}", at.getX(), at.getY(), at.getZ());
        List<String> wrong = new java.util.ArrayList<>();
        var steps = h.startSequence();
        for (var block : List.of(net.minecraft.world.level.block.Blocks.CHEST, net.minecraft.world.level.block.Blocks.BARREL,
                net.minecraft.world.level.block.Blocks.DISPENSER, net.minecraft.world.level.block.Blocks.SHULKER_BOX, net.minecraft.world.level.block.Blocks.DECORATED_POT)) {
            for (String road : List.of("build", "setblock " + xyz + " minecraft:stone", "fill " + xyz + " " + xyz + " minecraft:stone", "clone " + src + " " + src + " " + xyz)) {
                long[] change = new long[3];
                String[] was = {null};
                String what = block + " " + road.split(" ")[0];
                steps = steps.thenExecute(() -> {
                    level.setBlock(from, net.minecraft.world.level.block.Blocks.GOLD_BLOCK.defaultBlockState(), 2);
                    unopened(level, at, block, road.startsWith("fill") ? 5 : 0);
                    was[0] = loot(level, at);
                    check(was[0].contains("simple_dungeon"), "unopened: " + was[0]);
                    try {
                        change[0] = road.equals("build") ? gm.dispatch().invoke(GM, "build", params("%s", set)).join().getAsJsonObject().get("change").getAsLong() : command(gm, road);
                    } catch (Exception e) {
                        throw new GameTestAssertException(what + ": " + e);
                    }
                }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "written")).thenExecute(() -> {
                    check(level.getBlockEntity(at) == null, "replaced: " + what);
                    if (spilled(level, at, at) > 0) wrong.add(what + " spilled");
                    change[1] = undone(gm, change[0]);
                }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone")).thenExecute(() -> {
                    if (!loot(level, at).equals(was[0])) wrong.add(what + ", undone: " + loot(level, at));
                    change[2] = undone(gm, change[1]);
                }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone twice")).thenExecute(() -> {
                    if (level.getBlockEntity(at) != null) wrong.add(what + ", the undo's undo left the container");
                    undone(gm, change[2]);
                }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone three times")).thenExecute(() -> {
                    if (!loot(level, at).equals(was[0])) wrong.add(what + ", undone three times: " + loot(level, at));
                    if (spilled(level, at, at) > 0) wrong.add(what + " spilled by an undo");
                    level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(at).inflate(4)).forEach(Entity::discard);
                    level.removeBlockEntity(at);
                    level.setBlock(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                });
            }
        }
        steps.thenExecute(() -> check(wrong.isEmpty(), String.join("; ", wrong))).thenSucceed();
    }

    /** Undoes {@code change} and answers the undo's own change. */
    private static long undone(GmServer gm, long change) {
        try {
            long mark = mark(gm);
            undoAs(gm, Caller.INTERNAL, change);
            return gm.journal().entries(e -> true).stream().mapToLong(e -> e.get("id").getAsLong()).filter(i -> i > mark).max().orElseThrow();
        } catch (Exception e) {
            throw new GameTestAssertException("undo of " + change + ": " + e);
        }
    }

    /**
     * A block built over the same block, as when a plan is built again, holds the data the plan gives it, and its undo what was
     * there before: a chest does not stay emptied (vanilla 1.21.1 hands the data only to a block whose state changed).
     */
    @GameTest(template = "floor", batch = "gm_build_same_block", timeoutTicks = 30_000)
    public static void aBlockBuiltOverTheSameBlockHoldsItsData(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos bread = h.absolutePos(new BlockPos(2, 2, 4)), loot = bread.east(2);
        String set = "{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:%s\"}";
        String chests = set.formatted(bread.getX(), bread.getY(), bread.getZ(), "chest{Items:[{Slot:0b,id:'minecraft:bread',count:%s}]}") + ","
                + set.formatted(loot.getX(), loot.getY(), loot.getZ(), "chest{LootTable:'minecraft:chests/simple_dungeon'}");
        java.util.function.IntConsumer holds = n -> {
            var chest = (net.minecraft.world.Container) level.getBlockEntity(bread);
            check(chest.getItem(0).is(net.minecraft.world.item.Items.BREAD) && chest.getItem(0).getCount() == n, n + " bread: " + chest.getItem(0));
            check(loot(level, loot).contains("simple_dungeon"), "unopened: " + loot(level, loot));
        };
        long[] again = {0};
        gm.dispatch().invoke(GM, "build", params("{\"ops\":[%s],\"wait\":0}", chests.formatted("3"))).join();
        h.startSequence().thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "built")).thenExecute(() -> {
            holds.accept(3);
            try {
                again[0] = gm.dispatch().invoke(GM, "build", params("{\"ops\":[%s],\"wait\":0}", chests.formatted("5"))).join().getAsJsonObject().get("change").getAsLong();
            } catch (Exception e) {
                throw new GameTestAssertException("built again: " + e);
            }
        }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "built again")).thenExecute(() -> {
            holds.accept(5);
            undone(gm, again[0]);
        }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone")).thenExecute(() -> holds.accept(3)).thenSucceed();
    }

    /** Loot the game master lays out waits for whoever opens it: recording the change does not roll it. */
    @GameTest(template = "floor", batch = "gm_undo_loot_laid", timeoutTicks = 30_000)
    public static void lootLaidOutStaysUnrolled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 4)), built = at.east(2), cart = at.east(4);
        long set = command(gm, "setblock " + at.getX() + " " + at.getY() + " " + at.getZ() + " minecraft:chest{LootTable:\"minecraft:chests/simple_dungeon\"}");
        long b = gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:chest{LootTable:'minecraft:chests/simple_dungeon'}\"}],\"wait\":0}",
                built.getX(), built.getY(), built.getZ())).join().getAsJsonObject().get("change").getAsLong();
        long summoned = command(gm, "summon minecraft:chest_minecart " + cart.getX() + " " + cart.getY() + " " + cart.getZ() + " {LootTable:\"minecraft:chests/simple_dungeon\",NoGravity:1b,Tags:[\"lootcart\"]}");
        long full = command(gm, "summon minecraft:chest_minecart " + cart.getX() + " " + cart.getY() + " " + cart.getZ() + " {Items:[{Slot:0b,id:\"minecraft:emerald\",count:3}],NoGravity:1b,Tags:[\"fullcart\"]}");
        List<String> wrong = new java.util.ArrayList<>();
        h.startSequence().thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "built")).thenExecute(() -> {
            if (!loot(level, at).contains("simple_dungeon")) wrong.add("setblock: " + loot(level, at));
            if (!loot(level, built).contains("simple_dungeon")) wrong.add("build: " + loot(level, built));
            var carts = level.getEntities((Entity) null, new AABB(cart).inflate(3), e -> Mc.tags(e).contains("lootcart"));
            check(carts.size() == 1, "one cart: " + carts);
            if (!Mc.savedData(carts.getFirst()).toString().contains("simple_dungeon")) wrong.add("summon: rolled");
            JsonObject r;
            try {
                r = undo(gm, summoned);
                undo(gm, full);
                undo(gm, set);
                undo(gm, b);
            } catch (Exception e) {
                throw new GameTestAssertException("undo: " + e);
            }
            if (r.getAsJsonObject("entities").get("removed").getAsInt() != 1) wrong.add("the cart stays: " + r);
        }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone")).thenExecute(() -> {
            for (BlockPos p : List.of(at, built)) if (!level.getBlockState(p).isAir()) wrong.add("left standing: " + level.getBlockState(p));
            for (BlockPos p : List.of(at, built, cart)) if (spilled(level, p, p) > 0) wrong.add("loot on the ground at " + p);
            level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(built).inflate(6)).forEach(Entity::discard);
            check(wrong.isEmpty(), String.join("; ", wrong));
        }).thenSucceed();
    }

    /** Somebody opened the chest an undo brought back, or took from it: the undo of that undo leaves it to them. */
    @GameTest(template = "floor", batch = "gm_undo_loot_opened", timeoutTicks = 30_000)
    public static void lootSomebodyRolledSinceIsLeft(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        unopened(level, at, net.minecraft.world.level.block.Blocks.CHEST, 5);
        long change = command(gm, "setblock " + at.getX() + " " + at.getY() + " " + at.getZ() + " minecraft:stone");
        long[] back = {0};
        h.startSequence().thenExecute(() -> back[0] = undone(gm, change)).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone")).thenExecute(() -> {
            var chest = (net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity) level.getBlockEntity(at);
            chest.unpackLootTable(null);
            for (int i = 0; i < chest.getContainerSize(); i++) if (!chest.getItem(i).isEmpty()) {
                chest.removeItemNoUpdate(i);
                break;
            }
            undone(gm, back[0]);
        }).thenWaitUntil(() -> check(gm.jobs().active().isEmpty(), "undone twice")).thenExecute(() -> {
            check(level.getBlockEntity(at) instanceof net.minecraft.world.Container c && !c.isEmpty(), "the chest somebody took from stays");
            check(spilled(level, at, at) == 0, "nothing on the ground");
            level.removeBlockEntity(at);
            level.setBlock(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
        }).thenSucceed();
    }

    /**
     * A chest nobody opened still has its loot to roll: a command that replaces it, whichever it is, spills none of it, since
     * the undo brings the chest back with it.
     */
    @GameTest(template = "floor", batch = "gm_undo_loot", timeoutTicks = 200)
    public static void anUnopenedChestSpillsNoLoot(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        String xyz = at.getX() + " " + at.getY() + " " + at.getZ();
        var id = net.minecraft.resources.ResourceLocation.parse("almighty_test:loot_" + at.asLong());
        var file = Mc.templateFile(level.getServer(), id);
        java.nio.file.Files.createDirectories(file.getParent());
        // One block without data and, beside it, one with: vanilla replaces them in two ways.
        net.minecraft.nbt.NbtIo.writeCompressed(net.minecraft.nbt.NbtUtils.addCurrentDataVersion(Mc.parseCompound("{size:[2,1,1],entities:[],"
                + "palette:[{Name:\"minecraft:stone\",id:\"minecraft:stone\"},{Name:\"minecraft:barrel\",id:\"minecraft:barrel\"}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1,nbt:{id:\"minecraft:barrel\"}}]}")), file);
        var steps = h.startSequence();
        for (String c : List.of("setblock " + xyz + " minecraft:stone", "fill " + xyz + " " + xyz + " minecraft:stone", "place template " + id + " " + xyz)) {
            steps = steps.thenExecute(() -> {
                for (BlockPos p : List.of(at, at.east())) {
                    level.setBlock(p, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState(), 2);
                    level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(),
                            "data merge block " + p.getX() + " " + p.getY() + " " + p.getZ() + " {LootTable:\"minecraft:chests/simple_dungeon\",LootTableSeed:5L}");
                }
                try {
                    undo(gm, command(gm, c));
                } catch (Exception e) {
                    throw new GameTestAssertException(c + ": " + e);
                }
                check(spilled(level, at, at) == 0, "no loot on the ground: " + c);
            }).thenWaitUntil(() -> {
                for (BlockPos p : List.of(at, at.east())) {
                    check(level.getBlockEntity(p) instanceof net.minecraft.world.Container chest && !chest.isEmpty(), "the chest with its loot after " + c);
                }
                check(spilled(level, at, at) == 0, "no loot after the undo: " + c);
            });
        }
        // What a function puts there itself and then breaks open lies on the ground: no undo gives that back.
        steps.thenExecute(() -> {
            level.setBlock(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "function", params("{\"lines\":[\"setblock %s minecraft:chest\",\"item replace block %s container.0 with minecraft:emerald\",\"setblock %s minecraft:air destroy\"]}",
                        xyz, xyz, xyz)).join();
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException("function: " + e.getMessage());
            }
            check(level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(at).inflate(2)).stream().anyMatch(e -> e.getItem().is(Items.EMERALD)),
                    "its emerald dropped");
            Mc.templates(level.getServer()).remove(id);
        }).thenSucceed();
    }

    /** {@code execute store … block} writes after its command, where no record follows it: the change says it is partial. */
    @GameTest(template = "floor", batch = "gm_undo_store", timeoutTicks = 100)
    public static void executeStoreBlockLeavesTheChangePartial(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos chest = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(5, 2, 5));
        h.getLevel().setBlockAndUpdate(chest, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
        com.google.gson.JsonArray cmds = new com.google.gson.JsonArray();
        cmds.add(String.format(Locale.ROOT, "setblock %d %d %d minecraft:stone", mark.getX(), mark.getY(), mark.getZ()));
        cmds.add(String.format(Locale.ROOT, "execute store result block %d %d %d LootTableSeed long 1 run seed", chest.getX(), chest.getY(), chest.getZ()));
        JsonObject call = new JsonObject();
        call.add("commands", cmds);
        long before = mark(gm);
        gm.dispatch().invoke(GM, "command", call).join();
        long id = commandChange(gm, before);
        JsonObject d = gm.journal().describe(id);
        check(d.has("unrecorded") && "partial".equals(d.get("undo").getAsString()), "partial: " + d);
        h.getLevel().setBlockAndUpdate(chest, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        h.getLevel().setBlockAndUpdate(mark, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        h.succeed();
    }

    /**
     * The box copy's cost (the journal's record of a block command, CommandRecord): a 64 × 32 × 64 box (131 072
     * positions, the call's volume bound) copied before a command and compared after it. The fill replaces only bedrock
     * (none there; vanilla refuses a fill that size anyway), so it writes nothing and the time measured is the copy's. Logged for the PR; bounded loosely here.
     */
    @GameTest(template = "floor", batch = "gm_undo_box_cost", timeoutTicks = 200)
    public static void boxCopyCost(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos lo = h.absolutePos(new BlockPos(0, 1, 0));
        for (int cx = (lo.getX() >> 4); cx <= ((lo.getX() + 63) >> 4); cx++) {
            for (int cz = (lo.getZ() >> 4); cz <= ((lo.getZ() + 63) >> 4); cz++) h.getLevel().getChunk(cx, cz);
        }
        String fill = String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:air replace minecraft:bedrock", lo.getX(), lo.getY(), lo.getZ(), lo.getX() + 63, lo.getY() + 31, lo.getZ() + 63);
        var server = h.getLevel().getServer();
        var vec = net.minecraft.world.phys.Vec3.atCenterOf(lo);
        long plain = Long.MAX_VALUE, recorded = Long.MAX_VALUE;
        for (int run = 0; run < 5; run++) {
            long t0 = System.nanoTime();
            ua.zentix.almighty.act.CommandRunner.run(server, h.getLevel(), vec, null, List.of(fill), true);
            plain = Math.min(plain, System.nanoTime() - t0);
            Journal.Change c = gm.journal().begin("gm", "test", null);
            try {
                t0 = System.nanoTime();
                Journal.with(c, () -> ua.zentix.almighty.act.CommandRunner.run(server, h.getLevel(), vec, null, List.of(fill), true));
                recorded = Math.min(recorded, System.nanoTime() - t0);
            } finally {
                c.release();
            }
        }
        double ms = (recorded - plain) / 1e6;
        LogUtils.getLogger().info("Almighty journal: copying a box of 131072 positions before and after a command took {} ms (the command alone {} ms)",
                String.format(Locale.ROOT, "%.2f", ms), String.format(Locale.ROOT, "%.2f", plain / 1e6));
        check(ms < 1000, "the box copy costs " + ms + " ms");
        h.succeed();
    }
}
