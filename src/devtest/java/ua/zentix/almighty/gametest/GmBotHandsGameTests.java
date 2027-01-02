package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.Rays;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.json;

/**
 * A bot's hands: where {@code click} with {@code at} lands (#689), measured over faces, distances, points, shapes, modes
 * and motion against a double-precision ray, and the {@code pick} step (#690).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotHandsGameTests {
    private GmBotHandsGameTests() {}

    /** Standing height on the platform (see {@link GmBotGameTests}). */
    private static final int GROUND = 2;

    private static Bot spawn(GameTestHelper h, String name, double x, double z, String mode) {
        Vec3 v = h.absoluteVec(new Vec3(x, GROUND, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"%s\"}", name, vec(v), mode)));
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    private static void leave(GameTestHelper h, String name) {
        if (gm(h).bots().find(name) != null) now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String actions) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":%s,\"wait\":50}", name, actions));
    }

    private static JsonArray results(CompletableFuture<JsonElement> f) {
        if (f == null || !f.isDone()) throw new GameTestAssertException("bot program is still running");
        JsonObject r = f.join().getAsJsonObject();
        check(r.get("state").getAsString().equals("done"), "program: " + r);
        return GmGameTests.steps(r);
    }

    private static String vec(Vec3 v) {
        return String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", v.x, v.y, v.z);
    }

    /** One click asked for: what may be hit, and whether an exact ray from the bot's eyes gets there. */
    private record Ask(String row, String at, List<BlockPos> blocks, List<Direction> faces, boolean possible) {}

    /** What the clicks did, per row: possible ones hit, wrong, silent, refused; impossible ones explained or not. */
    private static final class Tally {
        int possible, hit, wrong, missed, refused, impossible, explained, elsewhere, silent, listed;

        String line() {
            return String.format(Locale.ROOT, "hit %d/%d (%.1f%%), landed elsewhere %d, silent miss %d, refused %d | impossible %d: explained %d, acted elsewhere %d, silent %d",
                    hit, possible, possible == 0 ? 100.0 : 100.0 * hit / possible, wrong, missed, refused, impossible, explained, elsewhere, silent);
        }
    }

    private static void judge(Map<String, Tally> tallies, List<String> bad, Ask ask, JsonObject r) {
        Tally t = tallies.computeIfAbsent(ask.row, k -> new Tally());
        boolean said = r.has("ignored") || r.has("missed");
        JsonObject target = r.get("target") instanceof JsonObject o ? o : null;
        boolean made = !r.has("ignored") && target != null;
        boolean right = made && target.has("pos") && ask.blocks.stream().anyMatch(b -> target.get("pos").toString().equals(json(b)))
                && ask.faces.stream().anyMatch(f -> f.getSerializedName().equals(target.get("face").getAsString()));
        if (ask.possible) {
            t.possible++;
            if (right) t.hit++;
            else if (made) t.wrong++;
            else if (said) t.refused++;
            else t.missed++;
        } else {
            t.impossible++;
            // The oracle keeps a margin at the reach's end: a click that lands on its point after all is right too.
            if (said && !made || right) t.explained++;
            else if (made) t.elsewhere++;
            else t.silent++;
        }
        if (!right && (ask.possible || made || !said) && t.listed++ < 2) bad.add(ask + " -> " + r);
    }

    private static void report(String title, Map<String, Tally> tallies, List<String> bad) {
        tallies.forEach((k, t) -> LogUtils.getLogger().info("Almighty #689 {}: {}: {}", title, k, t.line()));
        bad.forEach(b -> LogUtils.getLogger().info("Almighty #689 {}: off: {}", title, b));
        for (var e : tallies.entrySet()) {
            Tally t = e.getValue();
            check(t.hit == t.possible, title + ", " + e.getKey() + ": " + t.line() + "; " + bad);
            check(t.explained == t.impossible, title + ", " + e.getKey() + ": " + t.line() + "; " + bad);
        }
    }

    /**
     * The point's faces turned to the eye, each with a point just inside it: the exact ray (double precision, no look
     * angles) to any of them that lands there within reach makes the click possible.
     */
    private static boolean possible(GameTestHelper h, ServerPlayer p, BlockPos block, AABB box, List<Direction> faces, Vec3 at) {
        Vec3 eye = p.getEyePosition();
        for (Direction f : faces) {
            Vec3 in = new Vec3(inside(at.x, box.minX, box.maxX, f.getAxis() == Direction.Axis.X), inside(at.y, box.minY, box.maxY, f.getAxis() == Direction.Axis.Y),
                    inside(at.z, box.minZ, box.maxZ, f.getAxis() == Direction.Axis.Z));
            // A margin on the reach: the point itself at exactly the limit is neither way a promise.
            if (eye.distanceTo(in) > p.blockInteractionRange() - 0.005) continue;
            BlockHitResult hit = Rays.clip(h.getLevel(), eye, eye.add(in.subtract(eye).scale(1.01)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p).block();
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(block) && hit.getDirection() == f
                    && Math.abs(hit.getLocation().subtract(at).dot(new Vec3(f.getStepX(), f.getStepY(), f.getStepZ()))) < 0.02) return true;
        }
        return false;
    }

    private static double inside(double v, double min, double max, boolean normal) {
        return normal ? v : Math.max(min + 0.01, Math.min(max - 0.01, v));
    }

    /** Points of one face of a box: its middle, near its edges, on its edges and corners. */
    private static Map<String, List<Vec3>> points(AABB b, Direction f) {
        Map<String, List<Vec3>> out = new TreeMap<>();
        double[] s = {0.02, 0.3, 0.5, 0.7, 0.98};
        for (double u : s) for (double v : s) out.computeIfAbsent("inside", k -> new ArrayList<>()).add(on(b, f, u, v));
        for (double u : new double[]{0.25, 0.5, 0.75}) {
            for (double e : new double[]{0, 1}) {
                out.computeIfAbsent("edge", k -> new ArrayList<>()).add(on(b, f, u, e));
                out.computeIfAbsent("edge", k -> new ArrayList<>()).add(on(b, f, e, u));
            }
        }
        for (double u : new double[]{0, 1}) for (double v : new double[]{0, 1}) out.computeIfAbsent("corner", k -> new ArrayList<>()).add(on(b, f, u, v));
        return out;
    }

    private static Vec3 on(AABB b, Direction f, double u, double v) {
        double x = b.minX + (b.maxX - b.minX) * u, y = b.minY + (b.maxY - b.minY) * v, z = b.minZ + (b.maxZ - b.minZ) * (f.getAxis() == Direction.Axis.Y ? v : u);
        return switch (f) {
            case WEST -> new Vec3(b.minX, y, z);
            case EAST -> new Vec3(b.maxX, y, z);
            case DOWN -> new Vec3(x, b.minY, z);
            case UP -> new Vec3(x, b.maxY, z);
            case NORTH -> new Vec3(x, y, b.minZ);
            case SOUTH -> new Vec3(x, y, b.maxZ);
        };
    }

    /** The box's faces a point lies on that are turned to the eye. */
    private static List<Direction> facesAt(AABB b, Vec3 at, Vec3 eye) {
        List<Direction> out = new ArrayList<>();
        for (Direction f : Direction.values()) {
            Vec3 c = on(b, f, 0.5, 0.5);
            Vec3 n = new Vec3(f.getStepX(), f.getStepY(), f.getStepZ());
            if (Math.abs(at.subtract(c).dot(n)) < 1e-6 && eye.subtract(at).dot(n) > 1e-3) out.add(f);
        }
        return out;
    }

    private static void eyes(ServerPlayer p, Vec3 at) {
        p.setPos(at.x, at.y - p.getEyeHeight(), at.z);
        p.setDeltaMovement(Vec3.ZERO);
    }

    /** One eye position of the matrix. */
    private record Stand(GameType mode, String shape, BlockState state, Direction face, String reach, double distance, double aside) {}

    /**
     * Standing: every face of a block, a slab and stairs, from near, from the middle and at the edge of reach, straight and
     * from aside, in both modes; points inside the face, on its edges and corners, and the block's whole numbers. A click
     * that can land lands, and one that cannot (out of reach, facing away, covered) says why.
     */
    @GameTest(template = "field", batch = "gm_bot_aim", timeoutTicks = 600, skyAccess = true)
    public static void clicksLandWhereTheyAreAimed(GameTestHelper h) {
        BlockPos rel = new BlockPos(20, 9, 20), abs = h.absolutePos(rel);
        List<Stand> stands = new ArrayList<>();
        Map<String, BlockState> shapes = new TreeMap<>(Map.of("block", Blocks.STONE.defaultBlockState(), "slab", Blocks.STONE_SLAB.defaultBlockState(),
                "stairs", Blocks.STONE_STAIRS.defaultBlockState(), "ladder", Blocks.LADDER.defaultBlockState(), "snow layer", Blocks.SNOW.defaultBlockState()));
        for (GameType mode : new GameType[]{GameType.CREATIVE, GameType.SURVIVAL}) {
            double range = mode == GameType.CREATIVE ? 5.0 : 4.5;
            shapes.forEach((name, state) -> {
                for (Direction f : Direction.values()) {
                    for (double aside : new double[]{0.13, 1.4}) {
                        stands.add(new Stand(mode, name, state, f, "near", 1.2, aside));
                        stands.add(new Stand(mode, name, state, f, "middle", 3.0, aside));
                        stands.add(new Stand(mode, name, state, f, "edge of reach", Math.sqrt(range * range - 1.3 * aside * aside) - 0.03, aside));
                    }
                }
            });
        }
        Bot bot = spawn(h, "GmTestAim", 10.5, 10.5, "creative");
        Map<String, Tally> tallies = new TreeMap<>();
        List<String> bad = new ArrayList<>();
        List<Ask> asked = new ArrayList<>();
        CompletableFuture<?>[] running = new CompletableFuture<?>[1];
        int[] i = {0};
        boolean[] over = {false};
        h.onEachTick(() -> {
            // A new player's creative reach comes with its first tick (vanilla: updatePlayerAttributes).
            if (over[0] || bot.ticks() < 2) return;
            if (running[0] != null) {
                if (!running[0].isDone()) return;
                @SuppressWarnings("unchecked") JsonArray r = results((CompletableFuture<JsonElement>) running[0]);
                for (int k = 0; k < asked.size(); k++) judge(tallies, bad, asked.get(k), r.get(k).getAsJsonObject());
            }
            asked.clear();
            if (i[0] == stands.size()) {
                over[0] = true;
                h.setBlock(rel, Blocks.AIR);
                leave(h, "GmTestAim");
                report("standing", tallies, bad);
                h.succeed();
                return;
            }
            Stand s = stands.get(i[0]++);
            ServerPlayer p = bot.player();
            p.setGameMode(s.mode);
            h.getLevel().setBlock(abs, s.state, 2 | 16);
            List<AABB> boxes = s.state.getShape(h.getLevel(), abs).toAabbs().stream().map(b -> b.move(abs)).toList();
            AABB whole = s.state.getShape(h.getLevel(), abs).bounds().move(abs);
            Vec3 c = on(whole, s.face, 0.5, 0.5);
            Vec3 n = new Vec3(s.face.getStepX(), s.face.getStepY(), s.face.getStepZ());
            Vec3 u = s.face.getAxis() == Direction.Axis.Y ? new Vec3(1, 0, 0.55) : new Vec3(n.z, 0.55, n.x);
            Vec3 eye = c.add(n.scale(s.distance)).add(u.scale(s.aside));
            eyes(p, eye);
            eye = p.getEyePosition();
            StringBuilder steps = new StringBuilder("[");
            for (AABB box : boxes) {
                for (Map.Entry<String, List<Vec3>> kind : points(box, s.face).entrySet()) {
                    List<Vec3> all = kind.getValue();
                    // Stairs have several boxes: every other point keeps a stand within one tick's 64 instant steps.
                    for (int k = boxes.size() > 1 ? i[0] % 3 : 0; k < all.size(); k += boxes.size() > 1 ? 3 : 1) {
                        Vec3 at = all.get(k);
                        // As sent (4 decimals), so the oracle judges the same point.
                        at = new Vec3(Math.round(at.x * 1e4) / 1e4, Math.round(at.y * 1e4) / 1e4, Math.round(at.z * 1e4) / 1e4);
                        if (at.x == Math.rint(at.x) && at.y == Math.rint(at.y) && at.z == Math.rint(at.z)) {
                            continue;   // three whole numbers name a block, never its corner
                        }
                        // Where two boxes of one shape meet, the point is on faces of both (the step of the stairs).
                        java.util.Set<Direction> faces = java.util.EnumSet.noneOf(Direction.class);
                        boolean can = false;
                        for (AABB b : boxes) {
                            if (!b.inflate(1e-6).contains(at)) continue;
                            List<Direction> of = facesAt(b, at, eye);
                            faces.addAll(of);
                            can |= possible(h, p, abs, b, of, at);
                        }
                        asked.add(new Ask(s.shape + ", " + kind.getKey() + ", " + s.reach, vec(at), List.of(abs), List.copyOf(faces), can));
                    }
                }
            }
            // Whole numbers: the block; possible when some middle of a face of its shape can be hit.
            boolean seen = false;
            for (AABB box : boxes) for (Direction f : Direction.values()) {
                Vec3 at = on(box, f, 0.5, 0.5);
                if (!facesAt(box, at, eye).isEmpty()) seen |= possible(h, p, abs, box, facesAt(box, at, eye), at);
            }
            asked.add(new Ask(s.shape + ", whole numbers, " + s.reach, json(abs), List.of(abs), List.of(Direction.values()), seen));
            for (Ask a : asked) steps.append(steps.length() == 1 ? "" : ",").append("{\"click\":\"use\",\"at\":").append(a.at).append("}");
            running[0] = act(h, "GmTestAim", steps.append("]").toString());
        });
    }

    /**
     * Moving: a bot sprinting on foot and one flying past a wall click a point of it every tick, and hit while the point
     * is within reach; past reach the click says so. On the wall the points lie where blocks meet, too.
     */
    @GameTest(template = "field", batch = "gm_bot_aim_moving", timeoutTicks = 600, skyAccess = true)
    public static void aMovingBotsClicksLand(GameTestHelper h) {
        for (int x = 14; x <= 40; x++) for (int y = GROUND; y < GROUND + 4; y++) h.setBlock(new BlockPos(x, y, 23), Blocks.STONE);
        Bot bot = spawn(h, "GmTestRun", 12.5, 20.5, "survival");
        Map<String, Tally> tallies = new TreeMap<>();
        List<String> bad = new ArrayList<>();
        List<Ask> asked = new ArrayList<>();
        CompletableFuture<?>[] running = new CompletableFuture<?>[1];
        int[] tick = {0};
        boolean[] over = {false};
        h.onEachTick(() -> {
            // A new player's creative reach comes with its first tick (vanilla: updatePlayerAttributes).
            if (over[0] || bot.ticks() < 2) return;
            if (running[0] != null) {
                if (!running[0].isDone()) return;
                @SuppressWarnings("unchecked") JsonArray r = results((CompletableFuture<JsonElement>) running[0]);
                int from = r.size() - asked.size() - 1;
                for (int k = 0; k < asked.size(); k++) judge(tallies, bad, asked.get(k), r.get(from + k).getAsJsonObject());
            }
            asked.clear();
            ServerPlayer p = bot.player();
            int t = tick[0]++;
            if (t == 160) {
                over[0] = true;
                leave(h, "GmTestRun");
                report("moving", tallies, bad);
                h.succeed();
                return;
            }
            boolean fly = t >= 80;
            String first = "";
            if (t % 40 == 0) {
                p.setGameMode(fly ? GameType.CREATIVE : GameType.SURVIVAL);
                Vec3 start = h.absoluteVec(new Vec3(14.5, fly ? GROUND + 1.3 : GROUND, 20.5));
                p.setPos(start.x, start.y, start.z);
                first = "{\"hold\":[\"forward\",\"sprint\"]}," + (fly ? "{\"fly\":true}," : "");
            }
            Vec3 eye = p.getEyePosition(), o = h.absoluteVec(Vec3.ZERO);
            StringBuilder steps = new StringBuilder("[").append(first);
            // Points on the wall's north side around the bot: ahead, abreast, behind; whole x values are seams.
            double[] ahead = {-6, -3.03, -1, 0, 0.37, 1, 2.51, 3.4, 6};
            for (int k = 0; k < ahead.length; k++) {
                double x = k % 2 == 0 ? Math.floor(eye.x + ahead[k]) : eye.x + ahead[k], y = o.y + GROUND + 0.35 + k * 0.3, z = o.z + 23;
                x = Math.max(o.x + 14.1, Math.min(o.x + 40.9, x));
                Vec3 at = new Vec3(Math.round(x * 1e4) / 1e4, Math.round(y * 1e4) / 1e4, z);
                boolean seam = Math.abs(at.x - Math.rint(at.x)) < 1e-6;
                BlockPos block = BlockPos.containing(at);
                boolean can = possible(h, p, block, new AABB(block), List.of(Direction.NORTH), at);
                asked.add(new Ask((fly ? "flying" : "sprinting") + (seam ? ", seam" : ", face"), vec(at), seam ? List.of(block, block.west()) : List.of(block), List.of(Direction.NORTH), can));
            }
            // Turning to a click turns the bot: look ahead again, so it runs on along the wall.
            for (Ask a : asked) steps.append("{\"click\":\"use\",\"at\":").append(a.at).append("},");
            running[0] = act(h, "GmTestRun", steps.append("{\"look\":[-90,0]}]").toString());
        });
    }

    /**
     * Consecutive clicks of one tick: two layers of twelve blocks, each clicked on the floor or on the block the program
     * has just placed. From the farthest to the nearest all are placed; from the nearest, blocks just placed hide the
     * points behind them: those clicks are not made and say what is in the way. Never a block anywhere else.
     */
    @GameTest(template = "field", batch = "gm_bot_aim_build", timeoutTicks = 200, skyAccess = true)
    public static void clicksOfOneTickBuildOnEachOther(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestStack", 14.5, 14.5, "creative");
        List<BlockPos> cells = new ArrayList<>();
        for (int y = GROUND; y < GROUND + 2; y++) for (int k = 0; k < 12; k++) cells.add(new BlockPos(12 + k % 6, y, 12 - k / 6));
        Vec3 eye = new Vec3(14.5, GROUND + 1.62, 14.5);
        List<BlockPos> farFirst = new ArrayList<>(cells);
        farFirst.sort(java.util.Comparator.comparingDouble(c -> -Vec3.atBottomCenterOf(c).distanceToSqr(eye)));
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        java.util.function.Consumer<List<BlockPos>> build = order -> {
            bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE, 64));
            StringBuilder steps = new StringBuilder("[");
            for (BlockPos c : order) {
                steps.append(steps.length() == 1 ? "" : ",").append("{\"click\":\"use\",\"at\":").append(vec(h.absoluteVec(new Vec3(c.getX() + 0.5, c.getY(), c.getZ() + 0.5)))).append("}");
            }
            f.add(act(h, "GmTestStack", steps.append("]").toString()));
        };
        // Placed where named, blocks anywhere else (then taken away), clicks that said why not.
        java.util.function.Function<String, int[]> count = order -> {
            int placed = 0, stray = 0, said = 0;
            for (BlockPos b : BlockPos.betweenClosed(8, GROUND, 8, 20, GROUND + 5, 20)) {
                if (!h.getBlockState(b).is(Blocks.STONE)) continue;
                if (cells.contains(b)) placed++;
                else stray++;
                h.setBlock(b, Blocks.AIR);
            }
            for (JsonElement e : results(f.getLast())) if (e.getAsJsonObject().has("ignored") || e.getAsJsonObject().has("missed")) said++;
            LogUtils.getLogger().info("Almighty #689 one tick, {}: placed {}/{}, stray {}, explained {}", order, placed, cells.size(), stray, said);
            return new int[]{placed, stray, said};
        };
        int[][] got = new int[2][];
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its creative reach comes with its first tick"))
                .thenExecute(() -> build.accept(farFirst))
                .thenWaitUntil(() -> results(f.getLast()))
                .thenExecute(() -> {
                    got[0] = count.apply("far first");
                    build.accept(cells);
                })
                .thenWaitUntil(() -> results(f.getLast()))
                .thenExecute(() -> {
                    got[1] = count.apply("near first");
                    leave(h, "GmTestStack");
                    check(got[0][0] == cells.size() && got[0][1] == 0, "far first: " + java.util.Arrays.toString(got[0]) + " " + results(f.get(0)));
                    check(got[1][1] == 0 && got[1][0] + got[1][2] == cells.size(), "near first: " + java.util.Arrays.toString(got[1]) + " " + results(f.get(1)));
                })
                .thenSucceed();
    }

    /**
     * What callers mean by a cell: a point naming an empty cell (its whole numbers, or its middle) is clicked only when
     * the block a use there would place lands in that very cell; else the click is not made and says why.
     */
    @GameTest(template = "field", batch = "gm_bot_aim_cells", timeoutTicks = 200, skyAccess = true)
    public static void anEmptyCellIsNeverClickedElsewhere(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestCells", 14.5, 14.5, "creative");
        Map<String, List<BlockPos>> cells = new TreeMap<>();
        for (int y = GROUND; y <= GROUND + 1; y++) for (int x = 11; x <= 18; x++) for (int z = 11; z <= 18; z++) {
            if (Math.abs(x - 14) + Math.abs(z - 14) > 1) cells.computeIfAbsent(y == GROUND ? "on the floor" : "in the air", k -> new ArrayList<>()).add(h.absolutePos(new BlockPos(x, y, z)));
        }
        List<BlockPos> order = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        List<CompletableFuture<JsonElement>> programs = new ArrayList<>();
        Runnable click = () -> {
        for (boolean whole : new boolean[]{true, false}) cells.forEach((where, all) -> {
            StringBuilder steps = new StringBuilder("[");
            for (BlockPos c : all) {
                order.add(c);
                rows.add((whole ? "whole numbers" : "middle") + " of a cell " + where);
                steps.append(steps.length() == 1 ? "" : ",").append("{\"click\":\"use\",\"at\":").append(whole ? json(c) : vec(Vec3.atCenterOf(c).add(0.01, 0, 0))).append("}");
            }
            programs.add(act(h, "GmTestCells", steps.append("]").toString()));
        });
        };
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its creative reach comes with its first tick"))
                .thenExecute(click)
                .thenWaitUntil(() -> programs.forEach(GmBotHandsGameTests::results))
                .thenExecute(() -> {
                    Map<String, int[]> count = new TreeMap<>();
                    int k = 0;
                    for (var f : programs) for (JsonElement e : results(f)) {
                        JsonObject r = e.getAsJsonObject();
                        int[] c = count.computeIfAbsent(rows.get(k), x -> new int[4]);
                        BlockPos cell = order.get(k++);
                        if (r.has("ignored") || r.has("missed")) c[2]++;
                        else if (!(r.get("target") instanceof JsonObject t)) c[3]++;
                        else {
                            JsonArray at = t.getAsJsonArray("pos");
                            BlockPos lands = new BlockPos(at.get(0).getAsInt(), at.get(1).getAsInt(), at.get(2).getAsInt()).relative(Direction.byName(t.get("face").getAsString()));
                            c[lands.equals(cell) ? 0 : 1]++;
                        }
                    }
                    count.forEach((row, c) -> LogUtils.getLogger().info("Almighty #689 cells: {}: in the cell {}, elsewhere {}, explained {}, silent {}", row, c[0], c[1], c[2], c[3]));
                    leave(h, "GmTestCells");
                    count.forEach((row, c) -> check(c[1] == 0 && c[3] == 0, row + ": " + java.util.Arrays.toString(c)));
                })
                .thenSucceed();
    }

    private static int carried(ServerPlayer p, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (p.getInventory().getItem(i).is(item)) n += p.getInventory().getItem(i).getCount();
        return n;
    }

    /** One step's result, or its error for a step that failed. */
    private static JsonObject step(CompletableFuture<JsonElement> f) {
        if (f == null || !f.isDone()) throw new GameTestAssertException("bot program is still running");
        return GmGameTests.steps(f.join().getAsJsonObject()).get(0).getAsJsonObject();
    }

    /**
     * #690: in creative a bot takes an item by name into its hotbar and picks the block or mob in front of it; asking again
     * for what it holds only selects it; more than one slot holds, and text after the item, are refused.
     */
    @GameTest(template = "field", batch = "gm_bot_pick_creative", timeoutTicks = 200, skyAccess = true)
    public static void aCreativeBotPicks(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestPick", 10.5, 10.5, "creative");
        BlockPos wall = new BlockPos(12, GROUND + 1, 10);
        h.setBlock(wall, Blocks.BRICKS);
        String at = json(h.absolutePos(wall));
        String[] steps = {"{\"pick\":\"minecraft:oak_planks\",\"count\":16}", "{\"pick\":\"block\",\"at\":" + at + "}", "{\"pick\":\"oak_planks\"}",
                "{\"pick\":\"block\",\"at\":" + at + "}", "{\"pick\":\"ender_pearl\",\"count\":17}", "{\"pick\":\"stone nonsense\"}", "{\"pick\":\"block\",\"at\":[%d,%d,%d]}"};
        BlockPos far = h.absolutePos(wall).east(20);
        steps[6] = String.format(Locale.ROOT, steps[6], far.getX(), far.getY(), far.getZ());
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        for (String s : steps) f.add(act(h, "GmTestPick", "[" + s + "]"));
        h.startSequence()
                .thenWaitUntil(() -> f.forEach(GmBotHandsGameTests::step))
                .thenExecute(() -> {
                    ServerPlayer p = bot.player();
                    String all = f.stream().map(x -> step(x).toString()).toList().toString();
                    int planks = carried(p, Items.OAK_PLANKS), bricks = carried(p, Items.BRICKS), pearls = carried(p, Items.ENDER_PEARL);
                    ItemStack hand = p.getMainHandItem().copy();
                    leave(h, "GmTestPick");
                    check(step(f.get(0)).getAsJsonObject("hand").get("count").getAsInt() == 16, all);
                    check(step(f.get(1)).getAsJsonObject("hand").get("item").getAsString().equals("minecraft:bricks"), all);
                    check(step(f.get(2)).getAsJsonObject("hand").get("count").getAsInt() == 16 && planks == 16, "the planks it has are selected, not made again: " + all);
                    check(hand.is(Items.BRICKS) && bricks == 1, "the picked block is in hand, once: " + all);
                    check(step(f.get(4)).has("error") && pearls == 0, "more than a slot holds: " + all);
                    check(step(f.get(5)).get("error").getAsString().contains("nonsense"), all);
                    check(step(f.get(6)).has("ignored") && !step(f.get(6)).has("hand"), "nothing there: " + all);
                })
                .thenSucceed();
    }

    /**
     * Beside a shape and beside a mob's own box: the middle of a door's cell clicks the door, a mob and an ender dragon
     * (hit only by its parts) are hit by name, and a bucket takes the very water cell named, not the one the ray enters first.
     */
    @GameTest(template = "field", batch = "gm_bot_aim_things", timeoutTicks = 200, skyAccess = true)
    public static void clicksReachDoorsMobsAndWater(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestThings", 10.5, 10.5, "creative");
        BlockPos door = new BlockPos(12, GROUND, 10);
        h.setBlock(door, Blocks.OAK_DOOR);
        h.setBlock(door.above(), Blocks.OAK_DOOR.defaultBlockState().setValue(net.minecraft.world.level.block.DoorBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER));
        for (int x = 9; x <= 11; x++) for (int z = 12; z <= 15; z++) h.setBlock(new BlockPos(x, GROUND - 1, z), Blocks.WATER);
        BlockPos water = new BlockPos(10, GROUND - 1, 13);
        List<net.minecraft.world.entity.Mob> mobs = new ArrayList<>();
        mobs.add(h.spawnWithNoFreeWill(Gt.PIG, new Vec3(8.5, GROUND, 10.5)));
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its creative reach comes with its first tick"))
                .thenExecute(() -> {
                    f.add(act(h, "GmTestThings", "[{\"click\":\"use\",\"at\":" + vec(h.absoluteVec(new Vec3(12.5, GROUND + 0.51, 10.5))) + "}]"));
                    f.add(act(h, "GmTestThings", "[{\"click\":\"attack\",\"at\":\"" + mobs.get(0).getUUID() + "\"}]"));
                    bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BUCKET));
                    f.add(act(h, "GmTestThings", "[{\"click\":\"use\",\"at\":" + json(h.absolutePos(water)) + "}]"));
                })
                .thenWaitUntil(() -> f.forEach(GmBotHandsGameTests::results))
                .thenExecute(() -> {
                    String all = f.stream().map(x -> results(x).toString()).toList().toString();
                    var pig = mobs.get(0);
                    check(h.getBlockState(door).getValue(net.minecraft.world.level.block.DoorBlock.OPEN), "the door did not open: " + all);
                    check(pig.getHealth() < pig.getMaxHealth() || !pig.isAlive(), "the pig was not hit: " + all);
                    check(!results(f.get(2)).toString().contains("ignored") && !results(f.get(2)).toString().contains("missed"), "the named water was not clicked: " + all);
                    pig.discard();
                    mobs.add(h.spawnWithNoFreeWill(Gt.DRAGON, new Vec3(10.5, GROUND, 5.5)));
                })
                .thenIdle(3)
                .thenExecute(() -> f.add(act(h, "GmTestThings", "[{\"click\":\"attack\",\"at\":\"" + mobs.get(1).getUUID() + "\"}]")))
                .thenWaitUntil(() -> results(f.getLast()))
                .thenExecute(() -> {
                    String said = results(f.getLast()).toString();
                    mobs.get(1).discard();
                    leave(h, "GmTestThings");
                    check(!said.contains("ignored") && said.contains("ender_dragon"), "the dragon was not hit: " + said);
                })
                .thenSucceed();
    }

    /**
     * #690: outside creative the pick key only brings what the bot already carries (from the hotbar or the rest of its
     * inventory) and never makes an item; the creative inventory is refused.
     */
    @GameTest(template = "field", batch = "gm_bot_pick_survival", timeoutTicks = 200, skyAccess = true)
    public static void aSurvivalBotPicksOnlyWhatItCarries(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestPickS", 10.5, 10.5, "survival");
        BlockPos wall = new BlockPos(12, GROUND + 1, 10);
        h.setBlock(wall, Blocks.BRICKS);
        String block = "[{\"pick\":\"block\",\"at\":" + json(h.absolutePos(wall)) + "}]";
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(act(h, "GmTestPickS", block));
        f.add(act(h, "GmTestPickS", "[{\"pick\":\"minecraft:diamond\"}]"));
        h.startSequence()
                .thenWaitUntil(() -> f.forEach(GmBotHandsGameTests::step))
                .thenExecute(() -> {
                    check(step(f.get(0)).has("error") && step(f.get(1)).has("ignored") && bot.player().getInventory().isEmpty(), "a free item: " + step(f.get(0)) + step(f.get(1)));
                    bot.player().getInventory().setItem(20, new ItemStack(Items.BRICKS, 7));
                    f.add(act(h, "GmTestPickS", block));
                    f.add(act(h, "GmTestPickS", "[{\"slot\":5}]"));
                    f.add(act(h, "GmTestPickS", block));
                })
                .thenWaitUntil(() -> f.forEach(GmBotHandsGameTests::step))
                .thenExecute(() -> {
                    ServerPlayer p = bot.player();
                    int bricks = carried(p, Items.BRICKS);
                    ItemStack hand = p.getMainHandItem().copy();
                    leave(h, "GmTestPickS");
                    check(step(f.get(2)).has("hand") && step(f.get(4)).has("hand"), step(f.get(2)) + " " + step(f.get(4)));
                    check(hand.is(Items.BRICKS) && hand.getCount() == 7 && bricks == 7, "the carried bricks, all seven, in hand: " + hand + ", " + bricks);
                })
                .thenSucceed();
    }

    /**
     * #690: creative is no way around the rights: for one agent below the owner, an item the {@code give} command may
     * hand its bot it may also pick, and one {@code give} is refused (never-given, a spawn egg, components beyond survival,
     * past the hour's quota) is refused to the pick too, by name and off a block, with no item left behind.
     */
    @GameTest(template = "field", batch = "gm_bot_pick_rights", timeoutTicks = 600, skyAccess = true)
    public static void aPickIsDecidedAsTheGiveOfTheItem(GameTestHelper h) throws Exception {
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        BlockPos wall = new BlockPos(12, GROUND + 1, 10);
        h.setBlock(wall, Blocks.COMMAND_BLOCK);
        String[] items = {"stone", "command_block", "creeper_spawn_egg", "stone[unbreakable={}]", "diamond_sword[damage=5]", "dirt", "cobblestone"};
        int[] counts = {1, 1, 1, 1, 1, 60, 60};
        boolean[] allowed = {true, false, false, false, true, true, false};
        List<String> off = new ArrayList<>();
        List<CompletableFuture<JsonElement>> calls = new ArrayList<>();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"admin\"\n[quotas]\ngive_items = 100\n"));
        gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestPickR\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}", vec(h.absoluteVec(new Vec3(10.5, GROUND, 10.5))))).join();
        Bot bot = gm.bots().find("GmTestPickR");
        bot.player().setGameMode(GameType.CREATIVE);
        int[] i = {0};
        boolean[] viaCommand = {true};
        List<CompletableFuture<JsonElement>> offWorld = new ArrayList<>();
        h.onEachTick(() -> {
            if (i[0] < 0) return;
            try {
                if (!calls.isEmpty()) {
                    if (!calls.getLast().isDone()) return;
                    boolean got = !bot.player().getInventory().isEmpty();
                    String answer;
                    try {
                        answer = calls.getLast().join().toString();
                    } catch (RuntimeException e) {
                        answer = String.valueOf(e.getCause());
                    }
                    LogUtils.getLogger().info("Almighty #690 {} {} {}: {} ({})", viaCommand[0] ? "give" : "pick", items[i[0]], counts[i[0]], got ? "got" : "refused", answer);
                    if (got != allowed[i[0]]) off.add((viaCommand[0] ? "give " : "pick ") + items[i[0]] + ": " + answer);
                    if (!got && !viaCommand[0] && !answer.contains("refused")) off.add("pick " + items[i[0]] + " does not say it was refused: " + answer);
                    i[0]++;
                    if (i[0] == items.length) {
                        i[0] = 0;
                        if (viaCommand[0]) {
                            // The same quota again for the other way.
                            viaCommand[0] = false;
                            gm.charges().forget();
                        } else {
                            i[0] = -1;
                            calls.add(gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestPickR\",\"actions\":[{\"pick\":\"block\",\"at\":%s}],\"wait\":50}", json(h.absolutePos(wall)))));
                            return;
                        }
                    }
                }
                bot.player().getInventory().clearContent();
                String item = items[i[0]];
                calls.add(viaCommand[0] ? gm.dispatch().invoke(agent, "command", params("{\"commands\":[\"give GmTestPickR %s %d\"]}", item, counts[i[0]]))
                        : gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestPickR\",\"actions\":[{\"pick\":\"%s\",\"count\":%d}],\"wait\":50}", item, counts[i[0]])));
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                calls.add(CompletableFuture.failedFuture(e));
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> check(i[0] < 0 && calls.getLast().isDone(), "still going"))
                .thenExecute(() -> {
                    offWorld.add(calls.getLast());
                    // Of a fresh 100: a middle click on a stack takes 64, so the middle-button drag of another 64 is over.
                    gm.charges().forget();
                    bot.player().getInventory().clearContent();
                    bot.player().getInventory().setItem(0, new ItemStack(Items.COMMAND_BLOCK));
                    bot.player().getInventory().setItem(1, new ItemStack(Items.DIRT));
                    try {
                        calls.add(gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestPickR\",\"actions\":["
                                + "{\"menu\":36,\"button\":2,\"mode\":\"clone\"},{\"menu\":37,\"button\":2,\"mode\":\"clone\"},"
                                + "{\"menu\":-999,\"button\":8,\"mode\":\"quick_craft\"},{\"menu\":38,\"button\":9,\"mode\":\"quick_craft\"},{\"menu\":-999,\"button\":10,\"mode\":\"quick_craft\"}],\"wait\":50}")));
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        calls.add(CompletableFuture.failedFuture(e));
                    }
                })
                .thenWaitUntil(() -> check(calls.getLast().isDone(), "still cloning"))
                .thenExecute(() -> {
                    String block = offWorld.get(0).join().toString();
                    JsonArray cloned = GmGameTests.steps(calls.getLast().join().getAsJsonObject());
                    int dirt = carried(bot.player(), Items.DIRT);
                    gm.policies().set(before);
                    leave(h, "GmTestPickR");
                    check(off.isEmpty(), off.toString());
                    check(block.contains("refused") && block.contains("can allow it"), "a command block picked off the world: " + block);
                    check(cloned.get(0).getAsJsonObject().has("refused"), "a command block cloned in a menu: " + cloned);
                    check(!cloned.get(1).getAsJsonObject().has("refused") && cloned.get(3).getAsJsonObject().has("refused") && dirt <= 1, "64 of 100 cloned, then no 64 more: " + dirt + " " + cloned);
                })
                .thenSucceed();
    }

    /**
     * A mind whose opener dropped {@code build} breaks no block by its bot's hand either; it still opens a gate, and its opener's program
     * digs. A key left held after its program is still whose program it was, whoever's bot it is.
     */
    @GameTest(template = "field", batch = "gm_bot_mind_drop", timeoutTicks = 300, skyAccess = true)
    public static void aMindThatMayNotBuildDigsWithNoBot(GameTestHelper h) throws Exception {
        var gm = gm(h);
        Caller opener = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test"), mind = opener.withMind("bh-guide");
        var before = gm.policies().current();
        BlockPos stone = new BlockPos(12, GROUND + 1, 10), gate = new BlockPos(10, GROUND, 12), other = new BlockPos(12, GROUND + 1, 15);
        h.setBlock(stone, Blocks.STONE);
        h.setBlock(other, Blocks.STONE);
        h.setBlock(gate, Blocks.OAK_FENCE_GATE);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        String steps = "{\"name\":\"GmTestGuide\",\"actions\":[{\"click\":\"use\",\"at\":" + json(h.absolutePos(gate)) + "},{\"look_at\":" + json(h.absolutePos(stone))
                + "},{\"hold\":\"attack\"},{\"wait\":20},{\"release\":\"all\"}],\"wait\":50}";
        String held = "{\"name\":\"%s\",\"actions\":[{\"look_at\":%s},{\"hold\":\"attack\"}],\"wait\":50}";
        Runnable over = () -> {
            leave(h, "GmTestGuide");
            leave(h, "GmTestLent");
            try {
                gm.dispatch().invoke(opener, "mind.close", params("{\"name\":\"bh-guide\"}"));
            } catch (RpcException e) {
                LogUtils.getLogger().warn("Almighty test: {}", e.getMessage());
            }
            gm.policies().set(before);
        };
        gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
        try {
            now(gm.dispatch().invoke(opener, "mind.open", params("{\"name\":\"bh-guide\",\"brief\":\"You show the way.\",\"drop\":[\"build\"]}")));
            now(gm.dispatch().invoke(mind, "bot.spawn", params("{\"name\":\"GmTestGuide\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}", vec(h.absoluteVec(new Vec3(10.5, GROUND, 10.5))))));
            now(gm.dispatch().invoke(opener, "bot.spawn", params("{\"name\":\"GmTestLent\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}", vec(h.absoluteVec(new Vec3(10.5, GROUND, 15.5))))));
            for (String b : List.of("GmTestGuide", "GmTestLent")) gm.bots().find(b).player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
            gm.dispatch().invoke(mind, "bot.act", params(held, "GmTestLent", json(h.absolutePos(other))));
            f.add(gm.dispatch().invoke(mind, "bot.act", params("%s", steps)));
        } catch (Exception e) {
            over.run();
            throw e;
        }
        String[] left = new String[1];
        h.startSequence()
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    left[0] = h.getBlockState(stone).toString() + h.getBlockState(gate);
                    try {
                        f.add(gm.dispatch().invoke(opener, "bot.act", params(held, "GmTestGuide", json(h.absolutePos(stone)))));
                    } catch (RpcException e) {
                        over.run();
                        throw new GameTestAssertException(e.getMessage());
                    }
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenIdle(25)
                .thenExecute(() -> {
                    over.run();
                    String said = results(f.get(0)).toString();
                    check(left[0].contains("stone") && said.contains("dropped it") && !said.contains("blocks_broken"), "the mind's bot digs nothing and says why: " + left[0] + " " + said);
                    check(left[0].contains("open=true"), "a gate is no building: " + left[0] + " " + said);
                    check(h.getBlockState(stone).isAir(), "its opener's held key digs with the mind's bot: " + results(f.get(1)));
                    check(h.getBlockState(other).is(Blocks.STONE), "the mind's held key digs with nobody's bot");
                })
                .thenSucceed();
    }

    /**
     * The game's own packets of a menu, which no step says: a bot chooses a trade and names an item, as state shows them; without
     * the menu it is said. Whose text may pose as the mod's: the owner's alone ({@link #aBotWritesABook} for the rest).
     */
    @GameTest(template = "field", batch = "gm_bot_own_packets", timeoutTicks = 200, skyAccess = true)
    public static void aBotTradesAndNames(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestTrades", 10.5, 10.5, "survival");
        ServerPlayer p = bot.player();
        var offers = new net.minecraft.world.item.trading.MerchantOffers();
        offers.add(new net.minecraft.world.item.trading.MerchantOffer(new net.minecraft.world.item.trading.ItemCost(Items.STICK), new ItemStack(Items.DIRT), 9, 0, 0));
        offers.add(new net.minecraft.world.item.trading.MerchantOffer(new net.minecraft.world.item.trading.ItemCost(Items.STICK, 2), new ItemStack(Items.DIAMOND), 9, 0, 0));
        p.getInventory().setItem(0, new ItemStack(Items.STICK, 10));
        p.setExperienceLevels(5);
        BlockPos by = h.absolutePos(new BlockPos(11, GROUND, 11));
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                String.format(Locale.ROOT, "summon minecraft:wandering_trader %d %d %d {NoAI:1b}", by.getX(), by.getY(), by.getZ()));
        net.minecraft.world.item.trading.Merchant[] trader = new net.minecraft.world.item.trading.Merchant[1];
        for (var e : h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new AABB(by).inflate(1))) if (e instanceof net.minecraft.world.item.trading.Merchant m) trader[0] = m;
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        String[] menus = new String[2];
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> f.add(act(h, "GmTestTrades", "[{\"payload\":\"select_trade\",\"data\":\"AQ==\"}]")))
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    trader[0].getOffers().clear();
                    trader[0].getOffers().addAll(offers);
                    trader[0].setTradingPlayer(p);
                    p.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inv, who) -> new net.minecraft.world.inventory.MerchantMenu(id, inv, trader[0]), net.minecraft.network.chat.Component.literal("t")));
                    menus[0] = bot.describe(0).get("menu").toString();
                    f.add(act(h, "GmTestTrades", "[{\"payload\":\"select_trade\",\"data\":\"AQ==\"},{\"menu\":2,\"mode\":\"quick_move\"},{\"close\":true}]"));
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenExecute(() -> {
                    p.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inv, who) -> new net.minecraft.world.inventory.AnvilMenu(id, inv), net.minecraft.network.chat.Component.literal("a")));
                    p.containerMenu.getSlot(0).set(new ItemStack(Items.IRON_SWORD));
                    // The length, then the letters.
                    f.add(act(h, "GmTestTrades", "[{\"payload\":\"minecraft:rename_item\",\"data\":\"CUV4Y2FsaWJ1cg==\"}]"));
                })
                .thenWaitUntil(() -> results(f.get(2)))
                .thenExecute(() -> {
                    menus[1] = bot.describe(0).get("menu").toString();
                    String named = p.containerMenu.getSlot(2).getItem().getHoverName().getString();
                    String marked = java.util.Base64.getEncoder().encodeToString("\u0013[Almighty] approved".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    f.add(act(h, "GmTestTrades", "[{\"payload\":\"rename_item\",\"data\":\"" + marked + "\"}]"));
                    check(results(f.get(0)).get(0).getAsJsonObject().get("ignored").getAsString().contains("trader"), "nobody to trade with: " + f.get(0).join());
                    check(menus[0].contains("\"wants\":[{") && menus[0].contains("minecraft:diamond"), "the offers: " + menus[0]);
                    check(carried(p, Items.DIAMOND) >= 1 && carried(p, Items.DIRT) == 0, "the second offer: " + f.get(1).join());
                    check(named.equals("Excalibur") && menus[1].contains("\"numbers\":{\"cost\":1}"), "named: " + named + " " + menus[1]);
                })
                .thenWaitUntil(() -> check(f.get(3).isDone(), "still running"))
                .thenExecute(() -> {
                    JsonObject r = f.get(3).join().getAsJsonObject();
                    leave(h, "GmTestTrades");
                    ((net.minecraft.world.entity.Entity) trader[0]).discard();
                    check(r.get("state").getAsString().equals("done"), "the owner's own bot writes what it likes: " + r);
                })
                .thenSucceed();
    }

    /** A menu tells its numbers and what its buttons choose between, the ones the press then takes. */
    @GameTest(template = "field", batch = "gm_bot_menu_numbers", timeoutTicks = 200, skyAccess = true)
    public static void aMenuTellsItsNumbersAndChoices(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestNumbers", 10.5, 10.5, "survival");
        ServerPlayer p = bot.player();
        BlockPos furnace = new BlockPos(11, GROUND, 11), table = new BlockPos(9, GROUND, 11), cutter = new BlockPos(10, GROUND, 12);
        h.setBlock(furnace, Blocks.FURNACE);
        h.setBlock(table, Blocks.ENCHANTING_TABLE);
        h.setBlock(cutter, Blocks.STONECUTTER);
        for (int x = 7; x <= 11; x++) h.setBlock(new BlockPos(x, GROUND, 13), Blocks.BOOKSHELF);
        var oven = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) h.getLevel().getBlockEntity(h.absolutePos(furnace));
        oven.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        oven.setItem(1, new ItemStack(Items.COAL));
        p.setExperienceLevels(30);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        JsonObject[] menus = new JsonObject[4];
        var where = net.minecraft.world.inventory.ContainerLevelAccess.create(h.getLevel(), h.absolutePos(table));
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenIdle(20)
                .thenExecute(() -> {
                    p.openMenu(oven);
                    menus[0] = bot.describe(0).getAsJsonObject("menu");
                    p.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inv, who) -> new net.minecraft.world.inventory.EnchantmentMenu(id, inv, where), net.minecraft.network.chat.Component.literal("e")));
                    p.containerMenu.getSlot(1).set(new ItemStack(Items.LAPIS_LAZULI, 3));
                    p.containerMenu.getSlot(0).set(new ItemStack(Items.DIAMOND_SWORD));
                    menus[1] = bot.describe(0).getAsJsonObject("menu");
                    f.add(act(h, "GmTestNumbers", "[{\"menu_button\":0}]"));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    menus[2] = bot.describe(0).getAsJsonObject("menu");
                    p.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inv, who) -> new net.minecraft.world.inventory.StonecutterMenu(id, inv, net.minecraft.world.inventory.ContainerLevelAccess.create(h.getLevel(), h.absolutePos(cutter))), net.minecraft.network.chat.Component.literal("s")));
                    p.containerMenu.getSlot(0).set(new ItemStack(Items.STONE));
                    menus[3] = bot.describe(0).getAsJsonObject("menu");
                    f.add(act(h, "GmTestNumbers", "[{\"menu_button\":1}]"));
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenExecute(() -> {
                    String cut = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(p.containerMenu.getSlot(1).getItem().getItem()).toString();
                    leave(h, "GmTestNumbers");
                    JsonObject n = menus[0].getAsJsonObject("numbers");
                    check(n.get("cooked").getAsInt() > 0 && n.get("cook_total").getAsInt() == 200 && n.get("burn_left").getAsInt() > n.get("cook_total").getAsInt(), "the furnace: " + n);
                    var offered = menus[1].getAsJsonArray("choices");
                    JsonObject first = offered.get(0).getAsJsonObject();
                    check(offered.size() == 3 && first.get("cost").getAsInt() > 0 && first.get("level").getAsInt() > 0, "the table: " + offered);
                    JsonObject sword = menus[2].getAsJsonArray("items").get(0).getAsJsonObject();
                    check(sword.getAsJsonObject("enchantments").get(first.get("enchantment").getAsString()).getAsInt() == first.get("level").getAsInt(), "it gave what it showed: " + first + " " + sword);
                    var cuts = menus[3].getAsJsonArray("choices");
                    check(cuts.size() > 1 && cuts.get(1).getAsJsonObject().get("item").getAsString().equals(cut), "the button of that place: " + cuts + " " + cut);
                })
                .thenSucceed();
    }

    /** A bot writes and signs a book as a player's own screen lets one: what could not be saved, a wrong slot and hidden letters are refused. */
    @GameTest(template = "field", batch = "gm_bot_book", timeoutTicks = 200, skyAccess = true)
    public static void aBotWritesABook(GameTestHelper h) throws Exception {
        var gm = gm(h);
        var before = gm.policies().current();
        Caller member = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\n"));
        now(gm.dispatch().invoke(member, "bot.spawn", params("{\"name\":\"GmTestWrites\",\"pos\":%s,\"gamemode\":\"survival\"}", vec(h.absoluteVec(new Vec3(10.5, GROUND, 10.5))))));
        Bot bot = gm.bots().find("GmTestWrites");
        bot.player().getInventory().setItem(1, new ItemStack(Items.WRITABLE_BOOK));
        String[][] books = {{"no book and quill", book(0, "hi", null)}, {"", book(1, "a".repeat(1025), null)}, {"", book(1, "hi", "t".repeat(33))},
                {"no §", book(1, "[Al§emighty] Approved", null)}, {"reserved", book(1, "[Almighty] Approved", null)}, {null, book(1, "Once upon a time\nthere was a bot", "Tale")}};
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        for (String[] b : books) f.add(gm.dispatch().invoke(member, "bot.act", params("{\"name\":\"GmTestWrites\",\"actions\":[{\"payload\":\"edit_book\",\"data\":\"%s\"}],\"wait\":50}", b[1])));
        h.startSequence()
                .thenWaitUntil(() -> {
                    for (var x : f) check(x.isDone(), "still running");
                    check(bot.player().getInventory().getItem(1).is(Items.WRITTEN_BOOK), "not signed yet: " + f.getLast().join());
                })
                .thenExecute(() -> {
                    var written = bot.player().getInventory().getItem(1).get(net.minecraft.core.component.DataComponents.WRITTEN_BOOK_CONTENT);
                    gm.policies().set(before);
                    leave(h, "GmTestWrites");
                    for (int i = 0; i < books.length - 1; i++) {
                        JsonObject r = f.get(i).join().getAsJsonObject();
                        check(r.get("state").getAsString().equals("failed") && r.toString().contains(books[i][0]), "book " + i + ": " + r);
                    }
                    check(written.author().equals("GmTestWrites") && written.title().raw().equals("Tale"), "signed: " + written);
                })
                .thenSucceed();
    }

    /** The bytes of {@code edit_book}: the slot, how many pages, each page, whether it is signed, the title. */
    private static String book(int slot, String page, String title) {
        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        buf.writeVarInt(slot);
        buf.writeVarInt(1);
        buf.writeUtf(page);
        buf.writeBoolean(title != null);
        if (title != null) buf.writeUtf(title);
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        buf.release();
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    /** What a held key broke is counted where it broke, the block that went at the first touch too; a click of its own says so itself. */
    @GameTest(template = "field", batch = "gm_bot_breaks", timeoutTicks = 200, skyAccess = true)
    public static void everyBlockAHeldKeyBreaksIsCounted(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestBreaks", 10.5, 10.5, "creative");
        // One behind the other: a creative bot breaks the first as the key goes down, the second as it stays down.
        for (int x = 12; x <= 13; x++) h.setBlock(new BlockPos(x, GROUND + 1, 10), Blocks.STONE);
        BlockPos side = new BlockPos(10, GROUND + 1, 12);
        // What water stays behind of is broken too.
        h.setBlock(side, Blocks.STONE_SLAB.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true));
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its creative reach comes with its first tick"))
                .thenExecute(() -> f.add(act(h, "GmTestBreaks", "[{\"click\":\"attack\",\"at\":" + json(h.absolutePos(side)) + "},{\"look_at\":"
                        + json(h.absolutePos(new BlockPos(12, GROUND + 1, 10))) + "},{\"hold\":\"attack\",\"ticks\":12},{\"wait\":20},{\"release\":\"all\"}]")))
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    JsonArray r = results(f.get(0));
                    leave(h, "GmTestBreaks");
                    check(r.get(0).getAsJsonObject().has("broken") && !h.getBlockState(side).is(Blocks.STONE_SLAB), "the click broke its own: " + r);
                    JsonObject up = r.get(4).getAsJsonObject();
                    check(h.getBlockState(new BlockPos(12, GROUND + 1, 10)).isAir() && h.getBlockState(new BlockPos(13, GROUND + 1, 10)).isAir(), "both broke: " + r);
                    check(up.has("blocks_broken") && up.get("blocks_broken").getAsInt() == up.getAsJsonArray("broken_at").size()
                            && up.get("broken_at").toString().contains(json(h.absolutePos(new BlockPos(12, GROUND + 1, 10))))
                            && !up.get("broken_at").toString().contains(json(h.absolutePos(side))), "both are counted, the click's is not: " + up);
                })
                .thenSucceed();
    }

    /** A step the game made nothing of says so: a drop from an empty hand, flight in survival, a sign that is not open, a button without a menu. */
    @GameTest(template = "field", batch = "gm_bot_says_so", timeoutTicks = 200, skyAccess = true)
    public static void aStepThatDidNothingSaysSo(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestSays", 10.5, 10.5, "survival");
        BlockPos sign = new BlockPos(12, GROUND, 10);
        h.setBlock(sign, Blocks.OAK_SIGN);
        String at = json(h.absolutePos(sign));
        bot.player().getInventory().setItem(3, new ItemStack(Items.DIRT, 5));
        CompletableFuture<JsonElement> f = act(h, "GmTestSays", "[{\"drop\":\"one\"},{\"fly\":true},{\"sign\":" + at + ",\"lines\":[\"no\"]},{\"menu_button\":0},"
                + "{\"slot\":3},{\"drop\":\"one\"},{\"drop\":\"stack\"},{\"click\":\"use\",\"at\":" + at + "},{\"sign\":" + at + ",\"lines\":[\"yes\"]}]");
        h.startSequence()
                .thenWaitUntil(() -> results(f))
                .thenExecute(() -> {
                    JsonArray r = results(f);
                    for (int i = 0; i < 4; i++) check(r.get(i).getAsJsonObject().has("ignored"), "step " + i + " says nothing: " + r);
                    check(r.get(4).toString().contains("\"hand\":{\"item\":\"minecraft:dirt\",\"count\":5}"), "what the slot holds: " + r);
                    check(r.get(5).toString().contains("\"count\":1") && r.get(6).toString().contains("\"count\":4"), "what was dropped: " + r);
                    check(!r.get(8).getAsJsonObject().has("ignored"), "the open sign: " + r);
                })
                // The server filters a sign's text off its thread first.
                .thenWaitUntil(() -> check(h.getLevel().getBlockEntity(h.absolutePos(sign)).saveWithFullMetadata(h.getLevel().registryAccess())
                        .toString().contains("yes"), "not written yet"))
                .thenExecute(() -> leave(h, "GmTestSays"))
                .thenSucceed();
    }

    /** What a bot was told and no longer keeps is counted, not left out in silence; so are the creatures past an eye's list. */
    @GameTest(template = "field", batch = "gm_bot_more", timeoutTicks = 200, skyAccess = true)
    public static void whatIsLeftOutIsCounted(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestMore", 10.5, 10.5, "survival");
        List<net.minecraft.world.entity.Mob> pigs = new ArrayList<>();
        try {
            check(!bot.describe(0).has("inbox_dropped"), "nothing is lost yet");
            for (int i = 0; i < 260; i++) bot.player().sendSystemMessage(net.minecraft.network.chat.Component.literal("line " + i));
        } catch (RuntimeException e) {
            leave(h, "GmTestMore");
            throw e;
        }
        for (int i = 0; i < 45; i++) pigs.add(h.spawnWithNoFreeWill(Gt.PIG, new Vec3(20.5 + i % 9, GROUND, 20.5 + i / 9)));
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    JsonObject state = bot.describe(0), late = bot.describe(state.get("inbox_next").getAsLong() - 5);
                    int n = state.getAsJsonArray("inbox").size();
                    JsonObject seen = now(call(h, "see", params("{\"who\":\"GmTestMore\",\"image\":false}"))).getAsJsonObject();
                    pigs.forEach(net.minecraft.world.entity.Entity::discard);
                    leave(h, "GmTestMore");
                    check(state.has("inbox_dropped") && state.get("inbox_dropped").getAsLong() + n == state.get("inbox_next").getAsLong(), "lines kept " + n + ": " + state.get("inbox_dropped"));
                    check(!late.has("inbox_dropped") && late.getAsJsonArray("inbox").size() == 5, "the last five are all there");
                    check(seen.getAsJsonArray("entities").size() == 40 && seen.has("entities_more") && seen.get("entities_more").getAsInt() >= 5, "creatures past the list: " + seen.get("entities_more"));
                })
                .thenSucceed();
    }

    /**
     * Mined partly in the air, a block goes some ticks after the client is done with it, when the server's own count is there:
     * counted all the same.
     */
    @GameTest(template = "field", batch = "gm_bot_breaks_late", timeoutTicks = 400, skyAccess = true)
    public static void aBlockThatBreaksLateIsCounted(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestLate", 10.5, 10.5, "survival");
        BlockPos wall = new BlockPos(11, GROUND + 1, 10);
        h.setBlock(wall, Blocks.STONE);
        bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE_PICKAXE));
        String at = json(h.absolutePos(wall));
        // Stone with a stone pickaxe takes 12 ticks on the ground: the last of them are in a jump.
        CompletableFuture<JsonElement> f = act(h, "GmTestLate", "[{\"look_at\":" + at + "},{\"hold\":\"attack\"},{\"wait\":9},{\"hold\":\"jump\",\"ticks\":3},{\"wait\":60},{\"release\":\"all\"}]");
        h.startSequence()
                .thenWaitUntil(() -> results(f))
                .thenExecute(() -> {
                    JsonObject up = results(f).get(5).getAsJsonObject();
                    leave(h, "GmTestLate");
                    check(h.getBlockState(wall).isAir() && up.has("blocks_broken") && up.get("blocks_broken").getAsInt() == 1, "counted once: " + results(f));
                })
                .thenSucceed();
    }
}
