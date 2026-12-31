package ua.zentix.almighty.building;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** World-independent build plan: blocks remain raw strings. */
class BuildPlanTest {
    private static BuildPlan<String> plan(String json) throws RpcException {
        return plan(json, 1_000_000);
    }

    private static BuildPlan<String> plan(String json, long max) throws RpcException {
        JsonArray ops = JsonParser.parseString(json).getAsJsonArray();
        return BuildPlan.parse(ops, s -> {
            if (s.contains("bad")) throw RpcException.badRequest("unknown block " + s);
            return s;
        }, -64, 319, max);
    }

    /**
     * One building is one call (docs/features/building.md, Limits): no count of operations refuses a plan, only its
     * positions do, and that refusal names the owner's setting and never tells anyone to cut the building up.
     */
    @Test
    void onlyPositionsBoundAPlan() throws Exception {
        StringBuilder ops = new StringBuilder("[");
        for (int i = 0; i < 50_000; i++) {
            ops.append(i == 0 ? "" : ",").append("{\"op\":\"set\",\"pos\":[").append(i % 250).append(",0,").append(i / 250).append("],\"block\":\"stone\"}");
        }
        String json = ops.append("]").toString();
        BuildPlan<String> plan = plan(json, 50_000);
        assertEquals(50_000, plan.size());
        assertEquals(50_000, drain(plan, new ArrayList<>()).size());
        RpcException e = assertThrows(RpcException.class, () -> plan(json, 49_999));
        assertTrue(e.getMessage().contains("49999") && e.getMessage().contains("work.build_max_blocks"), e.getMessage());
        assertFalse(e.getMessage().matches("(?i).*(split|parts|several|pieces).*"), e.getMessage());
    }

    /** All positions: "x,y,z" to block (+ "!" for keep). */
    private static Map<String, String> drain(BuildPlan<String> plan, List<String> order) {
        Map<String, String> out = new HashMap<>();
        BuildPlan.Placement<String> p = new BuildPlan.Placement<>();
        while (plan.next(p)) {
            String key = p.x + "," + p.y + "," + p.z;
            order.add(key);
            out.put(key, p.block + (p.keep ? "!" : ""));
        }
        return out;
    }

    @Test
    void fillOrderBottomUpNorthToSouthWestToEast() throws Exception {
        BuildPlan<String> plan = plan("[{\"op\":\"fill\",\"from\":[1,5,1],\"to\":[0,4,0],\"block\":\"stone\"}]");
        assertEquals(8, plan.size());
        assertArrayEquals(new int[] {0, 4, 0, 1, 5, 1}, plan.bounds());
        List<String> order = new ArrayList<>();
        drain(plan, order);
        assertEquals(List.of("0,4,0", "1,4,0", "0,4,1", "1,4,1", "0,5,0", "1,5,0", "0,5,1", "1,5,1"), order);
    }

    @Test
    void hollowOutlineKeep() throws Exception {
        List<String> order = new ArrayList<>();
        Map<String, String> hollow = drain(plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[4,4,4],\"block\":\"glass\",\"mode\":\"hollow\"}]"), order);
        assertEquals(125, hollow.size());
        assertEquals("minecraft:air", hollow.get("2,2,2"));
        assertEquals("glass", hollow.get("0,2,2"));
        assertEquals(27, hollow.values().stream().filter("minecraft:air"::equals).count());

        BuildPlan<String> outline = plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[4,4,4],\"block\":\"glass\",\"mode\":\"outline\"}]");
        assertEquals(98, outline.size());
        Map<String, String> shell = drain(outline, new ArrayList<>());
        assertEquals(98, shell.size(), "each shell position exactly once");
        assertFalse(shell.containsKey("2,2,2"));
        assertFalse(shell.containsKey("1,1,1"));
        assertTrue(shell.containsKey("4,2,2") && shell.containsKey("2,4,2") && shell.containsKey("2,2,0"));

        Map<String, String> keep = drain(plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[1,0,0],\"block\":\"dirt\",\"mode\":\"keep\"}]"), new ArrayList<>());
        assertEquals("dirt!", keep.get("1,0,0"));
    }

    @Test
    void thinOutlineHasNoInterior() throws Exception {
        // A one-block-thick wall is entirely shell.
        assertEquals(15, plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[4,2,0],\"block\":\"s\",\"mode\":\"outline\"}]").size());
        assertEquals(15, drain(plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[4,2,0],\"block\":\"s\",\"mode\":\"outline\"}]"), new ArrayList<>()).size());
        assertEquals(3, drain(plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[0,2,0],\"block\":\"s\",\"mode\":\"outline\"}]"), new ArrayList<>()).size());
    }

    @Test
    void layersSkipUnknownSymbols() throws Exception {
        String json = """
                [{"op":"layers","origin":[10,0,20],"palette":{"#":"stone","d":"dirt"},
                  "layers":[["#.#", "d d"], {"y": 99, "rows": ["", "..#"]}]}]""";
        BuildPlan<String> plan = plan(json);
        assertEquals(5, plan.size());
        Map<String, String> m = drain(plan, new ArrayList<>());
        assertEquals("stone", m.get("10,0,20"));
        assertEquals("stone", m.get("12,0,20"));
        assertEquals("dirt", m.get("10,0,21"));
        assertEquals("dirt", m.get("12,0,21"));
        assertEquals("stone", m.get("12,1,21"), "second layer is one block higher; its y from blocks is irrelevant");
        assertFalse(m.containsKey("11,0,20"));
        assertArrayEquals(new int[] {10, 0, 20, 12, 1, 21}, plan.bounds());
    }

    /** {@code times}: a layer written once stands for that many, one above another; never for more than a world is high. */
    @Test
    void layersAlikeAreWrittenOnce() throws Exception {
        String op = "[{\"op\":\"layers\",\"origin\":[0,5,0],\"palette\":{\"#\":\"wall\",\"_\":\"roof\"},\"layers\":[{\"times\":%s,\"rows\":[\"#.#\"]},[\"___\"]]}]";
        BuildPlan<String> plan = plan(op.formatted(4));
        assertEquals(4 * 2 + 3, plan.size());
        Map<String, String> m = drain(plan, new ArrayList<>());
        for (int y = 5; y < 9; y++) assertEquals("wall", m.get("2," + y + ",0"));
        assertEquals("roof", m.get("1,9,0"));
        for (String bad : List.of("0", "1.5", "5000")) assertThrows(RpcException.class, () -> plan(op.formatted(bad)), bad);
        String many = "{\"times\":4000,\"rows\":[]}";
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"layers\",\"origin\":[0,0,0],\"palette\":{},\"layers\":[" + many + "," + many + "]}]"));
    }

    @Test
    void setAndSeveralOps() throws Exception {
        BuildPlan<String> plan = plan("[{\"op\":\"set\",\"pos\":[3,4,5],\"block\":\"a\"},{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[0,0,1],\"block\":\"b\"}]");
        List<String> order = new ArrayList<>();
        Map<String, String> m = drain(plan, order);
        assertEquals(List.of("3,4,5", "0,0,0", "0,0,1"), order);
        assertEquals("a", m.get("3,4,5"));
        assertArrayEquals(new int[] {0, 0, 0, 3, 4, 5}, plan.bounds());
    }

    @Test
    void errorsNameTheOp() {
        RpcException e = assertThrows(RpcException.class, () -> plan("[{\"op\":\"set\",\"pos\":[0,0,0],\"block\":\"a\"},{\"op\":\"set\",\"pos\":[0,0,0],\"block\":\"bad\"}]"));
        assertTrue(e.getMessage().startsWith("ops[1]"), e.getMessage());
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"spiral\"}]"));
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[1,1,1],\"block\":\"a\",\"mode\":\"weird\"}]"));
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"set\",\"pos\":[0,320,0],\"block\":\"a\"}]"), "above world");
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"set\",\"pos\":[0.5,3,0],\"block\":\"a\"}]"), "fractional coordinates");
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[9,9,9],\"block\":\"a\"}]", 999), "above limit");
        assertThrows(RpcException.class, () -> plan("[]"));
        assertThrows(RpcException.class, () -> plan("[{\"op\":\"layers\",\"origin\":[0,0,0],\"palette\":{\"ab\":\"x\"},\"layers\":[]}]"));
    }

    /** What the plan finally places at a position, the last operation winning, without walking it. */
    @org.junit.jupiter.api.Test
    void finalAtIsTheLastOperationThere() throws RpcException {
        BuildPlan<String> p = plan("[{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[4,4,4],\"block\":\"stone\"},"
                + "{\"op\":\"fill\",\"from\":[1,1,1],\"to\":[3,3,3],\"block\":\"air\"},"
                + "{\"op\":\"fill\",\"from\":[10,0,0],\"to\":[12,2,2],\"block\":\"glass\",\"mode\":\"outline\"},"
                + "{\"op\":\"layers\",\"origin\":[20,0,0],\"palette\":{\"#\":\"wood\"},\"layers\":[[\"#.\"]]}]");
        org.junit.jupiter.api.Assertions.assertEquals("air", p.finalAt(2, 2, 2).block, "carved out");
        org.junit.jupiter.api.Assertions.assertEquals("stone", p.finalAt(0, 2, 2).block, "the wall");
        org.junit.jupiter.api.Assertions.assertNull(p.finalAt(11, 1, 1), "an outline's inside is untouched");
        org.junit.jupiter.api.Assertions.assertEquals("glass", p.finalAt(10, 1, 1).block);
        org.junit.jupiter.api.Assertions.assertEquals("wood", p.finalAt(20, 0, 0).block);
        org.junit.jupiter.api.Assertions.assertNull(p.finalAt(21, 0, 0), "a palette gap leaves it");
        org.junit.jupiter.api.Assertions.assertNull(p.finalAt(50, 0, 0));
    }

    /** A template of a 2×2×1 box with one position left out; a save's box. */
    private static BuildPlan<String> templates(String json) throws RpcException {
        return BuildPlan.parse(JsonParser.parseString(json).getAsJsonArray(), new BuildPlan.Resolver<>() {
            @Override
            public String resolve(String block) {
                return block;
            }

            @Override
            public BuildPlan.Cells<String> template(String name, int[] origin, String rotation, String mirror, boolean entities) {
                return new BuildPlan.Cells<>(new int[] {2, 2, 1}, new long[] {BuildPlan.Cells.at(0, 0, 0), BuildPlan.Cells.at(1, 0, 0),
                        BuildPlan.Cells.at(1, 1, 0)}, List.of("a", "b", "c"));
            }

            @Override
            public String save(String name, int[] lo, int[] hi, boolean entities) {
                return "save " + name;
            }
        }, -64, 319, 100);
    }

    @Test
    void templateLaysDownWhatItHoldsAndLeavesTheRest() throws Exception {
        BuildPlan<String> plan = templates("[{\"op\":\"template\",\"origin\":[-10,-60,-5],\"template\":\"t\"}]");
        assertEquals(3, plan.size());
        assertArrayEquals(new int[] {-10, -60, -5, -9, -59, -5}, plan.bounds());
        List<String> order = new ArrayList<>();
        assertEquals(Map.of("-10,-60,-5", "a", "-9,-60,-5", "b", "-9,-59,-5", "c"), drain(plan, order));
        assertEquals(List.of("-10,-60,-5", "-9,-60,-5", "-9,-59,-5"), order);
        plan.rewind();
        assertEquals(3, drain(plan, new ArrayList<>()).size(), "walked again from the start");
        assertEquals("c", plan.finalAt(-9, -59, -5).block);
        assertNull(plan.finalAt(-10, -59, -5), "left out: stays as it is");
        assertNull(plan.finalAt(-8, -60, -5), "outside");
    }

    @Test
    void saveReadsItsBoxAndPlacesNothing() throws Exception {
        BuildPlan<String> plan = templates("[{\"op\":\"set\",\"pos\":[1,1,1],\"block\":\"stone\"},"
                + "{\"op\":\"save\",\"from\":[1,1,1],\"to\":[0,0,0],\"template\":\"t\"}]");
        assertArrayEquals(new int[] {0, 0, 0, 1, 1, 1}, plan.bounds());
        assertEquals("stone", plan.finalAt(1, 1, 1).block, "a save hides nothing placed before it");
        assertNull(plan.finalAt(0, 0, 0));
        Map<String, String> read = drain(plan, new ArrayList<>());
        assertEquals(8, read.size());
        assertTrue(read.values().stream().allMatch("save t"::equals), "read after the block was placed: " + read);
    }

    /** A field an op does not take is refused and named, never silently left out; a box as view blocks answers it is taken whole. */
    @Test
    void whatAnOpDoesNotTakeIsRefused() throws Exception {
        for (String[] bad : new String[][] {
                {"{\"op\":\"set\",\"pos\":[0,0,0],\"block\":\"stone\",\"to\":[1,1,1]}", "to"},
                {"{\"op\":\"fill\",\"from\":[0,0,0],\"to\":[1,1,1],\"block\":\"stone\",\"filter\":\"dirt\"}", "filter"},
                {"{\"op\":\"layers\",\"origin\":[0,0,0],\"palette\":{\"#\":\"stone\"},\"layers\":[[\"#\"]],\"rotate\":90}", "rotate"},
                {"{\"op\":\"layers\",\"origin\":[0,0,0],\"palette\":{\"#\":\"stone\"},\"layers\":[{\"rows\":[\"#\"],\"time\":3}]}", "time"}}) {
            RpcException e = assertThrows(RpcException.class, () -> plan("[" + bad[0] + "]"), bad[0]);
            assertEquals(400, e.status());
            assertTrue(e.getMessage().startsWith("ops[0]: ") && e.getMessage().contains("does not take " + bad[1]), e.getMessage());
        }
        assertEquals(2, plan("[{\"op\":\"layers\",\"origin\":[0,5,0],\"size\":[1,2,1],\"dimension\":\"minecraft:overworld\",\"legend\":\"layers from bottom to top\",\"palette\":{\"#\":\"stone\"},"
                + "\"layers\":[{\"y\":5,\"rows\":[\"#\"],\"times\":2}]}]").size());
        String two = "[{\"op\":\"layers\",\"origin\":[0,90,0],\"palette\":{\"#\":\"stone\"},\"layers\":[{\"y\":5,\"rows\":[\"#\"],\"times\":2},{\"y\":%d,\"rows\":[\"#\"]}]}]";
        assertEquals(3, plan(two.formatted(7)).size(), "a box moved to another origin");
        assertThrows(RpcException.class, () -> plan(two.formatted(9)), "a gap is not closed in silence");
        assertEquals(Map.of("0,0,0", "stone!"), drain(plan("[{\"op\":\"set\",\"pos\":[0,0,0],\"block\":\"stone\",\"mode\":\"keep\"}]"), new ArrayList<>()));
    }
}
