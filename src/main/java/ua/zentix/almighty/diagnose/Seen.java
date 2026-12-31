package ua.zentix.almighty.diagnose;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.feed.FeedListeners;
import ua.zentix.almighty.mixin.ChunkMapAccess;
import ua.zentix.almighty.mixin.TrackedEntityAccess;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.ui.Allowance;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The record of what each player's game was like: the stream {@code seen/<player>}, one event a minute. It holds the client
 * part's rows ({@link Span}) and what kept the server's own from the player's eyes and ears ({@link Hidden}). It is
 * made all the time and not on demand, because people say "it lagged" and "I did not see it" afterwards.
 *
 * <p>Whether the server sends a thing at all only the server knows, so outlines are looked at here too, and for players
 * without the client part as well. A client says numbers and our own words, never a text.
 * Server thread.
 */
public final class Seen {
    /** Rows in one event. */
    static final int ROWS = 60 / Span.SECONDS;
    private static final int SCAN_TICKS = Span.SECONDS * 20;
    /** A minute shorter than this is not ended for a reader, s: one who asks again and again would cut the record into crumbs. */
    private static final int CRUMB_S = 15;
    /** Farther away nobody expects to see an outline: the farthest the game itself can send a player. */
    private static final int LOOK = 512;
    /** Names given of one kind; the count says how many there were. */
    private static final int NAMED = 8;
    /** The most a client can name in one span: every kind of sound and more. */
    private static final int SAID = 32;

    /** One thing hidden within a minute: of what, and from which second to which. */
    private static final class Spell {
        final Set<String> of = new LinkedHashSet<>();
        int from = -1, to;
        /** {@link Hidden#NOT_SENT}: the most at once; of the nearest, how far away it was and how far this server sends such a thing. */
        int most, nearest = Integer.MAX_VALUE, sent;
    }

    private static final class Minute {
        long began;
        final JsonArray rows = new JsonArray();
        final Map<Hidden, Spell> hidden = new EnumMap<>(Hidden.class);

        Minute(double secondsAgo) {
            began = System.currentTimeMillis() - (long) (secondsAgo * 1000);
        }

        int second() {
            return (int) ((System.currentTimeMillis() - began) / 1000);
        }

        /** {@code since}: how many seconds ago it began to be hidden, at the most. */
        Spell hides(Hidden why, double since) {
            Spell h = hidden.computeIfAbsent(why, k -> new Spell());
            h.to = second();
            if (h.from < 0) h.from = (int) Math.max(0, h.to - since);
            return h;
        }
    }

    private final GmServer gm;
    private final Map<UUID, Minute> open = new HashMap<>();
    private boolean kept = GmConfig.CLIENTS_RECORD.get();
    private final Map<UUID, Allowance> rates = new HashMap<>();

    public Seen(GmServer gm) {
        this.gm = gm;
    }

    /** A client's span. */
    public void receive(ServerPlayer p, UiProtocol.Message m) {
        // One a span, with room for a few that a slow line held up.
        if (!GmConfig.CLIENTS_RECORD.get() || !rates.computeIfAbsent(p.getUUID(), k -> new Allowance(1.5 / Span.SECONDS, 4, System::nanoTime)).take(1)) return;
        JsonArray row = Span.read(m.body().get("row"));
        if (row == null) return;
        double seconds = Math.clamp(number(row, "seconds"), 0, 60);
        Minute minute = open.computeIfAbsent(p.getUUID(), k -> new Minute(seconds));
        // The look at outlines may have opened it within this row's span.
        if (minute.rows.isEmpty()) minute.began = Math.min(minute.began, System.currentTimeMillis() - (long) (seconds * 1000));
        minute.rows.add(row);
        if (m.object("hidden") instanceof JsonObject said) for (var e : said.entrySet()) hides(p, minute, e.getKey(), e.getValue(), seconds);
        if (minute.rows.size() >= ROWS) close(p);
    }

    private static void hides(ServerPlayer p, Minute minute, String key, JsonElement said, double seconds) {
        Hidden why = Hidden.of(key);
        if (why == null || why == Hidden.NOT_SENT || !(said instanceof JsonArray of)) return;
        Spell h = minute.hides(why, seconds);
        for (int i = 0; i < Math.min(SAID, of.size()) && h.of.size() < NAMED; i++) {
            if (!(of.get(i) instanceof JsonPrimitive one)) continue;
            // An entity by its number and a kind of sound by its name: words only the server or the game gave.
            if (one.isNumber()) {
                if (why != Hidden.TOO_SMALL) continue;
                if (Mc.level(p).getEntity((int) one.getAsDouble()) instanceof Entity entity) h.of.add(name(entity));
            } else if (why == Hidden.SOUND && Arrays.stream(SoundSource.values()).anyMatch(s -> s.getName().equals(one.getAsString()))) {
                h.of.add(one.getAsString());
            }
        }
    }

    public void tick(int tick) {
        boolean now = GmConfig.CLIENTS_RECORD.get();
        if (now != kept && tick % 20 == 0) {
            kept = now;
            close();
            // The clients hear it and begin or stop.
            UiChannel.welcomeAgain(gm.server());
        }
        if (!now) return;
        Map<ServerLevel, List<Entity>> glowing = new HashMap<>();
        for (ServerPlayer p : Logins.players(gm.server())) {
            // Each player in a tick of their own, so that many of them never meet in one.
            if (Math.floorMod(tick + p.getId(), SCAN_TICKS) != 0 || gm.bots().of(p) != null) continue;
            outlines(p, glowing.computeIfAbsent(Mc.level(p), Seen::glowing));
            Minute minute = open.get(p.getUUID());
            if (minute != null && minute.second() >= 60) close(p);
        }
    }

    private static List<Entity> glowing(ServerLevel level) {
        List<Entity> out = new ArrayList<>();
        for (Entity e : level.getAllEntities()) if (e.isCurrentlyGlowing()) out.add(e);
        return out;
    }

    /**
     * Those with an outline that this player could expect to see and is not sent. Measured with 500 of them and one player, the walk
     * over the level's entities included: 0.17 ms, once in {@link Span#SECONDS} seconds for each player.
     */
    private void outlines(ServerPlayer p, List<Entity> glowing) {
        int now = 0;
        for (Entity e : glowing) {
            int distance = (int) Math.hypot(e.getX() - p.getX(), e.getZ() - p.getZ());
            int range = range(e, p);
            // Within reach it is only not sent yet: they have just come, or its chunk is on its way.
            if (distance > LOOK || distance <= range) continue;
            // A spectator's body is for spectators only: nobody expects it.
            if (e == p || !e.broadcastToPlayer(p) || sent(e, p)) continue;
            Spell h = open.computeIfAbsent(p.getUUID(), k -> new Minute(0)).hides(Hidden.NOT_SENT, 0);
            h.most = Math.max(h.most, ++now);
            if (h.of.size() < NAMED) h.of.add(name(e));
            if (distance < h.nearest) {
                h.nearest = distance;
                h.sent = range;
            }
        }
    }

    private static String name(Entity e) {
        return e instanceof ServerPlayer p ? Mc.name(p.getGameProfile()) : BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()) + " #" + e.getId();
    }

    /** Ends every minute that is open. */
    public void close() {
        close(0, e -> true);
    }

    /** What is measured so far is told now to one who reads it: {@code may} is asked with an event of each player's record. */
    public void closeFor(Predicate<JsonObject> may) {
        close(CRUMB_S, may);
    }

    private void close(int seconds, Predicate<JsonObject> may) {
        for (UUID id : List.copyOf(open.keySet())) {
            ServerPlayer p = gm.server().getPlayerList().getPlayer(id);
            if (p == null) {
                open.remove(id);
                continue;
            }
            if (open.get(id).second() < seconds) continue;
            JsonObject e = FeedListeners.who(p);
            e.addProperty("stream", stream(p));
            e.add("source", source(p).json());
            if (may.test(e)) close(p);
        }
    }

    private static Streams.Source source(ServerPlayer p) {
        return Streams.Source.player(Mc.name(p.getGameProfile()));
    }

    public void left(ServerPlayer p) {
        close(p);
        rates.remove(p.getUUID());
    }

    private static String stream(ServerPlayer p) {
        return Streams.person("seen", Mc.name(p.getGameProfile()), p.getUUID());
    }

    private void close(ServerPlayer p) {
        Minute minute = open.remove(p.getUUID());
        if (minute == null || minute.rows.isEmpty() && minute.hidden.isEmpty()) return;
        JsonObject e = FeedListeners.who(p);
        e.addProperty("began", minute.began);
        if (!minute.rows.isEmpty()) {
            double[] fps = new double[minute.rows.size()];
            double longest = 0;
            for (int i = 0; i < fps.length; i++) {
                fps[i] = number(minute.rows.get(i), "fps");
                longest = Math.max(longest, number(minute.rows.get(i), "longest_ms"));
            }
            Arrays.sort(fps);
            // What a rule can ask for without reading the rows.
            e.addProperty("fps", fps[fps.length / 2]);
            e.addProperty("fps_low", fps[0]);
            e.addProperty("longest_ms", longest);
            e.add("rows", minute.rows);
        }
        if (!minute.hidden.isEmpty()) {
            JsonArray hidden = new JsonArray();
            minute.hidden.forEach((why, h) -> hidden.add(told(why, h)));
            e.add("hidden", hidden);
        }
        gm.streams().append(stream(p), source(p), GmServer.typed("minute", e));
    }

    /**
     * The event as a reader gets it: with the names of the columns and what each reason means, which are not kept a thousand times over; and, for
     * one who may not see where {@code players} are, without who was hidden and how far away, the player's own record too.
     */
    public static JsonObject shown(JsonObject e, boolean players) {
        if (e.has("rows")) {
            JsonArray columns = new JsonArray();
            Span.NUMBERS.forEach(columns::add);
            columns.add(Span.DOING);
            e.add("columns", columns);
        }
        if (e.get("hidden") instanceof JsonArray hidden) for (JsonElement one : hidden) {
            JsonObject h = one.getAsJsonObject();
            Hidden why = Hidden.of(h.get("why").getAsString());
            if (why == null) continue;
            h.addProperty("means", why.why);
            if (players || why != Hidden.NOT_SENT && why != Hidden.TOO_SMALL) continue;
            h.remove("of");
            h.remove("nearest");
            h.addProperty("place_hidden", true);
        }
        return e;
    }

    private static JsonObject told(Hidden why, Spell h) {
        JsonObject o = new JsonObject();
        o.addProperty("why", why.key());
        if (!h.of.isEmpty()) {
            JsonArray of = new JsonArray();
            h.of.forEach(of::add);
            o.add("of", of);
        }
        if (why == Hidden.NOT_SENT) {
            o.addProperty("most_at_once", h.most);
            o.addProperty("nearest", h.nearest);
            o.addProperty("sent_up_to", h.sent);
        }
        o.addProperty("from_s", h.from);
        o.addProperty("to_s", h.to);
        return o;
    }

    private static double number(JsonElement row, String column) {
        JsonElement n = row.getAsJsonArray().get(Span.NUMBERS.indexOf(column));
        return n.isJsonNull() ? 0 : n.getAsDouble();
    }

    /** Whether the server sends {@code e} to this player, as the game itself keeps it. */
    private static boolean sent(Entity e, ServerPlayer p) {
        Object tracked = ((ChunkMapAccess) Mc.level(p).getChunkSource().chunkMap).almighty$entities().get(e.getId());
        return tracked != null && ((TrackedEntityAccess) tracked).almighty$seenBy().contains(p.connection);
    }

    /** How far such a thing is sent to this player, blocks: the server's range for its kind, within the view distance. */
    private int range(Entity e, ServerPlayer p) {
        int view = Math.min(Math.max(2, p.requestedViewDistance()), gm.server().getPlayerList().getViewDistance()) * 16;
        return Math.min(view, gm.server().getScaledTrackingDistance(e.getType().clientTrackingRange() * 16));
    }
}
