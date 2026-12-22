package ua.zentix.almighty;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.WorldHistory.Row;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** How the logger's rows become the answer of {@code history}, and its page cursor. */
class ApiHistoryTest {
    private static final Instant T = Instant.parse("2026-12-20T10:00:00Z");
    private static final UUID ANN = new UUID(1, 1);

    private static Row row(int secondsAgo, String action, String name, String source, int x, String object, int count) {
        return new Row(T.minusSeconds(secondsAgo), action, name == null ? null : ANN, name, source, new BlockPos(x, 64, 0), object, null, count, false);
    }

    private static ApiHistory.Folded fold(boolean placesOnly, List<Row> rows) {
        ApiHistory.Folded f = new ApiHistory.Folded(placesOnly);
        // As pages of ten come in: folding goes on over their edges.
        for (int i = 0; i < rows.size(); i += 10) f.add(rows.subList(i, Math.min(rows.size(), i + 10)));
        return f;
    }

    @Test
    void oneBlastIsOneEntry() {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 40; i++) rows.add(row(0, "block-break", "Ann", "tnt", i, i % 2 == 0 ? "minecraft:dirt" : "minecraft:stone", 1));
        ApiHistory.Folded f = fold(false, rows);
        assertEquals(2, f.entries.size(), "alternating dirt and stone: one entry each");
        JsonObject dirt = f.entries.getFirst().json(ZoneOffset.UTC);
        assertEquals("{\"time\":\"2026-12-20T10:00Z\",\"who\":\"@tnt (Ann)\",\"action\":\"block-break\",\"object\":\"minecraft:dirt\",\"count\":20,"
                + "\"from\":[0,64,0],\"to\":[38,64,0]}", dirt.toString());
        assertEquals(40, f.shown);
    }

    @Test
    void apartInTimeWhoOrContainerStaysApart() {
        ApiHistory.Folded f = fold(false, List.of(
                row(0, "item-remove", "Ann", "player", 1, "minecraft:diamond", 3),
                row(5, "item-remove", "Ann", "player", 1, "minecraft:diamond", 2),
                row(6, "item-remove", "Ann", "player", 2, "minecraft:diamond", 1),
                row(7, "item-remove", null, "hopper", 1, "minecraft:diamond", 1),
                row(500, "item-remove", "Ann", "player", 1, "minecraft:diamond", 9)));
        assertEquals(List.of("Ann 5", "Ann 1", "@hopper 1", "Ann 9"), f.entries.stream().map(e -> {
            JsonObject o = e.json(ZoneOffset.UTC);
            return o.get("who").getAsString() + " " + (o.has("count") ? o.get("count").getAsInt() : 1);
        }).toList());
        assertEquals("2026-12-20T09:59:55Z", f.entries.getFirst().json(ZoneOffset.UTC).get("began").getAsString());
    }

    @Test
    void ownClaimShowsBlocksAndContainersOnly() {
        ApiHistory.Folded f = fold(true, List.of(
                row(0, "block-place", "Ann", "player", 1, "minecraft:dirt", 1), row(0, "item-insert", "Ann", "player", 1, "minecraft:dirt", 1),
                row(0, "item-drop", "Ann", "player", 1, "minecraft:dirt", 1), row(0, "item-pick-up", "Ann", "player", 1, "minecraft:dirt", 1),
                row(0, "entity-kill", "Ann", "player", 1, "minecraft:cow", 1)));
        assertEquals(2, f.entries.size());
        assertEquals(2, f.shown, "rows says how many the entries hold");
        assertEquals(5, f.read);
        assertFalse(f.entries.stream().anyMatch(e -> e.json(ZoneOffset.UTC).toString().contains("cow")));
    }

    @Test
    void theCursorKeepsTheTimeOfTheFirstPage() throws RpcException {
        assertArrayEquals(new long[]{1000, 2000, 7}, ApiHistory.cursor("1000-2000-7"));
        for (String bad : List.of("", "7", "1000-2000", "1000-2000-0", "2000-1000-1", "1000-2000-1-1", "a-b-c", "-5-2000-1",
                "1000-" + (System.currentTimeMillis() + 60_000) + "-1")) {
            assertThrows(RpcException.class, () -> ApiHistory.cursor(bad), bad);
        }
    }
}
