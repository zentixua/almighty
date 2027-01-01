package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.world.Claims;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Presets, zones, roles, quotas and claims (plan step 9): a zone that denies building, an arena the agent may build in
 * on its own, a granted role, a permission handler (the LuckPerms path), the hourly block quota, and a claim mod.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmLadderGameTests {
    private GmLadderGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm please build");
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            if (e.getAsJsonObject().get("type").getAsString().equals("gm")) return e.getAsJsonObject().get("ticket").getAsString();
        }
        throw new GameTestAssertException("no /gm event");
    }

    private static String set(BlockPos at, String extra) {
        return String.format(Locale.ROOT, "{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0%s}",
                at.getX(), at.getY(), at.getZ(), extra);
    }

    /** Refused at once (thrown, or a future already failed); never joins a call that needs another tick. */
    private static RpcException refused(GmServer gm, String method, JsonObject p) {
        CompletableFuture<?> f;
        try {
            f = gm.dispatch().invoke(GM, method, p);
        } catch (RpcException e) {
            return e;
        }
        if (f.isCompletedExceptionally()) {
            try {
                f.join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RpcException r) return r;
            }
        }
        throw new GameTestAssertException(method + " was allowed: " + p);
    }

    private static String box(BlockPos a, BlockPos b) {
        return String.format(Locale.ROOT, "from = [%d, %d, %d]\nto = [%d, %d, %d]\n", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
    }

    /**
     * Scenario O17: the owner says in game "make Bob a builder until 23:00"; the agent writes the role with the
     * owner's ticket and it applies at once. On its own, the agent may only restrict; a grant waits for the owner.
     */
    @GameTest(template = "floor", batch = "gm_ladder_role")
    public static void theOwnerMakesBobABuilder(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer owner = player(h, "role-owner", UUID.randomUUID()), bob = player(h, "role-bob", UUID.randomUUID()),
                admin = player(h, "role-admin", UUID.randomUUID());
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]"));
            Nodes.refresh(h.getLevel().getServer());
            String t = ticket(h, gm, owner);
            JsonObject done = gm.dispatch().invoke(GM, "role", params("{\"player\":\"role-bob\",\"role\":\"builder\",\"until\":\"23:00\",\"for\":\"%s\"}", t))
                    .get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
            check(done.get("role").getAsString().equals("builder") && done.has("until") && done.get("previous").getAsString().equals("none"),
                    "applied at once with its end: " + done);
            check(Nodes.role(bob.getUUID()) == Role.BUILDER, "Bob is a builder: " + Nodes.role(bob.getUUID()));
            // Unasked, the agent may lower it (the owner is told), but a raise waits for the owner.
            // Its own agent: an agent asks the owner at most once per 10 minutes, and other tests need gm's ask.
            Caller helper = new Caller(Agents.of(Map.of("role-helper", "h".repeat(32))).get("role-helper"), "test");
            RpcException wait;
            try {
                gm.dispatch().invoke(helper, "role", params("{\"player\":\"role-bob\",\"role\":\"admin\"}")).get(1, java.util.concurrent.TimeUnit.SECONDS);
                throw new GameTestAssertException("an unasked grant applied at once");
            } catch (java.util.concurrent.ExecutionException e) {
                wait = (RpcException) e.getCause();
            } catch (RpcException e) {
                wait = e;
            }
            check(wait.status() == 202, "an unasked grant waits for the owner: " + wait.status() + " " + wait.getMessage());
            check(Nodes.role(bob.getUUID()) == Role.BUILDER, "nothing granted while waiting");
            // An admin approving it (a delegated almighty.policy.approve) cannot give admin.
            var asked = gm.decisions().confirmations().waitingForAdmins().stream().filter(p -> p.method.equals("role")).findFirst().orElseThrow();
            check(asked.needed == Role.OWNER, "a grant of admin needs an owner to approve: " + asked.needed);
            UUID adminId = admin.getUUID();
            check(gm.roles().set(adminId, "role-admin", Role.ADMIN, null, Role.OWNER, "test") == null, "an admin");
            Nodes.refresh(h.getLevel().getServer());
            String why = gm.decisions().confirmations().decide(asked, adminId, "role-admin", true, n -> true);
            check(why != null && why.contains("needs owner"), "an admin cannot approve it: " + why);
            check(gm.decisions().confirmations().decide(asked, owner.getUUID(), "role-owner", false, n -> true) == null, "the owner says no");
            gm.dispatch().invoke(GM, "role", params("{\"player\":\"role-bob\",\"role\":\"clear\"}")).get(1, java.util.concurrent.TimeUnit.SECONDS);
            check(Nodes.role(bob.getUUID()) == Role.MEMBER, "cleared: back to the friends role: " + Nodes.role(bob.getUUID()));
            check(!done.has("note"), "a role that took effect says no more: " + done);
            // A role given below what the preset gives anyway changes nothing, and the answer says so.
            JsonObject lower = gm.dispatch().invoke(GM, "role", params("{\"player\":\"role-bob\",\"role\":\"guest\",\"for\":\"%s\"}", t))
                    .get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
            check(Nodes.role(bob.getUUID()) == Role.MEMBER && lower.get("holds").getAsString().equals("member")
                    && lower.get("note").getAsString().contains("never lowers"), "still a member, and told: " + lower);
            // A member's request cannot give roles.
            String bt = ticket(h, gm, bob);
            check(refused(gm, "role", params("{\"player\":\"role-owner\",\"role\":\"builder\",\"for\":\"%s\"}", bt)).status() == 403,
                    "a member gives no roles");
        } finally {
            gm.roles().set(bob.getUUID(), "role-bob", null, null, Role.OWNER, "test");
            gm.roles().set(admin.getUUID(), "role-admin", null, null, Role.OWNER, "test");
            h.getLevel().getServer().getPlayerList().remove(admin);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(owner);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_ladder")
    public static void zonesDenyAndAgentMay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(12, 2, 12));
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\n[zones.spawn]\n" + box(in.offset(-1, -1, -1), in.offset(1, 1, 1))
                    + "deny = [\"build\"]"));
            check(refused(gm, "build", params(set(in, ""))).getMessage().contains("Zone spawn"), "a zone denies building");
            gm.dispatch().invoke(GM, "build", params(set(out, "")));
            // Public: the agent is a guest unasked, but may build in its arena.
            gm.policies().set(Policy.parse("preset = \"public\"\n[zones.arena]\n" + box(in.offset(-1, -1, -1), in.offset(1, 1, 1))
                    + "agent_may = [\"build\"]"));
            gm.dispatch().invoke(GM, "build", params(set(in, "")));
            check(refused(gm, "build", params(set(out, ""))).status() == 403, "outside the arena the floor applies");
            JsonObject sneaky = params(set(out, ""));
            sneaky.addProperty("\u0000zone_only", true);
            check(refused(gm, "build", sneaky).status() == 403, "the marker cannot be sent by the agent");
        } finally {
            gm.policies().set(before);
        }
        h.succeed();
    }

    /**
     * Below the owner a picture's new maps count as blocks built, the same picture again takes nothing, the largest picture
     * goes up whole within the default quotas, and such a map may be handed out; a map that shows somebody's world stays the owner's to hand out.
     */
    @GameTest(template = "floor", batch = "gm_ladder_picture", timeoutTicks = 30_000)
    public static void aPicturesMapsCountAsBlocksBuilt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos at = h.absolutePos(new BlockPos(12, 3, 12));
        var one = new ua.zentix.almighty.view.Png(16, 16);
        var other = new ua.zentix.almighty.view.Png(16, 16);
        other.set(3, 3, 0xFF0000);
        gm.charges().forget();
        gm.policies().set(Policy.parse("preset = \"friends\"\n[quotas]\nbuild_blocks = 1"));
        CompletableFuture<JsonElement> first = GmGameTests.media(h, "media/test/one.png", one.encode()).thenCompose(v -> picture(gm, "one")),
                again = first.thenCompose(v -> picture(gm, "one")),
                over = again.thenCombine(GmGameTests.media(h, "media/test/other.png", other.encode()), (a, b) -> b).thenCompose(v -> picture(gm, "other"));
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(over.isDone(), "the maps are decided")).thenExecute(() -> {
            try {
                check(why(again).equals("done") && again.join().equals(first.join()), "the same picture again is free: " + why(again));
                check(why(over).contains("build.blocks"), "a new one is over the quota: " + why(over));
                gm.charges().forget();
                gm.policies().set(Policy.parse("preset = \"friends\""));
                int id = first.join().getAsJsonObject().getAsJsonArray("maps").get(0).getAsJsonArray().get(0).getAsInt();
                check(why(framed(gm, at, id)).equals("done"), "a picture's map is anybody's: " + why(framed(gm, at, id)));
                gm.charges().forget();
                gm.charges().charge(GM.name(), null, ua.zentix.almighty.policy.Taken.once("blocks", new ua.zentix.almighty.policy.ContentLimits.Amounts(0, 100, 0), 0));
                String frames = java.util.stream.IntStream.range(0, 100).mapToObj(i -> "\"summon glow_item_frame " + at.getX() + " " + at.getY() + " " + at.getZ()
                        + " {Fixed:1b,Item:{id:filled_map,count:1,components:{map_id:" + id + "}}}\"").collect(java.util.stream.Collectors.joining(","));
                JsonElement hung = gm.dispatch().invoke(GM, "command", params("{\"commands\":[%s]}", frames)).join();
                check(hung.getAsJsonArray().size() == 100 && hung.getAsJsonArray().asList().stream().allMatch(l -> l.getAsJsonObject().get("ok").getAsBoolean()),
                        "a hundred maps go up: " + hung.getAsJsonArray().get(99));
                h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.decoration.ItemFrame.class, new net.minecraft.world.phys.AABB(at).inflate(1))
                        .forEach(net.minecraft.world.entity.Entity::discard);
                int drawn = net.minecraft.world.item.MapItem.create(h.getLevel(), at.getX(), at.getZ(), (byte) 0, true, false)
                        .get(net.minecraft.core.component.DataComponents.MAP_ID).id();
                check(why(framed(gm, at, drawn)).contains("beyond what survival gives"), "a drawn map needs the owner: " + why(framed(gm, at, drawn)));
            } catch (Policy.Invalid | RpcException e) {
                throw new GameTestAssertException(e.toString());
            } finally {
                gm.policies().set(before);
                gm.charges().forget();
            }
        }).thenSucceed();
    }

    private static CompletableFuture<JsonElement> picture(GmServer gm, String name) {
        try {
            return gm.dispatch().invoke(GM, "picture", params("{\"picture\":\"media/test/%s.png\"}", name));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static CompletableFuture<JsonElement> framed(GmServer gm, BlockPos at, int map) {
        try {
            return gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"summon item_frame %d %d %d {Item:{id:filled_map,count:1,"
                    + "components:{map_id:%d}}}\"]}", at.getX(), at.getY(), at.getZ(), map));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static String why(CompletableFuture<?> f) {
        return f.handle((v, e) -> e == null ? "done" : String.valueOf(e.getCause() == null ? e : e.getCause())).join();
    }

    /**
     * Plan 4.3 with a permission plugin: a grant scoped by the context almighty:zone lets a guest build inside that
     * zone only; the integer node almighty.quota.build_blocks sets that player's hourly limit.
     */
    @GameTest(template = "field", batch = "gm_ladder_lp")
    public static void zoneScopedGrantsAndQuotaNodes(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer guest = player(h, "ladder_zoned", id);
        BlockPos in = h.absolutePos(new BlockPos(3, 2, 3)), out = h.absolutePos(new BlockPos(30, 2, 30));
        try {
            gm.policies().set(Policy.parse(String.format(Locale.ROOT, "preset = \"public\"\nidentity = \"proxy\"\n[zones.arena]\n"
                    + "from = [%d, %d, %d]\nto = [%d, %d, %d]\n", in.getX() - 2, in.getY() - 2, in.getZ() - 2, in.getX() + 2, in.getY() + 4, in.getZ() + 2)));
            String t = ticket(h, gm, guest);
            check(refused(gm, "build", params(set(in, ",\"for\":\"" + t + "\""))).status() == 403, "no grant: a guest cannot build");
            Nodes.handler(new Nodes.Handler() {
                public Boolean get(UUID player, Node node) {
                    return null;
                }

                public Boolean getIn(UUID player, Node node, String zone) {
                    return player.equals(id) && node == Node.BUILD && zone.equals("arena") ? Boolean.TRUE : null;
                }

                public Integer quota(UUID player, String counter) {
                    return player.equals(id) && counter.equals("build_blocks") ? 2 : null;
                }
            });
            gm.dispatch().invoke(GM, "build", params(set(in, ",\"for\":\"" + t + "\"")));
            check(refused(gm, "build", params(set(out, ",\"for\":\"" + t + "\""))).status() == 403, "outside the granted zone: refused");
            // The player's own quota node (2 an hour; the policy has the default): 1 used, 2 more would exceed it.
            String two = String.format(Locale.ROOT, "{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0,\"for\":\"%s\"}",
                    in.getX(), in.getY() + 1, in.getZ(), in.getX() + 1, in.getY() + 1, in.getZ(), t);
            check(refused(gm, "build", params(two)).status() == 429, "the quota node limits this player");
            // confirm_first applies to zone-scoped grants as to any: the requester confirms first.
            gm.policies().set(Policy.parse(String.format(Locale.ROOT, "preset = \"public\"\nidentity = \"proxy\"\n[safety]\nconfirm_first = [\"build\"]\n"
                    + "[zones.arena]\nfrom = [%d, %d, %d]\nto = [%d, %d, %d]\n", in.getX() - 2, in.getY() - 2, in.getZ() - 2, in.getX() + 2, in.getY() + 4, in.getZ() + 2)));
            check(refused(gm, "build", params(set(in.east(), ",\"for\":\"" + t + "\""))).status() == 202, "confirm_first waits for the requester");
        } finally {
            Nodes.handler(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(guest);
        }
        h.succeed();
    }

    /**
     * On a world deciding by effect, a permission plugin's explicit kind node wins over the profile (false takes
     * gifts away from a member; true lets a member hurt, which undo cannot bring back, so an owner decides first), and its almighty.role sets the role (the LuckPerms path through
     * the {@code Nodes.handler} stand-in).
     */
    @GameTest(template = "floor", batch = "gm_ladder_kinds")
    public static void handlerDecidesKind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID aid = UUID.randomUUID();
        ServerPlayer alex = player(h, "lk-alex", aid);
        ServerPlayer bob = player(h, "lk-bob", UUID.randomUUID());
        String[] role = {null};
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = GmDecideGameTests.ticket(h, gm, alex, "gifts and worse");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, "give lk-bob minecraft:bread 1"))),
                    "the profile lets a member give a friend bread");
            Nodes.handler(new Nodes.Handler() {
                public Boolean get(UUID player, Node node) {
                    return null;
                }

                public Boolean kind(UUID player, String kind) {
                    if (!player.equals(aid)) return null;
                    return kind.equals("others.give") ? Boolean.FALSE : kind.equals("others.harm") ? Boolean.TRUE : null;
                }

                public String role(UUID player) {
                    return player.equals(aid) ? role[0] : null;
                }
            });
            RpcException no = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, "give lk-bob minecraft:bread 1"));
            check(no.status() == 403 && no.getMessage().contains("others.give"), "the plugin's false wins: " + no.getMessage());
            // The plugin's true gives the kind; a kill undo cannot bring back still goes to the owner first, who is offline.
            RpcException hurt = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, "kill lk-bob"));
            check(hurt.details().get("layer").getAsString().equals(ua.zentix.almighty.policy.effect.Decide.UNRESTORABLE),
                    "the plugin's true lets a member hurt, past the allowance: " + hurt.getMessage() + " " + hurt.details());
            check(bob.isAlive(), "Bob alive until an owner decides");
            role[0] = "guest";
            check(Nodes.role(aid) == Role.GUEST, "the plugin's role: " + Nodes.role(aid));
            RpcException guest = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, "tp @s ~ ~1 ~"));
            check(guest.status() == 403 && guest.getMessage().contains("self.move"), "a guest by the plugin may not move: " + guest.getMessage());
        } finally {
            Nodes.handler(null);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_ladder")
    public static void rolesHandlersQuotasClaims(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        CompletableFuture<?>[] claimed = new CompletableFuture<?>[1];
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer guest = player(h, "ladder-guest", id);
        BlockPos at = h.absolutePos(new BlockPos(5, 2, 5));
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[quotas]\nbuild_blocks = 2"));
            String t = ticket(h, gm, guest);
            check(refused(gm, "build", params(set(at, ",\"for\":\"" + t + "\""))).status() == 403, "a guest cannot build");
            // A role from the ladder (what /almighty role does).
            check(gm.roles().set(id, "ladder-guest", Role.MEMBER, null, Role.OWNER, "test") == null, "role granted");
            gm.dispatch().invoke(GM, "build", params(set(at, ",\"for\":\"" + t + "\"")));
            // The hourly block quota: 1 used, 2 more would exceed 2.
            String two = String.format(Locale.ROOT, "{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0,\"for\":\"%s\"}",
                    at.getX(), at.getY() + 1, at.getZ(), at.getX() + 1, at.getY() + 1, at.getZ(), t);
            check(refused(gm, "build", params(two)).status() == 429, "block quota");
            gm.roles().set(id, "ladder-guest", null, null, Role.OWNER, "test");
            // A permission handler deciding (the LuckPerms path): it grants build to this guest.
            Nodes.handler((player, node) -> player.equals(id) && node == Node.BUILD ? Boolean.TRUE : null);
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\""));
            gm.dispatch().invoke(GM, "build", params(set(at.north(), ",\"for\":\"" + t + "\"")));
            // A claim mod: this chunk is someone else's claim.
            Claims.testSource(new Claims.Source() {
                public String name() {
                    return "test claims";
                }

                // The chunk of the build below (at.north(2), which is in another chunk than at when at.z % 16 < 2).
                public boolean mayBuild(UUID player, net.minecraft.server.level.ServerLevel level, int cx, int cz) {
                    return cx != (at.north(2).getX() >> 4) || cz != (at.north(2).getZ() >> 4);
                }
            });
            // The claim check is a world call: under a tight tick budget (slow CI) it runs on a later tick.
            CompletableFuture<?> f;
            try {
                f = gm.dispatch().invoke(GM, "build", params(set(at.north(2), ",\"for\":\"" + t + "\"")));
            } catch (RpcException e) {
                f = CompletableFuture.failedFuture(e);
            }
            claimed[0] = f;
        } finally {
            Nodes.handler(null);
            gm.roles().set(id, "ladder-guest", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(guest);
        }
        if (claimed[0] == null) {
            Claims.testSource(null);
            throw new GameTestAssertException("no claim check");
        }
        h.succeedWhen(() -> {
            if (!claimed[0].isDone()) throw new GameTestAssertException("waiting for the claim check");
            Claims.testSource(null);
            try {
                claimed[0].join();
            } catch (java.util.concurrent.CompletionException e) {
                check(e.getCause() instanceof RpcException r && r.getMessage().contains("claimed"), "claimed chunk: " + e.getCause());
                return;
            }
            throw new GameTestAssertException("build was allowed in a claimed chunk");
        });
    }

    //? if cpa {
    /*// Plan step 19: on Fabric, claims of any protection mod that registers with the Common Protection API. A
    // provider protecting one column of a chunk from everyone: the source refuses exactly that chunk, and the server's claims
    // (built at start from the installed mods) refuse a build there naming the API.
    @GameTest(template = "floor", batch = "gm_ladder_cpa")
    public static void commonProtectionApiDecidesClaims(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(5, 2, 5));
        int cx = at.getX() >> 4, cz = at.getZ() >> 4;
        net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("almighty", "test_protection");
        eu.pb4.common.protection.api.CommonProtection.register(id, new eu.pb4.common.protection.api.ProtectionProvider() {
            public boolean isProtected(net.minecraft.world.level.Level level, BlockPos pos) {
                return pos.getX() == (cx << 4) + 3 && pos.getZ() == (cz << 4) + 5;
            }

            // A small claim (one column, off the chunk's centre and corners): the area query finds it.
            public boolean isAreaProtected(net.minecraft.world.level.Level level, net.minecraft.world.phys.AABB box) {
                return box.minX <= (cx << 4) + 3 && box.maxX > (cx << 4) + 3 && box.minZ <= (cz << 4) + 5 && box.maxZ > (cz << 4) + 5;
            }

            public boolean canPlaceBlock(net.minecraft.world.level.Level level, BlockPos pos, net.minecraft.server.players.NameAndId who,
                                         net.minecraft.world.entity.player.Player player) {
                return !isProtected(level, pos);
            }

            public boolean canBreakBlock(net.minecraft.world.level.Level level, BlockPos pos, net.minecraft.server.players.NameAndId who,
                                         net.minecraft.world.entity.player.Player player) {
                return !isProtected(level, pos);
            }
        });
        try {
            var source = new ua.zentix.almighty.compat.cpa.CommonProtectionClaims();
            check(!source.mayBuild(null, h.getLevel(), cx, cz), "the protected chunk is refused to a stranger");
            check(!source.mayBuild(UUID.randomUUID(), h.getLevel(), cx, cz), "and to a player the provider does not allow");
            check(source.mayBuild(null, h.getLevel(), cx + 1, cz), "the next chunk is open");
            String refusal = gm.claims().refusal(null, h.getLevel(), at.getX(), at.getZ(), at.getX(), at.getZ());
            check(refusal != null && refusal.contains("Common Protection API"), "a build there is refused: " + refusal);
        } finally {
            eu.pb4.common.protection.api.CommonProtection.remove(id);
        }
        h.succeed();
    }
    *///?}

    /**
     * Below owner a command's block edits are checked against claims as a build's are. An agent
     * at builder floor (level 2) may setblock outside a claimed chunk, not inside it; a box too large to check is refused.
     */
    @GameTest(template = "floor", batch = "gm_ladder_command_claims")
    public static void commandsRespectClaims(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos in = h.absolutePos(new BlockPos(3, 2, 3));
        int cx = in.getX() >> 4, cz = in.getZ() >> 4;
        BlockPos out = new BlockPos((cx + 1) << 4, in.getY(), in.getZ());
        h.getLevel().getChunk(cx + 1, cz);
        Claims.testSource(new Claims.Source() {
            public String name() {
                return "test claims";
            }

            public boolean mayBuild(UUID player, net.minecraft.server.level.ServerLevel level, int x, int z) {
                return x != cx || z != cz;
            }
        });
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"builder\""));
            RpcException claimed = null;
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"]}", in.getX(), in.getY(), in.getZ())).join();
            } catch (java.util.concurrent.CompletionException e) {
                claimed = e.getCause() instanceof RpcException r ? r : null;
            }
            check(claimed != null && claimed.status() == 403 && claimed.getMessage().contains("claimed"), "setblock in a claim: " + claimed);
            check(!h.getLevel().getBlockState(in).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), "nothing placed in the claim");
            // A box far too large to check (far coordinates) is refused, never walked on the server thread.
            RpcException far = null;
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"execute if block 19999999 0 19999999 air run setblock %d %d %d minecraft:stone\"]}",
                        out.getX(), out.getY(), out.getZ())).join();
            } catch (java.util.concurrent.CompletionException e) {
                far = e.getCause() instanceof RpcException r ? r : null;
            }
            check(far != null && far.status() == 403 && far.getMessage().contains("too large"), "a far box: " + far);
            gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"]}", out.getX(), out.getY(), out.getZ())).join();
            check(h.getLevel().getBlockState(out).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), "setblock outside the claim runs");
            h.getLevel().setBlockAndUpdate(out, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        } finally {
            Claims.testSource(null);
            gm.policies().set(before);
        }
        h.succeed();
    }

    /** Review of step 9: commands reaching into a zone by coordinates, execute relocation, bots in a zone without pos. */
    @GameTest(template = "floor", batch = "gm_ladder_commands")
    public static void zonesCoverCommandsAndBots(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer builder = player(h, "ladder-builder", id);
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(12, 2, 12));
        builder.teleportTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5);
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[zones.spawn]\n" + box(in.offset(-1, -1, -1), in.offset(1, 1, 1))
                    + "deny = [\"build\", \"bots\"]"));
            check(gm.roles().set(id, "ladder-builder", Role.BUILDER, null, Role.OWNER, "test") == null, "role granted");
            String t = ticket(h, gm, builder);
            String fill = String.format(Locale.ROOT, "{\"commands\":[\"fill %d %d %d %d %d %d minecraft:stone\"],\"for\":\"%s\"}",
                    out.getX(), in.getY(), out.getZ(), in.getX() - 3, in.getY(), in.getZ() - 3, t);
            check(refused(gm, "command", params(fill)).getMessage().contains("Zone spawn"), "a fill straddling the zone is a build there");
            // A relative place after a command that moves its source is read on the parse, behind execute too.
            for (String mover : new String[]{"tp @s %d %d %d", "execute if entity @s run teleport @s %d %d %d"}) {
                String two = String.format(Locale.ROOT, "{\"commands\":[\"" + mover + "\",\"setblock ~ ~1 ~ minecraft:stone\"],\"for\":\"%s\"}",
                        out.getX(), out.getY(), out.getZ(), t);
                String why = refused(gm, "command", params(two)).getMessage();
                check(why.contains("separate call"), "relative after a move: " + mover + ": " + why);
            }
            String moved = String.format(Locale.ROOT, "{\"commands\":[\"execute positioned %d %d %d run setblock ~ ~ ~ minecraft:stone\"],\"for\":\"%s\"}",
                    in.getX(), in.getY(), in.getZ(), t);
            check(refused(gm, "command", params(moved)).getMessage().contains("execute positioned"), "execute relocation refused");
            // By effect a function runs line by line, each macro line filled in first: the filled line is checked like
            // any other (legacy refused every macro line, which it could not check).
            String macro = String.format(Locale.ROOT, "{\"lines\":[\"$setblock $(x) %d %d minecraft:stone\"],\"args\":{\"x\":%d},\"for\":\"%s\"}",
                    in.getY(), in.getZ(), in.getX(), t);
            RpcException m = refused(gm, "function", params(macro));
            check(m.status() == 403 && m.getMessage().contains("Zone spawn"), "a macro line filled into the zone: " + m.getMessage());
            String fine = String.format(Locale.ROOT, "{\"commands\":[\"setblock %d %d %d minecraft:stone\"],\"for\":\"%s\"}",
                    out.getX(), out.getY(), out.getZ(), t);
            gm.dispatch().invoke(GM, "command", params(fine)).get(5, java.util.concurrent.TimeUnit.SECONDS);
            check(h.getLevel().getBlockState(out).is(net.minecraft.world.level.block.Blocks.STONE), "outside the zone it runs");
            // bots denies bots.admin too (a creative bot), and a bot without pos is checked at the world spawn.
            String creative = String.format(Locale.ROOT, "{\"name\":\"zonebot\",\"pos\":[%d,%d,%d],\"gamemode\":\"creative\"}", in.getX(), in.getY(), in.getZ());
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nfloor = \"admin\"\n[zones.spawn]\n" + box(in.offset(-1, -1, -1), in.offset(1, 1, 1))
                    + "deny = [\"bots\"]"));
            String m1 = refused(gm, "bot.spawn", params(creative)).getMessage();
            check(m1.contains("Zone spawn"), "bots denies bots.admin: " + m1);
            BlockPos spawn = Mc.spawnPos(h.getLevel().getServer().overworld());
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nfloor = \"admin\"\n[zones.spawn]\n" + box(spawn.offset(-1, -400, -1), spawn.offset(1, 400, 1))
                    + "deny = [\"bots\"]"));
            check(refused(gm, "bot.spawn", params("{\"name\":\"zonebot\"}")).getMessage().contains("Zone spawn"), "no pos: checked at spawn");
            // An operator (level 4) who is not an owner cannot make owners or agent tokens; the console can.
            var almighty = ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()).getRoot().getChild("almighty");
            var op = Mc.withLevel(builder.createCommandSourceStack(), 4);
            for (String sub : new String[]{"owner", "agent", "revoke"}) {
                check(!ua.zentix.almighty.platform.CommandTree.mayUse(almighty.getChild(sub), op), "an operator who is not an owner: /almighty " + sub);
                check(ua.zentix.almighty.platform.CommandTree.mayUse(almighty.getChild(sub), h.getLevel().getServer().createCommandSourceStack()), "the console: /almighty " + sub);
            }
        } finally {
            gm.roles().set(id, "ladder-builder", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(builder);
        }
        h.succeed();
    }

    //? if neoforge {
    /**
     * What a permission plugin leaves unset is no answer of its own, though NeoForge's API then gives the node's default:
     * a right the owner gives members through this agent reaches a member, for a method and for an effect kind, and the
     * plugin's own "no" stands above it, also when the handler asks for the default first; so does a failure to answer. A right
     * given to a role ([Tonight]) is no refusal's either. The handler asks the real one and sets a single node.
     */
    @GameTest(template = "floor", batch = "gm_ladder_unset_plugin")
    public static void whatAPluginLeavesUnsetIsNoRefusal(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        // The questions about bob: asked for by turn, as 26.4 hands the handler the player's ParseContext, which does not say whose it is.
        boolean[] ofBob = {false}, fails = {false};
        ServerPlayer ann = player(h, "unset-ann", UUID.randomUUID()), bob = player(h, "unset-bob", UUID.randomUUID());
        var active = ua.zentix.almighty.platform.Reflect.field(net.neoforged.neoforge.server.permission.PermissionAPI.class, "activeHandler");
        Object real = active.get(null);
        Thread here = Thread.currentThread();
        var api = net.neoforged.neoforge.server.permission.handler.IPermissionHandler.class;
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm.grant]\nmember = [\"bots.admin\", \"server.admin\"]"));
            Nodes.refresh(h.getLevel().getServer());
            active.set(null, java.lang.reflect.Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api}, (proxy, method, args) -> {
                if (Thread.currentThread() == here) {
                    if (method.getName().equals("getIdentifier")) return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("almighty_test", "unset");
                    if (method.getName().equals("getPermission") && ofBob[0]
                            && ((net.neoforged.neoforge.server.permission.nodes.PermissionNode<?>) args[1]).getNodeName().equals(Node.BOTS_ADMIN.key())) {
                        if (fails[0]) throw new IllegalStateException("not loaded");
                        method.invoke(real, args);
                        return false;
                    }
                }
                try {
                    return method.invoke(real, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            }));
            check(Nodes.kindValue(ann.getUUID(), "server.admin") == null, "the plugin says nothing of her");
            check(Nodes.holds(ann.getUUID(), Node.BUILD) && !Nodes.holds(ann.getUUID(), Node.BOTS_ADMIN), "the ladder answers for herself");
            check(gm.gate().holds(new ua.zentix.almighty.policy.Doer("gm", ann.getUUID()), Node.BOTS_ADMIN), "the owner's grant of a method through gm");
            var rights = gm.rights();
            check(rights.table().holds(gm.gate().subject(new ua.zentix.almighty.policy.Doer("gm", ann.getUUID())), "server.admin", null, rights.now()), "and of an effect kind");
            // An explicit refusal is what a person's consent never reaches past (EffectDecisions.consented): here there is none.
            check(rights.table().deniedBy(gm.gate().subject(new ua.zentix.almighty.policy.Doer("gm", ann.getUUID())), "others.harm", null, rights.now()) == null, "no refusal where the plugin says nothing");
            check(gm.gate().holds(new ua.zentix.almighty.policy.Doer("gm", bob.getUUID()), Node.BOTS_ADMIN), "the same grant reaches him while the plugin says nothing");
            ofBob[0] = true;
            check(!gm.gate().holds(new ua.zentix.almighty.policy.Doer("gm", bob.getUUID()), Node.BOTS_ADMIN), "the plugin's own no stands above it");
            fails[0] = true;
            check(!gm.gate().holds(new ua.zentix.almighty.policy.Doer("gm", bob.getUUID()), Node.BOTS_ADMIN), "nor does the grant reach one it fails to answer for");
            ofBob[0] = false;
            check(!rights.table().holds(gm.gate().subject(new ua.zentix.almighty.policy.Doer("other", ann.getUUID())), "others.take", null, rights.now()), "a member has no such right");
            check(gm.roles().grantEffect("others.take", Role.MEMBER, 0, "test") == null, "given to members");
            check(rights.table().holds(gm.gate().subject(new ua.zentix.almighty.policy.Doer("other", ann.getUUID())), "others.take", null, rights.now()), "and theirs beside a plugin");
        } finally {
            active.set(null, real);
            gm.roles().clearKey(ua.zentix.almighty.policy.Roles.EFFECT + "others.take");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(ann);
            h.getLevel().getServer().getPlayerList().remove(bob);
            Nodes.refresh(h.getLevel().getServer());
        }
        h.succeed();
    }

    /**
     * A permission plugin built for another version of NeoForge's permission API (LuckPerms 5.5.95 on 26.4.1) throws a
     * {@link LinkageError} on every question: the server goes on, a player who is not an owner has a guest's rights
     * whatever the preset and their granted role give, and an owner keeps theirs. The real handler is swapped for one
     * that fails on this thread only, so the tests beside this one keep the real answers.
     */
    @GameTest(template = "floor", batch = "gm_ladder_broken_plugin")
    public static void aPluginThatCannotAnswerLeavesAGuest(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer owner = player(h, "broken-owner", UUID.randomUUID()), bob = player(h, "broken-bob", UUID.randomUUID());
        var active = ua.zentix.almighty.platform.Reflect.field(net.neoforged.neoforge.server.permission.PermissionAPI.class, "activeHandler");
        Object real = active.get(null);
        Thread here = Thread.currentThread();
        var api = net.neoforged.neoforge.server.permission.handler.IPermissionHandler.class;
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]"));
            check(gm.roles().set(bob.getUUID(), "broken-bob", Role.ADMIN, null, Role.OWNER, "test") == null, "bob is an admin");
            Nodes.refresh(h.getLevel().getServer());
            check(Nodes.role(bob.getUUID()) == Role.ADMIN && Nodes.holds(bob.getUUID(), Node.APPROVE), "an admin while the handler answers");
            active.set(null, java.lang.reflect.Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api}, (proxy, method, args) -> {
                if (Thread.currentThread() == here) {
                    if (method.getName().equals("getPermission")) throw new AbstractMethodError("built for another API");
                    if (method.getName().equals("getIdentifier")) return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("almighty_test", "broken");
                }
                try {
                    return method.invoke(real, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            }));
            check(Nodes.role(bob.getUUID()) == Role.GUEST, "a guest: " + Nodes.role(bob.getUUID()));
            for (Node n : Node.values()) {
                check(Nodes.holds(bob.getUUID(), n) == Nodes.roleHolds(Role.GUEST, n), "a guest's answer for " + n);
                check(!Nodes.holdsIn(bob.getUUID(), n, "arena"), "no grant in a zone for " + n);
                check(Nodes.holds(owner.getUUID(), n), "the owner keeps " + n);
            }
            for (String kind : Nodes.KIND_NODES) check(Nodes.kindValue(bob.getUUID(), kind) == null, "no answer for the kind " + kind);
            check(Nodes.maxLevel(bob.getUUID()) == null && Nodes.quotaValue(bob.getUUID(), "build_blocks") == null, "no level and no quota from it");
            check(Nodes.role(owner.getUUID()) == Role.OWNER, "the owner stays the owner");
            // Leaving makes nobody more than a guest (#693).
            h.getLevel().getServer().getPlayerList().remove(bob);
            Nodes.refresh(h.getLevel().getServer());
            check(Nodes.role(bob.getUUID()) == Role.GUEST && !Nodes.holds(bob.getUUID(), Node.APPROVE), "a guest while away: " + Nodes.role(bob.getUUID()));
        } finally {
            active.set(null, real);
            gm.roles().set(bob.getUUID(), "broken-bob", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            Nodes.refresh(h.getLevel().getServer());
            h.getLevel().getServer().getPlayerList().remove(owner);
            if (h.getLevel().getServer().getPlayerList().getPlayer(bob.getUUID()) != null) h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }
    //?}
}
