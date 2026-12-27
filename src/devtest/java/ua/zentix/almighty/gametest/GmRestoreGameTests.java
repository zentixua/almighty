package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Affected;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.Claims;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.within;

/**
 * "What was done to me" (feedback F7): the victim lists the changes that touched them, their things, their builds or
 * their claim, and puts back their own part with one click, asking nobody and telling nobody; the server sends the
 * victim nothing by itself.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmRestoreGameTests {
    private GmRestoreGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** A mock player that keeps every chat and actionbar line the server sends them. */
    record Heard(ServerPlayer player, List<Component> lines) {
        String name() {
            return Mc.name(player.getGameProfile());
        }

        /** Lines the mod sent (its keys or its name), leaving out vanilla broadcasts such as advancements. */
        List<Component> ours() {
            return lines.stream().filter(c -> c.toString().toLowerCase(Locale.ROOT).contains("almighty")).toList();
        }

        UUID id() {
            return player.getUUID();
        }
    }

    static Heard heard(GameTestHelper h, String name) {
        UUID id = UUID.randomUUID();
        List<Component> lines = new CopyOnWriteArrayList<>();
        GameProfile profile = new GameProfile(id, name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(h.getLevel().getServer(), h.getLevel(), profile, cookie.clientInformation()) {
            @Override
            public void sendSystemMessage(Component message, boolean overlay) {
                lines.add(message);
                super.sendSystemMessage(message, overlay);
            }
        };
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        ua.zentix.almighty.platform.Platform.get().configureMockConnection(connection);
        h.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        //? if >=26.1
        /*player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());*/
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        Mc.teleport(player, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        // The join notice is the server's, before anything this test does.
        lines.clear();
        return new Heard(player, lines);
    }

    private static void leave(GameTestHelper h, Heard... ps) {
        for (Heard p : ps) h.getLevel().getServer().getPlayerList().remove(p.player());
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    private static long command(GmServer gm, String ticket, String... commands) throws Exception {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        if (ticket != null) p.addProperty("for", ticket);
        JsonElement r = gm.dispatch().invoke(GM, "command", p).join();
        for (JsonElement e : r.getAsJsonArray()) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return newest(gm);
    }

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.get("player").getAsString().equals(Mc.name(p.getGameProfile()))) {
                return o.get("ticket").getAsString();
            }
        }
        throw new GameTestAssertException("no /gm event");
    }

    private static void type(GameTestHelper h, ServerPlayer p, String command) {
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), command);
    }

    private static Policy policy(String preset, UUID owner) {
        try {
            return Policy.parse("preset = \"" + preset + "\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]");
        } catch (Policy.Invalid e) {
            throw new GameTestAssertException("policy: " + e.getMessage());
        }
    }

    private static int count(ServerPlayer p, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            if (p.getInventory().getItem(i).is(item)) n += p.getInventory().getItem(i).getCount();
        }
        return n;
    }

    private static String xyz(BlockPos p) {
        return String.format(Locale.ROOT, "%d %d %d", p.getX(), p.getY(), p.getZ());
    }

    /**
     * G46 (live proof): a call from the bridge (another thread) keeps what it did to a player. The call is queued to
     * the server thread; completing it there ends the change at once, so the players' deltas must be recorded before
     * it completes, or the change is dropped and neither undo nor /gm restore can give the items back.
     */
    @GameTest(template = "floor", batch = "gm_restore_bridge", timeoutTicks = 2000)
    public static void aBridgeCallKeepsWhatItDidToAPlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Heard lena = heard(h, "g46lena");
        lena.player().getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 5));
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        a.add("clear g46lena");
        p.add("commands", a);
        // From another thread, as the bridge calls: the server thread runs it between ticks.
        java.util.concurrent.CompletableFuture<JsonElement> call = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return gm.dispatch().invoke(GM, "command", p);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).thenCompose(f -> f);
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(call.isDone(), "the call has not run yet"))
                .thenExecute(() -> {
                    check(count(lena.player(), net.minecraft.world.item.Items.DIAMOND) == 0, "cleared");
                    // Other tests write changes meanwhile: find the call's own by its player.
                    JsonObject c = null;
                    for (JsonElement e : gm.journal().list(50)) {
                        JsonObject o = e.getAsJsonObject();
                        if (o.get("method").getAsString().equals("command") && o.has("players")
                                && o.getAsJsonArray("players").toString().contains(lena.id().toString())) c = o;
                    }
                    check(c != null, "the change keeps Lena's delta: " + gm.journal().list(5));
                    type(h, lena.player(), "almighty restore " + c.get("id").getAsLong());
                })
                .thenWaitUntil(() -> inRealTime(count(lena.player(), net.minecraft.world.item.Items.DIAMOND) == 5, "her diamonds are not back yet"))
                .thenExecute(() -> leave(h, lena))
                .thenSucceed();
    }

    /**
     * Bob's list names the change that touched him (items it gave him, his own build overwritten, a pig summoned at him),
     * with who it was for and [Restore]; his own request's change is not in it; the list comes only when he asks.
     */
    @GameTest(template = "floor", batch = "gm_restore_list", timeoutTicks = 2000)
    public static void victimListsChangesToThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Heard bob = heard(h, "f7bob");
        ServerLevel level = h.getLevel();
        BlockPos built = h.absolutePos(new BlockPos(5, 2, 5));
        long[] ids = new long[2];
        try {
            // Bob's own request built here (a change with him as requester).
            Journal.Change own = gm.journal().begin("gm", "command", bob.id());
            within(h, own, "setblock " + xyz(built) + " minecraft:oak_planks");
            own.release();
            ids[0] = newest(gm);
            ids[1] = command(gm, null, "setblock " + xyz(built) + " minecraft:pink_wool", "give f7bob minecraft:poisonous_potato 3",
                    "summon minecraft:pig " + xyz(bob.player().blockPosition()), "summon minecraft:pig " + xyz(bob.player().blockPosition()));
            // #575: he names one of the two pigs, which is his doing: his restore leaves it.
            var pigs = level.getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(built).inflate(16),
                    x -> Mc.tags(x).contains(Journal.summonTag(ids[1])));
            var tag = new net.minecraft.world.item.ItemStack(Items.NAME_TAG);
            tag.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("Porky"));
            bob.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, tag);
            Gt.click(bob.player(), pigs.get(0));
            List<Affected.Entry> list = Affected.of(gm, bob.player(), Affected.MAX);
            check(list.size() == 1 && list.get(0).id() == ids[1], "only the prank is listed: " + list.stream().map(Affected.Entry::id).toList()
                    + " (own " + ids[0] + ")");
            check(list.get(0).why().containsAll(java.util.EnumSet.of(Affected.Why.YOU, Affected.Why.BUILD, Affected.Why.NEARBY)),
                    "his items, his build, a pig summoned at him: " + list.get(0).why());
            check(bob.ours().isEmpty(), "nothing told to Bob by itself: " + bob.ours());
            type(h, bob.player(), "gm restore");
        } catch (Exception | Error ex) {
            leave(h, bob);
            throw ex;
        }
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(!bob.ours().isEmpty(), "no answer yet"))
                .thenExecute(() -> {
                    check(bob.ours().size() == 1, "one answer when he asks: " + bob.ours());
                    String shown = bob.ours().get(0).toString();
                    check(shown.contains("almighty restore " + ids[1]), "with [Restore] for the prank: " + shown);
                    check(!shown.contains("almighty restore " + ids[0] + "\""), "not his own request");
                    type(h, bob.player(), "almighty restore " + ids[1]);
                })
                .thenWaitUntil(() -> inRealTime(level.getBlockState(built).is(Blocks.OAK_PLANKS), "his planks are not back yet"))
                .thenExecute(() -> {
                    check(count(bob.player(), Items.POISONOUS_POTATO) == 0, "the potatoes are taken back");
                    var left = level.getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(built).inflate(16),
                            x -> Mc.tags(x).contains(Journal.summonTag(ids[1])) && !x.isRemoved());
                    check(left.size() == 1 && left.get(0).hasCustomName(), "the pig summoned at him is gone, the one he named stays: " + left);
                    left.forEach(net.minecraft.world.entity.Entity::discard);
                    leave(h, bob);
                })
                .thenSucceed();
    }

    /**
     * Carol's own request (a block beside Bob's build, a pig at her) and a claim Bob makes afterwards: none of it is
     * Bob's to restore, even standing next to it; his restore puts back nothing of hers.
     */
    @GameTest(template = "floor", batch = "gm_restore_others", timeoutTicks = 2000)
    public static void othersWorkStaysOthers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Heard bob = heard(h, "f7near"), carol = heard(h, "f7owns");
        ServerLevel level = h.getLevel();
        BlockPos bobs = h.absolutePos(new BlockPos(5, 2, 5)), hers = bobs.east(2);
        Mc.teleport(carol.player(), level, hers.getX() + 0.5, hers.getY(), hers.getZ() + 0.5, 0, 0);
        Mc.teleport(bob.player(), level, hers.getX() + 3.5, hers.getY(), hers.getZ() + 0.5, 0, 0);
        long[] id = new long[1];
        try {
            Journal.Change own = gm.journal().begin("gm", "command", bob.id());
            within(h, own, "setblock " + xyz(bobs) + " minecraft:oak_planks");
            own.release();
            Journal.Change c = gm.journal().begin("gm", "command", carol.id());
            within(h, c, "setblock " + xyz(hers) + " minecraft:gold_block", "summon minecraft:pig " + xyz(hers.above()));
            c.release();
            id[0] = newest(gm);
            // Bob claims that chunk only now.
            int cx = hers.getX() >> 4, cz = hers.getZ() >> 4;
            Claims.testSource(new Claims.Source() {
                @Override
                public String name() {
                    return "test";
                }

                @Override
                public boolean mayBuild(UUID player, ServerLevel l, int x, int z) {
                    return x != cx || z != cz || bob.id().equals(player);
                }
            });
            Affected.Entry e = Affected.one(gm, bob.player(), id[0]);
            check(e == null || e.why().equals(java.util.EnumSet.of(Affected.Why.BUILD)), "neither his claim nor near him: " + (e == null ? null : e.why()));
            type(h, bob.player(), "gm restore");
            type(h, bob.player(), "almighty restore " + id[0]);
        } catch (Exception | Error ex) {
            Claims.testSource(null);
            leave(h, bob, carol);
            throw ex;
        }
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(bob.ours().size() >= 2, "the list and the restore have not both answered: " + bob.ours()))
                .thenExecuteAfter(20, () -> {
                    String all = bob.ours().toString();
                    check(!all.contains("almighty restore " + id[0] + "\""), "Carol's change is not offered to Bob: " + all);
                    check(level.getBlockState(hers).is(Blocks.GOLD_BLOCK), "her block stays");
                    check(!level.getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(hers).inflate(8),
                            x -> Mc.tags(x).contains(Journal.summonTag(id[0])) && !x.isRemoved()).isEmpty(), "her pig stays");
                    Claims.testSource(null);
                    leave(h, bob, carol);
                })
                .thenSucceed();
    }

    /**
     * Alex's request took Bob's emeralds and gave them to Alex: Bob's restore gets them back from Alex; had Alex
     * stashed them, Bob would get nothing yet (no duplicate) and could restore again later.
     */
    @GameTest(template = "floor", batch = "gm_restore_stolen", timeoutTicks = 2000)
    public static void stolenItemsComeBackOnlyFromTheThief(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Heard alex = heard(h, "f7thief"), bob = heard(h, "f7robbed");
        gm.policies().set(policy("private", alex.id()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        long[] id = new long[2];
        try {
            bob.player().getInventory().setItem(4, new ItemStack(Items.EMERALD, 5));
            bob.player().getInventory().setItem(5, new ItemStack(Items.GOLD_INGOT, 2));
            String t = ticket(h, gm, alex.player(), "steal Bob's emeralds and gold");
            id[0] = command(gm, t, "clear f7robbed minecraft:emerald 5", "give f7thief minecraft:emerald 5");
            id[1] = command(gm, t, "clear f7robbed minecraft:gold_ingot 2", "give f7thief minecraft:gold_ingot 2");
            // Alex stashes the gold in a chest: it cannot be taken back from him.
            for (int i = 0; i < alex.player().getInventory().getContainerSize(); i++) {
                if (alex.player().getInventory().getItem(i).is(Items.GOLD_INGOT)) alex.player().getInventory().setItem(i, ItemStack.EMPTY);
            }
            check(count(alex.player(), Items.GOLD_INGOT) == 0 && count(alex.player(), Items.EMERALD) == 5, "set up");
            type(h, bob.player(), "almighty restore " + id[0]);
            type(h, bob.player(), "almighty restore " + id[1]);
        } catch (Exception | Error ex) {
            leave(h, alex, bob);
            throw ex;
        } finally {
            gm.policies().set(before);
        }
        h.succeedWhen(() -> {
            inRealTime(count(bob.player(), Items.EMERALD) == 5 && count(alex.player(), Items.EMERALD) == 0, "the emeralds went back from Alex to Bob");
            inRealTime(!gm.undo().reverting(id[1]), "the second restore has not run yet");
            check(count(bob.player(), Items.GOLD_INGOT) == 0, "no gold out of nothing while Alex's cannot be taken back");
            check(Affected.one(gm, bob.player(), id[1]) != null, "the gold stays Bob's to restore later");
            check(Affected.one(gm, bob.player(), id[0]) == null, "the emeralds are done");
            leave(h, alex, bob);
        });
    }

    /**
     * One change gave Bob and Carol diamonds and wrote in Bob's claim and outside it: Bob's restore takes back only his
     * diamonds and his claim's block; Carol keeps hers, the outside block stays, the change is not marked undone.
     */
    @GameTest(template = "floor", batch = "gm_restore_part", timeoutTicks = 2000)
    public static void victimRestoresOnlyTheirPart(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Heard bob = heard(h, "f7part"), carol = heard(h, "f7carol");
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = in.offset(48, 0, 0);
        for (BlockPos p : new BlockPos[] {in, out}) {
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) h.getLevel().getChunk((p.getX() >> 4) + i, (p.getZ() >> 4) + j);
        }
        int cx = in.getX() >> 4, cz = in.getZ() >> 4;
        Claims.testSource(new Claims.Source() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public boolean mayBuild(UUID player, ServerLevel level, int x, int z) {
                return x != cx || z != cz || bob.id().equals(player);
            }
        });
        long[] id = new long[1];
        try {
            id[0] = command(gm, null, "give f7part minecraft:diamond 3", "give f7carol minecraft:diamond 3",
                    "setblock " + xyz(in) + " minecraft:gold_block", "setblock " + xyz(out) + " minecraft:gold_block");
            Affected.Entry e = Affected.one(gm, bob.player(), id[0]);
            check(e != null && e.why().contains(Affected.Why.CLAIM) && e.why().contains(Affected.Why.YOU), "listed for Bob: " + (e == null ? null : e.why()));
            check(Affected.one(gm, carol.player(), id[0]) != null, "and for Carol (her diamonds)");
            type(h, bob.player(), "almighty restore " + id[0]);
        } catch (Exception | Error ex) {
            Claims.testSource(null);
            leave(h, bob, carol);
            throw ex;
        }
        h.succeedWhen(() -> {
            inRealTime(h.getLevel().getBlockState(in).isAir(), "the block in Bob's claim is back: " + h.getLevel().getBlockState(in));
            check(count(bob.player(), Items.DIAMOND) == 0, "Bob's diamonds taken back");
            check(count(carol.player(), Items.DIAMOND) == 3, "Carol keeps hers");
            check(h.getLevel().getBlockState(out).is(Blocks.GOLD_BLOCK), "the block outside his claim stays");
            check(!gm.journal().describe(id[0]).has("undone_by"), "the change is not marked undone");
            check(Affected.one(gm, bob.player(), id[0]) == null, "Bob's part is not offered again");
            check(!gm.undo().reverting(id[0]), "done");
            Claims.testSource(null);
            leave(h, bob, carol);
        });
    }

    /**
     * Alex (an owner) asks for a prank on Bob: Alex gets the receipt; Bob is sent nothing by the server, neither
     * while it runs nor after.
     */
    @GameTest(template = "floor", batch = "gm_restore_prank", timeoutTicks = 2000)
    public static void prankSendsNothingToVictim(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Heard alex = heard(h, "f7alex"), bob = heard(h, "f7victim");
        gm.policies().set(policy("private", alex.id()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        int sent = gm.receiptSender().receiptsSent();
        try {
            String t = ticket(h, gm, alex.player(), "make Bob glow");
            command(gm, t, "effect give f7victim minecraft:glowing 30", "summon minecraft:pig " + xyz(bob.player().blockPosition()));
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/f7alex\",\"text\":\"done\"}],\"for\":\"%s\"}", t));
            check(bob.player().hasEffect(MobEffects.GLOWING), "the prank ran");
        } catch (Exception | Error ex) {
            leave(h, alex, bob);
            throw ex;
        } finally {
            gm.policies().set(before);
        }
        h.succeedWhen(() -> {
            inRealTime(gm.receiptSender().receiptsSent() > sent, "Alex's receipt not sent yet");
            check(bob.ours().isEmpty(), "the server told Bob nothing: " + bob.ours());
            check(!alex.ours().isEmpty(), "Alex heard the receipt and the reply");
            leave(h, alex, bob);
        });
    }

    /**
     * Bob, a member on friends, restores his part of a change made for an owner: no question to anyone, nothing to
     * the requester; and the agent can do the same with Bob's own ticket (his part only), though he lacks undo.any.
     */
    @GameTest(template = "floor", batch = "gm_restore_nobody", timeoutTicks = 2000)
    public static void restoreNeedsNoOneElse(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Heard alex = heard(h, "f7owner"), bob = heard(h, "f7member"), carol = heard(h, "f7third");
        gm.policies().set(policy("friends", alex.id()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        long[] ids = new long[2];
        try {
            String t = ticket(h, gm, alex.player(), "prank them");
            ids[0] = command(gm, t, "give f7member minecraft:poisonous_potato 3");
            ids[1] = command(gm, t, "give f7member minecraft:diamond 2", "give f7third minecraft:diamond 2");
            alex.lines().clear();
            bob.lines().clear();
            // By his click: nobody asked.
            type(h, bob.player(), "almighty restore " + ids[0]);
            // By the agent, with Bob's own ticket: his part of the other change only (he has no undo.any on friends).
            String bt = ticket(h, gm, bob.player(), "please give my stuff back, it was a prank");
            JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"for\":\"%s\",\"wait\":0}", ids[1], bt))
                    .join().getAsJsonObject();
            check(r.get("part_of").getAsString().equals(bob.id().toString()), "his part: " + r);
            check(count(bob.player(), Items.DIAMOND) == 0 && count(carol.player(), Items.DIAMOND) == 2, "only Bob's diamonds back: " + r);
        } catch (Exception | Error ex) {
            leave(h, alex, bob, carol);
            throw ex;
        } finally {
            gm.policies().set(before);
        }
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(count(bob.player(), Items.POISONOUS_POTATO) == 0, "his potatoes are not taken back yet"))
                .thenExecuteAfter(20, () -> {
                    check(!gm.journal().describe(ids[1]).has("undone_by") && !gm.journal().describe(ids[0]).has("undone_by"),
                            "the changes themselves stay");
                    check(alex.ours().isEmpty(), "the requester was told nothing: " + alex.ours());
                    check(bob.ours().stream().noneMatch(c -> c.toString().contains("almighty.confirm")), "no question to Bob: " + bob.ours());
                    leave(h, alex, bob, carol);
                })
                .thenSucceed();
    }
}
