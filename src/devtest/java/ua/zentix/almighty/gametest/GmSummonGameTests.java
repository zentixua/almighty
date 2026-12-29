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
import net.minecraft.world.level.storage.LevelResource;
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
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.world.Claims;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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

    /** The effect of a command for {@code p} is on somebody else's thing or on a mob they may ask for. */
    private static void whose(GameTestHelper h, GmServer gm, ServerPlayer p, Entity e, EffectTable.Target want, String what) {
        for (String c : new String[] {"kill %s", "data merge entity %s {Glowing:1b}"}) {
            var effect = gm.effects().read(h.getLevel().getServer().createCommandSourceStack(), List.of(String.format(Locale.ROOT, c, e.getStringUUID())), p.getUUID()).get(0);
            check(effect.target() == want, what + ": " + effect.command() + " is on " + effect.target() + ", not " + want);
        }
    }

    /**
     * A named mob a change summoned for a person is theirs to remove or change ({@link Journal#summonedFor}) until somebody
     * changes it; one summoned for another, one only tagged as theirs and one whose UUID the command chose are not.
     */
    @GameTest(template = "floor", batch = "gm_summon_theirs", timeoutTicks = 100)
    public static void aNamedSummonIsItsRequesters(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ServerPlayer alex = player(h, "s7-alex", UUID.randomUUID()), bob = player(h, "s7-bob", UUID.randomUUID());
        Mc.teleport(bob, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        List<Entity> all = new ArrayList<>();
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = GmDecideGameTests.ticket(h, gm, alex, "guests"), other = GmDecideGameTests.ticket(h, gm, bob, "a guest");
            Entity guest = guest(h, gm, t, at, "guest", "", all), pet = guest(h, gm, t, at, "pet", "", all), bobs = guest(h, gm, other, at, "bobs", "", all);
            Entity chosen = guest(h, gm, t, at, "chosen", ",UUID:[I;7,7,7,7]", all);
            Entity carrier = guest(h, gm, t, at, "carrier", ",Passengers:[{id:\"minecraft:chicken\",UUID:[I;7,7,7,8],Tags:[\"s7_rider\"],CustomName:'\"Rider\"'}]", all);
            whose(h, gm, alex, guest, EffectTable.Target.ENTITIES, "summoned for her");
            whose(h, gm, bob, guest, EffectTable.Target.OTHERS, "summoned for Alex");
            whose(h, gm, alex, bobs, EffectTable.Target.OTHERS, "summoned for Bob");
            whose(h, gm, alex, chosen, EffectTable.Target.OTHERS, "a UUID the command chose is no proof");
            whose(h, gm, alex, carrier.getPassengers().get(0), EffectTable.Target.OTHERS, "nor a passenger's");
            all.add(carrier.getPassengers().get(0));

            // Anyone may write the tag on a wild animal before somebody names it: the change's own list decides.
            Entity wild = h.spawn(Gt.PIG, new BlockPos(6, 2, 6));
            all.add(wild);
            String forged = "tag " + wild.getStringUUID() + " add " + Journal.summonTag(Journal.changeOf(guest));
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, forged))), "a member may tag a wild pig");
            wild.setCustomName(Component.literal("Babe"));
            whose(h, gm, alex, wild, EffectTable.Target.OTHERS, "a written tag is no proof");

            // Bob's click changes the other one: it is no longer only hers.
            hold(h, bob, "name_tag");
            bob.getMainHandItem().set(DataComponents.CUSTOM_NAME, Component.literal("Bessie"));
            Gt.click(bob, pet);
            whose(h, gm, alex, pet, EffectTable.Target.OTHERS, "renamed by Bob");
            // Whatever the requester did to its tags before: all 1024 taken, or the change's own tag gone.
            StringBuilder tags = new StringBuilder();
            for (int i = 0; i < 1022; i++) tags.append(",\"").append(i).append('"');
            Entity full = guest(h, gm, t, at, "full\"" + tags + ",\"s7_last", "", all), bare = guest(h, gm, t, at, "bare", "", all);
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, "tag " + bare.getStringUUID() + " remove "
                    + Journal.summonTag(Journal.changeOf(bare))))), "she may untag her own");
            for (Entity e : new Entity[] {full, bare}) {
                whose(h, gm, alex, e, EffectTable.Target.ENTITIES, "still hers");
                Gt.click(bob, e);
                check(e.getCustomName().getString().equals("Bessie"), "renamed: " + e.getCustomName());
                whose(h, gm, alex, e, EffectTable.Target.OTHERS, "renamed by Bob whatever its tags");
            }
            // Other items on it than at first, and a name that came after the summon.
            Entity dressed = guest(h, gm, t, at, "dressed", "", all), late = guest(h, gm, t, at, "late", "", all, false);
            console(h, "item replace entity " + dressed.getStringUUID() + " weapon.mainhand with minecraft:diamond");
            whose(h, gm, alex, dressed, EffectTable.Target.OTHERS, "it holds somebody's diamond");
            whose(h, gm, alex, late, EffectTable.Target.ENTITIES, "nobody named it");
            late.setCustomName(Component.literal("Late"));
            whose(h, gm, alex, late, EffectTable.Target.OTHERS, "named after its summon");

            // The list is on disk with the change, and no listing shows it.
            check(gm.journal().list(1000).toString().indexOf("\"named\"") < 0, "the list stays the server's");
            gm.journal().saveIndex();
            check(new Journal(h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("changes")).summonedFor(guest, alex.getUUID()),
                    "after a restart too");

            check(GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, "kill " + bobs.getStringUUID())).status() != 200 && bobs.isAlive(),
                    "Bob's stays");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, "kill " + guest.getStringUUID()))) && !guest.isAlive(),
                    "her guest goes home without a question");
        } finally {
            all.forEach(Entity::discard);
            GmDecideGameTests.restore(h, gm, before);
            for (ServerPlayer p : List.of(alex, bob)) h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** A named cow a member's request summons. */
    private static Entity guest(GameTestHelper h, GmServer gm, String ticket, BlockPos at, String name, String nbt, List<Entity> all) throws Exception {
        return guest(h, gm, ticket, at, name, nbt, all, true);
    }

    private static Entity guest(GameTestHelper h, GmServer gm, String ticket, BlockPos at, String name, String nbt, List<Entity> all, boolean named) throws Exception {
        String line = String.format(Locale.ROOT, "summon minecraft:cow %d %d %d {NoAI:1b,Tags:[\"s7_%s\"]%s%s}", at.getX(), at.getY(), at.getZ(), name,
                named ? ",CustomName:'\"Guest\"'" : "", nbt);
        check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(ticket, line))), "summoned " + name);
        var found = h.getLevel().getEntities((Entity) null, new AABB(at).inflate(3), e -> Mc.tags(e).contains("s7_" + name.split("\"")[0]));
        check(found.size() == 1, name + ": " + found);
        all.add(found.get(0));
        return found.get(0);
    }

    /** The right ends when the change leaves the journal: the mob is somebody's again. */
    @GameTest(template = "floor", batch = "gm_summon_dropped")
    public static void aNamedSummonOutlivesItsChangeAsSomebodys(GameTestHelper h) throws Exception {
        UUID alex = UUID.randomUUID();
        Entity cow = h.spawn(Gt.PIG, new BlockPos(4, 2, 4));
        cow.setCustomName(Component.literal("Guest"));
        var dir = java.nio.file.Files.createTempDirectory("almighty-s7");
        Journal journal = new Journal(dir);
        var change = journal.begin("gm", "command", alex);
        change.summoned("minecraft:overworld", cow, false);
        change.release();
        var newer = journal.begin("gm", "command", alex);
        newer.keep();
        newer.release();
        journal.saveIndex();
        check(new Journal(dir).summonedFor(cow, alex), "listed while the change is kept");
        Thread.sleep(5);
        check(!new Journal(dir, 1L << 20, 1).summonedFor(cow, alex), "not once it is dropped by age");
        cow.discard();
        h.succeed();
    }

    /** Named or not, her summon meets other people's claims: neither sent into one nor changed inside it. */
    @GameTest(template = "floor", batch = "gm_summon_claims")
    public static void aNamedSummonMeetsClaims(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ServerPlayer alex = player(h, "s7-claims", UUID.randomUUID());
        List<Entity> all = new ArrayList<>();
        boolean[] everywhere = {false};
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            Claims.testSource(new Claims.Source() {
                public String name() {
                    return "test claims";
                }

                public boolean mayBuild(UUID player, net.minecraft.server.level.ServerLevel level, int cx, int cz) {
                    return !everywhere[0] && cx == at.getX() >> 4 && cz == at.getZ() >> 4;
                }
            });
            String t = GmDecideGameTests.ticket(h, gm, alex, "a guest");
            Entity guest = guest(h, gm, t, at, "claims", "", all);
            claimed(gm, t, String.format(Locale.ROOT, "tp %s %d %d %d", guest.getStringUUID(), at.getX() + 32, at.getY(), at.getZ()));
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, "data merge entity " + guest.getStringUUID() + " {Glowing:1b}"))),
                    "changed where she may build");
            everywhere[0] = true;
            claimed(gm, t, "data merge entity " + guest.getStringUUID() + " {Glowing:0b}");
        } finally {
            Claims.testSource(null);
            all.forEach(Entity::discard);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    private static void claimed(GmServer gm, String ticket, String command) {
        var e = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(ticket, command));
        check(e.details() != null && e.details().has("content_kind") && e.details().get("content_kind").getAsString().equals("others.claims"),
                command + " meets the claim: " + e.getMessage());
    }
}
