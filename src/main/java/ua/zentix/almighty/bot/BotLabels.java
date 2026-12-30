package ua.zentix.almighty.bot;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Forgery;

import java.util.Locale;

/**
 * The marker by which players tell a bot: in the tab list, in chat and over its head. A default that only the
 * {@code bots.disguise} row lifts, per bot, by spawning it unmarked. Server thread.
 */
public final class BotLabels {
    /**
     * The scoreboard team whose prefix is the marker: clients draw a player's floating nametag from its profile name and
     * team, never from the server's display name, so a team (vanilla's own way to decorate a nametag) is the only way there.
     */
    private static final String TEAM = "almighty_bots";

    private BotLabels() {}

    /**
     * The marker shown before a bot's name; a blank or unfit setting is the default: never lifted for all bots by a config
     * line nobody sees.
     */
    private static String marker() {
        String m = GmConfig.BOTS_MARKER.get();
        return m == null || m.isBlank() || !visible(m) ? "[bot]" : m;
    }

    /**
     * A marker players can read and never take for the server or a GM: at most 24 characters, a letter or digit, no
     * formatting, control or invisible characters, never spelling the server's marker or the mod's name.
     */
    public static boolean visible(String m) {
        if (m.length() > 24 || m.indexOf('§') >= 0 || m.codePoints().noneMatch(Character::isLetterOrDigit)) return false;
        if (m.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || Character.getType(c) == Character.PRIVATE_USE || Character.getType(c) == Character.UNASSIGNED)) return false;
        // Read as forged text is read (look-alike letters, accents, separators): the marker word, a GM speaking.
        if (Forgery.text(m, true) != null) return false;
        // Kept beside Forgery's spelling check, not in it: the mod's Russian name is refused only where the marker stands
        // (before a name, where the server's own label goes); Russian chat may name the mod.
        return !m.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}]", "").contains("алмайти");
    }

    private static Component prefix() {
        return Component.literal(marker() + " ").withStyle(ChatFormatting.GRAY);
    }

    /**
     * The marker over a marked bot's head: a bot in no team joins {@link #TEAM}, put back as it was if a command changed it.
     * In another team, which it keeps, its tab line and chat name still carry the marker.
     */
    static void overHead(MinecraftServer server, Bot bot) {
        if (!bot.marked) return;
        Scoreboard board = server.getScoreboard();
        PlayerTeam team = board.getPlayerTeam(TEAM);
        if (team == null) team = board.addPlayerTeam(TEAM);
        Component prefix = prefix();
        if (!team.getPlayerPrefix().equals(prefix)) team.setPlayerPrefix(prefix);
        if (team.getNameTagVisibility() != Team.Visibility.ALWAYS) team.setNameTagVisibility(Team.Visibility.ALWAYS);
        if (board.getPlayersTeam(bot.name) == null) board.addPlayerToTeam(bot.name, team);
    }

    static void remove(MinecraftServer server, String name) {
        Scoreboard board = server.getScoreboard();
        PlayerTeam team = board.getPlayerTeam(TEAM);
        if (team != null && board.getPlayersTeam(name) == team) board.removePlayerFromTeam(name, team);
    }

    /** Tab line: marker before the name; null leaves the line as it is. */
    public static Component tabName(Player player, Component current) {
        if (!marked(player)) return null;
        return mark(current != null ? current : player.getName());
    }

    /** Name in chat and server messages (join, death), with a marker, as the bot's team is now: that team's prefix already marks it. */
    static Component displayName(BotPlayer player, Component current) {
        return !marked(player) || labelled(player) ? current : mark(current);
    }

    private static boolean marked(Player player) {
        if (!(player instanceof ServerPlayer sp)) return false;
        GmServer gm = GmServer.of(Mc.server(sp));
        Bot bot = gm == null ? null : gm.bots().of(sp);
        return bot != null && bot.marked;
    }

    /** Beside the name, not around it: the name keeps its own colour (its team's) and takes nothing from the marker. */
    private static Component mark(Component name) {
        return Component.empty().append(prefix()).append(name);
    }

    private static boolean labelled(ServerPlayer player) {
        PlayerTeam team = Mc.server(player).getScoreboard().getPlayersTeam(player.getScoreboardName());
        return team != null && team.getName().equals(TEAM) && team.getPlayerPrefix().getString().contains(marker());
    }
}
