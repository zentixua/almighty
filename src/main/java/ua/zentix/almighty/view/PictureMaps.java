package ua.zentix.almighty.view;

import com.google.common.hash.Hashing;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFile;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The world's maps that show pictures, by what they show ({@code <world>/almighty/maps.json}: the SHA-256 of a map's
 * colours, its id). The game never deletes a map, so one that shows the same is given again instead of made twice.
 */
public final class PictureMaps {
    private final JsonFile file;
    private final Map<String, Integer> ids = new ConcurrentHashMap<>();

    /** What the maps still to be made take from whoever asked; it may refuse. */
    public interface Charge {
        void take(int maps) throws RpcException;
    }

    /** {@code file} null (GameTest): in memory alone. */
    public PictureMaps(Path file) {
        this.file = file == null ? null : new JsonFile(file, "maps", false);
        JsonObject saved = this.file == null ? null : this.file.read();
        if (saved == null) return;
        for (Map.Entry<String, JsonElement> e : saved.entrySet()) {
            // Anything else a hand wrote there: that map is made again.
            if (e.getValue() instanceof JsonPrimitive id && id.isNumber()) ids.put(e.getKey(), id.getAsInt());
        }
    }

    /** A picture's maps with their names, cut and hashed off the server thread. */
    public record Cut(int wide, int high, byte[][] colors, String[] names) {
        public static Cut of(MapPicture p) {
            byte[][] colors = new byte[p.wide * p.high][];
            String[] names = new String[colors.length];
            for (int i = 0; i < colors.length; i++) {
                colors[i] = p.map(i % p.wide, i / p.wide);
                names[i] = Hashing.sha256().hashBytes(colors[i]).toString();
            }
            return new Cut(p.wide, p.high, colors, names);
        }
    }

    /** The maps' ids, row by row; those the world does not have yet are made, locked, once {@code charge} let them. Server thread. */
    public int[][] ids(ServerLevel level, Cut cut, Charge charge) throws RpcException {
        Map<String, Integer> made = new LinkedHashMap<>();
        for (int i = 0; i < cut.names.length; i++) {
            Integer id = ids.get(cut.names[i]);
            MapItemSavedData map = id == null ? null : level.getMapData(new MapId(id));
            // Looked at, not trusted: a crash or a restored copy of the world may leave the id to somebody's own map.
            if (!MapPicture.is(map) || !Arrays.equals(map.colors, cut.colors[i])) made.putIfAbsent(cut.names[i], i);
        }
        if (!made.isEmpty()) {
            charge.take(made.size());
            made.forEach((name, i) -> {
                MapItemSavedData map = MapItemSavedData.createForClient((byte) 0, true, level.dimension());
                System.arraycopy(cut.colors[i], 0, map.colors, 0, map.colors.length);
                map.setDirty();
                MapId id = level.getFreeMapId();
                level.setMapData(id, map);
                ids.put(name, id.id());
            });
            if (file != null) file.saveSoon(this::saved);
        }
        int[][] out = new int[cut.high][cut.wide];
        for (int i = 0; i < cut.names.length; i++) out[i / cut.wide][i % cut.wide] = ids.get(cut.names[i]);
        return out;
    }

    private JsonObject saved() {
        JsonObject out = new JsonObject();
        ids.forEach(out::addProperty);
        return out;
    }

    public void close() {
        if (file != null) file.close(this::saved);
    }
}
