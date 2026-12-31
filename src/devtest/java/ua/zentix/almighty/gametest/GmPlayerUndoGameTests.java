package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Affected;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.PlayerSnapshot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * What an undo gives back of a player beside their items ({@code audit/PlayerState}): place, game mode, effects,
 * experience, health, food and the ender chest, each only while it is as the change left it.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmPlayerUndoGameTests {
    private GmPlayerUndoGameTests() {}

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

    private static JsonObject undo(GmServer gm, long id) throws Exception {
        return gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
    }

    private static void leave(GameTestHelper h, ServerPlayer... players) {
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    private static void put(GameTestHelper h, ServerPlayer p, BlockPos at) {
        Mc.teleport(p, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 90, 10);
    }

    private static String xyz(BlockPos b) {
        return String.format(Locale.ROOT, "%d %d %d", b.getX(), b.getY(), b.getZ());
    }

    private static String names(JsonObject undone, String list) {
        JsonObject p = undone.getAsJsonArray("players").get(0).getAsJsonObject();
        return p.has(list) ? p.get(list).toString() : "[]";
    }

    /**
     * One change that sends a player away, turns them creative, gives and takes effects, levels, health and a thing in their
     * ender chest is undone as one: all of it is as it was, the time an effect would have run included.
     */
    @UndoCase(kind = "self.state", command = "effect give {p} minecraft:speed 30", self = true)
    @GameTest(template = "floor", batch = "gm_player_undo_all", timeoutTicks = 100)
    public static void aPlayerIsAsTheyWere(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puall", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), to = h.absolutePos(new BlockPos(9, 2, 9));
            put(h, p, from);
            p.setGameMode(GameType.SURVIVAL);
            p.addEffect(new MobEffectInstance(Gt.JUMP, 600, 1));
            p.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0));
            p.setExperienceLevels(12);
            p.experienceProgress = 0.5F;
            p.setHealth(9);
            p.getEnderChestInventory().setItem(4, new ItemStack(Items.EMERALD, 3));
            long id = command(gm, "tp puall " + xyz(to), "damage puall 4 minecraft:out_of_world", "gamemode creative puall", "effect clear puall minecraft:jump_boost",
                    "effect give puall minecraft:glowing 60", "xp add puall 30 levels", "xp add puall 11 points",
                    "item replace entity puall enderchest.4 with minecraft:stone");
            check(p.blockPosition().equals(to) && p.isCreative() && !p.hasEffect(Gt.JUMP) && p.experienceLevel >= 42
                    && p.getHealth() == 5 && p.getEnderChestInventory().getItem(4).is(Items.STONE), "all of it was done");
            JsonObject r = undo(gm, id);
            String all = r + " " + p.position() + " " + p.getActiveEffects() + " " + p.experienceLevel + "+" + p.experienceProgress;
            check(p.blockPosition().equals(from) && Math.abs(p.getYRot() - 90) < 0.01, "back where they stood, facing the same way: " + all);
            check(p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "their mode: " + all);
            check(p.hasEffect(Gt.JUMP) && p.getEffect(Gt.JUMP).getAmplifier() == 1 && p.getEffect(Gt.JUMP).getDuration() == 600, "the effect taken: " + all);
            check(p.hasEffect(MobEffects.GLOWING) && p.getEffect(MobEffects.GLOWING).getDuration() == 100, "the effect made longer: " + all);
            check(p.experienceLevel == 12 && Math.abs(p.experienceProgress - 0.5F) < 0.02, "their levels: " + all);
            check(r.getAsJsonObject("report").get("moved").toString().equals("[\"puall\"]"), "whom it moved: " + r);
            check(p.getHealth() == 9, "health: " + p.getHealth());
            check(p.getEnderChestInventory().getItem(4).is(Items.EMERALD) && p.getEnderChestInventory().getItem(4).getCount() == 3, "the ender chest");
            check(names(r, "kept").equals("[]") && gm.journal().describe(id).has("undone_by"), "nothing left, marked undone: " + all);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** What changed since stays, and the answer names it: they walked off, were given a stronger effect, changed mode, spent the levels. */
    @GameTest(template = "floor", batch = "gm_player_undo_since", timeoutTicks = 100)
    public static void whatChangedSinceStays(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pusince", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), to = h.absolutePos(new BlockPos(9, 2, 9)), off = to.east(17);
            put(h, p, from);
            p.setGameMode(GameType.SURVIVAL);
            long id = command(gm, "tp pusince " + xyz(to), "gamemode creative pusince", "effect give pusince minecraft:glowing 60", "xp add pusince 5 levels");
            put(h, p, off);
            p.setGameMode(GameType.ADVENTURE);
            p.addEffect(new MobEffectInstance(MobEffects.GLOWING, 6000, 0));
            p.giveExperienceLevels(-3);
            JsonObject r = undo(gm, id);
            check(p.blockPosition().equals(off) && p.gameMode.getGameModeForPlayer() == GameType.ADVENTURE && p.hasEffect(MobEffects.GLOWING)
                    && p.experienceLevel == 2, "all of it stays: " + p.position() + " " + p.experienceLevel + " " + r);
            for (String what : new String[] {"place", "game mode", "effect minecraft:glowing", "experience"}) {
                check(names(r, "kept").contains("\"" + what + "\""), "named: " + what + ": " + r);
            }
            check(r.getAsJsonObject("report").getAsJsonObject("kept").get("player_parts").getAsInt() == 4, "counted: " + r);
            check(!r.getAsJsonObject("report").has("moved"), "nobody was moved: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * Of an amount only the change's own part goes: points earned since stay, health lost since is not given back, and taking a
     * healing back never kills. A few steps from where they were sent is still there; an effect that ran out is as before.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_own", timeoutTicks = 100)
    public static void onlyTheChangesOwnPartGoes(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puown", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), to = h.absolutePos(new BlockPos(9, 2, 9));
            put(h, p, from);
            p.setHealth(10);
            long id = command(gm, "xp add puown 100 points", "tp puown " + xyz(to), "effect give puown minecraft:glowing 60", "damage puown 4 minecraft:out_of_world");
            check(p.getHealth() == 6, "hurt: " + p.getHealth());
            p.giveExperiencePoints(20);
            put(h, p, to.east(3));
            p.removeEffect(MobEffects.GLOWING);
            p.setHealth(5);
            JsonObject r = undo(gm, id);
            // 20 points: two levels (7 + 9) and 4 of 11.
            check(p.experienceLevel == 2 && Math.abs(p.experienceProgress - 4 / 11F) < 0.01, "the 20 earned stay: " + p.experienceLevel + "+" + p.experienceProgress);
            check(p.blockPosition().equals(from) && p.getHealth() == 9 && names(r, "kept").equals("[]"), "place and health: " + p.position() + " " + p.getHealth() + " " + r);

            // Undoing that undo hurts them again, unless that would kill now.
            p.setHealth(3);
            JsonObject k = GmGameTests.now(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", gm.journal().describe(id).get("undone_by").getAsLong()))).getAsJsonObject();
            check(p.isAlive() && p.getHealth() == 3 && names(k, "kept").contains("health"), "never killed by an undo: " + p.getHealth() + " " + k);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * The state is kept whatever changed it (food by a mod's command, say): taking it back leaves what was eaten since. An
     * effect that acts at once does so after its command, so an undo leaves the health and says so.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_food", timeoutTicks = 100)
    public static void foodGoesBackAndAHealingSaysItStays(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pufood", UUID.randomUUID());
        try {
            p.getFoodData().setFoodLevel(6);
            p.getFoodData().setSaturation(1);
            Journal.Change c = gm.journal().begin("gm", "command", null);
            long id = c.id;
            PlayerSnapshot.around(h.getLevel().getServer(), c, List.of(p), () -> {
                p.getFoodData().setFoodLevel(16);
                p.getFoodData().setSaturation(5);
                return 0;
            });
            c.release();
            p.getFoodData().setFoodLevel(18);
            undo(gm, id);
            check(p.getFoodData().getFoodLevel() == 8 && p.getFoodData().getSaturationLevel() == 1, "food: " + p.getFoodData().getFoodLevel() + " " + p.getFoodData().getSaturationLevel());

            long heal = command(gm, "effect give pufood minecraft:instant_health 1 0");
            check("partial".equals(gm.journal().describe(heal).get("undo").getAsString()), "a healing is partial: " + gm.journal().describe(heal));
            p.removeEffect(Gt.HEAL);
            JsonObject r = undo(gm, heal);
            check(names(r, "kept").contains("effect minecraft:instant_health"), "it says so: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** Sent twice in one change they go back to where the first found them; undoing the undo sends them there again. */
    @GameTest(template = "floor", batch = "gm_player_undo_twice", timeoutTicks = 100)
    public static void aChangeGoesBackAsOneAndForthAgain(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "putwice", UUID.randomUUID()), to = player(h, "putarget", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), one = h.absolutePos(new BlockPos(9, 2, 9)), two = h.absolutePos(new BlockPos(13, 2, 3));
            put(h, p, from);
            put(h, to, two);
            // The second runs as the player and names only where they go.
            long id = command(gm, "tp putwice " + xyz(one), "execute as putwice run tp putarget", "xp add putwice 5 levels", "xp add putwice 5 levels");
            check(p.blockPosition().equals(two) && p.experienceLevel == 10, "sent: " + p.position());
            undo(gm, id);
            check(p.blockPosition().equals(from) && p.experienceLevel == 0, "back as one: " + p.position() + " " + p.experienceLevel);
            long back = gm.journal().describe(id).get("undone_by").getAsLong();
            JsonObject again = GmGameTests.now(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", back))).getAsJsonObject();
            check(p.blockPosition().equals(two) && p.experienceLevel == 10, "and there again: " + p.position() + " " + again);
        } finally {
            leave(h, p, to);
        }
        h.succeed();
    }

    /** Someone goes back only once the blocks are back: the floor the change took away is under them again. */
    @GameTest(template = "floor", batch = "gm_player_undo_floor", timeoutTicks = 400)
    public static void theFloorIsBackBeforeThePlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pufloor", UUID.randomUUID());
        BlockPos from = h.absolutePos(new BlockPos(2, 5, 2)), to = h.absolutePos(new BlockPos(9, 2, 9));
        h.setBlock(new BlockPos(2, 4, 2), Blocks.GLASS);
        put(h, p, from);
        p.setGameMode(GameType.SURVIVAL);
        long id = command(gm, "tp pufloor " + xyz(to), "gamemode spectator pufloor", "setblock " + xyz(from.below()) + " minecraft:air");
        JsonObject r = undo(gm, id);
        boolean[] early = {false};
        h.onEachTick(() -> early[0] |= p.blockPosition().equals(from) && !h.getLevel().getBlockState(from.below()).is(Blocks.GLASS)
                // Nor is flight taken from them before they are there.
                || !p.isSpectator() && !p.blockPosition().equals(from));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by"), "still going back: " + r);
            check(h.getLevel().getBlockState(from.below()).is(Blocks.GLASS) && p.blockPosition().equals(from) && !p.isSpectator() && !early[0], "floor and player: " + p.position() + " " + early[0]);
            JsonArray jobs = r.getAsJsonArray("jobs");
            check(gm.jobs().get(jobs.get(jobs.size() - 1).getAsLong()).describe().toString().contains("\"back\":[\"place\",\"game mode\"]"), "said so");
            leave(h, p);
        });
    }

    /**
     * Whose word is needed follows what comes back: below the owner a gift of levels runs at once, as an item does. A
     * move, a mode, levels taken and every effect on another player, a helpful one too, still ask the owner: an undo ends the effect, not what
     * it did to them while it lasted.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_asks", timeoutTicks = 200)
    public static void whatComesBackInPartStillAsks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer alex = player(h, "puask", UUID.randomUUID()), artem = player(h, "puowner", owner), bob = player(h, "pubob", UUID.randomUUID());
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            for (ServerPlayer x : new ServerPlayer[] {alex, bob}) put(h, x, h.absolutePos(new BlockPos(4, 2, 4)));
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "levels for bob"),
                    "xp add pubob 3 levels"))) && bob.experienceLevel == 3, "a gift runs at once");
            bob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 600, 0));
            for (String c : new String[] {"effect give pubob minecraft:speed 30", "effect give pubob minecraft:speed 30 200", "effect give pubob minecraft:jump_boost infinite 1", "xp add pubob -2 levels",
                    "effect give pubob minecraft:instant_health 1", "tp pubob " + xyz(h.absolutePos(new BlockPos(5, 2, 5))), "gamemode adventure pubob", "effect clear pubob"}) {
                var asked = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "do it"), c));
                // 429: it asks too, but their first three questions still wait.
                check(asked.status() == 202 || asked.status() == 403 || asked.status() == 429 && asked.getMessage().contains("questions waiting"), c + " did not ask: " + asked.status() + " " + asked.getMessage());
            }
            check(!bob.hasEffect(Gt.SPEED) && bob.hasEffect(MobEffects.GLOWING) && bob.experienceLevel == 3, "nothing was done");
        } finally {
            GmDecideGameTests.restore(h, gm, before);
            leave(h, alex, artem, bob);
        }
        h.succeed();
    }

    /**
     * Half a trade is never undone: levels and items are one plan, whichever of them was given and whichever taken, and whoever has it.
     * A gift that is gone, or whose player is away, keeps what was taken where it went; the answer counts it as held.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_trade", timeoutTicks = 100)
    public static void halfATradeIsNeverUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer ann = player(h, "putrade", UUID.randomUUID()), ben = player(h, "putrader", UUID.randomUUID());
        try {
            // Levels for diamonds: the levels are spent.
            ann.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
            long id = command(gm, "xp add putrade 5 levels", "clear putrade minecraft:diamond");
            ann.giveExperienceLevels(-3);
            JsonObject r = undo(gm, id);
            check(ann.getInventory().getItem(3).isEmpty() && ann.experienceLevel == 2, "levels spent, diamonds stay taken: " + r);
            check(r.getAsJsonArray("players").get(0).getAsJsonObject().get("held").getAsInt() == 1, "said: " + r);
            // Diamonds for levels: the diamonds are gone.
            ann.setExperienceLevels(20);
            id = command(gm, "xp add putrade -10 levels", "give putrade minecraft:diamond 5");
            check(ann.experienceLevel == 10, "taken");
            ann.getInventory().clearContent();
            r = undo(gm, id);
            check(ann.experienceLevel == 10 && names(r, "kept").contains("experience"), "diamonds gone, levels stay taken: " + ann.experienceLevel + " " + r);
            check(r.getAsJsonArray("players").get(0).getAsJsonObject().get("held").getAsInt() == 1, "said: " + r);
            // Both are there: both go back.
            id = command(gm, "xp add putrade -10 levels", "give putrade minecraft:diamond 5");
            r = undo(gm, id);
            check(ann.experienceLevel == 10 && ann.getInventory().isEmpty(), "a whole trade goes back: " + ann.experienceLevel + " " + r);
            // Another player got the levels and is away.
            ann.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
            id = command(gm, "clear putrade minecraft:diamond", "xp add putrader 5 levels");
            leave(h, ben);
            r = undo(gm, id);
            check(ann.getInventory().isEmpty() && r.has("incomplete"), "the other half is away: " + r);
        } finally {
            leave(h, ann, ben);
        }
        h.succeed();
    }

    /**
     * The same over two undos, when one of them is away for the first: what is held waits with them, and a gift that was gone then keeps the
     * other half taken later too. For levels and for items, whichever of the two is away.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_trade_later", timeoutTicks = 100)
    public static void aTradeIsWholeOverTwoUndos(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID annId = UUID.randomUUID(), benId = UUID.randomUUID();
        for (boolean items : new boolean[] {false, true}) {
            for (boolean spent : new boolean[] {false, true}) {
                String of = (items ? "diamonds" : "levels") + (spent ? ", spent" : ", kept") + ": ";
                ServerPlayer ann = player(h, "pupayer", annId), ben = player(h, "pupayee", benId);
                try {
                    for (ServerPlayer p : List.of(ann, ben)) {
                        p.getInventory().clearContent();
                        p.setExperienceLevels(0);
                    }
                    if (items) ann.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 10));
                    else ann.setExperienceLevels(10);
                    long id = items ? command(gm, "clear pupayer minecraft:diamond", "give pupayee minecraft:diamond 10") : command(gm, "xp add pupayer -10 levels", "xp add pupayee 10 levels");
                    if (spent) {
                        // Ben has none left, and Ann is away.
                        ben.getInventory().clearContent();
                        ben.setExperienceLevels(0);
                        leave(h, ann);
                    } else {
                        // Ben has all of it, and is away.
                        leave(h, ben);
                    }
                    JsonObject r = undo(gm, id);
                    check(r.has("incomplete") && !gm.journal().describe(id).has("undone_by"), of + "still to undo: " + r);
                    if (spent) ann = player(h, "pupayer", annId);
                    else {
                        ben = player(h, "pupayee", benId);
                        // As he left: on 26.x a stand-in player comes without what was saved of him.
                        if (items) ben.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 10));
                        else ben.setExperienceLevels(10);
                    }
                    int had = held(ann, items) + held(ben, items);
                    check(had == (spent ? 0 : 10), of + "nothing moved in the first: " + had + " " + r);
                    r = undo(gm, id);
                    check(held(ann, items) == (spent ? 0 : 10) && held(ben, items) == 0, of + held(ann, items) + " and " + held(ben, items) + " " + r);
                } finally {
                    leave(h, ann, ben);
                }
            }
        }
        h.succeed();
    }

    /** Without the mod's own marks. */
    private static java.util.Set<String> tags(ServerPlayer p) {
        return Mc.tags(p).stream().filter(t -> !t.startsWith("almighty.")).collect(java.util.stream.Collectors.toSet());
    }

    private static int held(ServerPlayer p, boolean items) {
        return items ? p.getInventory().countItem(Items.DIAMOND) : p.experienceLevel;
    }

    /** Whoever restores their own things gives back what they were paid for them, once: a full undo later takes nothing twice. */
    @GameTest(template = "floor", batch = "gm_player_undo_paid", timeoutTicks = 100)
    public static void aRestoreGivesBackThePay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pupaid", UUID.randomUUID());
        try {
            p.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
            long id = command(gm, "xp add pupaid 5 levels", "clear pupaid minecraft:diamond");
            gm.undo().revert(id, null, null, 0, Affected.one(gm, p, id).part()).join();
            check(p.experienceLevel == 0 && p.getInventory().getItem(3).getCount() == 5, "diamonds for levels: " + p.experienceLevel);
            p.setExperienceLevels(7);
            undo(gm, id);
            check(p.experienceLevel == 7 && p.getInventory().getItem(3).getCount() == 5, "nothing twice: " + p.experienceLevel);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** Where somebody built since, nobody is put into the blocks. */
    @GameTest(template = "floor", batch = "gm_player_undo_walled", timeoutTicks = 100)
    public static void nobodyIsPutIntoAWall(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puwalled", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), to = h.absolutePos(new BlockPos(9, 2, 9));
            put(h, p, from);
            long id = command(gm, "tp puwalled " + xyz(to));
            h.setBlock(new BlockPos(2, 2, 2), Blocks.STONE);
            JsonObject r = undo(gm, id);
            check(p.blockPosition().equals(to) && names(r, "kept").contains("place"), "they stay where they are: " + p.position() + " " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** A player's own effect is not taken for the change's, and a weaker one the taken effect hid comes back under it. */
    @GameTest(template = "floor", batch = "gm_player_undo_effects", timeoutTicks = 100)
    public static void effectsAreToldApart(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pueffect", UUID.randomUUID());
        try {
            long id = command(gm, "effect give pueffect minecraft:glowing 60");
            // Milk, then a potion of their own, shorter than what was given.
            p.removeEffect(MobEffects.GLOWING);
            p.addEffect(new MobEffectInstance(MobEffects.GLOWING, 600, 0));
            JsonObject r = undo(gm, id);
            check(p.hasEffect(MobEffects.GLOWING) && names(r, "kept").contains("effect minecraft:glowing"), "their own potion stays: " + r);

            p.addEffect(new MobEffectInstance(Gt.JUMP, 6000, 0));
            p.addEffect(new MobEffectInstance(Gt.JUMP, 600, 1));
            String was = saved(p);
            check(was.contains("hidden_effect"), "one hides the other: " + was);
            id = command(gm, "effect clear pueffect minecraft:jump_boost");
            undo(gm, id);
            check(saved(p).equals(was), "both are back: " + saved(p) + ", were " + was);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    private static String saved(ServerPlayer p) {
        return MobEffectInstance.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, p.getEffect(Gt.JUMP)).getOrThrow().toString();
    }

    /** A rule that does something to a player each tick fills no journal: after the first few times all of it is one record, undone as one. */
    @GameTest(template = "floor", batch = "gm_player_undo_often", timeoutTicks = 100)
    public static void manyTimesAreAFewRecords(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puoften", UUID.randomUUID());
        try {
            var server = h.getLevel().getServer();
            Journal.Change c = gm.journal().begin("gm", "command", null);
            for (int i = 0; i < 200; i++) {
                PlayerSnapshot.around(server, c, List.of(p), () -> {
                    p.giveExperiencePoints(3);
                    p.getInventory().add(new ItemStack(Items.DIAMOND));
                    return 0;
                });
            }
            c.release();
            int records = gm.journal().read(c.id, t -> Blocks.AIR.defaultBlockState()).players().size();
            check(records == 17, "the first few as they happen, the rest as one: " + records);
            undo(gm, c.id);
            check(p.experienceLevel == 0 && p.experienceProgress == 0 && p.getInventory().isEmpty(), "all of it went: " + p.experienceLevel + " " + p.getInventory().getItem(0));
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * A tag on another player runs without a question where others.take is theirs, and an undo takes it off (or puts it back on);
     * who changed it since has settled it. Without others.take it stays refused.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_tags", timeoutTicks = 100)
    public static void aTagRunsAndComesOff(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer alex = player(h, "putagger", UUID.randomUUID()), bob = player(h, "putagged", UUID.randomUUID());
        try {
            GmDecideGameTests.byEffect(h, gm, "creative-friends", owner);
            bob.addTag("old");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "teams"),
                    "tag putagged add red", "tag putagged add blue", "tag putagged remove old"))), "tags run at once");
            long id = gm.journal().list(1, e -> e.get("method").getAsString().equals("command")).get(0).getAsJsonObject().get("id").getAsLong();
            check(tags(bob).equals(java.util.Set.of("red", "blue")), "tagged: " + tags(bob));
            bob.removeTag("blue");
            bob.addTag("own");
            gm.undo().typed(id, true).join();
            check(tags(bob).equals(java.util.Set.of("old", "own")), "off, back on, and their own stays: " + tags(bob));

            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            var no = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "teams again"), "tag putagged add red"));
            check(no.status() == 403 && !Mc.tags(bob).contains("red"), "not theirs to do: " + no.status() + " " + no.getMessage());
        } finally {
            GmDecideGameTests.restore(h, gm, before);
            leave(h, alex, bob);
        }
        h.succeed();
    }

    /** A fall they are in when they are fetched back ends there, not on that floor. */
    @GameTest(template = "floor", batch = "gm_player_undo_fall", timeoutTicks = 100)
    public static void aFallEndsWithTheWayBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pufall", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(2, 2, 2));
            put(h, p, from);
            long id = command(gm, "tp pufall " + xyz(from.above(200)));
            put(h, p, from.above(100));
            p.fallDistance = 100;
            undo(gm, id);
            check(p.blockPosition().equals(from) && p.fallDistance == 0, "back, and not falling: " + p.position() + " " + p.fallDistance);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * What a player may restore for themselves is their things, never their state: an owner's word about their mode, place or
     * levels stands. A full undo still gives the state back, once, whatever they restored before.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_victim", timeoutTicks = 100)
    public static void aRestoreGivesNoStateBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puvictim", UUID.randomUUID());
        try {
            p.setGameMode(GameType.CREATIVE);
            p.setExperienceLevels(20);
            long only = command(gm, "gamemode survival puvictim");
            check(Affected.one(gm, p, only) == null, "a change of their mode alone is not theirs to restore");
            p.setGameMode(GameType.CREATIVE);
            p.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
            long id = command(gm, "gamemode survival puvictim", "xp add puvictim -10 levels", "clear puvictim minecraft:diamond");
            Affected.Entry mine = Affected.one(gm, p, id);
            check(mine != null, "their diamonds are theirs to restore");
            gm.undo().revert(id, null, null, 0, mine.part()).join();
            check(GmGameTests.count(p, Items.DIAMOND) == 5 && !p.isCreative() && p.experienceLevel == 10, "the diamonds, and nothing else: " + p.experienceLevel);
            undo(gm, id);
            check(GmGameTests.count(p, Items.DIAMOND) == 5 && p.isCreative() && p.experienceLevel == 20, "the undo gives the rest: " + p.experienceLevel);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** What an undo could not finish is finished by the next one, and nothing is taken twice: here a friend is offline with their diamonds. */
    @GameTest(template = "floor", batch = "gm_player_undo_again", timeoutTicks = 100)
    public static void aSecondUndoTakesNothingTwice(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "puagain", UUID.randomUUID()), away = player(h, "puaway", UUID.randomUUID());
        try {
            p.setExperienceLevels(20);
            long id = command(gm, "xp add puagain 10 levels", "give puaway minecraft:diamond 2");
            leave(h, away);
            JsonObject r = undo(gm, id);
            check(p.experienceLevel == 20 && r.has("incomplete") && !gm.journal().describe(id).has("undone_by"), "one is away: " + r);
            undo(gm, id);
            check(p.experienceLevel == 20, "taken once: " + p.experienceLevel);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * A member who was creative for a while and may not take that mode is not put back into it by undoing their own request,
     * by the agent, by typing it or by a click; an operator's undo does it.
     */
    @GameTest(template = "floor", batch = "gm_player_undo_lost_right", timeoutTicks = 2000)
    public static void aLostModeStaysLost(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer alex = player(h, "pulost", UUID.randomUUID()), artem = player(h, "pulostown", owner);
        var server = h.getLevel().getServer();
        long[] typed = new long[2];
        Runnable end = () -> {
            GmDecideGameTests.restore(h, gm, before);
            leave(h, alex, artem);
        };
        try {
            GmDecideGameTests.byEffect(h, gm, "public", owner);
            check(!gm.gate().allows("gm", alex.getUUID(), "self.creative"), "the profile does not give it");
            long asked = event(h, gm, alex);
            String t = GmDecideGameTests.ticket(h, gm, alex, "undo that");
            JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0,\"for\":\"%s\"}", asked, t)).join().getAsJsonObject();
            check(!alex.isCreative() && alex.experienceLevel == 7 && names(r, "kept").contains("game mode"), "the levels, not the mode: " + r);
            typed[0] = event(h, gm, alex);
            server.getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "almighty undo " + typed[0]);
        } catch (Exception | Error e) {
            end.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.journal().describe(typed[0]).has("undone_by"), "their own undo has not run"))
                .thenExecute(() -> {
                    check(!alex.isCreative() && alex.experienceLevel == 7, "typed by them: " + alex.gameMode.getGameModeForPlayer() + " " + alex.experienceLevel);
                    typed[1] = event(h, gm, alex);
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "almighty undo " + typed[1]);
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.journal().describe(typed[1]).has("undone_by"), "the console's undo has not run"))
                .thenExecute(() -> {
                    boolean back = alex.isCreative();
                    end.run();
                    check(back, "the console gives the mode back");
                })
                .thenSucceed();
    }

    /** A change as their own request would make it: from creative to survival, from 7 levels to 3. */
    private static long event(GameTestHelper h, GmServer gm, ServerPlayer p) {
        p.setGameMode(GameType.CREATIVE);
        p.setExperienceLevels(7);
        Journal.Change c = gm.journal().begin("gm", "command", p.getUUID());
        PlayerSnapshot.around(h.getLevel().getServer(), c, List.of(p), () -> {
            p.setGameMode(GameType.SURVIVAL);
            p.setExperienceLevels(3);
            return 0;
        });
        c.release();
        return c.id;
    }
}
