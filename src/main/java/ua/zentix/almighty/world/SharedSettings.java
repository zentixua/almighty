package ua.zentix.almighty.world;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.commands.arguments.NbtPathArgument;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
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
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * What a whole server shares and a command may change, for undo: a list of fields, each read as values by kind ({@code spawn},
 * {@code team red color}), so a change is the values that differ before and after it, whatever command made it. A new setting is
 * one more entry of {@link #FIELDS}, never a case for a command. A value is a fingerprint and the vanilla commands that set it
 * ({@link Value}); it goes back only while it still is what the change left. The lane's own settings (time,
 * weather, difficulty, the border's place, game rules) are {@link Globals}'s, in the same form.
 *
 * <p>A thing with settings of its own (a team, an objective, a boss bar) is a value too: where a change added or removed it, that one
 * stands for all of them, and one somebody else has used since stays. Server thread.
 *
 * <p>Cost, twice a command that begins as a field says (what others do costs nothing): the things the command names ({@link Named}),
 * who is in which team, and a copy of the storage values its paths begin with; scores only of an objective it may remove. What an undo
 * could not set back is known before the command runs ({@link #keeps}), so that it asks first.
 *
 * <p>Not kept: biomes, a dimension's own clock (26.x), a sprint or a step of the ticks.
 */
public final class SharedSettings {
    private SharedSettings() {}

    static final String ABSENT = "absent";
    /** Begins no command: who sees a boss bar, by UUID, set through the bar itself. */
    static final String PLAYERS = "bossbar players ";
    /**
     * How large a storage value may be ({@code Tag.sizeInBytes}; as text at most six times that, within the journal's own limit) and
     * how many scores an objective may have to be set back: past them the command is no undoable one ({@link #keeps}). {@code
     * MAX_HELD}: characters of who uses a thing kept beside one that was added; one with more stays, as if others used it.
     */
    static final int MAX_BYTES = 4 << 20, MAX_SCORES = 2_000, MAX_HELD = 20_000;

    /**
     * One value as it {@code is}, a text or a storage's own tag, with what sets it so, made only when it is wanted; one that cannot be
     * set back has no commands.
     */
    public record Value(String kind, Object is, Function<Object, List<String>> restore) {
        public String after() {
            return is instanceof Tag tag ? mark(tag) : is.toString();
        }

        Recorded recorded() {
            return new Recorded(kind, after(), restore.apply(is));
        }

        /** For later: vanilla writes into a storage's tag itself. */
        private Value held() {
            return is instanceof Tag tag ? new Value(kind, tag.copy(), restore) : this;
        }
    }

    /** What commands name: things by name or id, storage values by the keys their paths begin with. */
    public static final class Named {
        private final Set<String> names = new HashSet<>(), keys = new HashSet<>(), removed = new HashSet<>(), added = new HashSet<>();
        /** A path that does not say where it begins; a command that takes things away. */
        private boolean everyKey, removing;

        /** What a command whose literals are {@code path} names in its {@code arguments}. */
        public void add(List<String> path, Collection<? extends ParsedArgument<?, ?>> arguments) {
            removing |= path.contains("remove");
            for (ParsedArgument<?, ?> a : arguments) {
                switch (a.getResult()) {
                    case String name -> {
                        names.add(name);
                        if (path.contains("remove")) removed.add(name);
                        if (path.contains("add")) added.add(name);
                    }
                    case ResourceLocation id -> names.add(id.toString());
                    case CompoundTag merged -> keys.addAll(Mc.keys(merged));
                    case NbtPathArgument.NbtPath at -> begins(at);
                    case null, default -> { }
                }
            }
        }

        /** The path itself says which key it begins with: the one it makes in nothing. */
        private void begins(NbtPathArgument.NbtPath path) {
            CompoundTag made = new CompoundTag();
            try {
                path.getOrCreate(made, CompoundTag::new);
            } catch (CommandSyntaxException e) {
                // It asks for more than a new value has (list[0]): what it begins with is made by then.
            }
            if (made.isEmpty()) everyKey = true;
            else keys.addAll(Mc.keys(made));
        }

        public void add(Named more) {
            names.addAll(more.names);
            keys.addAll(more.keys);
            removed.addAll(more.removed);
            added.addAll(more.added);
            everyKey |= more.everyKey;
            removing |= more.removing;
        }

        /** What is both taken away and added by the commands together: it is there before and after them, but not with what it held. */
        public Set<String> anew() {
            Set<String> out = new HashSet<>(removed);
            out.retainAll(added);
            return out;
        }

        /** The value of a storage that {@code path} begins with. */
        public static Named storage(String id, Object path) {
            Named out = new Named();
            out.names.add(id);
            out.add(List.of(), List.of(new ParsedArgument<>(0, 0, path)));
            return out;
        }

        /** Things and whole storages, by name and id. */
        public static Named whole(String... ids) {
            Named out = new Named();
            out.names.addAll(List.of(ids));
            out.everyKey = true;
            return out;
        }

        /** The one thing or value {@code kind} is of. */
        private static Named of(String kind) {
            Named out = new Named();
            String[] of = kind.split(" ", 3);
            if (of.length > 1) out.names.add(of[1]);
            if (of.length > 2) out.keys.add(of[2]);
            out.removing = true;
            return out;
        }
    }

    /** One kind of setting. */
    public abstract static class Field {
        /** How the commands begin that may change it. */
        private final List<String> commands;

        Field(String... commands) {
            this.commands = List.of(commands);
        }

        /** Its values as they are, of what is {@code named} where it has things. */
        abstract void read(MinecraftServer server, Named named, Consumer<Value> out);

        /** The one value {@code kind}; null when it is not there. */
        Value one(MinecraftServer server, String kind) {
            Map<String, Value> out = new LinkedHashMap<>();
            read(server, Named.of(kind), v -> out.put(v.kind(), v));
            return out.get(kind);
        }

        /** Whether an undo could set back whatever a command that names {@code named} does to it. */
        boolean keeps(MinecraftServer server, Named named) {
            return true;
        }

        /** Who or what uses the thing {@code name}, a line each: a change takes one it added away only while others do not. */
        Collection<String> uses(MinecraftServer server, String name) {
            return List.of();
        }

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
    private static class One extends Field {
        private final String kind;
        private final Function<MinecraftServer, String> command;

        One(String kind, Function<MinecraftServer, String> command, String... commands) {
            super(commands);
            this.kind = kind;
            this.command = command;
        }

        @Override
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
            String now = command.apply(server);
            out.accept(value(kind, now, now));
        }

        @Override
        boolean has(String of) {
            return kind.equals(of);
        }
    }

    /** A border's damage and warnings; its place and size are the lane's. Of each dimension on 26.x. */
    private static final Field BORDER = new Field("worldborder damage", "worldborder warning") {
        @Override
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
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

        private void each(Consumer<Value> out, String in, String what, String value) {
            out.accept(value("border " + in + " " + what, value, "execute in " + in + " run worldborder " + what + " " + value));
        }

        @Override
        boolean has(String kind) {
            return kind.startsWith("border ");
        }
    };

    /** A thing, all its settings and who is in it: {@code team red}, {@code team red color}, {@code member Steve}. */
    private static final Field TEAMS = new Field("team") {
        @Override
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
            for (PlayerTeam t : server.getScoreboard().getPlayerTeams()) for (String who : t.getPlayers()) out.accept(member(who, t));
            for (String name : named.names) {
                PlayerTeam t = server.getScoreboard().getPlayerTeam(name);
                if (t == null) continue;
                Map<String, String> now = new LinkedHashMap<>(), fresh = new LinkedHashMap<>();
                settings(server, t, now);
                // Vanilla refuses to set what is so already: a new team takes only what differs from one.
                settings(server, new PlayerTeam(server.getScoreboard(), name), fresh);
                String modify = "team modify " + name + " ";
                List<String> anew = new ArrayList<>(List.of("team add " + name));
                now.forEach((what, value) -> {
                    out.accept(value("team " + name + " " + what, value, modify + what + " " + value));
                    if (!value.equals(fresh.get(what))) anew.add(modify + what + " " + value);
                });
                out.accept(whole("team " + name, now.toString(), uses(server, name), anew));
            }
        }

        /** A mod's team may have a name no command can say. */
        private Value member(String who, PlayerTeam t) {
            boolean said = word(t.getName()) && who.indexOf(' ') < 0;
            return new Value("member " + who, t.getName(), is -> said ? List.of("team join " + t.getName() + " " + who) : List.of());
        }

        @Override
        Value one(MinecraftServer server, String kind) {
            if (!kind.startsWith("member ")) return super.one(server, kind);
            PlayerTeam t = server.getScoreboard().getPlayersTeam(kind.substring(7));
            return t == null ? null : member(kind.substring(7), t);
        }

        @Override
        Collection<String> uses(MinecraftServer server, String name) {
            PlayerTeam t = server.getScoreboard().getPlayerTeam(name);
            return t == null ? List.of() : t.getPlayers();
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
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
            var board = server.getScoreboard();
            for (DisplaySlot slot : DisplaySlot.values()) {
                Objective shown = board.getDisplayObjective(slot);
                if (shown == null) continue;
                String show = "scoreboard objectives setdisplay " + slot.getSerializedName() + " " + shown.getName();
                out.accept(new Value("display " + slot.getSerializedName(), shown.getName(), is -> word(is.toString()) ? List.of(show) : List.of()));
            }
            for (String name : named.names) {
                Objective o = board.getObjective(name);
                if (o == null) continue;
                String modify = "scoreboard objectives modify " + name + " ";
                Map<String, String> now = new LinkedHashMap<>();
                now.put("displayname", text(server, o.getDisplayName()));
                now.put("rendertype", o.getRenderType().getSerializedName());
                now.put("displayautoupdate", String.valueOf(o.displayAutoUpdate()));
                now.put("numberformat", format(server, o.numberFormat()));
                now.forEach((what, value) -> out.accept(value("objective " + name + " " + what, value, (modify + what + " " + value).strip())));
                // One taken away and added anew by one function counts something else: no command sets that.
                out.accept(new Value("objective " + name + " criteria", o.getCriteria().getName(), is -> List.of()));
                out.accept(whole("objective " + name, o.getCriteria().getName() + now, uses(server, name), named.removing ? anew(server, o, modify, now) : List.of()));
            }
        }

        /** What makes it anew with its scores; nothing where they are too many. */
        private List<String> anew(MinecraftServer server, Objective o, String modify, Map<String, String> now) {
            List<String> anew = new ArrayList<>(List.of("scoreboard objectives add " + o.getName() + " " + o.getCriteria().getName() + " " + now.get("displayname")));
            if (o.getRenderType() != o.getCriteria().getDefaultRenderType()) anew.add(modify + "rendertype " + now.get("rendertype"));
            if (o.displayAutoUpdate()) anew.add(modify + "displayautoupdate true");
            if (o.numberFormat() != null) anew.add(modify + "numberformat " + now.get("numberformat"));
            if (o.getCriteria().isReadOnly()) return anew;
            var scores = server.getScoreboard().listPlayerScores(o);
            if (scores.size() > MAX_SCORES) return List.of();
            for (PlayerScoreEntry s : scores) {
                String of = s.owner() + " " + o.getName();
                anew.addAll(Globals.score(server, ScoreHolder.forNameOnly(s.owner()), o).back().restore());
                if (s.display() != null) anew.add("scoreboard players display name " + of + " " + text(server, s.display()));
                if (s.numberFormatOverride() != null) anew.add("scoreboard players display numberformat " + of + " " + format(server, s.numberFormatOverride()));
            }
            return anew;
        }

        @Override
        boolean keeps(MinecraftServer server, Named named) {
            var board = server.getScoreboard();
            return !named.removing || named.names.stream().map(board::getObjective)
                    .allMatch(o -> o == null || o.getCriteria().isReadOnly() || board.listPlayerScores(o).size() <= MAX_SCORES);
        }

        /** Its scores and where it is shown; what the game counts by itself (health, deaths) is nobody's use of it. */
        @Override
        Collection<String> uses(MinecraftServer server, String name) {
            var board = server.getScoreboard();
            Objective o = board.getObjective(name);
            List<String> out = new ArrayList<>();
            if (o == null) return out;
            for (DisplaySlot slot : DisplaySlot.values()) if (board.getDisplayObjective(slot) == o) out.add("shown " + slot.getSerializedName());
            if (o.getCriteria() == ObjectiveCriteria.DUMMY || o.getCriteria() == ObjectiveCriteria.TRIGGER) {
                for (PlayerScoreEntry s : board.listPlayerScores(o)) out.add(s.owner() + " " + s.value());
            }
            return out;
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
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
            for (String id : named.names) {
                CustomBossEvent b = bar(server, id);
                if (b == null) continue;
                int[] amount = Mc.bossbar(b);
                Map<String, String> now = new LinkedHashMap<>();
                now.put("name", text(server, b.getName()));
                now.put("color", b.getColor().name().toLowerCase(Locale.ROOT));
                now.put("style", b.getOverlay().name().toLowerCase(Locale.ROOT));
                now.put("max", String.valueOf(amount[1]));
                now.put("value", String.valueOf(amount[0]));
                now.put("visible", String.valueOf(b.isVisible()));
                Collection<String> players = uses(server, id);
                now.put("players", String.join(" ", players));
                Map<String, String> fresh = Map.of("color", "white", "style", "progress", "max", "100", "value", "0", "visible", "true", "players", "", "name", now.get("name"));
                List<String> anew = new ArrayList<>(List.of("bossbar add " + id + " " + now.get("name")));
                now.forEach((what, value) -> {
                    String set = what.equals("players") ? (PLAYERS + id + " " + value).strip() : "bossbar set " + id + " " + what + " " + value;
                    out.accept(value("bossbar " + id + " " + what, value, set));
                    if (!value.equals(fresh.get(what))) anew.add(set);
                });
                now.remove("players");
                out.accept(whole("bossbar " + id, now.toString(), players, anew));
            }
        }

        private CustomBossEvent bar(MinecraftServer server, String id) {
            ResourceLocation of = ResourceLocation.tryParse(id);
            return of == null ? null : server.getCustomBossEvents().get(of);
        }

        @Override
        Collection<String> uses(MinecraftServer server, String id) {
            CustomBossEvent b = bar(server, id);
            Set<String> out = new TreeSet<>();
            if (b != null) for (ServerPlayer p : b.getPlayers()) out.add(p.getUUID().toString());
            return out;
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
        void read(MinecraftServer server, Named named, Consumer<Value> out) {
            each(server, named, (id, key, value) -> {
                out.accept(new Value("storage " + id + " " + key, value, is -> ((Tag) is).sizeInBytes() > MAX_BYTES ? List.of()
                        : List.of("data modify storage " + id + " " + quoted(key) + " set value " + is)));
            });
        }

        private interface Visit {
            void at(ResourceLocation id, String key, Tag value);
        }

        private void each(MinecraftServer server, Named named, Visit visit) {
            for (String name : named.names) {
                ResourceLocation id = name.indexOf(':') < 0 ? null : ResourceLocation.tryParse(name);
                if (id == null) continue;
                CompoundTag all = server.getCommandStorage().get(id);
                for (String key : named.everyKey ? Mc.keys(all) : named.keys) if (all.get(key) instanceof Tag value) visit.at(id, key, value);
            }
        }

        @Override
        boolean keeps(MinecraftServer server, Named named) {
            boolean[] all = {true};
            each(server, named, (id, key, value) -> all[0] &= value.sizeInBytes() <= MAX_BYTES);
            return all[0];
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
            new One("default game mode", s -> "defaultgamemode " + s.getDefaultGameType().getName(), "defaultgamemode") {
                /** A forced one is set for everybody online as well (server.properties, which a GameTest server has none of: read, not tested). */
                @Override
                boolean keeps(MinecraftServer server, Named named) {
                    return server.getForcedGameType() == null;
                }
            },
            new One("tick rate", s -> "tick rate " + single(s.tickRateManager().tickrate()), "tick rate"),
            new One("tick freeze", s -> s.tickRateManager().isFrozen() ? "tick freeze" : "tick unfreeze", "tick freeze", "tick unfreeze"),
            BORDER, TEAMS, OBJECTIVES, BARS, STORAGE);

    /** What a command whose literals are {@code path} may change here. */
    public static List<Field> of(List<String> path) {
        String line = String.join(" ", path) + " ";
        return FIELDS.stream().filter(f -> f.commands.stream().anyMatch(c -> line.startsWith(c + " "))).toList();
    }

    /** Whether undo could set back whatever a command whose literals are {@code path} does here to what it names. */
    public static boolean keeps(MinecraftServer server, List<String> path, Named named) {
        for (Field f : of(path)) if (!f.keeps(server, named)) return false;
        return true;
    }

    /** The values of {@code fields} now, by kind, to compare with later. */
    public static Map<String, Value> read(MinecraftServer server, Collection<Field> fields, Named named) {
        Map<String, Value> out = live(server, fields, named);
        out.replaceAll((kind, v) -> v.held());
        return out;
    }

    private static Map<String, Value> live(MinecraftServer server, Collection<Field> fields, Named named) {
        Map<String, Value> out = new LinkedHashMap<>();
        for (Field f : fields) f.read(server, named, v -> out.put(v.kind(), v));
        return out;
    }

    /**
     * What differs from {@code before} now, recorded in the order that undoes, last first: things that came, then what is in or on
     * things ({@code scores} too), then things that went.
     */
    public static void record(MinecraftServer server, Journal.Change change, Collection<Field> fields, Named named, Map<String, Value> before, Runnable scores) {
        Map<String, Value> now = live(server, fields, named);
        Set<String> kinds = new LinkedHashSet<>(before.keySet());
        kinds.addAll(now.keySet());
        List<String> came = new ArrayList<>(), went = new ArrayList<>();
        for (String kind : kinds) if (thing(kind) && before.containsKey(kind) != now.containsKey(kind)) (now.containsKey(kind) ? came : went).add(kind);
        for (String kind : came) changed(change, kind, null, now.get(kind));
        scores.run();
        for (String kind : kinds) {
            // A thing's settings are its own to tell of.
            if (thing(kind) || java.util.stream.Stream.of(came, went).flatMap(List::stream).anyMatch(t -> kind.startsWith(t + " "))) continue;
            changed(change, kind, before.get(kind), now.get(kind));
        }
        for (String kind : went) changed(change, kind, before.get(kind), null);
    }

    private static void changed(Journal.Change change, String kind, Value was, Value is) {
        if (was != null && is != null && was.is().equals(is.is())) return;
        String found = was == null ? ABSENT : was.after(), left = is == null ? ABSENT : is.after();
        // A step after another of one change needs no commands of its own.
        Recorded back = change.follows(kind, found) ? new Recorded(kind, found, List.of()) : was == null ? new Recorded(kind, ABSENT, field(kind).away(kind)) : was.recorded();
        if (back.restore().isEmpty() && !change.follows(kind, found)) change.unrecorded();
        else change.setting(back, left);
    }

    /** Whether {@code kind} is a thing others are in or on (a team, an objective, a boss bar) itself. */
    public static boolean thing(String kind) {
        Field f = field(kind);
        return f != null && f.thing(kind);
    }

    /** Whether {@code fields} record the thing {@code kind} with all it holds. */
    public static boolean covers(Collection<Field> fields, String kind) {
        return fields.contains(field(kind));
    }

    /** The thing {@code g} would put back something in or on; null: none. */
    public static String in(Recorded g) {
        String[] of = g.kind().split(" ", 3), to = g.restore().getFirst().split(" ");
        switch (of[0]) {
            case "score": return "objective " + of[1];
            case "member": return to[1].equals("join") ? "team " + to[2] : null;
            case "display": return to.length > 4 ? "objective " + to[4] : null;
            default: return of.length > 2 && thing(of[0] + " " + of[1]) ? of[0] + " " + of[1] : null;
        }
    }

    private static Field field(String kind) {
        for (Field f : FIELDS) if (f.has(kind)) return f;
        return null;
    }

    /** What {@code kind} is now; null: no setting of this list. */
    static String fingerprint(MinecraftServer server, String kind) {
        Value now = value(server, kind);
        return now == null ? null : now.after();
    }

    /** {@code kind} as it is, with what sets it so; null where nothing does. */
    static Recorded now(MinecraftServer server, String kind) {
        Value now = value(server, kind);
        Recorded back = now == null ? null : now.recorded();
        return back == null || back.restore().isEmpty() ? null : back;
    }

    private static Value value(MinecraftServer server, String kind) {
        Field f = field(kind);
        if (f == null) return null;
        Value now = f.one(server, kind);
        return now == null ? new Value(kind, ABSENT, is -> f.away(kind)) : now;
    }

    /** Whether a change that found {@code kind} as {@code first} sets it (its commands, a line each) and {@code left} it so only made and removed it. */
    public static boolean passed(String kind, String first, String left) {
        Field f = field(kind);
        return f != null && left.equals(ABSENT) && first.equals(String.join("\n", f.away(kind)));
    }

    /** A fingerprint without who uses the thing, who come and go while it is the same. */
    static String settings(String fingerprint) {
        int uses = fingerprint.indexOf('\n');
        return uses < 0 ? fingerprint : fingerprint.substring(0, uses);
    }

    /**
     * Whether what {@code g} would take away is a thing somebody else uses: it holds what was not there when the change had added it
     * (what the change put there later an undo has put back before).
     */
    static boolean used(MinecraftServer server, Recorded g) {
        Field f = field(g.kind());
        if (f == null || !f.thing(g.kind()) || !g.restore().equals(f.away(g.kind()))) return false;
        Set<String> own = new HashSet<>(List.of(g.after().split("\n")));
        return !own.containsAll(f.uses(server, g.kind().split(" ", 2)[1]));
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

    private static Value value(String kind, String value, String command) {
        return new Value(kind, brief(value), is -> List.of(command));
    }

    /** A thing: its settings, and beside them who uses it, one a line: whatever it holds beyond them is others' ({@link #used}). */
    private static Value whole(String kind, String settings, Collection<String> uses, List<String> anew) {
        StringBuilder after = new StringBuilder("there ").append(brief(settings));
        int bare = after.length();
        for (String use : uses) if (after.length() - bare <= MAX_HELD) after.append('\n').append(use);
        return new Value(kind, after.toString(), is -> anew);
    }

    /** Whether commands can say the name of a team or an objective. */
    private static boolean word(String name) {
        return !name.isEmpty() && name.chars().allMatch(c -> StringReader.isAllowedInUnquotedString((char) c));
    }

    /** A storage value to compare: a small one itself, else a hash of all it holds, whatever the order of its keys. */
    private static String mark(Tag value) {
        return value instanceof CompoundTag || value instanceof CollectionTag ? "nbt " + Long.toHexString(hash(value)) : brief(value.toString());
    }

    private static long hash(Tag value) {
        long h = value.getId();
        if (value instanceof CompoundTag c) {
            for (String key : Mc.keys(c)) h += HashCommon.mix(key.hashCode() * 31L + hash(c.get(key)));
        } else if (value instanceof ListTag list) {
            for (Tag t : list) h = HashCommon.mix(h * 31 + hash(t));
        } else {
            h = h * 31 + value.hashCode();
        }
        return HashCommon.mix(h);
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
