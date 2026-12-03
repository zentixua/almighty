package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.Effect;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * E3.8 (ADR-2): {@code undoable} in the effect tables is tested data. Every kind some entry or default marks
 * {@code journal} has a GameTest that performs a command of that kind and reverts it ({@link UndoCase} on the test;
 * the kinds the older undo tests already cover are marked there), and {@link #everyJournalKindHasATest} fails when one
 * is missing or a marked command is not that kind. The tests here cover the kinds no older test did. Each runs its
 * command as the GM (the undo is the same whoever asked); the kind is read for the player's own request by the coverage
 * test. Every revert result says what it restored, kept and missed ({@code report}).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmUndoKindGameTests {
    private GmUndoKindGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The test classes whose methods may carry {@link UndoCase}. */
    private static final List<Class<?>> CLASSES = List.of(GmUndoKindGameTests.class, GmUndoGameTests.class, GmJournalGameTests.class,
            GmBlastGameTests.class);

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** A GM command call, run at once on the server thread: its result and its change id. */
    private static JsonArray command(GmServer gm, String... commands) throws Exception {
        JsonArray a = new JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        JsonArray r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray();
        for (JsonElement e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return r;
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    private static JsonObject undo(GmServer gm, long id) throws Exception {
        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
        check(r.has("report"), "the revert says what it restored, kept and missed: " + r);
        return r;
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

    private static long restoredParts(JsonObject undo) {
        JsonObject restored = undo.getAsJsonObject("report").getAsJsonObject("restored");
        return restored.has("player_parts") ? restored.get("player_parts").getAsLong() : 0;
    }

    /**
     * The check CI runs (ADR-2): every kind the live effect tables mark journal (but {@code read}, which changes
     * nothing) has a marked GameTest, and every marked command is read as its kind with {@code undoable: journal}.
     */
    @GameTest(template = "floor", batch = "gm_undo_kinds_covered")
    public static void everyJournalKindHasATest(GameTestHelper h) {
        GmServer gm = gm(h);
        Set<String> journal = new TreeSet<>(gm.effects().table().journalKinds().keySet());
        journal.remove(Effect.READ);
        journal.remove("others.observe");   // a read of another player: nothing to undo (G78)
        check(journal.contains("blocks") && journal.size() > 5, "the shipped table marks kinds journal: " + journal);
        String name = "e38cover";
        ServerPlayer p = player(h, name, UUID.randomUUID());
        Map<String, List<String>> covered = new TreeMap<>();
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            CommandSourceStack source = h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()).withPosition(Vec3.atBottomCenterOf(at));
            for (Class<?> c : CLASSES) {
                for (Method m : c.getDeclaredMethods()) {
                    UndoCase[] cases = m.getAnnotationsByType(UndoCase.class);
                    if (cases.length == 0) continue;
                    check(m.isAnnotationPresent(GameTest.class), c.getSimpleName() + "." + m.getName() + " is marked but is not a GameTest");
                    for (UndoCase u : cases) {
                        String cmd = u.command().replace("{p}", name);
                        Effect e = gm.effects().read(source, List.of(cmd), u.self() ? p.getUUID() : null).get(0);
                        String where = c.getSimpleName() + "." + m.getName() + ": " + cmd + " → " + e.plain();
                        check(e.kinds().contains(u.kind()), where + " is not " + u.kind());
                        check("journal".equals(e.undoable()), where + " is not journal: " + e.undoable());
                        covered.computeIfAbsent(u.kind(), k -> new java.util.ArrayList<>()).add(c.getSimpleName() + "." + m.getName());
                    }
                }
            }
        } finally {
            leave(h, p);
        }
        Set<String> missing = new TreeSet<>(journal);
        missing.removeAll(covered.keySet());
        check(missing.isEmpty(), "kinds marked journal with no GameTest that performs and reverts them: " + missing
                + " (where: " + gm.effects().table().journalKinds() + "); add one marked @UndoCase or mark the kind partial or none");
        h.succeed();
    }

    /**
     * What the journal does not record is never called journal: a player's ender chest, a harmful effect raised to {@code others.harm} (the damage stays), a border setting other
     * than its center and size.
     */
    @GameTest(template = "floor", batch = "gm_undo_kinds_not_journal")
    public static void whatTheJournalCannotRestoreIsNotJournal(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38not", UUID.randomUUID());
        net.minecraft.world.entity.Entity pig = h.spawn(Gt.PIG, new BlockPos(3, 2, 3));
        pig.setCustomName(net.minecraft.network.chat.Component.literal("e38rex"));
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            CommandSourceStack source = h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()).withPosition(Vec3.atBottomCenterOf(at));
            Map<String, String> expected = new java.util.LinkedHashMap<>();
            expected.put("tp e38not ~ ~ ~", "journal");
            // G53: a named mob moved is kept whole before the command and put back.
            expected.put("tp @e[name=e38rex] ~ ~ ~", "journal");
            expected.put("item replace entity e38not enderchest.0 with minecraft:stone", "partial");
            // 26.3's item command takes a slot source, which the reader does not resolve: partial there.
            //? if >=26.3 {
            /*expected.put("item replace entity e38not hotbar.0 with minecraft:stone", "partial");
            *///?} else {
            expected.put("item replace entity e38not hotbar.0 with minecraft:stone", "journal");
            //?}
            expected.put("effect give e38not minecraft:slowness 10", "journal");
            expected.put("effect give e38not minecraft:wither 60 2", "none");
            expected.put("worldborder damage amount 5", "none");
            expected.put("worldborder set 1000", "journal");
            for (var e : expected.entrySet()) {
                Effect read = gm.effects().read(source, List.of(e.getKey()), null).get(0);
                check(e.getValue().equals(read.undoable()), e.getKey() + " → " + read.plain() + ", expected undo: " + e.getValue());
            }
        } finally {
            pig.discard();
            leave(h, p);
        }
        h.succeed();
    }

    /** An entity by tag in the test area. */
    private static net.minecraft.world.entity.Entity tagged(GameTestHelper h, String tag) {
        var box = new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(5, 3, 5))).inflate(8);
        for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.Entity.class, box)) if (Mc.tags(e).contains(tag)) return e;
        return null;
    }

    /** A pig standing still, tagged, placed by the test (no GM change made it). */
    private static net.minecraft.world.entity.Entity pig(GameTestHelper h, BlockPos at, String tag) {
        var pig = h.spawn(Gt.PIG, at);
        pig.setNoAi(true);
        pig.addTag(tag);
        return pig;
    }

    /**
     * G53 (VISION principle 5): entities a GM command moved or rewrote come back with one undo. A pig teleported goes
     * back to its place; a pig whose data, attribute, effect, armour slot and tags the change rewrote is itself again,
     * under its own UUID. A command that only reads entities records nothing.
     */
    @UndoCase(kind = "spawn", command = "data merge entity @e[tag=g53none,limit=1] {Silent:1b}")
    @GameTest(template = "floor", batch = "gm_undo_kind_entities", timeoutTicks = 100)
    public static void movedAndRewrittenEntitiesComeBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var a = pig(h, new BlockPos(2, 2, 2), "g53a");
        var b = pig(h, new BlockPos(6, 2, 6), "g53b");
        UUID ua = a.getUUID(), ub = b.getUUID();
        Vec3 from = a.position();
        BlockPos to = h.absolutePos(new BlockPos(9, 2, 2));
        //? if >=26.1 {
        /*String armor = "minecraft:armor";
        *///?} else {
        String armor = "minecraft:generic.armor";
        //?}
        try {
            long before = gm.journal().list(1).size() == 0 ? 0 : newest(gm);
            command(gm, "data get entity @e[tag=g53a,limit=1]");
            check((gm.journal().list(1).size() == 0 ? 0 : newest(gm)) == before, "a read records no change");
            command(gm, String.format(Locale.ROOT, "tp @e[tag=g53a] %d %d %d", to.getX(), to.getY(), to.getZ()),
                    "data merge entity @e[tag=g53b,limit=1] {Invulnerable:1b,Silent:1b}",
                    "attribute @e[tag=g53b,limit=1] " + armor + " base set 5",
                    "effect give @e[tag=g53b] minecraft:slowness 100 1",
                    "item replace entity @e[tag=g53b] armor.head with minecraft:diamond_helmet",
                    "tag @e[tag=g53b] add g53x");
            long id = newest(gm);
            check(a.blockPosition().equals(to), "moved: " + a.blockPosition());
            var lb = (net.minecraft.world.entity.LivingEntity) b;
            check(b.isInvulnerable() && b.isSilent() && !lb.getActiveEffects().isEmpty() && Mc.tags(b).contains("g53x")
                    && lb.getAttributeBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR) == 5
                    && !lb.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty(), "rewritten");
            check(gm.journal().list(1).get(0).getAsJsonObject().get("moved").getAsInt() == 2, "two entities in the change: " + gm.journal().list(1));
            JsonObject r = undo(gm, id);
            var back = h.getLevel().getEntity(ua);
            check(back != null && back.position().distanceTo(from) < 0.01, "the moved pig is back at " + from + ": "
                    + (back == null ? null : back.position()) + " " + r);
            var nb = h.getLevel().getEntity(ub);
            check(nb instanceof net.minecraft.world.entity.LivingEntity && !nb.isRemoved(), "the rewritten pig stands under its own UUID: " + r);
            var ln = (net.minecraft.world.entity.LivingEntity) nb;
            check(!nb.isInvulnerable() && !nb.isSilent() && ln.getActiveEffects().isEmpty() && !Mc.tags(nb).contains("g53x")
                    && Mc.tags(nb).contains("g53b") && ln.getAttributeBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR) == 0
                    && ln.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty(), "the rewritten pig is itself again: " + Mc.saveEntity(nb));
            JsonObject restored = r.getAsJsonObject("report").getAsJsonObject("restored");
            check(restored.has("entities_moved") && restored.get("entities_moved").getAsInt() == 2, "reported: " + r);
            check(gm.effects().read(h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()),
                    List.of("tp @e[tag=g53b] ~ ~ ~"), null).get(0).undoable().equals("journal"), "an entity's move reads journal");
        } finally {
            for (String t : List.of("g53a", "g53b")) {
                var e = tagged(h, t);
                if (e != null) e.discard();
            }
        }
        h.succeed();
    }

    /** G53: an entity changed since the change (a tag someone added) is kept as it is, and the undo says so. */
    @GameTest(template = "floor", batch = "gm_undo_kind_entities_kept", timeoutTicks = 100)
    public static void anEntityChangedSinceIsKept(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var a = pig(h, new BlockPos(2, 2, 2), "g53k");
        BlockPos to = h.absolutePos(new BlockPos(8, 2, 8));
        try {
            command(gm, String.format(Locale.ROOT, "tp @e[tag=g53k] %d %d %d", to.getX(), to.getY(), to.getZ()));
            long id = newest(gm);
            a.addTag("g53later");
            JsonObject r = undo(gm, id);
            check(a.blockPosition().equals(to) && !a.isRemoved(), "left where it is: " + a.blockPosition());
            JsonObject kept = r.getAsJsonObject("report").getAsJsonObject("kept");
            check(kept.has("entities_moved"), "reported kept: " + r);
        } finally {
            a.discard();
        }
        h.succeed();
    }

    /** self.move: a player's own teleport goes back. */
    @UndoCase(kind = "self.move", command = "tp {p} ~ ~ ~", self = true)
    @GameTest(template = "floor", batch = "gm_undo_kind_self_move", timeoutTicks = 100)
    public static void selfMoveUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38move", UUID.randomUUID());
        try {
            BlockPos from = h.absolutePos(new BlockPos(1, 2, 1)), to = h.absolutePos(new BlockPos(6, 2, 6));
            Mc.teleport(p, h.getLevel(), from.getX() + 0.5, from.getY(), from.getZ() + 0.5, 0, 0);
            command(gm, String.format(Locale.ROOT, "tp e38move %d %d %d", to.getX(), to.getY(), to.getZ()));
            check(p.blockPosition().equals(to), "moved: " + p.blockPosition());
            JsonObject r = undo(gm, newest(gm));
            check(p.blockPosition().equals(from), "back: " + p.blockPosition() + " " + r);
            check(restoredParts(r) >= 1, "reported restored: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** self.state: an effect on oneself is taken back. */
    @UndoCase(kind = "self.state", command = "effect give {p} minecraft:glowing 60", self = true)
    @GameTest(template = "floor", batch = "gm_undo_kind_self_state", timeoutTicks = 100)
    public static void selfStateUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38state", UUID.randomUUID());
        try {
            command(gm, "effect give e38state minecraft:glowing 60");
            check(p.hasEffect(MobEffects.GLOWING), "given");
            JsonObject r = undo(gm, newest(gm));
            check(!p.hasEffect(MobEffects.GLOWING), "taken back: " + r);
            check(restoredParts(r) >= 1, "reported restored: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** self.creative: creative mode for oneself goes back to survival. */
    @UndoCase(kind = "self.creative", command = "gamemode creative {p}", self = true)
    @GameTest(template = "floor", batch = "gm_undo_kind_self_creative", timeoutTicks = 100)
    public static void selfCreativeUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38mode", UUID.randomUUID());
        try {
            p.setGameMode(GameType.SURVIVAL);
            command(gm, "gamemode creative e38mode");
            check(p.gameMode.getGameModeForPlayer() == GameType.CREATIVE, "creative");
            JsonObject r = undo(gm, newest(gm));
            check(p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "survival again: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** self.items: items for oneself are taken back, the player's own stay. */
    @UndoCase(kind = "self.items", command = "give {p} minecraft:diamond 3", self = true)
    @GameTest(template = "floor", batch = "gm_undo_kind_self_items", timeoutTicks = 100)
    public static void selfItemsUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38items", UUID.randomUUID());
        try {
            p.getInventory().setItem(5, new ItemStack(Items.DIAMOND, 1));
            command(gm, "give e38items minecraft:diamond 3");
            check(count(p, Items.DIAMOND) == 4, "given");
            JsonObject r = undo(gm, newest(gm));
            check(count(p, Items.DIAMOND) == 1, "the gift went back, the own diamond stays: " + count(p, Items.DIAMOND) + " " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** others.take: what was cleared from another player comes back. */
    @UndoCase(kind = "others.take", command = "clear {p} minecraft:bread")
    @GameTest(template = "floor", batch = "gm_undo_kind_others_take", timeoutTicks = 100)
    public static void othersTakeUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38take", UUID.randomUUID());
        try {
            p.getInventory().setItem(2, new ItemStack(Items.BREAD, 7));
            command(gm, "clear e38take minecraft:bread");
            check(count(p, Items.BREAD) == 0, "taken");
            JsonObject r = undo(gm, newest(gm));
            check(count(p, Items.BREAD) == 7 && p.getInventory().getItem(2).is(Items.BREAD), "back in its slot: " + r);
            check(restoredParts(r) >= 1, "reported restored: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** others.prank: a short harmful effect on another player is taken back. */
    @UndoCase(kind = "others.prank", command = "effect give {p} minecraft:slowness 10")
    @GameTest(template = "floor", batch = "gm_undo_kind_others_prank", timeoutTicks = 100)
    public static void othersPrankUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38prank", UUID.randomUUID());
        try {
            check(p.getActiveEffects().isEmpty(), "no effect before");
            command(gm, "effect give e38prank minecraft:slowness 10");
            check(!p.getActiveEffects().isEmpty(), "slowed");
            JsonObject r = undo(gm, newest(gm));
            check(p.getActiveEffects().isEmpty(), "taken back: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * Results say it (ADR-2): each command's result names its {@code undoable}, and a revert's {@code report} counts what
     * it put back, what it left because it changed since ({@code kept}), and blocks still {@code pending} at wait 0.
     */
    @GameTest(template = "floor", batch = "gm_undo_kind_report", timeoutTicks = 200)
    public static void resultsSayWhatUndoCanAndDid(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), b = h.absolutePos(new BlockPos(3, 2, 2));
        JsonArray ran = command(gm, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ()),
                "say hello");
        check(ran.get(0).getAsJsonObject().get("undoable").getAsString().equals("journal"), "a fill is journal: " + ran);
        check(ran.get(1).getAsJsonObject().get("undoable").getAsString().equals("none"), "a line said is none: " + ran);
        long id = newest(gm);
        // Someone builds over one of the two positions since: the revert keeps it and says so.
        h.getLevel().setBlockAndUpdate(b, Blocks.GOLD_BLOCK.defaultBlockState());
        JsonObject r = undo(gm, id);
        JsonObject report = r.getAsJsonObject("report");
        check(report.has("pending") || report.getAsJsonObject("restored").has("blocks"), "blocks pending or restored at wait 0: " + r);
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(a).isAir() && h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK), "reverted, the gold stays");
            JsonObject again;
            try {
                // The finished revert's jobs, described as a later wait would report them.
                JsonArray jobs = r.getAsJsonArray("jobs");
                List<JsonObject> ds = new java.util.ArrayList<>();
                for (JsonElement j : jobs) ds.add(gm.jobs().get(j.getAsLong()).describe());
                again = ua.zentix.almighty.audit.RevertReport.of(r, ds, null);
            } catch (RuntimeException e) {
                throw new GameTestAssertException(e.toString());
            }
            check(again.getAsJsonObject("restored").get("blocks").getAsInt() == 1 && again.getAsJsonObject("kept").get("blocks").getAsInt() == 1,
                    "one restored, one kept: " + again);
        });
    }
}
