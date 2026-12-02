package ua.zentix.almighty.policy;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.platform.Mc;

import java.util.List;

/**
 * What players see of confirmations (plan 4.8) and every other line the server itself sends about the game master:
 * rendered by the server from the parsed call ({@link Facts}, beside the agent's optional, cleaned {@link Summary};
 * the exact call on hover, in the dialog and behind {@code /almighty show}), marked with the reserved {@value #PREFIX}
 * (agent text can never carry it, {@code ua.zentix.almighty.act.Chat}), with clickable buttons that type
 * {@code /almighty confirm <nonce>}. Typing the command works too (Bedrock players, the console).
 *
 * <p>One shape for all of them (Artem, 29.11): the marker in light purple, then plain text in normal weight, white for
 * a question and gray for a notice, outcome or receipt. Nothing is bold, and the marker's style never reaches the
 * text after it (each part is a sibling of an empty root). Meaning is in words, never in colour alone: the agent's
 * words are in quotes after "asks to", the server's facts after "Will run", the buttons say what they do. Server thread.
 */
public final class Prompts {
    public static final String PREFIX = ua.zentix.almighty.act.Chat.RESERVED;

    private Prompts() {}

    /** The reserved marker alone: light purple, normal weight. */
    static MutableComponent marker() {
        return Component.literal(PREFIX).withStyle(ChatFormatting.LIGHT_PURPLE);
    }

    /** The start of a server line: an empty root (so no style is inherited), the marker and a space. */
    static MutableComponent start() {
        return Component.empty().append(marker()).append(" ");
    }

    private static Component button(Component label, String command, ChatFormatting color, Component hover) {
        return Component.literal("[").append(label).append("]").withStyle(s -> s.withColor(color)
                .withClickEvent(Mc.runCommand(command))
                .withHoverEvent(Mc.showText(hover)));
    }

    private static MutableComponent t(String key, String lang, Object... args) {
        return ua.zentix.almighty.feed.GmMessages.get(key, lang, args).copy();
    }

    /** Whether the question goes to someone other than the requester (a teleport partner). */
    static boolean partner(Confirmations.Pending p) {
        return p.confirmer != null && !p.confirmer.equals(p.requester);
    }

    /** Minutes a question waits ({@link Confirmations#REQUESTER_TTL_MS}, {@link Confirmations#ADMIN_TTL_MS}). */
    static String minutes(Confirmations.Pending p) {
        long ms = p.kind == Confirmations.Kind.ADMIN ? Confirmations.ADMIN_TTL_MS : Confirmations.REQUESTER_TTL_MS;
        return String.valueOf(Math.max(1, ms / 60_000));
    }

    /**
     * The question to the player who must decide a requester confirmation, in their language (English or Russian).
     * On 26.x a request the player made themself also opens a dialog (lead's P14); a teleport partner, whom someone
     * else's request concerns, is asked in chat only, never interrupted by a window.
     */
    public static void ask(MinecraftServer server, Confirmations.Pending p) {
        ServerPlayer player = server.getPlayerList().getPlayer(p.confirmer);
        if (player == null) return;
        String lang = ua.zentix.almighty.feed.GmMessages.language(player);
        boolean bedrock = Identity.bedrock(player.getUUID());
        player.sendSystemMessage(question(p, lang, bedrock));
        // The chat line stays: Bedrock, and a dialog closed with Later or Escape leaves the request waiting. Not
        // asserted in GameTest: a mock connection keeps no packets.
        if (dialog(p, bedrock)) {
            Mc.confirmDialog(player, t("almighty.prompt.dialog_title", lang), dialogBody(p, lang),
                    "/almighty confirm " + p.nonce(), "/almighty deny " + p.nonce(),
                    t("almighty.prompt.allow", lang), t("almighty.prompt.deny", lang), t("almighty.prompt.later", lang));
        }
    }

    /** Whether a question also opens the 26.x dialog: only for the requester's own request, never on Bedrock. */
    public static boolean dialog(Confirmations.Pending p, boolean bedrock) {
        return !bedrock && !partner(p);
    }

    /** The dialog's text: what it asks, the exact call in full, whether it can be undone where that is known, and how long Later keeps it. */
    public static Component dialogBody(Confirmations.Pending p, String lang) {
        MutableComponent body = Component.empty().withStyle(ChatFormatting.WHITE).append(t("almighty.prompt.dialog_body", lang));
        body.append("\n").append(what(p.summary, p.facts, p.text, lang)).append("\n\n")
                .append(t("almighty.prompt.exact", lang, p.text).withStyle(ChatFormatting.GRAY));
        String undo = switch (p.undo) {
            case REVERTIBLE -> "almighty.prompt.dialog_undoable";
            case PERMANENT -> "almighty.prompt.dialog_irreversible";
            case UNSTATED -> null;
        };
        if (undo != null) body.append("\n\n").append(t(undo, lang).withStyle(ChatFormatting.GRAY));
        body.append("\n\n").append(t("almighty.prompt.dialog_later", lang, minutes(p)).withStyle(ChatFormatting.GRAY));
        return body;
    }

    /** The question's end after the facts: whether it can be undone, only where that is true ({@link Confirmations#undo}). */
    static String ending(Confirmations.Undo undo) {
        return switch (undo) {
            case REVERTIBLE -> "almighty.prompt.undoable";
            case PERMANENT -> "almighty.prompt.irreversible";
            case UNSTATED -> "almighty.prompt.end";
        };
    }

    /** The agent's words in the language's quotes (a summary holds no quote characters, so it cannot close them). */
    private static MutableComponent quoted(String summary, String lang) {
        return t("almighty.prompt.quote", lang, summary);
    }

    /**
     * What a call will do, as a player reads it before it runs: the agent's summary in quotes (its own words, said on
     * hover), then ". Will run:" and the server's own facts (always; alone when there is no summary), the exact call
     * on hover of the facts.
     */
    public static MutableComponent what(String summary, List<Facts.Fact> facts, String exact, String lang) {
        MutableComponent c = Component.empty();
        if (summary != null) {
            Component hover = t("almighty.prompt.words_hover", lang);
            c.append(quoted(summary, lang).withStyle(s -> s.withItalic(true).withHoverEvent(Mc.showText(hover))));
            c.append(t("almighty.prompt.what_runs", lang));
        }
        Component hover = t("almighty.prompt.exact", lang, exact);
        c.append(Facts.component(facts, lang).withStyle(s -> s.withHoverEvent(Mc.showText(hover))));
        return c;
    }

    /**
     * What a call did (a receipt, an outcome): the player's own words read back, the summary alone with the facts and
     * the exact call on hover; without a summary the facts stand in the line, the exact call on hover.
     */
    public static MutableComponent done(String summary, List<Facts.Fact> facts, String exact, String lang) {
        if (summary != null) {
            Component detail = Facts.component(facts, lang).append("\n").append(t("almighty.prompt.exact", lang, exact));
            return quoted(summary, lang).withStyle(s -> s.withHoverEvent(Mc.showText(detail)));
        }
        Component hover = t("almighty.prompt.exact", lang, exact);
        return Facts.component(facts, lang).withStyle(s -> s.withHoverEvent(Mc.showText(hover)));
    }

    public static Component question(Confirmations.Pending p, String lang) {
        return question(p, lang, false);
    }

    /**
     * The chat question: "[Almighty] Almighty asks to “summary”. Will run: facts. It cannot be undone. [Allow] [Deny]
     * [Details] (answer within 2 min)". A teleport partner reads who asks and the facts alone ("Alex asks you to
     * allow: teleport Alex to Bob."): the agent's summary speaks for the requester, not to the partner.
     * {@code bedrock}: the client shows no hover, so the exact call is written out.
     */
    public static Component question(Confirmations.Pending p, String lang, boolean bedrock) {
        MutableComponent c = start();
        MutableComponent text = Component.empty().withStyle(ChatFormatting.WHITE);
        if (partner(p)) {
            text.append(t("almighty.prompt.partner", lang, p.requesterName)).append(done(null, p.facts, p.text, lang));
        } else {
            text.append(t("almighty.prompt.wants", lang)).append(what(p.summary, p.facts, p.text, lang));
        }
        text.append(t(ending(p.undo), lang));
        c.append(text);
        buttons(c, p, lang);
        c.append(t("almighty.prompt.expires", lang, minutes(p)).withStyle(ChatFormatting.GRAY));
        if (bedrock) typed(c, p, lang);
        return c;
    }

    /** [Allow] [Deny] [Details]: the words say what each does, the colour only repeats it. */
    private static void buttons(MutableComponent c, Confirmations.Pending p, String lang) {
        String confirm = "/almighty confirm " + p.nonce(), deny = "/almighty deny " + p.nonce(), show = "/almighty show " + p.nonce();
        c.append(button(t("almighty.prompt.allow", lang), confirm, ChatFormatting.GREEN, Component.literal(confirm))).append(" ")
                .append(button(t("almighty.prompt.deny", lang), deny, ChatFormatting.RED, Component.literal(deny))).append(" ")
                .append(button(t("almighty.prompt.details", lang), show, ChatFormatting.AQUA, t("almighty.prompt.exact", lang, p.text)));
    }

    /** For clients without clicks (Bedrock through Geyser, the console): the typed commands and the exact call written out. */
    private static void typed(MutableComponent c, Confirmations.Pending p, String lang) {
        String confirm = "/almighty confirm " + p.nonce(), deny = "/almighty deny " + p.nonce(), show = "/almighty show " + p.nonce();
        c.append(t("almighty.prompt.typed", lang, confirm, deny, show).withStyle(ChatFormatting.DARK_GRAY))
                .append(" ").append(t("almighty.prompt.exact", lang, p.text).withStyle(ChatFormatting.GRAY));
    }

    /** {@code /almighty show <nonce>}: the exact call written out, for clients without hover (Bedrock) and the console. */
    public static Component show(Confirmations.Pending p, String lang) {
        return start().append(Component.empty().withStyle(ChatFormatting.WHITE).append(what(p.summary, p.facts, p.text, lang))
                .append("\n").append(t("almighty.prompt.exact", lang, p.text).withStyle(ChatFormatting.GRAY)));
    }

    /**
     * An admin request put straight to an admin online: "[Almighty] Alex asks Almighty for something only an admin
     * can allow: “summary”. Will run: … [Allow] [Deny] [Details] (answer within 30 min)"; {@code noClicks}: the
     * typed commands and the exact call written out after it.
     */
    public static Component adminQuestion(Confirmations.Pending p, String lang, boolean noClicks) {
        return adminQuestion(p, lang, noClicks, false);
    }

    /**
     * As {@link #adminQuestion(Confirmations.Pending, String, boolean)}; {@code grants}: an owner's ask (F10) also offers
     * to give the right to the requester's role ("[Members, tonight] [Members, always]"), typed out without clicks.
     */
    public static Component adminQuestion(Confirmations.Pending p, String lang, boolean noClicks, boolean grants) {
        MutableComponent c = start().append(adminText(p, lang)).append(" ");
        buttons(c, p, lang);
        if (grants && p.grantRole != null) {
            String role = ua.zentix.almighty.feed.GmMessages.raw("almighty.grant.role." + p.grantRole.id(), lang);
            String tonight = "/almighty grant " + p.nonce() + " tonight", always = "/almighty grant " + p.nonce() + " always";
            c.append(" ").append(button(t("almighty.prompt.grant_tonight", lang, role), tonight, ChatFormatting.GOLD,
                            t("almighty.prompt.grant_hover", lang, role, p.what != null ? p.what : p.node.description())))
                    .append(" ").append(button(t("almighty.prompt.grant_always", lang, role), always, ChatFormatting.GOLD,
                            t("almighty.prompt.grant_hover", lang, role, p.what != null ? p.what : p.node.description())));
            if (noClicks) c.append(" ").append(Component.literal(tonight + " | " + always).withStyle(ChatFormatting.DARK_GRAY));
        }
        c.append(t("almighty.prompt.expires", lang, minutes(p)).withStyle(ChatFormatting.GRAY));
        if (noClicks) typed(c, p, lang);
        return c;
    }

    private static MutableComponent adminText(Confirmations.Pending p, String lang) {
        return Component.empty().withStyle(ChatFormatting.WHITE)
                .append(p.requester != null ? t("almighty.inbox.player", lang, p.requesterName) : t("almighty.inbox.agent", lang, p.caller.name()))
                .append(what(p.summary, p.facts, p.text, lang)).append(".");
    }

    /** One admin request in {@code /almighty inbox}, in the admin's language ({@code noClicks}: as {@link #adminQuestion}). */
    public static Component inboxLine(Confirmations.Pending p, String lang, boolean noClicks) {
        MutableComponent c = start().append(adminText(p, lang))
                .append(Component.literal(p.count > 1 ? " (×" + p.count + ") " : " ").withStyle(ChatFormatting.GRAY));
        // The facts stay in the line; the exact call is on hover, behind [Details], or written out without clicks.
        buttons(c, p, lang);
        if (noClicks) typed(c, p, lang);
        return c;
    }

    /** The quiet digest: one line, never one per request, with a [Show] button that lists them. */
    public static Component digest(List<Confirmations.Pending> waiting, String lang) {
        return start().append(t("almighty.inbox.digest", lang, String.valueOf(waiting.size())).withStyle(ChatFormatting.GRAY))
                .append(button(t("almighty.inbox.show", lang), "/almighty inbox", ChatFormatting.AQUA, Component.literal("/almighty inbox")));
    }

    /**
     * F17: the owner's one line offering the switch to rights by profile, with numbers from the audit:
     * "In the last day ENOT was refused 5 times and asked 4 times. With the survival-friends template, 6 of those
     * would have just worked. [Switch] [Show me]".
     */
    public static Component migrationOffer(Migration.Offer o, String profile, String lang, String switchCode) {
        return line(t("almighty.migrate.offer", lang, Migration.who(o, lang), profile, String.valueOf(o.wouldRun())))
                .copy().append(" ").append(button(t("almighty.migrate.switch", lang), "/almighty migrate switch " + switchCode, ChatFormatting.GREEN,
                        t("almighty.migrate.switch_hover", lang, profile)))
                .append(" ").append(button(t("almighty.migrate.show", lang), "/almighty migrate show", ChatFormatting.GRAY,
                        t("almighty.migrate.show_hover", lang)));
    }

    /** A plain server line in English (owners' and the console's lines). */
    public static Component line(String text) {
        return line(Component.literal(text));
    }

    /** A server line around text already built (gray unless the text sets its own colour). */
    public static Component line(Component text) {
        return start().append(Component.empty().withStyle(ChatFormatting.GRAY).append(text));
    }

    /** A translated server line to a player ({@code key} from the lang files, {@code arg} shown as is). */
    public static Component line(String key, String lang, Object... args) {
        return line(t(key, lang, args));
    }

    /** An outcome of a confirmation ("Not allowed: …"), naming the call as a receipt does. */
    public static Component outcome(String key, Confirmations.Pending p, String lang) {
        return line(t(key, lang, done(p.summary, p.facts, p.text, lang)));
    }

    /** An outcome with names before the call ("Bob said no: …", "Ann allowed Alex's request: …"). */
    public static Component outcome(String key, Object[] names, Confirmations.Pending p, String lang) {
        Object[] args = java.util.Arrays.copyOf(names, names.length + 1);
        args[names.length] = done(p.summary, p.facts, p.text, lang);
        return line(t(key, lang, args));
    }

    /** The receipt's [Undo] alone, for the agent's own closing line (say {done}): the same command and hover. */
    public static Component undoButton(long change, String lang) {
        return Component.literal(" ").append(button(t("almighty.receipt.undo", lang), "/almighty undo " + change, ChatFormatting.AQUA,
                t("almighty.receipt.undo_hover", lang)));
    }

    /**
     * A receipt with an undo that runs on click (lead's F10): "Done for you: “summary” [Undo]" (or the facts when
     * there is no summary), in the player's language; facts and the exact call on hover.
     */
    public static Component receipt(String summary, List<Facts.Fact> facts, String exact, Long job, String lang) {
        return receipt(summary, facts, exact, job, false, lang);
    }

    /** The same; {@code partial}: a change of it is not fully undoable (E0.11), said after the button. */
    public static Component receipt(String summary, List<Facts.Fact> facts, String exact, Long job, boolean partial, String lang) {
        MutableComponent c = start().append(t("almighty.receipt.done", lang, done(summary, facts, exact, lang)).withStyle(ChatFormatting.GRAY));
        if (job != null) c.append(button(t("almighty.receipt.undo", lang), "/almighty undo " + job, ChatFormatting.AQUA,
                t("almighty.receipt.undo_hover", lang)));
        if (partial) c.append(Component.literal(" ").append(t("almighty.receipt.partial", lang).withStyle(ChatFormatting.YELLOW)));
        return c;
    }
}
