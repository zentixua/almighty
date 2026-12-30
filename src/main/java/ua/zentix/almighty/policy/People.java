package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.stream.Streams;

import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who a name or a UUID means on this server: whoever is online, came before (the kept {@code game/join} events) or is in
 * vanilla's name cache. Beside a login mod a name alone proves nobody.
 */
public final class People {
    private final MinecraftServer server;
    private final Streams streams;

    public People(MinecraftServer server, Streams streams) {
        this.server = server;
        this.streams = streams;
    }

    private static boolean loginMod() {
        return Logins.check() != Logins.Check.NONE;
    }

    /**
     * A player this server has seen, by name or by id (the other null): the newest kept {@code game/join}, else the
     * game's name resolver when the player it names has data in this world. The resolver alone is not proof: on a
     * real server it looks an unknown name up (or makes an offline profile for it), and GameTest's 26.x resolver
     * answers every name. Null for someone never seen.
     */
    public GameProfile knownPlayer(String name, UUID id) {
        GameProfile joined = joined(name, id);
        // Beside a login mod the name cache holds whoever came last under a name, logged in or not: no proof of anybody.
        if (joined != null || name != null && loginMod()) return joined;
        GameProfile cached = null;
        if (name != null) cached = Mc.cachedProfile(server, name);
        else {
            String n = Mc.cachedName(server, id);
            if (n != null) cached = new GameProfile(id, n);
        }
        return cached != null && hasPlayerData(Mc.id(cached)) ? cached : null;
    }

    /**
     * Whom {@code text}, a name or a UUID, means where somebody is given a right by it: online, or known from before; null
     * when that is nobody, or beside a login mod more than one. Server thread.
     */
    public GameProfile person(String text) {
        UUID id = Uuids.parse(text);
        if (id != null) {
            GameProfile known = knownPlayer(null, id);
            return known != null ? known : new GameProfile(id, text);
        }
        if (loginMod()) return joined(text, null);
        var online = Mc.playerByName(server, text);
        return online != null ? online.getGameProfile() : Mc.cachedProfile(server, text);
    }

    /** Whether a name reads as that of somebody who plays here, in any case: nobody else speaks under it. */
    public boolean taken(String name) {
        for (var p : server.getPlayerList().getPlayers()) if (Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) return true;
        for (JsonObject j : streams.stream("game/join", 0)) if (name.equalsIgnoreCase(JsonFields.string(j, "player"))) return true;
        return knownPlayer(name, null) != null;
    }

    /** What to answer when {@link #person} finds nobody. */
    public String nobody(String text) {
        return "No player " + text + " (they must have joined this server"
                + (loginMod() ? " and logged in; the name counts letter for letter, and one that two players have needs a UUID)" : ")");
    }

    /** A person's name for what people read (an actor, a notice): online or seen since start, else the newest join, else the profile cache, else the id. */
    public String nameOf(UUID id) {
        // The snapshots first: callers run on the bridge threads too, which never read the server's lists.
        String seen = Nodes.nameOf(id);
        if (seen != null) return seen;
        GameProfile known = knownPlayer(null, id);
        if (known != null) return Mc.name(known);
        String cached = Mc.cachedName(server, id);
        return cached != null ? cached : id.toString();
    }

    /**
     * The one player of exactly this name who has logged in here, as far as the server and the kept {@code game/join} events know: beside a
     * login mod {@code Ann} and {@code ann} are two people, and even {@code Ann} may be two (a licence and a password).
     */
    private GameProfile only(String name) {
        Set<UUID> ids = new HashSet<>(Nodes.seenAs(name));
        for (JsonObject j : streams.stream("game/join", 0)) {
            UUID u = Uuids.parse(JsonFields.string(j, "uuid"));
            if (u != null && name.equals(JsonFields.string(j, "player"))) ids.add(u);
        }
        ids.remove(Bots.uuid(name));
        return ids.size() == 1 ? new GameProfile(ids.iterator().next(), name) : null;
    }

    /** The newest kept {@code game/join} of a player by name or by id (the other null), or null. Any thread. */
    private GameProfile joined(String name, UUID id) {
        if (name != null && loginMod()) return only(name);
        List<JsonObject> joins = streams.stream("game/join", 0);
        for (int i = joins.size() - 1; i >= 0; i--) {
            JsonObject j = joins.get(i);
            String n = JsonFields.string(j, "player");
            String u = JsonFields.string(j, "uuid");
            if (n == null || u == null) continue;
            if (name != null ? n.equalsIgnoreCase(name) : u.equals(id.toString())) return new GameProfile(UUID.fromString(u), n);
        }
        return null;
    }

    /** Whether this world keeps data for the player (vanilla writes it at every leave and save). */
    private boolean hasPlayerData(UUID id) {
        return Files.exists(server.getWorldPath(LevelResource.PLAYER_DATA_DIR)
                .resolve(id + ".dat"));
    }

    /** The id of the player of this name who has played here; null: nobody. */
    public UUID seen(String name) {
        GameProfile p = joined(name, null);
        if (loginMod()) return p == null ? null : Mc.id(p);
        // A bot of the game master's that joined under the name is nobody's name.
        if (p == null || Mc.id(p).equals(Bots.uuid(Mc.name(p)))) p = Mc.cachedProfile(server, name);
        return p == null ? null : Mc.id(p);
    }
}
