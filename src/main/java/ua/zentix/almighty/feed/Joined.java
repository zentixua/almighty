package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.stream.Streams;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who has joined this server, by the {@code game/join} events: those the streams still keep at the start and every one
 * since. Asked for each call made for somebody, so it is an answer kept ready and not a search. Any thread.
 */
public final class Joined {
    private final Map<UUID, GameProfile> byId = new ConcurrentHashMap<>();
    /** The last to join under a name, whatever its case. */
    private final Map<String, GameProfile> byName = new ConcurrentHashMap<>();
    /** Everybody who joined under exactly this name: beside a login mod they may be several. */
    private final Map<String, Set<UUID>> exact = new ConcurrentHashMap<>();

    public Joined(Streams streams) {
        streams.follow("game/join", this::add);
    }

    private void add(JsonObject join) {
        String name = JsonFields.string(join, "player");
        UUID id = Uuids.parse(JsonFields.string(join, "uuid"));
        if (name == null || id == null) return;
        GameProfile p = new GameProfile(id, name);
        byId.put(id, p);
        byName.put(name.toLowerCase(Locale.ROOT), p);
        exact.computeIfAbsent(name, n -> ConcurrentHashMap.newKeySet()).add(id);
    }

    /** The player of this id under the name they last joined with, or null. */
    public GameProfile byId(UUID id) {
        return byId.get(id);
    }

    /** Whoever joined last under this name, in any case, or null. */
    public GameProfile byName(String name) {
        return byName.get(name.toLowerCase(Locale.ROOT));
    }

    /** Everybody who joined under exactly this name. */
    public Set<UUID> under(String name) {
        return exact.getOrDefault(name, Set.of());
    }
}
