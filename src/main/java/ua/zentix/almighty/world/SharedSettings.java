package ua.zentix.almighty.world;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.numbers.NumberFormat;
import net.minecraft.network.chat.numbers.NumberFormatTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.bossevents.CustomBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Globals.Recorded;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * What a whole server shares and a command may change, for undo: a list of fields, each read as values by kind ({@code spawn},
 * {@code team red color}), so a change is the values that differ before and after it, whatever command made it. A new setting is
 * one more entry of {@link #FIELDS}, never a case for a command. A value is a fingerprint and the vanilla commands that set it
 * ({@link Globals.Recorded}); it goes back only while it still is what the change left. The lane's own settings (time,
 * weather, difficulty, the border's place, game rules) are {@link Globals}'s, in the same form.
 *
 * <p>A thing with settings of its own (a team, an objective, a boss bar) is a value too: where a change added or removed it, that one
 * stands for all of them, and one somebody else has used since stays. Read around the commands that begin as a field says, so
 * what others do costs nothing. Server thread.
 *
 * <p>Not kept: biomes, a dimension's own clock (26.x), a sprint or a step of the ticks, what {@code execute store} writes.
 */
public final class SharedSettings {
    private SharedSettings() {}

    static final String ABSENT = "absent";
    /** Begins no command: who sees a boss bar, by UUID, set through the bar itself. */
    static final String PLAYERS = "bossbar players ";
    /**
     * Characters one value may take to set back, and scores an objective may have: past them the change says it is partial. {@code
     * MAX_HELD}: characters of scores kept beside an objective that was added; one with more stays, as if others used it.
     */
    static final int MAX_VALUE = 200_000, MAX_SCORES = 2_000, MAX_HELD = 20_000;

    /** One kind of setting. */
    public abstract static class Field {
        /** How the commands begin that may change it. */
        private final List<String> commands;

        Field(String... commands) {
            this.commands = List.of(commands);
        }

        /** Its values as they are, each with what sets it so; one that cannot be set back has no commands. {@code named}: the ids the command names. */
        abstract void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out);

        /** Whether {@code kind} is one of its values. */
        abstract boolean has(String kind);

        /** What a value that is there now takes to be away again. */
        List<String> away(String kind) {
            return List.of();
        }

        /** Whether {@code kind} is a thing whose settings begin with its name. */
        boolean thing(String kind) {
            return false;
        }
    }

    /** One value, always there. */
    private static final class One extends Field {
        private final String kind;
        private final java.util.function.Function<MinecraftServer, String> command;

        One(String kind, java.util.function.Function<MinecraftServer, String> command, String... commands) {
            super(commands);
            this.kind = kind;
            this.command = command;
        }

        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            String now = command.apply(server);
            out.accept(new Recorded(kind, now, List.of(now)));
        }

        @Override
        boolean has(String of) {
            return kind.equals(of);
        }
    }

    /** A border's damage and warnings; its place and size are the lane's. Of each dimension on 26.x. */
    private static final Field BORDER = new Field("worldborder damage", "worldborder warning") {
        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            for (ServerLevel level : server.getAllLevels()) {
                if (Mc.sharedBorder() && level != server.overworld()) continue;
                var b = level.getWorldBorder();
                String in = Dims.id(level);
                each(out, in, "damage amount", single(b.getDamagePerBlock()));
                each(out, in, "damage buffer", single(Mc.borderBuffer(b)));
                each(out, in, "warning distance", String.valueOf(b.getWarningBlocks()));
                each(out, in, "warning time", String.valueOf(b.getWarningTime()));
            }
        }

        private void each(Consumer<Recorded> out, String in, String what, String value) {
            out.accept(new Recorded("border " + in + " " + what, value, List.of("execute in " + in + " run worldborder " + what + " " + value)));
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("border ");
        }
    };

    /** A thing, all its settings and who is in it: {@code team red}, {@code team red color}, {@code member Steve}. */
    private static final Field TEAMS = new Field("team") {
        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            for (PlayerTeam t : server.getScoreboard().getPlayerTeams()) {
                Map<String, String> now = new LinkedHashMap<>(), fresh = new LinkedHashMap<>();
                settings(server, t, now);
                // Vanilla refuses to set what is so already: a new team takes only what differs from one.
                settings(server, new PlayerTeam(server.getScoreboard(), t.getName()), fresh);
                String modify = "team modify " + t.getName() + " ";
                List<String> anew = new ArrayList<>(List.of("team add " + t.getName()));
                now.forEach((what, value) -> {
                    out.accept(valued("team " + t.getName() + " " + what, value, modify + what + " " + value));
                    if (!value.equals(fresh.get(what))) anew.add(modify + what + " " + value);
                });
                for (String who : t.getPlayers()) out.accept(new Recorded("member " + who, t.getName(), List.of("team join " + t.getName() + " " + who)));
                out.accept(whole("team " + t.getName(), now + "|" + new TreeSet<>(t.getPlayers()), anew));
            }
        }

        private void settings(MinecraftServer server, PlayerTeam t, Map<String, String> out) {
            out.put("displayName", text(server, t.getDisplayName()));
            Object color = t.getColor();
            if (color instanceof Optional<?> o) color = o.orElse(null);
            out.put("color", color instanceof StringRepresentable c ? c.getSerializedName() : "reset");
            out.put("friendlyFire", String.valueOf(t.isAllowFriendlyFire()));
            out.put("seeFriendlyInvisibles", String.valueOf(t.canSeeFriendlyInvisibles()));
            out.put("nametagVisibility", t.getNameTagVisibility().name);
            out.put("deathMessageVisibility", t.getDeathMessageVisibility().name);
            out.put("collisionRule", t.getCollisionRule().name);
            out.put("prefix", text(server, t.getPlayerPrefix()));
            out.put("suffix", text(server, t.getPlayerSuffix()));
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("team ") || kind.startsWith("member ");
        }

        @Override
        boolean thing(String kind) {
            return kind.startsWith("team ") && kind.indexOf(' ', 5) < 0;
        }

        @Override
        List<String> away(String kind) {
            return List.of(kind.startsWith("member ") ? "team leave " + kind.substring(7) : "team remove " + kind.substring(5));
        }
    };

    /** Objectives, their settings, and where each is shown. Scores in one are {@link Globals#score}'s, but those of one that is removed. */
    private static final Field OBJECTIVES = new Field("scoreboard objectives") {
        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            var board = server.getScoreboard();
            for (DisplaySlot slot : DisplaySlot.values()) {
                Objective shown = board.getDisplayObjective(slot);
                if (shown != null) out.accept(new Recorded("display " + slot.getSerializedName(), shown.getName(), List.of("scoreboard objectives setdisplay " + slot.getSerializedName() + " " + shown.getName())));
            }
            for (Objective o : board.getObjectives()) {
                String name = o.getName(), modify = "scoreboard objectives modify " + name + " ";
                Map<String, String> now = new LinkedHashMap<>();
                now.put("displayname", text(server, o.getDisplayName()));
                now.put("rendertype", o.getRenderType().getSerializedName());
                now.put("displayautoupdate", String.valueOf(o.displayAutoUpdate()));
                now.put("numberformat", format(server, o.numberFormat()));
                now.forEach((what, value) -> out.accept(valued("objective " + name + " " + what, value, (modify + what + " " + value).strip())));
                List<String> anew = new ArrayList<>(List.of("scoreboard objectives add " + name + " " + o.getCriteria().getName() + " " + now.get("displayname")));
                if (o.getRenderType() != o.getCriteria().getDefaultRenderType()) anew.add(modify + "rendertype " + now.get("rendertype"));
                if (o.displayAutoUpdate()) anew.add(modify + "displayautoupdate true");
                if (o.numberFormat() != null) anew.add(modify + "numberformat " + now.get("numberformat"));
                var scores = board.listPlayerScores(o);
                if (scores.size() > MAX_SCORES) anew.clear();
                StringBuilder held = new StringBuilder();
                for (PlayerScoreEntry s : new ArrayList<>(scores)) {
                    if (held.length() <= MAX_HELD) held.append('\n').append(s.owner()).append(' ').append(s.value());
                    if (anew.isEmpty() || o.getCriteria().isReadOnly()) continue;
                    String of = s.owner() + " " + name;
                    anew.addAll(Globals.score(server, ScoreHolder.forNameOnly(s.owner()), o).back().restore());
                    if (s.display() != null) anew.add("scoreboard players display name " + of + " " + text(server, s.display()));
                    if (s.numberFormatOverride() != null) anew.add("scoreboard players display numberformat " + of + " " + format(server, s.numberFormatOverride()));
                }
                Recorded whole = whole("objective " + name, o.getCriteria().getName() + now, anew);
                // Its scores beside it, one a line: whatever it holds beyond them is others' (used).
                out.accept(new Recorded(whole.kind(), whole.after() + held, whole.restore()));
            }
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("objective ") || kind.startsWith("display ");
        }

        @Override
        boolean thing(String kind) {
            return kind.startsWith("objective ") && kind.indexOf(' ', 10) < 0;
        }

        @Override
        List<String> away(String kind) {
            return List.of(kind.startsWith("display ") ? "scoreboard objectives setdisplay " + kind.substring(8) : "scoreboard objectives remove " + kind.substring(10));
        }
    };

    /** Boss bars and what each shows to whom. Whom has no command for more than one selector: {@link #PLAYERS}. */
    private static final Field BARS = new Field("bossbar") {
        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            for (ResourceLocation id : List.copyOf(server.getCustomBossEvents().getIds())) {
                CustomBossEvent b = server.getCustomBossEvents().get(id);
                if (b == null) continue;
                int[] amount = Mc.bossbar(b);
                Map<String, String> now = new LinkedHashMap<>();
                now.put("name", text(server, b.getName()));
                now.put("color", b.getColor().name().toLowerCase(Locale.ROOT));
                now.put("style", b.getOverlay().name().toLowerCase(Locale.ROOT));
                now.put("max", String.valueOf(amount[1]));
                now.put("value", String.valueOf(amount[0]));
                now.put("visible", String.valueOf(b.isVisible()));
                Set<String> players = new TreeSet<>();
                for (ServerPlayer p : b.getPlayers()) players.add(p.getUUID().toString());
                now.put("players", String.join(" ", players));
                Map<String, String> fresh = Map.of("color", "white", "style", "progress", "max", "100", "value", "0", "visible", "true", "players", "", "name", now.get("name"));
                List<String> anew = new ArrayList<>(List.of("bossbar add " + id + " " + now.get("name")));
                now.forEach((what, value) -> {
                    String set = what.equals("players") ? (PLAYERS + id + " " + value).strip() : "bossbar set " + id + " " + what + " " + value;
                    out.accept(valued("bossbar " + id + " " + what, value, set));
                    if (!value.equals(fresh.get(what))) anew.add(set);
                });
                out.accept(whole("bossbar " + id, now.toString(), anew));
            }
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("bossbar ");
        }

        @Override
        boolean thing(String kind) {
            return kind.startsWith("bossbar ") && kind.indexOf(' ', 8) < 0;
        }

        @Override
        List<String> away(String kind) {
            return List.of("bossbar remove " + kind.substring(8));
        }
    };

    /** Command storage, each value at its top by itself, so what others keep beside it stays theirs. */
    private static final Field STORAGE = new Field("data merge storage", "data modify storage", "data remove storage") {
        @Override
        void read(MinecraftServer server, Set<ResourceLocation> named, Consumer<Recorded> out) {
            for (ResourceLocation id : named) {
                CompoundTag all = server.getCommandStorage().get(id);
                for (String key : Mc.keys(all)) {
                    Tag value = all.get(key);
                    if (value != null) out.accept(valued("storage " + id + " " + key, value.toString(), "data modify storage " + id + " " + quoted(key) + " set value " + value));
                }
            }
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("storage ");
        }

        @Override
        List<String> away(String kind) {
            String[] of = kind.split(" ", 3);
            return List.of("data remove storage " + of[1] + " " + quoted(of[2]));
        }
    };

    private static final List<Field> FIELDS = List.of(
            new One("spawn", Mc::spawnCommand, "setworldspawn"),
            new One("default game mode", s -> "defaultgamemode " + s.getDefaultGameType().getName(), "defaultgamemode"),
            new One("tick rate", s -> "tick rate " + single(s.tickRateManager().tickrate()), "tick rate"),
            new One("tick freeze", s -> s.tickRateManager().isFrozen() ? "tick freeze" : "tick unfreeze", "tick freeze", "tick unfreeze"),
            BORDER, TEAMS, OBJECTIVES, BARS, STORAGE);

    /** What a command whose literals are {@code path} may change here. */
    public static List<Field> of(List<String> path) {
        String line = String.join(" ", path) + " ";
        return FIELDS.stream().filter(f -> f.commands.stream().anyMatch(c -> line.startsWith(c + " "))).toList();
    }

    /** The values of {@code fields} now, by kind. */
    public static Map<String, Recorded> read(MinecraftServer server, java.util.Collection<Field> fields, Set<ResourceLocation> named) {
        Map<String, Recorded> out = new LinkedHashMap<>();
        for (Field f : fields) f.read(server, named, r -> out.put(r.kind(), r));
        return out;
    }

    /** What differs from {@code before} now, recorded: things that came or went after what is in or on them, so that an undo has them first. */
    public static void record(MinecraftServer server, Journal.Change change, java.util.Collection<Field> fields, Set<ResourceLocation> named, Map<String, Recorded> before) {
        Map<String, Recorded> now = read(server, fields, named);
        Set<String> kinds = new java.util.LinkedHashSet<>(before.keySet());
        kinds.addAll(now.keySet());
        List<String> things = new ArrayList<>();
        for (String kind : kinds) if (field(kind).thing(kind) && before.containsKey(kind) != now.containsKey(kind)) things.add(kind);
        for (String kind : kinds) {
            // A thing's settings are its own to tell of.
            if (field(kind).thing(kind) || things.stream().anyMatch(t -> kind.startsWith(t + " "))) continue;
            changed(change, kind, before.get(kind), now.get(kind));
        }
        for (String kind : things) changed(change, kind, before.get(kind), now.get(kind));
    }

    private static void changed(Journal.Change change, String kind, Recorded was, Recorded is) {
        String after = is == null ? ABSENT : is.after();
        if (was == null) was = new Recorded(kind, ABSENT, field(kind).away(kind));
        if (was.after().equals(after)) return;
        if (was.restore().isEmpty()) change.unrecorded();
        else change.setting(was, after);
    }

    private static Field field(String kind) {
        for (Field f : FIELDS) if (f.has(kind)) return f;
        return null;
    }

    /** What {@code kind} is now; null: no setting of this list. */
    static String fingerprint(MinecraftServer server, String kind) {
        Recorded now = value(server, kind);
        return now == null ? null : now.after();
    }

    /** {@code kind} as it is, with what sets it so; null where nothing does. */
    static Recorded now(MinecraftServer server, String kind) {
        Recorded now = value(server, kind);
        return now == null || now.restore().isEmpty() ? null : now;
    }

    private static Recorded value(MinecraftServer server, String kind) {
        Field f = field(kind);
        if (f == null) return null;
        Set<ResourceLocation> named = f == STORAGE && ResourceLocation.tryParse(kind.split(" ", 3)[1]) instanceof ResourceLocation id ? Set.of(id) : Set.of();
        Recorded now = read(server, List.of(f), named).get(kind);
        return now == null ? new Recorded(kind, ABSENT, f.away(kind)) : now;
    }

    /** Whether a change that found {@code kind} as {@code first} sets it (its commands, a line each) and {@code left} it so only made and removed it. */
    public static boolean passed(String kind, String first, String left) {
        Field f = field(kind);
        return f != null && left.equals(ABSENT) && first.equals(String.join("\n", f.away(kind)));
    }

    /** A fingerprint without the scores of an objective, which come and go while it is the same. */
    static String settings(String fingerprint) {
        int scores = fingerprint.indexOf('\n');
        return scores < 0 ? fingerprint : fingerprint.substring(0, scores);
    }

    /**
     * Whether what {@code g} would take away is an objective somebody else counts in: it holds a score that was not there when the
     * change had added it (those the change set later an undo has put back before). What the game counts by itself (health, deaths)
     * is nobody's use of it.
     */
    static boolean used(MinecraftServer server, Recorded g) {
        if (!OBJECTIVES.has(g.kind()) || !OBJECTIVES.thing(g.kind()) || !g.restore().equals(OBJECTIVES.away(g.kind()))) return false;
        Objective o = server.getScoreboard().getObjective(g.kind().substring(10));
        if (o == null || o.getCriteria() != ObjectiveCriteria.DUMMY && o.getCriteria() != ObjectiveCriteria.TRIGGER) return false;
        Set<String> own = new java.util.HashSet<>(List.of(g.after().split("\n")));
        return server.getScoreboard().listPlayerScores(o).stream().anyMatch(s -> !own.contains(s.owner() + " " + s.value()));
    }

    /** The commands that set it back now: a thing that was removed and added anew goes first. */
    static List<String> restoring(MinecraftServer server, Recorded g) {
        Field f = field(g.kind());
        if (f == null || !f.thing(g.kind()) || g.restore().equals(f.away(g.kind())) || fingerprint(server, g.kind()).equals(ABSENT)) return g.restore();
        List<String> out = new ArrayList<>(f.away(g.kind()));
        out.addAll(g.restore());
        return out;
    }

    /** Sets a boss bar's players, those of them who are online ({@link #PLAYERS}). */
    static void players(MinecraftServer server, String line) {
        String[] of = line.substring(PLAYERS.length()).split(" ");
        CustomBossEvent bar = server.getCustomBossEvents().get(ResourceLocation.parse(of[0]));
        if (bar == null) return;
        List<ServerPlayer> players = new ArrayList<>();
        for (int i = 1; i < of.length; i++) if (server.getPlayerList().getPlayer(UUID.fromString(of[i])) instanceof ServerPlayer p) players.add(p);
        bar.setPlayers(players);
    }

    /** A value and the command that sets it; one too long to keep has none. */
    private static Recorded valued(String kind, String value, String command) {
        return new Recorded(kind, brief(value), command.length() > MAX_VALUE ? List.of() : List.of(command));
    }

    private static Recorded whole(String kind, String value, List<String> anew) {
        return new Recorded(kind, "there " + brief(value), List.copyOf(anew));
    }

    /** A long value by its length and hash: it is only compared. */
    private static String brief(String value) {
        return value.length() <= 200 ? value : value.length() + ":" + value.hashCode() + ":" + new StringBuilder(value).reverse().toString().hashCode();
    }

    /** A number as a command reads it, in single precision: 0.2 is not another value for having been set back. */
    private static String single(double v) {
        return Globals.plain(Double.parseDouble(Float.toString((float) v)));
    }

    private static String quoted(String key) {
        return "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static <T> com.google.gson.JsonElement json(MinecraftServer server, Codec<T> codec, T value) {
        return codec.encodeStart(server.registryAccess().createSerializationContext(JsonOps.INSTANCE), value).getOrThrow();
    }

    private static String text(MinecraftServer server, Component c) {
        return json(server, ComponentSerialization.CODEC, c).toString();
    }

    /** As {@code numberformat} takes it; empty: the usual one. */
    private static String format(MinecraftServer server, NumberFormat f) {
        if (f == null) return "";
        JsonObject o = json(server, NumberFormatTypes.CODEC, f).getAsJsonObject();
        String type = o.remove("type").getAsString().replace("minecraft:", "");
        return switch (type) {
            case "fixed" -> "fixed " + o.get("value");
            case "styled" -> "styled " + o;
            default -> type;
        };
    }
}
