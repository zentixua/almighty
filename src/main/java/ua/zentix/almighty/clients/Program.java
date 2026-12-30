package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.rules.Declarative.Creator;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A program the game master keeps on players' clients, as its document {@code <world>/almighty/client/<name>.json} holds
 * it. {@code players}: whose clients; null for everyone's. {@code data}: what the program reads as its live {@code data}
 * (no null members, {@link MergePatch}). {@code maker}: whose rights it runs with and the scope it joined.
 */
record Program(String name, List<Person> players, String code, JsonObject data, Creator maker) {
    /** A player it is for, by account: a later rename changes nothing. */
    record Person(UUID id, String name) {}

    static final String DIR = "client/";
    static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    static final int MAX_CODE = 256 << 10;
    static final int MAX_DATA = 256 << 10;
    /** Copying or writing deeper JSON overflows the server thread's stack. */
    static final int MAX_DEPTH = 64;

    Program by(Creator other) {
        return new Program(name, players, code, data, other);
    }

    static String doc(String name) {
        return DIR + name + ".json";
    }

    boolean runsFor(UUID player) {
        return players == null || players.stream().anyMatch(p -> p.id().equals(player));
    }

    /** Whether it reaches nobody's client but its maker's person's. */
    boolean makersOwn() {
        return players != null && maker.player() != null && players.stream().allMatch(p -> p.id().equals(maker.player()));
    }

    /** {@code "all"}, or the names. */
    JsonElement playersJson() {
        if (players == null) return new com.google.gson.JsonPrimitive("all");
        JsonArray out = new JsonArray();
        players.forEach(p -> out.add(p.name()));
        return out;
    }

    String text() {
        JsonObject o = new JsonObject();
        if (players == null) o.addProperty("players", "all");
        else {
            JsonArray list = new JsonArray();
            for (Person p : players) {
                JsonObject one = new JsonObject();
                one.addProperty("uuid", p.id().toString());
                one.addProperty("name", p.name());
                list.add(one);
            }
            o.add("players", list);
        }
        o.addProperty("code", code);
        o.add("data", data);
        o.add("maker", maker.json());
        return o.toString();
    }

    /** What {@link #text} wrote; {@link IllegalArgumentException} with the reason for anything else. */
    static Program parse(String name, String text) {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            List<Person> players = null;
            if (o.get("players") instanceof JsonArray list) {
                players = new ArrayList<>();
                for (JsonElement e : list) {
                    JsonObject p = e.getAsJsonObject();
                    players.add(new Person(UUID.fromString(p.get("uuid").getAsString()), p.get("name").getAsString()));
                }
            } else if (!"all".equals(JsonFields.string(o, "players"))) throw new IllegalArgumentException("players: \"all\" or a list");
            if (deeper(o.get("data"), MAX_DEPTH)) throw new IllegalArgumentException("data: nested deeper than " + MAX_DEPTH + " levels");
            return new Program(name, players, o.get("code").getAsString(), o.getAsJsonObject("data"), Creator.from(o.get("maker")));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a client program: " + e, e);
        }
    }

    /** The document's validator: null when good; empty is no program. */
    static String invalid(String name, String text) {
        if (text.isBlank()) return null;
        try {
            parse(name, text);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    static boolean deeper(JsonElement e, int levels) {
        if (e == null || e.isJsonPrimitive() || e.isJsonNull()) return false;
        if (levels == 0) return true;
        for (JsonElement x : e.isJsonArray() ? e.getAsJsonArray().asList() : e.getAsJsonObject().asMap().values()) if (deeper(x, levels - 1)) return true;
        return false;
    }
}
