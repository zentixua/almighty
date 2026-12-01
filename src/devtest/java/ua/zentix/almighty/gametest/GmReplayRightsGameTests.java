package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * SPIKE (Q1b): the bridge calls of the 29.11 friends game on Open Skies (the friends' calls as tools/replay/lab_replay.py
 * lists them, synthetic names; plus the owner's command calls), issued with a fresh ticket under legacy (today's Open
 * Skies: v1, preset friends, friends builder by roles.json) and under profiles, and classified as the agent would see
 * them: ran, game (200 with a command the game refused), asked (202), refused (403 with node or layer), quota (429).
 * Writes {@code $TMPDIR/q1b-replay.txt}. Never asserts on outcomes: a measurement.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmReplayRightsGameTests {
    private GmReplayRightsGameTests() {}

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
            {"R36", "F", "command", "{\"commands\":[\"locate structure #minecraft:village\"]}"},
            {"R36", "F", "command", "{\"commands\":[\"effect give @me slow_falling 60 0 true\",\"tp @me @x @y @z\"]}"},
            {"R37", "F", "command", "{\"commands\":[\"effect give @me minecraft:instant_health 1 4\",\"effect give @me minecraft:saturation 1 4\"]}"},
            {"R41", "F", "command", "{\"commands\":[\"data get entity @me LastDeathLocation\"]}"},
            {"R42", "F", "command", "{\"commands\":[\"summon minecraft:villager ~1 ~ ~\",\"summon minecraft:villager ~-1 ~ ~\",\"summon minecraft:villager ~ ~ ~1\"]}"},
            {"R47", "F", "command", "{\"commands\":[\"effect give @me minecraft:slow_falling 30 0\"]}"},
            {"R48", "F", "command", "{\"commands\":[\"give @me minecraft:netherite_pickaxe[minecraft:enchantments={levels:{\\\"minecraft:efficiency\\\":5,\\\"minecraft:unbreaking\\\":3,\\\"minecraft:fortune\\\":3,\\\"minecraft:mending\\\":1}}] 1\"]}"},
            {"R49", "F", "command", "{\"commands\":[\"give @me minecraft:cooked_beef 32\",\"give @me minecraft:golden_carrot 16\",\"effect give @me minecraft:saturation 5 1\"]}"},
            {"R70", "F", "command", "{\"commands\":[\"list\"]}"},
            {"S_day", "F", "command", "{\"commands\":[\"time set day\",\"weather clear\"]}"},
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
            {"legacy friends, friend builder (Open Skies after 20:06)", "friends", null, "builder"},
            {"legacy friends, friend member (Open Skies before 20:06)", "friends", null, null},
            {"legacy private, friend builder", "private", null, "builder"},
            {"survival-friends, friends preset, friend builder", "friends", "survival-friends", "builder"},
            {"survival-friends, friends preset, friend member", "friends", "survival-friends", null},
            {"survival-friends, private preset, friend builder", "private", "survival-friends", "builder"},
            {"survival-friends, private preset, friend no role", "private", "survival-friends", null},
            {"creative-friends, friends preset, friend builder", "friends", "creative-friends", "builder"},
    };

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

    @GameTest(template = "floor", batch = "q1b_replay", timeoutTicks = 2400)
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
                Path toml = gm.profiles().worldToml();
                if (cfg[2] == null) {
                    Files.deleteIfExists(toml);
                } else {
                    Files.createDirectories(toml.getParent());
                    Files.writeString(toml, "profile = \"" + cfg[2] + "\"\n");
                }
                gm.profiles().refresh(server.getResourceManager(), Long.MAX_VALUE / 2 + i * 1_000_000_000L);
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
                } catch (net.minecraft.gametest.framework.GameTestAssertException e) {
                    tf = null; // the agent does not hear this player (private preset: only those covering the floor)
                }
                Map<String, String> col = new LinkedHashMap<>();
                int r = 0;
                for (String[] c : CALLS) {
                    ServerPlayer who = c[1].equals("O") ? owner : friend;
                    String text = c[3].replace("@me", who.getGameProfile().getName())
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
            Files.deleteIfExists(gm.profiles().worldToml());
            gm.profiles().refresh(server.getResourceManager(), Long.MAX_VALUE - 1);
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
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "q1b-replay.txt"), out.toString());
        h.succeed();
    }
}
