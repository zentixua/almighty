package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.mcp.Tools;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Forgery;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * {@code say {deliveries}}: output streams. One call puts a list of deliveries out in the same server tick, so
 * several audiences get one moment; the answer lists who received each. The address is the privacy:
 * <ul>
 * <li>{@code to/<player>}: that player alone; offline, the line is kept on {@code to/<player>} and shown at their next
 * join ({@code KeptLines#showKept});</li>
 * <li>{@code to/@a[...]}: a vanilla selector audience, read with vanilla's own {@link EntitySelectorParser} (never a
 * regex) and resolved as the server's console would;</li>
 * <li>{@code to/@near(x,y,z,r[,dimension])}: everyone within r blocks;</li>
 * <li>{@code to/@all}: everyone online (a form no player's name can take: a player named All is {@code to/All});</li>
 * <li>{@code mind/<name>}: another mind's inbox (an event on {@code mind/<name>}, origin {@code note}, the sender
 * its source; who takes it is the mind registry's business);</li>
 * <li>{@code out/<name>}: an outside connector's stream.</li>
 * </ul>
 * Every line a person is shown is appended to their {@code to/<p>} stream (what they were shown). Text is MiniMessage
 * through {@link Markup} (one renderer) or a JSON component; {@code as} speaks as a character (never a game master's
 * name or the server's marker, {@link Forgery}, nor a player's); {@code buttons} are calls
 * deferred to a click ({@link ChatActions#mintCall}). Parsed on the bridge thread ({@link #parse}), delivered on the server
 * thread ({@link #deliver}): every audience and text is checked before the first line goes out.
 */
public final class Deliveries {
    private static final Logger LOG = LogUtils.getLogger();
    /** Deliveries in one call. */
    static final int MAX_DELIVERIES = 32;
    /** Buttons on one line. */
    static final int MAX_BUTTONS = 8;
    /** A button's label, a character's name. */
    static final int MAX_LABEL = 48;
    /** A deferred call shown on a button's hover (its arguments clipped). */
    static final int HOVER_CHARS = 240;
    static final Set<String> STYLES = Set.of("chat", "title", "subtitle", "actionbar");
    private static final Pattern PLAYER = Pattern.compile("[A-Za-z0-9_.\\-]{1,32}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.\\-]{1,64}");
    private static final Pattern NUMBER = Pattern.compile("-?\\d{1,9}(\\.\\d{1,6})?");

    private Deliveries() {}

    /** Who a delivery is for. */
    public sealed interface Audience permits ToPlayer, ToSelector, ToNear, ToAll, ToMind, ToOut {}

    public record ToPlayer(String name) implements Audience {}

    public record ToSelector(String text, EntitySelector selector) implements Audience {}

    public record ToNear(double x, double y, double z, double r, String dimension) implements Audience {}

    public record ToAll() implements Audience {}

    public record ToMind(String name) implements Audience {}

    public record ToOut(String name) implements Audience {}

    /** A button: its label, the routed call ({@code tool, args, method, params}) and how long it works. */
    public record Button(String label, JsonObject call, long ttlMs) {}

    public record Delivery(String to, Audience audience, String text, JsonElement component, String style, String as, List<Button> buttons) {
        /** Whether people read it (not a mind's inbox or a connector). */
        boolean people() {
            return !(audience instanceof ToMind) && !(audience instanceof ToOut);
        }
    }

    /** {@code deliveries} as the caller sent them (bridge thread): every address, style and button checked. */
    public static List<Delivery> parse(Args a) throws RpcException {
        JsonArray list = a.array("deliveries");
        if (list.isEmpty()) throw RpcException.badRequest("deliveries: at least one");
        if (list.size() > MAX_DELIVERIES) throw RpcException.badRequest("deliveries: at most " + MAX_DELIVERIES);
        List<Delivery> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof JsonObject o)) throw RpcException.badRequest("deliveries[" + i + "]: an object {to, text, ...}");
            Args d = new Args(o, a.caller());
            String to = d.string("to");
            Audience audience = audience(to);
            String style = d.string("style", "chat").toLowerCase(Locale.ROOT);
            if (!STYLES.contains(style)) throw RpcException.badRequest("deliveries[" + i + "].style: chat, title, subtitle or actionbar");
            if (d.has("text") == d.has("component")) throw RpcException.badRequest("deliveries[" + i + "]: exactly one of text or component");
            String text = d.has("text") ? d.string("text") : null;
            JsonElement component = d.has("component") ? o.get("component") : null;
            String as = d.string("as", null);
            if (as != null && (as.isBlank() || as.length() > MAX_LABEL || !plainLine(as))) {
                throw RpcException.badRequest("deliveries[" + i + "].as: a name of 1 to " + MAX_LABEL + " characters on one line");
            }
            List<Button> buttons = new ArrayList<>();
            if (d.has("buttons")) {
                JsonArray bs = d.array("buttons");
                if (!(audience instanceof ToPlayer || audience instanceof ToSelector || audience instanceof ToNear || audience instanceof ToAll)
                        || !style.equals("chat")) {
                    throw RpcException.badRequest("deliveries[" + i + "].buttons: only on a chat line to people");
                }
                if (bs.size() > MAX_BUTTONS) throw RpcException.badRequest("deliveries[" + i + "].buttons: at most " + MAX_BUTTONS);
                for (JsonElement b : bs) buttons.add(button(i, b, a.caller()));
            }
            d.nothingElse("deliveries[" + i + "]: ", "it takes to, text, component, style, as, buttons");
            out.add(new Delivery(to, audience, text, component, style, as, List.copyOf(buttons)));
        }
        return out;
    }

    /** Text a label or name may be: no line breaks, control, format or section characters. */
    static boolean plainLine(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) return false;
        }
        return true;
    }

    private static Button button(int i, JsonElement e, Caller caller) throws RpcException {
        if (!(e instanceof JsonObject o)) throw RpcException.badRequest("deliveries[" + i + "].buttons: {label, call: {tool, args}, ttl_minutes}");
        Args b = new Args(o, caller);
        String label = b.string("label");
        if (label.isBlank() || label.length() > MAX_LABEL || !plainLine(label)) {
            throw RpcException.badRequest("deliveries[" + i + "].buttons.label: 1 to " + MAX_LABEL + " characters on one line");
        }
        Args call = new Args(b.object("call"), caller);
        if (!call.has("tool") || !(call.raw().get("tool") instanceof JsonPrimitive tool) || !tool.isString()) {
            throw RpcException.badRequest("deliveries[" + i + "].buttons.call: {tool, args}");
        }
        JsonObject args = call.has("args") ? call.object("args") : new JsonObject();
        call.nothingElse("deliveries[" + i + "].buttons.call: ", "it takes tool, args");
        // The tool call is routed now, as the MCP endpoint routes it: a wrong call is the sender's 400, not a dead button.
        Tools.Call routed;
        try {
            routed = Tools.route(tool.getAsString(), args.deepCopy());
        } catch (Tools.ToolError err) {
            throw RpcException.badRequest("deliveries[" + i + "].buttons.call: " + err.getMessage());
        }
        // The clicker's own request: the sender's for never rides along.
        routed.params().remove("for");
        long ttl = Math.round(b.number("ttl_minutes", ChatActions.TTL_MS / 60_000.0, 0.1, 10_080) * 60_000);
        b.nothingElse("deliveries[" + i + "].buttons: ", "each takes label, call, ttl_minutes");
        JsonObject c = new JsonObject();
        c.addProperty("label", label);
        c.addProperty("tool", tool.getAsString());
        c.add("args", args);
        c.addProperty("method", routed.method());
        c.add("params", routed.params());
        return new Button(label, c, ttl);
    }

    /**
     * The player a {@code to/<player>} address names, or null for any other address (a selector, {@code @near},
     * {@code @all}, a mind, an outside stream, or no address). Every audience starting with {@code @} is a form no
     * player's name can take, so a player named All is only ever {@code to/All}. No selector is parsed here (the
     * gate's reply check runs it on the bridge thread without the game's registries).
     */
    public static String personName(String to) {
        if (to == null || !to.startsWith("to/")) return null;
        String who = to.substring(3);
        return PLAYER.matcher(who).matches() ? who : null;
    }

    /**
     * Whether a {@code say}'s parameters only speak to {@code person} ({@code to/<person>}, case aside), with no buttons
     * (a button is a deferred call): the reply a fence lets through to the person who stopped the work.
     */
    public static boolean onlyTo(JsonObject params, String person) {
        if (person == null || !(params.get("deliveries") instanceof JsonArray list) || list.isEmpty()) return false;
        for (JsonElement e : list) {
            if (!(e instanceof JsonObject o) || o.has("buttons") || !(o.get("to") instanceof JsonPrimitive to)
                    || !to.isString() || !person.equalsIgnoreCase(personName(to.getAsString()))) return false;
        }
        return true;
    }

    /** Whether a {@code say} is nothing but words to people: no markup or component, no character, no button. */
    static boolean plainWords(JsonObject params) {
        if (!(params.get("deliveries") instanceof JsonArray list) || list.isEmpty()) return false;
        for (JsonElement e : list) {
            if (!(e instanceof JsonObject o) || !java.util.Set.of("to", "text", "style").containsAll(o.keySet())) return false;
            if (!(o.get("to") instanceof JsonPrimitive to) || !to.isString() || !to.getAsString().startsWith("to/")) return false;
            if (!(o.get("text") instanceof JsonPrimitive text) || !text.isString() || text.getAsString().indexOf('<') >= 0) return false;
        }
        return true;
    }

    /** An address: {@code to/<player>}, {@code to/@a[...]}, {@code to/@near(x,y,z,r)}, {@code to/@all}, {@code mind/<n>}, {@code out/<n>}. */
    static Audience audience(String to) throws RpcException {
        // Mind names are lowercase (Minds.companionName, a rule's deliver): mind/companion-Alex is Alex's companion.
        if (to.startsWith("mind/") && NAME.matcher(to.substring(5)).matches()) return new ToMind(to.substring(5).toLowerCase(Locale.ROOT));
        if (to.startsWith("out/") && NAME.matcher(to.substring(4)).matches()) return new ToOut(to.substring(4));
        if (!to.startsWith("to/")) throw RpcException.badRequest("to: to/<player>, to/@a[...], to/@near(x,y,z,r), to/@all, mind/<name> or out/<name>, not " + to);
        String who = to.substring(3);
        String person = personName(to);
        if (person != null) return new ToPlayer(person);
        if (who.equals("@all")) return new ToAll();
        if (who.startsWith("@near(") && who.endsWith(")")) {
            String[] parts = who.substring("@near(".length(), who.length() - 1).split(",", -1);
            if (parts.length != 4 && parts.length != 5) throw RpcException.badRequest("to/@near(x,y,z,r) or to/@near(x,y,z,r,dimension)");
            double[] n = new double[4];
            for (int k = 0; k < 4; k++) {
                String p = parts[k].strip();
                if (!NUMBER.matcher(p).matches()) throw RpcException.badRequest("to/@near: " + p + " is not a number");
                n[k] = Double.parseDouble(p);
            }
            if (n[3] <= 0) throw RpcException.badRequest("to/@near: the radius is above 0");
            String dim = parts.length == 5 ? Dims.id(parts[4].strip()) : "minecraft:overworld";
            return new ToNear(n[0], n[1], n[2], n[3], dim);
        }
        if (who.startsWith("@")) {
            StringReader reader = new StringReader(who);
            try {
                EntitySelector selector = new EntitySelectorParser(reader, true).parse();
                if (reader.canRead()) throw RpcException.badRequest("to: a selector, then nothing: " + who);
                return new ToSelector(who, selector);
            } catch (CommandSyntaxException e) {
                throw RpcException.badRequest("to: " + e.getMessage());
            }
        }
        throw RpcException.badRequest("to/<player>: a player's name, not " + who);
    }

    /** Who one person-delivery reaches: online players, or the offline player it is kept for. */
    private record Reach(List<ServerPlayer> players, String keptName, UUID keptId) {}

    /**
     * Deliver on the server thread, all in this tick: every audience is resolved and every text rendered and checked
     * before the first line goes out, so a refused delivery sends none. {@code source}: who the streams name (the
     * authenticated caller, or the rule that spoke).
     */
    public static JsonObject deliver(GmServer gm, Caller caller, JsonObject raw, List<Delivery> deliveries, Streams.Source source)
            throws RpcException {
        boolean owner = Chat.owner(gm, caller, raw);
        return deliver(gm, caller, raw, deliveries, source, owner, owner || Chat.clicksLifted(gm, caller, raw), false, gm.lines().actors(caller),
                () -> gm.charges().chargeCounters(caller.name(), caller.requester(), SPOKEN));
    }

    /** Speech to others, as a command's: what an owner may put an amount on ({@code policy/Taken}). */
    private static final Map<String, Long> SPOKEN = Map.of("chat.all", 1L);

    /** Counts a call that speaks to others, or refuses it: once nothing else can, before its first line goes out. */
    private interface Count {
        void once() throws RpcException;
    }

    /** Whether anybody hears {@code d} but one of those the call serves ({@code by}): an answer to whoever asked, in any style, is never counted. */
    private static boolean toOthers(Delivery d, List<Gate.Actor> by) {
        return d.people() && !(d.audience() instanceof ToPlayer p && by.stream().anyMatch(a -> a.person() != null && Nodes.isSelf(a.person(), a.name(), p.name())));
    }

    /**
     * A rule's deliveries ({@code rules/RuleActions}): in-process, with the owner's markup only when the rule's creator is
     * the owner (below the owner: the forgery check, no clicks that act as the clicker, no buttons, no speaking as a
     * player's name), whatever the in-process caller would get.
     */
    public static JsonObject deliverAsRule(GmServer gm, JsonObject raw, List<Delivery> deliveries, Streams.Source source, boolean owner,
                                           List<Gate.Actor> by, ua.zentix.almighty.rules.Declarative.Creator creator) throws RpcException {
        if (!owner) {
            for (Delivery d : deliveries) {
                if (!d.buttons().isEmpty()) throw new RpcException(403, "policy", "A rule below the owner sends no buttons (a click runs as whoever clicks)");
            }
        }
        return deliver(gm, Caller.INTERNAL, raw, deliveries, source, owner, owner, true, by,
                () -> gm.charges().chargeCounters(creator.agent(), creator.player(), SPOKEN));
    }

    private static JsonObject deliver(GmServer gm, Caller caller, JsonObject raw, List<Delivery> deliveries, Streams.Source source,
                                      boolean owner, boolean clicks, boolean rule, List<Gate.Actor> by, Count others) throws RpcException {
        MinecraftServer server = gm.server();
        List<Reach> reaches = new ArrayList<>();
        for (Delivery d : deliveries) {
            // A note goes to a live mind's inbox: a name nobody answers to is the sender's 404, before anything goes out.
            if (d.audience() instanceof ToMind m && !gm.minds().isLive(m.name())) {
                throw RpcException.notFound("No live mind " + m.name() + " (mind list shows them)");
            }
            reaches.add(d.people() ? reach(gm, d) : null);
            if (d.as() != null && !owner) {
                // A character's name is never a game master's, the server's marker, or a player's (no one speaks as Steve).
                String forged = Forgery.text(d.as() + ": .");
                if (forged != null) throw new RpcException(403, "policy", "as: " + forged);
                if (gm.people().taken(d.as())) {
                    throw new RpcException(403, "policy", "as: " + d.as() + " is a player's name; a character speaks under its own");
                }
            }
            for (Button b : d.buttons()) {
                String forged = owner ? null : Forgery.text(b.label());
                if (forged != null) throw new RpcException(403, "policy", "Button label: " + forged);
            }
        }
        List<Markup.Line> lines = new ArrayList<>();
        for (int i = 0; i < deliveries.size(); i++) {
            Delivery d = deliveries.get(i);
            Reach r = reaches.get(i);
            List<UUID> ids = r == null ? List.of() : r.players().stream().map(ServerPlayer::getUUID).toList();
            lines.add(d.people() ? Chat.text(server, caller, raw, d.text(), d.component(), ids, owner, clicks, rule) : null);
        }
        if (!owner && deliveries.stream().anyMatch(d -> toOthers(d, by))) others.once();
        JsonArray results = new JsonArray();
        String speaker = caller.agent() == null ? GmConfig.name() : GmConfig.displayName(caller.name());
        List<ServerPlayer> direct = new ArrayList<>();
        boolean everyone = false;
        // Everyone a mind's lines reached, kept or shown: their lines to it are answered (no reply at its ack).
        Set<UUID> reached = new HashSet<>();
        for (int i = 0; i < deliveries.size(); i++) {
            Delivery d = deliveries.get(i);
            JsonObject result = new JsonObject();
            result.addProperty("to", d.to());
            result.addProperty("style", d.style());
            if (!d.people()) {
                JsonObject e = new JsonObject();
                e.addProperty("type", d.audience() instanceof ToMind ? "note" : "line");
                if (d.audience() instanceof ToMind) e.addProperty("origin", "note");
                if (d.text() != null) e.addProperty("text", d.text());
                else e.add("component", d.component());
                if (d.as() != null) e.addProperty("as", d.as());
                // It carries its writer's authority: the turn a note wakes acts as no more than the call that wrote it, and
                // so does whoever a rule hands an outside line on to.
                long seq = d.audience() instanceof ToMind m ? gm.minds().note(m.name(), source, e, by, rule)
                        : gm.streams().append(d.to(), source, Words.by(e, by));
                result.addProperty("seq", seq);
                if (d.audience() instanceof ToMind) result.addProperty("delivery", "d" + seq);
                results.add(result);
                continue;
            }
            Reach r = reaches.get(i);
            Markup.Line line = lines.get(i);
            JsonArray received = new JsonArray();
            if (r.keptName() != null) {
                // Offline: kept on their to/ stream, shown at their next join (buttons need someone to click now: none).
                JsonObject e = shown(d, line.shown().getString(), r.keptName(), r.keptId());
                e.addProperty("kept", true);
                // Who speaks, by the name a player reads: shown at the join as it would have been now.
                e.addProperty("speaker", speaker);
                gm.streams().append("to/" + r.keptName(), source, Words.by(e, by));
                if (r.keptId() != null) reached.add(r.keptId());
                result.addProperty("kept", true);
            } else {
                boolean isDirect = d.audience() instanceof ToPlayer;
                if (isDirect) direct.addAll(r.players());
                if (d.audience() instanceof ToAll && d.style().equals("chat")) everyone = true;
                List<UUID> ids = r.players().stream().map(ServerPlayer::getUUID).toList();
                var buttons = buttons(server, caller, d, ids);
                for (ServerPlayer p : r.players()) {
                    // A muted player reads no line meant for many; a line to them by name still reaches them.
                    if (!isDirect && gm.mutes() != null && gm.mutes().muted(p.getUUID())) continue;
                    send(p, d, line, speaker, isDirect, buttons);
                    received.add(Mc.name(p.getGameProfile()));
                    reached.add(p.getUUID());
                    gm.streams().append("to/" + Mc.name(p.getGameProfile()), source,
                            Words.by(shown(d, line.shown().getString(), Mc.name(p.getGameProfile()), p.getUUID()), by));
                }
                if (d.audience() instanceof ToAll && d.style().equals("chat")) server.sendSystemMessage(Chat.speech(d.as() != null ? d.as() : speaker, line.shown()));
            }
            result.add("received", received);
            results.add(result);
            LOG.info("GM say ({}, {}): {}", d.to(), d.style(), line.shown().getString());
        }
        if (caller.mind() != null && !reached.isEmpty()) gm.minds().spoke(caller.mind(), reached);
        // A reply opens a conversation: the players' next lines reach the GM without its name.
        if (gm.inbox() != null) {
            if (everyone) gm.inbox().replied(null);
            else if (!direct.isEmpty()) gm.inbox().replied(direct);
        }
        JsonObject out = new JsonObject();
        out.add("deliveries", results);
        return out;
    }

    /** The event a person was shown (their {@code to/<p>} stream): the line's plain text and how it was shown. */
    private static JsonObject shown(Delivery d, String plain, String name, UUID id) {
        JsonObject e = new JsonObject();
        e.addProperty("type", "line");
        e.addProperty("player", name);
        if (id != null) e.addProperty("uuid", id.toString());
        e.addProperty("text", plain);
        e.addProperty("style", d.style());
        e.addProperty("address", d.to());
        if (d.as() != null) e.addProperty("as", d.as());
        if (!d.buttons().isEmpty()) {
            JsonArray labels = new JsonArray();
            for (Button b : d.buttons()) labels.add(b.label());
            e.add("buttons", labels);
        }
        return e;
    }

    private static Reach reach(GmServer gm, Delivery d) throws RpcException {
        MinecraftServer server = gm.server();
        List<ServerPlayer> players = new ArrayList<>();
        switch (d.audience()) {
            case ToPlayer p -> {
                ServerPlayer online = Logins.byName(server, p.name());
                if (online != null) return new Reach(List.of(online), null, null);
                var known = gm.people().knownPlayer(p.name(), null);
                if (known == null) throw RpcException.notFound("No player " + p.name() + " on this server");
                return new Reach(List.of(), Mc.name(known), Mc.id(known));
            }
            case ToSelector s -> {
                try {
                    players.addAll(s.selector().findPlayers(server.createCommandSourceStack()));
                    players.removeIf(p -> !Logins.here(p));
                } catch (CommandSyntaxException e) {
                    throw RpcException.badRequest("to: " + e.getMessage());
                }
            }
            case ToNear n -> {
                var level = Dims.level(server, n.dimension());
                for (ServerPlayer p : Logins.players(server)) {
                    if (p.level() == level && p.distanceToSqr(n.x(), n.y(), n.z()) <= n.r() * n.r()) players.add(p);
                }
            }
            case ToAll a -> players.addAll(Logins.players(server));
            default -> throw new IllegalStateException("not a person audience");
        }
        return new Reach(players, null, null);
    }

    /**
     * The line's buttons, " [label]" each, minted once for its recipients; each reader's copy in their language (the
     * hover says exactly what the click runs, as their own request). Null when it has none.
     */
    private static Function<String, Component> buttons(MinecraftServer server, Caller caller, Delivery d, List<UUID> recipients) {
        if (d.buttons().isEmpty() || recipients.isEmpty()) return null;
        List<String> ids = new ArrayList<>();
        for (Button b : d.buttons()) ids.add(ChatActions.mintCall(server, caller, b.call(), recipients, b.ttlMs()));
        Map<String, Component> byLang = new HashMap<>();
        return lang -> byLang.computeIfAbsent(lang, l -> {
            MutableComponent out = Component.empty();
            for (int i = 0; i < d.buttons().size(); i++) {
                Button b = d.buttons().get(i);
                String what = b.call().get("tool").getAsString() + " " + b.call().get("args");
                if (what.length() > HOVER_CHARS) what = what.substring(0, HOVER_CHARS) + "…";
                Component hover = GmMessages.get("almighty.markup.call.hover", l, what);
                String id = ids.get(i);
                out.append(Component.literal(" [").append(b.label()).append("]").withStyle(s -> s.withColor(ChatFormatting.GREEN)
                        .withClickEvent(Mc.runCommand(ChatActions.COMMAND + id)).withHoverEvent(Mc.showText(hover))));
            }
            return out;
        });
    }

    /** One player's copy of a delivery, in its style and their language. */
    private static void send(ServerPlayer p, Delivery d, Markup.Line line, String speaker, boolean direct,
                             Function<String, Component> buttons) {
        String lang = GmMessages.language(p);
        switch (d.style()) {
            case "chat" -> {
                Component shape = direct ? Chat.whisper(line.shown(), lang, speaker, d.as())
                        : d.as() != null ? Chat.speech(d.as(), line.shown(), Chat.CHARACTER_COLOR) : Chat.speech(speaker, line.shown());
                MutableComponent mine = line.forPlayer(shape, p).copy();
                if (buttons != null) mine.append(buttons.apply(lang));
                p.sendSystemMessage(mine);
            }
            case "title", "subtitle" -> {
                Component text = line.forPlayer(line.shown(), p);
                p.connection.send(new ClientboundSetTitlesAnimationPacket(10, 70, 20));
                if (d.style().equals("title")) {
                    p.connection.send(new ClientboundSetTitleTextPacket(text));
                } else {
                    // A subtitle is visible only alongside a title: an empty title makes it visible.
                    p.connection.send(new ClientboundSetSubtitleTextPacket(text));
                    p.connection.send(new ClientboundSetTitleTextPacket(Component.empty()));
                }
            }
            default -> p.sendSystemMessage(line.forPlayer(line.shown(), p), true);
        }
    }

    /**
     * Who a {@code say} reached, read from its answer: {@code direct} the players named ({@code to/<player>}),
     * {@code many} those reached by an audience; {@code bar}: every delivery was on the actionbar.
     */
    public record Reached(List<String> direct, List<String> many, boolean bar) {
        public static Reached of(JsonElement result) {
            List<String> direct = new ArrayList<>(), many = new ArrayList<>();
            boolean bar = true;
            if (result instanceof JsonObject o && o.get("deliveries") instanceof JsonArray list) {
                for (JsonElement e : list) {
                    JsonObject r = e.getAsJsonObject();
                    String to = r.get("to").getAsString();
                    if (!r.has("received")) continue;
                    bar &= "actionbar".equals(JsonFields.string(r, "style"));
                    String named = personName(to);
                    // A line kept for an offline player reaches them (at their next join): it answers them as well.
                    if (named != null && r.get("kept") instanceof JsonPrimitive k && k.getAsBoolean()) direct.add(named);
                    for (JsonElement n : r.getAsJsonArray("received")) (named != null ? direct : many).add(n.getAsString());
                }
            }
            return new Reached(direct, many, bar && !(direct.isEmpty() && many.isEmpty()));
        }
    }
}
