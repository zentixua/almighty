package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What waits for a player who is away: the lines on their {@code to/<p>} stream marked {@code kept} since the join that
 * last showed some ({@code shown_at_join}). By the player's id: two people may have one name (a login mod lets a password
 * player use a licensed account's). Any thread.
 */
public final class Kept {
    private final Map<UUID, List<Long>> waiting = new ConcurrentHashMap<>();
    private final Streams streams;

    public Kept(Streams streams) {
        this.streams = streams;
        streams.follow("to/*", e -> {
            UUID id = Uuids.parse(JsonFields.string(e, "uuid"));
            if (id == null) return;
            if ("shown_at_join".equals(JsonFields.string(e, "type"))) waiting.remove(id);
            else if ("true".equals(JsonFields.string(e, "kept"))) {
                waiting.compute(id, (k, seqs) -> {
                    List<Long> more = seqs == null ? new ArrayList<>() : seqs;
                    more.add(e.get("seq").getAsLong());
                    return more;
                });
            }
        });
    }

    /** Takes what waits for a player, oldest first; without what the streams no longer keep. */
    public List<JsonObject> take(UUID player) {
        List<Long> seqs = waiting.remove(player);
        return seqs == null ? List.of() : seqs.stream().map(streams::get).filter(java.util.Objects::nonNull).toList();
    }
}
