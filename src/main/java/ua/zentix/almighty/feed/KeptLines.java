package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.Chat;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.People;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.List;
import java.util.UUID;

/** What reached a player while they were away: kept on their {@code to/<p>} stream, shown at their next join. */
public final class KeptLines {
    private final Streams streams;
    private final People people;
    private final Kept waiting;

    public KeptLines(Streams streams, People people) {
        this.streams = streams;
        this.waiting = new Kept(streams);
        this.people = people;
    }

    /** The key of the line counting kept lines left out at a join ({@code args}: how many). */
    public static final String KEPT_CUT = "almighty.request.kept_cut";

    /**
     * A server notice for a player who is offline now (a drop's {@code key}, a receipt's {@code key} and
     * {@code args}): kept on their {@code to/<p>} stream, shown at their next join ({@link #showKept}).
     */
    public void keep(UUID player, JsonObject notice) {
        GameProfile known = people.knownPlayer(null, player);
        String name = known != null ? Mc.name(known) : null;
        JsonObject e = GmServer.typed("notice", notice);
        if (name != null) e.addProperty("player", name);
        e.addProperty("uuid", player.toString());
        e.addProperty("kept", true);
        // What fills a notice in (a receipt's summary) is not the server's own.
        if (e.has("args")) Words.by(e, List.of(Gate.Actor.FLOOR));
        streams.append("to/" + (name != null ? name : player.toString()), Streams.Source.SERVER, e);
    }

    /**
     * A player joined: what reached them while offline, kept on their {@code to/<p>} stream since the
     * last join that showed kept lines, is shown now: the newest {@code streams.kept_lines}, the first of them counting
     * what was left out (nothing goes silently). The agents' lines in their own shape, never under the server's
     * marker; the server's notices as the server's. What was shown is recorded on the same stream.
     * Server thread.
     */
    public void showKept(ServerPlayer p) {
        String name = Mc.name(p.getGameProfile());
        List<JsonObject> kept = waiting.take(p.getUUID());
        if (kept.isEmpty()) return;
        String lang = GmMessages.language(p);
        int max = GmConfig.KEPT_LINES.get();
        if (kept.size() > max) {
            int cut = kept.size() - (max - 1);
            kept = kept.subList(cut, kept.size());
            p.sendSystemMessage(Prompts.line(KEPT_CUT, lang, String.valueOf(cut)));
        }
        JsonArray seqs = new JsonArray();
        for (JsonObject line : kept) {
            seqs.add(line.get("seq"));
            if (!line.has("key")) {
                String as = JsonFields.string(line, "as");
                p.sendSystemMessage(Chat.whisper(Component.literal(
                        PlainText.fit(JsonFields.string(line, "text", ""))), lang,
                        JsonFields.string(line, "speaker", GmConfig.name()), as));
                continue;
            }
            String key = line.get("key").getAsString();
            Object[] args = new Object[line.has("args") ? line.getAsJsonArray("args").size() : 0];
            for (int i = 0; i < args.length; i++) args[i] = line.getAsJsonArray("args").get(i).getAsString();
            p.sendSystemMessage(Prompts.line(key, lang, args));
        }
        JsonObject shown = new JsonObject();
        shown.addProperty("type", "shown_at_join");
        shown.addProperty("player", name);
        shown.addProperty("uuid", p.getUUID().toString());
        shown.add("seqs", seqs);
        streams.append("to/" + name, Streams.Source.SERVER, shown);
    }
}
