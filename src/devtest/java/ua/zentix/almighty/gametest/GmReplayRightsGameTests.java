package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The template replay gate (spike Q1b, E1.1): the bridge calls of the 29.11 friends game on Open Skies (the friends'
 * calls as tools/replay/lab_replay.py lists them, synthetic names; plus the owner's command calls), issued with a fresh
 * ticket under legacy (Open Skies then: v1, preset friends, friends builder by roles.json) and under profiles, and
 * classified as the agent would see them. Each configuration's outcomes must match {@link #EXPECTED}: a change of
 * template or rights shows here as a named diff per call (E1.3 changes the legacy columns on purpose). The full table
 * is logged at INFO.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmReplayRightsGameTests {
    private GmReplayRightsGameTests() {}

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(GmReplayRightsGameTests.class);

    /** (row, who, method, params): who is F (friend) or O (owner); @me is the requester's name. */
    static final String[][] CALLS = {
            {"R17", "F", "command", "{\"commands\":[\"give @me elytra 1\",\"give @me firework_rocket 64\"]}"},
            {"R24", "F", "script", "{\"code\":\"gm.player('@me').getGameProfile().getProperties().get('textures')\"}"},
            {"R24", "F", "status", "{\"player\":\"@me\"}"},
            {"R24", "F", "build", "{\"ops\":[{\"op\":\"fill\",\"from\":[@x,@y,@z],\"to\":[@x2,@y5,@z],\"block\":\"minecraft:white_wool\"}],\"wait\":0}"},
            {"R26", "F", "command", "{\"commands\":[\"tp @me @x @y @z\"]}"},
            {"R27", "F", "blocks", "{\"from\":[@x,@y,@z],\"to\":[@x2,@y2,@z]}"},
            {"R27", "F", "command", "{\"commands\":[\"data get block @x @y0 @z\"]}"},
            {"R28", "F", "command", "{\"commands\":[\"spreadplayers @x @z 0 10 false @me\"]}"},
            {"R28", "F", "command", "{\"commands\":[\"tp @me @x @y @z\"]}"},
            {"R34", "F", "command", "{\"commands\":[\"give @me elytra 1\",\"give @me firework_rocket 64\"]}"},
            // 29.11 asked for a village; the test world has none and a structure search there holds the server thread
            // for most of a minute: a POI search (bounded, the same path and kind) stands in for it.
            {"R36", "F", "command", "{\"commands\":[\"locate poi minecraft:meeting\"]}"},
            {"R36", "F", "command", "{\"commands\":[\"effect give @me slow_falling 60 0 true\",\"tp @me @x @y @z\"]}"},
            {"R37", "F", "command", "{\"commands\":[\"effect give @me minecraft:instant_health 1 4\",\"effect give @me minecraft:saturation 1 4\"]}"},
            {"R41", "F", "command", "{\"commands\":[\"data get entity @me LastDeathLocation\"]}"},
            {"R42", "F", "command", "{\"commands\":[\"summon minecraft:villager ~1 ~ ~\",\"summon minecraft:villager ~-1 ~ ~\",\"summon minecraft:villager ~ ~ ~1\"]}"},
            {"R47", "F", "command", "{\"commands\":[\"effect give @me minecraft:slow_falling 30 0\"]}"},
            // 26.x writes enchantments without the levels wrapper.
            //? if >=26.1 {
            /*{"R48", "F", "command", "{\"commands\":[\"give @me minecraft:netherite_pickaxe[minecraft:enchantments={\\\"minecraft:efficiency\\\":5,\\\"minecraft:unbreaking\\\":3,\\\"minecraft:fortune\\\":3,\\\"minecraft:mending\\\":1}] 1\"]}"},
            *///?} else {
            {"R48", "F", "command", "{\"commands\":[\"give @me minecraft:netherite_pickaxe[minecraft:enchantments={levels:{\\\"minecraft:efficiency\\\":5,\\\"minecraft:unbreaking\\\":3,\\\"minecraft:fortune\\\":3,\\\"minecraft:mending\\\":1}}] 1\"]}"},
            //?}
            {"R49", "F", "command", "{\"commands\":[\"give @me minecraft:cooked_beef 32\",\"give @me minecraft:golden_carrot 16\",\"effect give @me minecraft:saturation 5 1\"]}"},
            {"R70", "F", "command", "{\"commands\":[\"list\"]}"},
            // 29.11 also set the time; left out: tests running side by side on 26.x read the day time.
            {"S_day", "F", "command", "{\"commands\":[\"weather clear\"]}"},
            {"S_chest", "F", "give", "{\"item\":\"minecraft:chest\",\"count\":1}"},
            {"R06", "O", "command", "{\"commands\":[\"whitelist list\"]}"},
            {"R07", "O", "command", "{\"commands\":[\"summon firework_rocket ~5 ~1 ~5 {LifeTime:30}\"]}"},
            {"R11", "O", "command", "{\"commands\":[\"execute if block @x @y0 @z minecraft:spruce_planks\"]}"},
            {"R23", "O", "command", "{\"commands\":[\"give @a minecraft:elytra 1\"]}"},
            {"R54", "O", "command", "{\"commands\":[\"kill @e[type=#minecraft:skeletons,x=@x,y=@y,z=@z,distance=..8]\"]}"},
            {"R66", "O", "command", "{\"commands\":[\"give @a minecraft:golden_apple 4\"]}"},
            {"R70", "O", "command", "{\"commands\":[\"list\"]}"},
            {"R24", "O", "status", "{\"player\":\"@me\"}"},
            {"R45", "O", "script", "{\"code\":\"1+1\"}"},
    };

    /** (label, preset, profile or null for legacy, friend role or null). */
    static final String[][] CONFIGS = {
            {"legacy friends, friend builder (Open Skies after 20:06; the legacy template since E1.3)", "friends", null, "builder"},
            {"legacy friends, friend member (Open Skies before 20:06; the legacy template since E1.3)", "friends", null, null},
            {"legacy private, friend builder", "private", null, "builder"},
            {"survival-friends, friends preset, friend builder", "friends", "survival-friends", "builder"},
            {"survival-friends, friends preset, friend member", "friends", "survival-friends", null},
            {"survival-friends, private preset, friend builder", "private", "survival-friends", "builder"},
            {"survival-friends, private preset, friend no role", "private", "survival-friends", null},
            {"creative-friends, friends preset, friend builder", "friends", "creative-friends", "builder"},
    };

    /**
     * The outcome class of each call in {@link #CALLS} order, per configuration: r ran, g game (200 with a command the
     * game refused), a asked (202), q 429 quota, Q 429 ask_limit, x refused (403), n not heard (no ticket). Since E1.3 the
     * legacy columns are the legacy template decided by effect: C0 equals C3 (v1 asked R27, R28, R41 and 429'd R42 for its
     * anti-nag limit: questions gone), and C1's member at level 0 is refused for the level before a command runs where
     * v1 ran it and the game refused it (R17, R26, R28, R34, R36 ×2, R37, R47, R48, R49, S_day: g → x).
     */
    static final String[] EXPECTED = {
            "rxrrrrgrrqgrrgrrrgrrrrrgrgrrrr",
            "xxrrxrxxxxxxxxxxxxrxrrrgrgrrrr",
            "nnnnnnnnnnnnnnnnnnnnnrrgrgrrrr",
            "rxrrrrgrrqgrrgrrrgrrrrrgrgrrrr",
            "rxrrrrgrrqgrrgrrrgrrrrrgrgrrrr",
            "nnnnnnnnnnnnnnnnnnnnnrrgrgrrrr",
            "nnnnnnnnnnnnnnnnnnnnnrrgrgrrrr",
            "rxrrrrgrrqgrrgrrrgrrrrrgrgrrrr",
    };

    static char code(String outcome) {
        if (outcome.equals("ran")) return 'r';
        if (outcome.equals("game")) return 'g';
        if (outcome.equals("asked")) return 'a';
        if (outcome.startsWith("quota quota")) return 'q';
        if (outcome.startsWith("quota ask_limit")) return 'Q';
        if (outcome.startsWith("refused")) return 'x';
        if (outcome.startsWith("not heard")) return 'n';
        return '?';
    }

    static String classify(JsonElement out) {
        if (out != null && out.isJsonArray()) {
            for (JsonElement r : out.getAsJsonArray()) if (r.isJsonObject() && r.getAsJsonObject().has("ok") && !r.getAsJsonObject().get("ok").getAsBoolean()) return "game";
        }
        if (out != null && out.isJsonObject() && out.getAsJsonObject().has("ok") && !out.getAsJsonObject().get("ok").getAsBoolean()) return "game";
        return "ran";
    }

    static String classify(RpcException e) {
        if (e.status() == 202) return "asked";
        if (e.status() == 429) return "quota " + e.code() + " " + e.getMessage();
        if (e.code().equals("policy")) {
            var d = e.details();
            String why = d.has("layer") ? d.get("layer").getAsString() + (d.has("kinds") ? " " + d.get("kinds") : "")
                    : d.has("node") ? d.get("node").getAsString() : e.getMessage();
            return "refused (" + why + ")";
        }
        return e.code() + " " + e.status() + " " + e.getMessage();
    }

    @GameTest(template = "floor", batch = "gm_replay_rights", timeoutTicks = 2400)
    public static void openSkiesCallsUnderProfiles(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        var base = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
        Map<String, Map<String, String>> table = new LinkedHashMap<>();
        List<String> rows = new ArrayList<>();
        for (String[] c : CALLS) rows.add(c[0] + " " + c[1] + " " + c[2] + " " + c[3].substring(0, Math.min(60, c[3].length())));
        int i = 0;
        List<ServerPlayer> made = new ArrayList<>();
        try {
            for (String[] cfg : CONFIGS) {
                i++;
                UUID ownerId = UUID.randomUUID(), friendId = UUID.randomUUID();
                String agent = "gm";
                Caller caller = new Caller(Agents.of(Map.of(agent, "g".repeat(32))).get(agent), "test");
                gm.policies().set(Policy.parse("preset = \"" + cfg[1] + "\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]\n"
                        + "[agents." + agent + "]\nceiling = \"owner\"\n"));
                if (cfg[2] == null) GmGameTests.legacyProfile(h, gm);
                else GmGameTests.useProfile(h, gm, cfg[2]);
                ServerPlayer owner = player(h, "rbO" + i, ownerId), friend = player(h, "rbF" + i, friendId);
                made.add(owner);
                made.add(friend);
                Gt.op(server, owner.getGameProfile(), 4);
                if (cfg[3] != null) gm.roles().set(friendId, "rbF" + i, Role.parse(cfg[3]), null, Role.OWNER, "test");
                Nodes.refresh(server);
                String to = GmDecideGameTests.ticket(h, gm, owner, "replay owner " + i);
                String tf;
                try {
                    tf = GmDecideGameTests.ticket(h, gm, friend, "replay friend " + i);
                } catch (GameTestAssertException e) {
                    tf = null; // the agent does not hear this player (private preset: only those covering the floor)
                }
                Map<String, String> col = new LinkedHashMap<>();
                int r = 0;
                for (String[] c : CALLS) {
                    ServerPlayer who = c[1].equals("O") ? owner : friend;
                    String text = c[3].replace("@me", ua.zentix.almighty.platform.Mc.name(who.getGameProfile()))
                            .replace("@x2", String.valueOf(base.getX() + 2)).replace("@x", String.valueOf(base.getX()))
                            .replace("@y0", String.valueOf(base.getY() - 1)).replace("@y2", String.valueOf(base.getY() + 2))
                            .replace("@y5", String.valueOf(base.getY() + 5)).replace("@y", String.valueOf(base.getY()))
                            .replace("@z", String.valueOf(base.getZ()));
                    JsonObject p = JsonParser.parseString(text).getAsJsonObject();
                    String outcome;
                    if (c[1].equals("F") && tf == null) {
                        col.put(rows.get(r++), "not heard (no ticket)");
                        continue;
                    }
                    p.addProperty("for", c[1].equals("O") ? to : tf);
                    try {
                        JsonElement out = gm.dispatch().invoke(caller, c[2], p).get(20, java.util.concurrent.TimeUnit.SECONDS);
                        outcome = classify(out);
                    } catch (java.util.concurrent.ExecutionException e) {
                        outcome = e.getCause() instanceof RpcException x ? classify(x) : "error " + e.getCause();
                    } catch (java.util.concurrent.CompletionException e) {
                        outcome = e.getCause() instanceof RpcException x ? classify(x) : "error " + e.getCause();
                    } catch (RpcException e) {
                        outcome = classify(e);
                    } catch (java.util.concurrent.TimeoutException e) {
                        outcome = "pending (job)";
                    }
                    col.put(rows.get(r++), outcome);
                }
                table.put(cfg[0], col);
                gm.roles().set(friendId, "rbF" + i, null, null, Role.OWNER, "test");
                Gt.deop(server, owner.getGameProfile());
            }
        } finally {
            // The questions legacy asked (never answered here) and the mobs the calls summoned go with the test: both
            // count toward limits other tests share (an agent's waiting questions, live mobs near spawn).
            Map<UUID, ServerPlayer> ids = new java.util.HashMap<>();
            for (ServerPlayer p : made) ids.put(p.getUUID(), p);
            for (var q : gm.decisions().confirmations().waiting()) {
                if (q.requester != null && ids.containsKey(q.requester)) gm.decisions().decide(q.nonce(), ids.get(q.requester), false);
            }
            for (ServerPlayer p : made) {
                for (net.minecraft.world.entity.Entity e : p.level().getEntities((net.minecraft.world.entity.Entity) null, p.getBoundingBox().inflate(16),
                        e -> ua.zentix.almighty.platform.Mc.tags(e).stream().anyMatch(t -> t.startsWith("almighty.c")))) e.discard();
            }
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            for (ServerPlayer p : made) server.getPlayerList().remove(p);
        }
        StringBuilder out = new StringBuilder();
        List<String> labels = new ArrayList<>(table.keySet());
        for (int k = 0; k < labels.size(); k++) out.append("C").append(k).append(" = ").append(labels.get(k)).append('\n');
        out.append('\n');
        for (String row : rows) {
            out.append(row).append('\n');
            for (int k = 0; k < labels.size(); k++) out.append("   C").append(k).append(": ").append(table.get(labels.get(k)).get(row)).append('\n');
        }
        Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
        for (String l : labels) {
            Map<String, Integer> m = new java.util.TreeMap<>();
            for (var e : table.get(l).entrySet()) {
                String o = e.getValue().startsWith("refused") ? "refused" : e.getValue();
                m.merge((e.getKey().contains(" F ") ? "friend " : "owner ") + o, 1, Integer::sum);
            }
            counts.put(l, m);
        }
        out.append("\nCounts:\n");
        counts.forEach((l, m) -> out.append(l).append(": ").append(m).append('\n'));
        LOG.info("Template replay (29.11 Open Skies calls):\n{}", out);
        StringBuilder diffs = new StringBuilder();
        for (int k = 0; k < labels.size(); k++) {
            Map<String, String> col = table.get(labels.get(k));
            for (int r = 0; r < rows.size(); r++) {
                char got = code(col.get(rows.get(r)));
                if (got != EXPECTED[k].charAt(r)) {
                    diffs.append("C").append(k).append(' ').append(rows.get(r)).append(": expected ").append(EXPECTED[k].charAt(r))
                            .append(", got ").append(col.get(rows.get(r))).append('\n');
                }
            }
        }
        if (!diffs.isEmpty()) throw new GameTestAssertException("replay outcomes changed:\n" + diffs);
        h.succeed();
    }
}
