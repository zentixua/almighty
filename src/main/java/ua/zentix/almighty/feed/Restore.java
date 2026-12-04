package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Affected;
import ua.zentix.almighty.platform.Mc;

import java.util.List;
import java.util.Locale;

/**
 * "What was done to me" for the player it was done to (feedback F7, technical design §4.6): {@code /gm restore} (and
 * the menu's [Done to me]) lists the last 24 hours of changes that touched the player, newest first, each with who
 * it was for and [Restore]; {@code /almighty restore <change>} puts back that player's part of it. Only the player's
 * own typing or click counts; nobody is asked, and the requester is not told. The server never sends the victim
 * anything unprompted: this answers only the player's own command.
 */
public final class Restore {
    private Restore() {}

    /** When each player last asked for the list: one lookup per {@link #EVERY_MS}. Server thread. */
    private static final java.util.Map<java.util.UUID, Long> asked = new java.util.HashMap<>();
    static final long EVERY_MS = 3_000;

    /**
     * {@code /gm restore}: the list, in the player's language. Candidates are found on the server thread (bounded,
     * {@link Affected}); a change listed only for the player's builds is confirmed off it (its file read: did it
     * overwrite exactly what their own change left?), then the list is sent.
     */
    static int list(GmServer gm, ServerPlayer player) {
        String lang = GmMessages.language(player);
        long now = System.currentTimeMillis();
        Long last = asked.get(player.getUUID());
        if (last != null && now - last < EVERY_MS) {
            player.sendSystemMessage(GmMessages.get("almighty.restore.wait", lang).copy().withStyle(ChatFormatting.GRAY));
            return 0;
        }
        if (asked.size() > 4096) asked.clear();
        asked.put(player.getUUID(), now);
        List<Affected.Entry> candidates = Affected.of(gm, player, Affected.MAX);
        var server = gm.server();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            List<Affected.Entry> out = new java.util.ArrayList<>();
            for (Affected.Entry e : candidates) {
                boolean onlyBuild = e.why().equals(java.util.EnumSet.of(Affected.Why.BUILD));
                if (!onlyBuild || gm.undo().overwroteOwn(e.id(), e.part())) out.add(e);
            }
            return out;
        }).whenComplete((entries, error) -> server.execute(() -> {
            if (error != null || entries.isEmpty()) {
                player.sendSystemMessage(GmMessages.get("almighty.restore.none", lang).copy().withStyle(ChatFormatting.GRAY));
                return;
            }
            MutableComponent out = GmMessages.get("almighty.restore.header", lang).copy().withStyle(ChatFormatting.GRAY);
            long at = System.currentTimeMillis();
            for (Affected.Entry e : entries) out.append("\n").append(line(gm, e, at, lang));
            player.sendSystemMessage(out);
        }));
        return 1;
    }

    private static Component line(GmServer gm, Affected.Entry e, long now, String lang) {
        JsonObject m = e.meta();
        long minutes = Math.max(0, (now - m.get("time").getAsLong()) / 60_000);
        Component ago = minutes < 60 ? GmMessages.get("almighty.restore.minutes", lang, String.valueOf(minutes))
                : GmMessages.get("almighty.restore.hours", lang, String.valueOf(minutes / 60));
        String who = null;
        if (m.has("requester")) {
            try {
                java.util.UUID u = java.util.UUID.fromString(m.get("requester").getAsString());
                ServerPlayer online = gm.server().getPlayerList().getPlayer(u);
                who = online != null ? Mc.name(online.getGameProfile()) : Mc.cachedName(gm.server(), u);
            } catch (IllegalArgumentException ignored) {
                // Not a UUID: shown as the agent's own.
            }
        }
        Component by = who != null ? GmMessages.get("almighty.restore.for", lang, who) : GmMessages.get("almighty.restore.unasked", lang);
        MutableComponent what = Component.empty();
        boolean first = true;
        for (Affected.Why w : e.why()) {
            if (!first) what.append(", ");
            first = false;
            what.append(GmMessages.get("almighty.restore.why." + w.name().toLowerCase(Locale.ROOT), lang));
        }
        String command = "/almighty restore " + e.id();
        Component button = Component.literal(" [").append(GmMessages.get("almighty.restore.button", lang)).append("]")
                .withStyle(s -> s.withColor(ChatFormatting.GREEN).withClickEvent(Mc.runCommand(command))
                        .withHoverEvent(Mc.showText(GmMessages.get("almighty.restore.button_hint", lang))));
        return Component.literal("• ").append(ago).append(" · ").append(by).append(" · ").append(what).withStyle(ChatFormatting.GRAY)
                .append(button);
    }

    /**
     * {@code /almighty restore <change>}: put back the typing player's part of a change that touched them. Read and
     * grouped off the server thread (as an undo), started on it; the player is told when it starts and if it fails.
     */
    public static int run(CommandSourceStack source, long id) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        ServerPlayer player = Mc.typedBy(source);
        if (player == null) {
            source.sendFailure(Component.literal("Only the player it was done to can restore it (/almighty undo for the owner)."));
            return 0;
        }
        String lang = GmMessages.language(player);
        Affected.Entry entry = Affected.one(gm, player, id);
        if (entry == null) {
            source.sendFailure(GmMessages.get("almighty.restore.not_yours", lang));
            return 0;
        }
        if (gm.undo().reverting(id)) {
            source.sendSuccess(() -> GmMessages.get("almighty.undo.running", lang), false);
            return 0;
        }
        var server = source.getServer();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return gm.undo().revert(id, null, new JsonObject(), 0, entry.part());
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).thenCompose(f -> f).whenComplete((started, e) -> server.execute(() -> {
            Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
            if (cause != null) {
                source.sendFailure(GmMessages.get("almighty.restore.failed", lang));
                return;
            }
            source.sendSuccess(() -> GmMessages.get("almighty.restore.started", lang).copy().withStyle(ChatFormatting.GRAY), false);
        }));
        gm.audit().owner(Mc.name(player.getGameProfile()), "restore", "change " + id);
        return 1;
    }
}
