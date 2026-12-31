package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ReadOnlyScoreInfo;
import net.minecraft.world.scores.ScoreHolder;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Global settings for undo: what a setting the global lane knows is now (a fingerprint) and the vanilla
 * commands that put it back. Restoring through vanilla's own commands, run as the GM, works the same on every node:
 * the settings' Java APIs differ between 1.21.1 and 26.x (game rules became registry entries, weather moved to
 * {@code WeatherData}), their commands do not. A change records, per global line, the commands that restore the value
 * before it and the fingerprint after it; an undo runs them only while the setting still holds what the change left
 * (conflict-aware, as block writes). Server thread.
 */
public final class Globals {
    private Globals() {}

    /** One recorded global: its kind, the fingerprint the change left, and the commands that restore the value before. */
    public record Recorded(String kind, String after, List<String> restore) {}

    /**
     * The journal's kind for a lane kind run in dimension {@code dim}: the world border is per dimension on 26.x
     * ({@code worldborder <dim>}; on 1.21.1 every dimension follows the overworld's, so the overworld's is the one).
     */
    public static String kind(String laneKind, String dim) {
        //? if >=26.1 {
        /*if (laneKind.equals("worldborder") && dim != null) return "worldborder " + dim;
        // A dimension with a clock of its own (the End): nothing here sets that one back.
        if (laneKind.equals("time") && dim != null && !dim.equals("minecraft:overworld")) return "time " + dim;
        *///?}
        return laneKind;
    }

    /** The level a kind's setting lives in: a border's own dimension (26.x), else the overworld. */
    private static ServerLevel level(MinecraftServer server, String kind) {
        if (kind.startsWith("worldborder ")) {
            for (ServerLevel l : server.getAllLevels()) if (Dims.id(l).equals(kind.substring("worldborder ".length()))) return l;
        }
        return server.overworld();
    }

    private static boolean border(String kind) {
        return kind.equals("worldborder") || kind.startsWith("worldborder ");
    }

    /** The value of a setting before a line runs: its fingerprint and restoring commands; null for a kind it cannot restore. */
    public static Recorded before(MinecraftServer server, String kind) {
        ServerLevel level = level(server, kind);
        List<String> restore = new ArrayList<>();
        switch (border(kind) ? "worldborder" : kind) {
            case "time" -> restore.add("time set " + Mc.dayTime(level));
            case "weather" -> restore.add("weather " + Mc.weather(level));
            case "difficulty" -> restore.add("difficulty " + server.getWorldData().getDifficulty().getSerializedName());
            case "worldborder" -> {
                var b = level.getWorldBorder();
                restore.add(String.format(Locale.ROOT, "worldborder center %s %s", exact(b.getCenterX()), exact(b.getCenterZ())));
                restore.add(String.format(Locale.ROOT, "worldborder set %s", plain(b.getLerpTarget())));
            }
            default -> {
                if (!kind.startsWith("gamerule ")) return null;
                String rule = kind.substring("gamerule ".length());
                Integer value = query(server, kind);
                if (value == null) return null;
                restore.add("gamerule " + rule + " " + (isBoolean(server, rule) ? String.valueOf(value != 0) : String.valueOf(value)));
            }
        }
        return new Recorded(kind, fingerprint(server, kind), List.copyOf(restore));
    }

    /**
     * What a setting is now, as text two readings can compare. Time is the day time and the game time (the clock runs
     * on, see {@link #holds}); weather, difficulty and the border their values; a game rule its value.
     */
    public static String fingerprint(MinecraftServer server, String kind) {
        ServerLevel level = level(server, kind);
        return switch (border(kind) ? "worldborder" : kind) {
            case "time" -> Mc.dayTime(level) + "/" + level.getGameTime();
            case "weather" -> Mc.weather(level);
            case "difficulty" -> server.getWorldData().getDifficulty().getSerializedName();
            case "worldborder" -> {
                var b = level.getWorldBorder();
                // The size it is set to (a border moving over time is at its target already, for undo).
                yield plain(b.getCenterX()) + "," + plain(b.getCenterZ()) + "," + plain(b.getLerpTarget());
            }
            default -> kind.startsWith("gamerule ") ? String.valueOf(query(server, kind))
                    : kind.startsWith("objective ") ? (objectives(server).contains(kind.substring("objective ".length())) ? "exists" : "absent")
                    // A team or boss bar a line added is undone by removing it while it still exists.
                    : kind.startsWith("team ") ? team(server, kind.substring("team ".length()))
                    : kind.startsWith("bossbar ") ? bossbar(server, kind.substring("bossbar ".length()))
                    : kind.startsWith("score ") ? score(server, kind.substring("score ".length()))
                    // A chunk the GM forced (world/ForcedChunks): undone by unforcing it while it is still forced.
                    : kind.startsWith("forceload ") ? ForcedChunks.fingerprint(server, kind) : "";
        };
    }

    /**
     * Whether the setting still holds what the change left ({@code after}). Time: nobody set it since, so the day time
     * moved by the game time at most (the clock alone ran on, or the daylight cycle is off).
     */
    public static boolean holds(MinecraftServer server, String kind, String after) {
        String now = fingerprint(server, kind);
        if (!kind.equals("time")) return now.equals(after);
        long[] a = time(after), n = time(now);
        long day = n[0] - a[0], game = n[1] - a[1];
        return day == 0 || day == game;
    }

    /**
     * One record of two steps: {@code held}, what a change recorded of a setting so far ({@code restore} empty: its step before is
     * a record of its own), and the step from {@code before} to {@code after}; null when somebody else changed it between them.
     * A clock that only ran on between them has gone as far for the time that comes back.
     */
    public static Recorded then(Recorded held, Recorded before, String after) {
        List<String> restore = held.restore().isEmpty() ? before.restore() : held.restore();
        if (!held.kind().equals("time")) return held.after().equals(before.after()) ? new Recorded(held.kind(), after, restore) : null;
        long[] left = time(held.after()), found = time(before.after());
        long day = found[0] - left[0];
        if (day != 0 && day != found[1] - left[1]) return null;
        if (!held.restore().isEmpty()) restore = List.of("time set " + (Long.parseLong(restore.get(0).substring("time set ".length())) + day));
        return new Recorded("time", after, restore);
    }

    /** The commands to run for an undo of {@code g} now: the time keeps the ticks the clock ran since the change. */
    public static List<String> restoring(MinecraftServer server, Recorded g) {
        if (border(g.kind())) {
            // Vanilla's worldborder commands fail when nothing would change: only the part that differs now.
            var b = level(server, g.kind()).getWorldBorder();
            String center = String.format(Locale.ROOT, "worldborder center %s %s", exact(b.getCenterX()), exact(b.getCenterZ()));
            String size = String.format(Locale.ROOT, "worldborder set %s", plain(b.getLerpTarget()));
            List<String> out = new ArrayList<>();
            for (String c : g.restore()) if (!c.equals(center) && !c.equals(size)) out.add(c);
            return out;
        }
        if (g.kind().startsWith("score ") && g.restore().size() > 1 && open(server, g.kind().substring("score ".length()))) return g.restore().subList(0, 1);
        if (!g.kind().equals("time")) return g.restore();
        long[] a = time(g.after()), n = time(fingerprint(server, "time"));
        long before = Long.parseLong(g.restore().get(0).substring("time set ".length()));
        return List.of("time set " + (before + (n[0] - a[0])));
    }

    /** Run {@code g}'s restoring commands as the GM; true if every one ran. */
    public static boolean restore(MinecraftServer server, Recorded g) {
        JsonArray r = CommandRunner.runInternal(server, level(server, g.kind()), Vec3.ZERO, restoring(server, g));
        for (var e : r) if (!(e instanceof JsonObject o) || !o.get("ok").getAsBoolean()) return false;
        if (g.kind().startsWith("forceload ") && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) gm.forced().forget(g.kind());
        return true;
    }

    /** Teams now (a line that adds one is undone by removing it). */
    public static Set<String> teams(MinecraftServer server) {
        return new TreeSet<>(server.getScoreboard().getTeamNames());
    }

    /** Custom boss bars now, by id (a line that adds one is undone by removing it). */
    public static Set<String> bossbars(MinecraftServer server) {
        Set<String> out = new TreeSet<>();
        for (var id : server.getCustomBossEvents().getIds()) out.add(id.toString());
        return out;
    }

    /**
     * A team as it stands: its members and every setting of {@code /team modify}, so one someone joined or changed since is a conflict
     * an undo leaves, never removes; "absent" when there is none.
     */
    static String team(MinecraftServer server, String name) {
        var t = server.getScoreboard().getPlayerTeam(name);
        if (t == null) return "absent";
        return "exists:" + new TreeSet<>(t.getPlayers()) + "|" + t.getColor() + "|" + t.getDisplayName() + "|" + t.getPlayerPrefix() + "|"
                + t.getPlayerSuffix() + "|" + t.isAllowFriendlyFire() + "|" + t.canSeeFriendlyInvisibles() + "|" + t.getNameTagVisibility() + "|"
                + t.getDeathMessageVisibility() + "|" + t.getCollisionRule();
    }

    /** A boss bar as it stands: its players, value, maximum, visibility, name, colour and style; "absent" when there is none. */
    static String bossbar(MinecraftServer server, String id) {
        for (var key : server.getCustomBossEvents().getIds()) {
            if (!key.toString().equals(id)) continue;
            var b = server.getCustomBossEvents().get(key);
            if (b == null) return "absent";
            Set<String> players = new TreeSet<>();
            for (var p : b.getPlayers()) players.add(p.getUUID().toString());
            // The base BossEvent's own getters; the custom bar's value and maximum are named differently on 26.3.
            return "exists:" + players + "|" + query(server, "bossbar get " + id + " value") + "|" + query(server, "bossbar get " + id + " max") + "|" + b.isVisible() + "|" + b.getName() + "|" + b.getColor() + "|" + b.getOverlay();
        }
        return "absent";
    }

    /** One holder's score as it stands ({@code "<objective> <holder>"}: an objective's name has no space); "absent" when there is none. */
    private static String score(MinecraftServer server, String of) {
        ReadOnlyScoreInfo score = info(server, of);
        return score == null ? "absent" : String.valueOf(score.value());
    }

    private static ReadOnlyScoreInfo info(MinecraftServer server, String of) {
        int space = of.indexOf(' ');
        var objective = server.getScoreboard().getObjective(of.substring(0, space));
        return objective == null ? null : server.getScoreboard().getPlayerScoreInfo(ScoreHolder.forNameOnly(of.substring(space + 1)), objective);
    }

    /**
     * A holder's score as it stands: what sets it back, whether its trigger is open to them, and what nothing sets back: its own
     * name and number format (null: none).
     */
    public record Score(Recorded back, boolean open, Object name, Object format) {
        /** Whether a command that left {@code after} (null: no score) took a name or number format nothing brings back. */
        public boolean loses(Score after) {
            return name != null && (after == null || !name.equals(after.name)) || format != null && (after == null || !format.equals(after.format));
        }
    }

    /**
     * One score as it stands, null when there is none (#576). A score of a read-only criterion (health) is the game's to
     * write: nothing sets it back.
     */
    public static Score score(MinecraftServer server, ScoreHolder holder, Objective objective) {
        var board = server.getScoreboard();
        var info = board.getPlayerScoreInfo(holder, objective);
        if (info == null) return null;
        String name = holder.getScoreboardName(), kind = "score " + objective.getName() + " " + name, on = name + " " + objective.getName();
        if (objective.getCriteria().isReadOnly()) return new Score(new Recorded(kind, String.valueOf(info.value()), List.of()), false, null, null);
        List<String> back = new ArrayList<>(List.of("scoreboard players set " + on + " " + info.value()));
        // Only a trigger a player may still use is unlocked; a score set anew is not.
        if (!info.isLocked()) back.add("scoreboard players enable " + on);
        return new Score(new Recorded(kind, String.valueOf(info.value()), List.copyOf(back)), !info.isLocked(),
                board.getOrCreatePlayerScore(holder, objective).display(), info.numberFormat());
    }

    /** No score: undone by taking the one that is there away. */
    public static Recorded noScore(ScoreHolder holder, Objective objective) {
        String name = holder.getScoreboardName();
        return new Recorded("score " + objective.getName() + " " + name, "absent", List.of("scoreboard players reset " + name + " " + objective.getName()));
    }

    /**
     * What an undo finds instead of what the change left: {@code NOTHING} to do, since what the change added is gone already
     * (the change itself took it away again, or somebody did); a score whose objective is gone, which is {@code MISSED};
     * else {@code KEPT}, as somebody changed it since.
     */
    public enum Found { RESTORED, NOTHING, MISSED, KEPT }

    /** Puts a setting back while it holds what the change left, and says what came of it. */
    public static Found revert(MinecraftServer server, Recorded g) {
        if (holds(server, g.kind(), g.after()) && restore(server, g)) return Found.RESTORED;
        if (!fingerprint(server, g.kind()).equals("absent")) return Found.KEPT;
        boolean score = g.kind().startsWith("score ");
        if (!score || g.restore().getFirst().startsWith("scoreboard players reset ")) return Found.NOTHING;
        return hasObjective(server, g.kind()) ? Found.KEPT : Found.MISSED;
    }

    /** Whether the objective of a score's kind is there now. */
    public static boolean hasObjective(MinecraftServer server, String kind) {
        return server.getScoreboard().getObjective(kind.split(" ", 3)[1]) != null;
    }

    /** Whether a trigger is open to the holder of a score now: vanilla fails to open it twice. */
    private static boolean open(MinecraftServer server, String of) {
        ReadOnlyScoreInfo score = info(server, of);
        return score != null && !score.isLocked();
    }

    /** What a line may add, by its registry: names now. */
    public static Map<String, Set<String>> added(MinecraftServer server) {
        return Map.of("objective", objectives(server), "team", teams(server), "bossbar", bossbars(server));
    }

    /** Scoreboard objectives now (a line that adds one is undone by removing it). */
    public static Set<String> objectives(MinecraftServer server) {
        return new TreeSet<>(server.getScoreboard().getObjectiveNames());
    }

    private static long[] time(String fingerprint) {
        int slash = fingerprint.indexOf('/');
        return new long[] {Long.parseLong(fingerprint.substring(0, slash)), Long.parseLong(fingerprint.substring(slash + 1))};
    }

    /** What vanilla's own query answers ({@code gamerule <rule>}: a boolean as 1 or 0); null if nothing. */
    private static Integer query(MinecraftServer server, String command) {
        JsonArray r = CommandRunner.runInternal(server, server.overworld(), Vec3.ZERO, List.of(command));
        if (r.size() == 0 || !(r.get(0) instanceof JsonObject o) || !o.get("ok").getAsBoolean() || !o.has("result")) return null;
        return o.get("result").getAsInt();
    }

    /** Whether vanilla's {@code gamerule <rule> <value>} takes a boolean (its argument node's type). */
    private static boolean isBoolean(MinecraftServer server, String rule) {
        CommandNode<CommandSourceStack> node = ua.zentix.almighty.platform.CommandTree.of(server).getRoot().getChild("gamerule");
        node = node == null ? null : node.getChild(rule);
        if (node == null) return false;
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            if (child instanceof ArgumentCommandNode<CommandSourceStack, ?> a && ua.zentix.almighty.platform.CommandTree.isBoolean(a)) return true;
        }
        return false;
    }

    /**
     * A coordinate exactly as given: vanilla centers a whole number on its block (0 becomes 0.5), but takes a number
     * with a decimal point as it is.
     */
    private static String exact(double v) {
        String p = plain(v);
        return p.contains(".") ? p : p + ".0";
    }

    /** A coordinate or size as a command takes it, without exponent notation. */
    private static String plain(double v) {
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }
}
