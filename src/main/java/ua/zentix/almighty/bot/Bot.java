package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChatAckPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.flow.Flow;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.platform.Reflect;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.stream.Words;
import ua.zentix.almighty.world.Observe;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A bot is a player whose client lives in server memory: a networkless connection ({@link BotSink} instead of a
 * socket), login through {@code PlayerList.placeNewPlayer} like a real player. To everyone else, an ordinary
 * player (tab, chat, entity, inventory, death and respawn, saving under its own UUID). The GM controls it as a
 * client: keys and mouse ({@link Controls}), step programs ({@link Program}), any client packet ({@link #send}).
 * The bot reads what the server sends to the client: acknowledges teleports, puts chat and titles in its inbox,
 * and sounds in hearing.
 * <p>
 * {@code ServerConnectionListener} ticks vanilla connections; ours is absent from its list, so the bot handles
 * player ticking ({@code doTick}) and disconnection itself at server tick end. The packet listener does not tick:
 * keepalive, idle and "flying" checks concern networking, and resetting to the movement packet position would
 * undo bot physics. The connection is the key, not the entity: respawn puts a new {@code ServerPlayer} into it.
 */
public final class Bot {
    private static final Logger LOG = LogUtils.getLogger();
    static final int INBOX = 200;
    static final int SOUNDS = 64;
    /** Lines of an item's lore in a menu's description. */
    private static final int MAX_LORE = 12;
    /** The client acknowledges signed chat messages above this count (otherwise the server disconnects at 4096). */
    static final int CHAT_ACK_AFTER = 64;

    final GameProfile profile;
    final String name;
    final UUID uuid;
    final boolean marked;
    final Bots bots;
    private final BotConnection connection = new BotConnection();
    private final EmbeddedChannel channel;
    private final BotSink sink = new BotSink();
    final Controls controls = new Controls(this);
    final Vehicles vehicles = new Vehicles(this);
    /** A drag begun with the middle button, which in creative puts a full new stack in every slot it adds. */
    boolean cloneDrag;
    boolean autoRespawn;
    /** Creatures its program looked at in this tick ({@link Eye#nearest}). */
    int looked;
    /** The tick of its last click for a {@link Cell}. */
    long cellAt = -1;

    private final ArrayDeque<Program> programs = new ArrayDeque<>();
    private Program current, last;
    private long programIds;
    private final ArrayDeque<JsonObject> inbox = new ArrayDeque<>();
    private volatile String controller = "internal";
    /** The agent whose call spawned this bot ({@code internal}: a script, a rule, a test); others need bots.admin to drive it. */
    public volatile String spawner = "internal";
    /** Whom it was spawned for, or null (the agent unasked): with {@link #spawner} it says whose bot it is, as a job's requester does (#577). */
    public volatile UUID spawnedFor;
    /** The scope its spawn joined ({@code scope/Scopes}): a stop of it removes the bot. */
    public volatile String scope;
    /** The scope of the last program that began, once one has (server thread). */
    private String driver;
    private boolean driven;
    /** Its program is held by a paused scope: keys released once, steps wait (server thread). */
    private boolean holding;
    /** The agent charged for this bot's online minutes (spawned below owner), or null; server thread. */
    String meter;
    long meteredTicks;
    /** The server's tick at which its login began. */
    long loginTick;
    private long inboxSeq;
    private final ArrayDeque<Heard> heard = new ArrayDeque<>();
    private Refusal refusal;
    private int chatAcks, deadTicks;
    /** Its ticks run so far: bots take turns within the tick budget, so this can lag the server's ticks (#654). */
    private long ticks;
    /** A teleport not yet acknowledged by the bot: waits for the destination chunk ({@link #acceptTeleport}). */
    private int teleportId;
    private boolean teleportPending;
    //? if >=26.1 {
    /*// 26.x: the server ignores a player's input, attacks and use, and keeps them invulnerable, until the client
    // reports its level loaded (ServerboundPlayerLoadedPacket, after login and each respawn; ClientPacketListener).
    private boolean levelLoading;
    *///?}
    private Instant lastChat = Instant.EPOCH;
    private String leftReason;
    /** Whether that is the server's own text, not what somebody wrote. */
    private boolean ownReason;
    /** A stop requested outside the bot tick (its controlling rule turned off): apply at the next tick start. */
    private String stopReason;

    /**
     * Bots controlled by the running rule script ({@link #act}, {@link #send}): when the rule turns off, they stop
     * ({@link #stop}) instead of holding their last input. {@code Rules} sets and clears this around execution.
     */
    private static final ThreadLocal<Set<Bot>> DRIVEN = new ThreadLocal<>();

    /** A sound delivered to the bot in a packet. */
    record Heard(long tick, String sound, String source, Vec3 pos, String entity, float volume) {}

    Bot(Bots bots, GameProfile profile, boolean marked, boolean autoRespawn) {
        this.bots = bots;
        this.profile = profile;
        this.name = Mc.name(profile);
        this.uuid = Mc.id(profile);
        this.marked = marked;
        this.autoRespawn = autoRespawn;
        // Register the channel immediately: Connection receives channelActive with the "embedded" address.
        this.channel = new EmbeddedChannel(sink, connection);
        // Like the loader's GameTest: both ends speak the loader with all mod channels; otherwise the bot cannot receive mod packets.
        Platform.get().configureMockConnection(connection);
    }

    BotConnection connection() {
        return connection;
    }

    public String name() {
        return name;
    }

    /** The bot's current entity; a new one after respawn. */
    public ServerPlayer player() {
        return ((ServerGamePacketListenerImpl) connection.getPacketListener()).player;
    }

    public boolean online() {
        return channel.isOpen();
    }

    /**
     * Packet from the bot's "client" to the server, through the same path as a network packet
     * ({@code Connection.channelRead0} to handler), on this thread. Client-to-server packets only;
     * a handler error disconnects the bot like a client.
     */
    public void send(Packet<?> packet) {
        if (packet.type().flow() != PacketFlow.SERVERBOUND) throw new IllegalArgumentException("a bot only takes client-to-server packets (Serverbound…), not " + packet.type());
        if (!channel.isOpen()) return;
        driven();
        channel.writeInbound(packet);
    }

    /** A step program from a script value (list of maps, like {@code actions} in {@code bot.act}); returns the program id. */
    public long act(Object steps) throws RpcException {
        return act(steps, false);
    }

    /** The same; {@code replace} removes running and queued programs (like {@code replace} in {@code bot.act}). */
    public long act(Object steps, boolean replace) throws RpcException {
        JsonElement given;
        try {
            // A rule's or gm.sync's program is converted on the server thread: within a size, refused past it.
            given = Json.exact(steps, Json.ON_MAIN_SIZE);
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest("act: steps " + e.getMessage());
        }
        if (!(given instanceof JsonArray array)) throw RpcException.badRequest("act: expected a list of steps");
        Flow<Program.Leaf> parsed = Program.parse(array);
        driven();
        return start(parsed, replace).id;
    }

    private void driven() {
        Set<Bot> set = DRIVEN.get();
        if (set != null) set.add(this);
    }

    /** Who controls bots on this thread (a rule during execution); returns the previous value for restoration. */
    public static Set<Bot> driving(Set<Bot> set) {
        Set<Bot> previous = DRIVEN.get();
        if (set == null) DRIVEN.remove();
        else DRIVEN.set(set);
        return previous;
    }

    /** The keys it holds down now, by name. */
    public Set<String> controls() {
        return controls.held().stream().map(Controls.Key::id).collect(java.util.stream.Collectors.toSet());
    }

    /** The agent whose call gave this bot its last program ({@code internal} for scripts and rules). */
    public String controller() {
        return controller;
    }

    /**
     * Stop: remove programs and release keys at the next bot tick start (requested from a rule mid-tick,
     * possibly in this same bot's step); emit {@code bot_stopped} to the feed.
     */
    public void stop(String reason) {
        if (stopReason == null) stopReason = reason;
    }

    /**
     * Submit a program (parsed steps). Not named {@code act}: Groovy ignores access restrictions and would select
     * this method from a script's {@code act(list, true)}, passing a list of maps instead of steps.
     */
    Program start(Flow<Program.Leaf> steps, boolean replace) {
        Caller caller = Dispatch.current();
        String by = caller.name();
        // Paused (including a rule started inside a paused agent's call): no new program for the bot.
        if (bots.paused(by)) throw new IllegalStateException("paused by the owner (/almighty resume)");
        controller = by;
        // Replace takes back only what this same request's player (or the agent unasked) started; another player's program
        // goes on and the new one waits its turn.
        if (replace) cancel(p -> Objects.equals(caller.requester(), p.requester), "replaced by a new program");
        Program program = new Program(++programIds, this, steps, caller.requester(), by, bots.scopeHere());
        programs.add(program);
        return program;
    }

    /** A scope's stop: cancel the running and queued programs whose scope {@code in} accepts; their ids. Server thread. */
    List<String> cancelIn(Predicate<String> in, String why) {
        return cancel(p -> in.test(p.scope), why);
    }

    /** Cancels those of the running and queued programs, keys up if the running one was; their ids as {@code <bot>#<id>}. */
    private List<String> cancel(Predicate<Program> which, String why) {
        List<String> ids = new ArrayList<>();
        if (current != null && which.test(current)) {
            end(current, why, ids);
            current = null;
            if (online()) controls.releaseAll(player());
        }
        for (Program p : List.copyOf(programs)) if (which.test(p) && programs.remove(p)) end(p, why, ids);
        return ids;
    }

    private void end(Program program, String why, List<String> ids) {
        ids.add(name + "#" + program.id);
        program.cancel(why);
        finished(program);
    }

    /** Its running and queued programs by {@code <bot>#<id>}, with the scope each joined. */
    void programs(Map<String, String> out) {
        if (current != null && current.scope != null) out.put(name + "#" + current.id, current.scope);
        for (Program p : programs) if (p.scope != null) out.put(name + "#" + p.id, p.scope);
    }

    /** The player whose request the running (or next) program serves, or null: its acts are decided as theirs. */
    UUID requester() {
        Program p = current != null ? current : programs.peek();
        return p == null ? null : p.requester;
    }

    /**
     * The mind the bot acts for, or null: what it may not do, its bot may not. Whose program runs (or is next), else ran last,
     * since a key it left held goes on after it; whose bot this is before any.
     */
    String mind() {
        Program p = current != null ? current : programs.peek();
        return ua.zentix.almighty.scope.ScopePaths.mind(p != null ? p.scope : driven ? driver : scope);
    }

    /** Whether its program runs with the owner's rights: the console's and in-process ones do. */
    boolean ofOwner() {
        return bots.owner(agent(), requester(), mind());
    }

    /** The agent whose call gave the running (or next) program. */
    String agent() {
        Program p = current != null ? current : programs.peek();
        return p == null ? controller : p.agent;
    }

    /** Bot tick at server tick end; false means the bot left (kicked, error, shutdown). */
    boolean tick() {
        long began = System.nanoTime();
        try {
            return ticked();
        } finally {
            lastTickNanos = System.nanoTime() - began;
        }
    }

    private long lastTickNanos;

    /** How long its last tick took (GameTest). */
    public long lastTickNanos() {
        return lastTickNanos;
    }

    private Runnable nextPress;

    /** GameTest: run at the next key pressed again after a pause, as a rule on its click would be. */
    public void onNextPress(Runnable r) {
        nextPress = r;
    }

    private boolean ticked() {
        if (!channel.isOpen()) return false;
        ticks++;
        try {
            drain();
            acceptTeleport();
            ServerPlayer p = player();
            //? if >=26.1
            /*reportLoaded();*/
            if (p.isDeadOrDying()) {
                if (++deadTicks >= 20 && autoRespawn) {
                    deadTicks = 0;
                    send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                }
            } else {
                deadTicks = 0;
            }
            Spam.decay((ServerGamePacketListenerImpl) connection.getPacketListener());
            if (stopReason != null) {
                String why = stopReason;
                stopReason = null;
                cancel(any -> true, why);
                controls.releaseAll(player());
                JsonObject d = new JsonObject();
                d.addProperty("bot", name);
                d.addProperty("reason", why);
                bots.feed("bot_stopped", d);
            }
            controls.begin(player());
            runPrograms();
            if (channel.isOpen()) controls.end(player());
            drain();
        } catch (RuntimeException e) {
            // Like a server handling a client packet failure: disconnect the player and keep the server alive.
            LOG.warn("Bot {}: error in tick, disconnecting", name, e);
            disconnect(Component.literal("Internal server error"));
        }
        return channel.isOpen();
    }

    /** Its ticks run so far (GameTest: bots take turns within the tick budget). */
    public long ticks() {
        return ticks;
    }

    /**
     * The packet listener's spam counters (chat, commands, creative dropping): vanilla lowers them once per listener tick,
     * which a bot's never has; its 11th message in a lifetime would get it kicked for spamming. No public way to them.
     */
    private static final class Spam {
        //? if >=26.3 {
        /*private static final List<Field> COUNTERS = counters("chatSpamThrottler", "commandSpamThrottler", "dropSpamThrottler");
        *///?} else if >=26.1 {
        /*private static final List<Field> COUNTERS = counters("chatSpamThrottler", "dropSpamThrottler");
        *///?} else {
        private static final List<Field> COUNTERS = counters("chatSpamTickCount", "dropSpamTickCount");
        //?}

        private static List<Field> counters(String... names) {
            return Arrays.stream(names).map(n -> Reflect.field(ServerGamePacketListenerImpl.class, n)).toList();
        }

        static void decay(ServerGamePacketListenerImpl listener) {
            try {
                for (Field counter : COUNTERS) {
                    //? if >=26.1 {
                    /*((net.minecraft.util.TickThrottler) counter.get(listener)).tick();
                    *///?} else {
                    int left = counter.getInt(listener);
                    if (left > 0) counter.setInt(listener, left - 1);
                    //?}
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private void runPrograms() {
        for (int i = 0; i < 8 && channel.isOpen(); i++) {
            if (current == null) {
                // Dead, it would run through all that waits in a few ticks and come back with nothing to do.
                if (autoRespawn && player().isDeadOrDying()) return;
                current = programs.poll();
                if (current == null) return;
                driver = current.scope;
                driven = true;
            }
            // Its scope paused (scope pause): the bot stands in place, keys up, until resume; the program waits as it is.
            if (bots.scopePaused(current.scope)) {
                if (!holding) controls.rest(player());
                holding = true;
                return;
            }
            Program program = current;
            if (holding) {
                // Its keys would do nothing until its level is there.
                if (loading()) return;
                holding = false;
                // A pressed button clicks, and a rule on that may give the bot another program.
                controls.goOn(player(), () -> {
                    Runnable r = nextPress;
                    nextPress = null;
                    if (r != null) r.run();
                    return current == program;
                });
                if (current != program) continue;
            }
            if (!program.tick()) return;
            // A step may trigger a rule that calls act(..., true) on this same bot: the removed program has already ended.
            if (current != program) continue;
            finished(program);
            current = null;
        }
    }

    private void finished(Program program) {
        last = program;
        program.complete();
        if (program.detached) {
            JsonObject d = program.describe();
            d.addProperty("bot", name);
            // What its steps saw and answered may quote anybody.
            bots.feed("bot_done", Words.unknown(d, "error", "results"));
        }
    }

    /** Disconnect the bot as the server disconnects a player: chat and feed leave events, saving, removal from the list. */
    void disconnect(Component reason) {
        if (channel.isOpen()) {
            left(reason, true);
            connection.disconnect(reason);
        }
        closed();
    }

    /** Channel closed: handle disconnection if the server has not done so already (it does when kicking). */
    void closed() {
        // Whoever kicked it may have written why.
        if (leftReason == null && connection.getDisconnectionDetails() != null) left(connection.getDisconnectionDetails().reason(), false);
        cancel(any -> true, "the bot left the server");
        if (connection.getPacketListener() instanceof ServerGamePacketListenerImpl listener && listener.player.hasDisconnected()) return;
        connection.handleDisconnection();
    }

    long tickNow() {
        return bots.tickNow();
    }

    String leftReason() {
        return leftReason;
    }

    boolean ownReason() {
        return ownReason;
    }

    private void left(Component reason, boolean own) {
        leftReason = reason.getString();
        ownReason = own || Words.fixed(reason);
    }

    /** Immediately after login or teleport: acknowledge the teleport without waiting for a tick. */
    void settle() {
        drain();
        //? if >=26.1
        /*reportLoaded();*/
    }

    /** 26.x: the server ignores its keys until its level is loaded, after login, respawn and a change of dimension. */
    boolean loading() {
        //? if >=26.1 {
        /*return levelLoading;
        *///?} else
        return false;
    }

    //? if >=26.1 {
    /*// As the client: loaded once the chunks around the player are there (a bot waits for them on the server).
    private void reportLoaded() {
        if (levelLoading && !teleportPending && Controls.ready(player())) {
            levelLoading = false;
            send(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        }
    }
    *///?}

    /** Everything the server has written to the "client" so far. */
    private void drain() {
        for (Packet<?> p; (p = sink.poll()) != null; ) receive(p);
    }

    private void receive(Packet<?> packet) {
        switch (packet) {
            case BundlePacket<?> bundle -> bundle.subPackets().forEach(this::receive);
            case ClientboundPlayerPositionPacket pos -> {
                // The server waits only for the last id.
                //? if >=26.1 {
                /*teleportId = pos.id();
                *///?} else {
                teleportId = pos.getId();
                //?}
                teleportPending = true;
                acceptTeleport();
            }
            case ClientboundPlayerChatPacket chat -> {
                // Only signed messages enter the server's last-seen window (26.3: the signature is optional).
                //? if >=26.3 {
                /*boolean signed = chat.signature().isPresent();
                *///?} else
                boolean signed = chat.signature() != null;
                if (signed && ++chatAcks > CHAT_ACK_AFTER) {
                    send(new ServerboundChatAckPacket(chatAcks));
                    chatAcks = 0;
                }
                //? if >=26.3 {
                /*String text = chat.unsignedContent().map(Component::getString).orElse(chat.body().content());
                *///?} else
                String text = chat.unsignedContent() != null ? chat.unsignedContent().getString() : chat.body().content();
                chat(chat.chatType(), text, chat.sender());
            }
            case ClientboundDisguisedChatPacket chat -> chat(chat.chatType(), chat.message().getString(), null);
            case ClientboundSystemChatPacket system -> mail(system.overlay() ? "actionbar" : "system", system.content().getString(), null);
            case ClientboundSetActionBarTextPacket bar -> mail("actionbar", bar.text().getString(), null);
            case ClientboundSetTitleTextPacket title -> mail("title", title.text().getString(), null);
            case ClientboundSetSubtitleTextPacket title -> mail("subtitle", title.text().getString(), null);
            case ClientboundOpenScreenPacket screen -> {
                JsonObject m = mail("screen", screen.getTitle().getString(), null);
                m.addProperty("menu", String.valueOf(BuiltInRegistries.MENU.getKey(screen.getType())));
            }
            case ClientboundOpenSignEditorPacket sign -> {
                JsonObject m = mail("sign_editor", "", null);
                //? if >=26.3 {
                /*m.add("pos", Observe.pos(sign.pos()));
                m.addProperty("front", sign.slot() == net.minecraft.world.level.block.entity.SignTextSlot.FRONT);
                *///?} else {
                m.add("pos", Observe.pos(sign.getPos()));
                m.addProperty("front", sign.isFrontText());
                //?}
            }
            case ClientboundPlayerCombatKillPacket kill -> mail("death", kill.message().getString(), null);
            case ClientboundDisconnectPacket bye -> mail("disconnect", bye.reason().getString(), null);
            case ClientboundSoundPacket sound -> hear(sound.getSound().getRegisteredName(), sound.getSource().getName(),
                    new Vec3(sound.getX(), sound.getY(), sound.getZ()), null, sound.getVolume());
            case ClientboundSoundEntityPacket sound -> {
                Entity source = player().level().getEntity(sound.getId());
                if (source != null) hear(sound.getSound().getRegisteredName(), sound.getSource().getName(), source.position(),
                        EntityType.getKey(source.getType()).toString(), sound.getVolume());
            }
            //? if >=26.1 {
            /*case net.minecraft.network.protocol.game.ClientboundLoginPacket login -> levelLoading = true;
            case net.minecraft.network.protocol.game.ClientboundRespawnPacket respawn -> levelLoading = true;
            *///?}
            // The bot cannot reconfigure its connection: silently ignoring it would hang the bot while the server awaited a reply.
            case ClientboundStartConfigurationPacket ignored -> connection.disconnect(Component.literal("bots do not support connection reconfiguration"));
            default -> {}
        }
    }

    /**
     * Acknowledge a teleport once the destination's chunks are ready: acknowledgment moves the player
     * ({@code absMoveTo}), and NeoForge teleports load the destination chunk immediately. This occurs when a bot
     * logs in at a distant saved position (login teleport is acknowledged after adding it to the world);
     * a client loading the world also replies later. The player ticket loads the chunk.
     */
    private void acceptTeleport() {
        if (!teleportPending) return;
        ServerPlayer p = player();
        // Not only the chunk under its middle: from 26.3 the server checks the whole box for collisions as it moves the player.
        if (!Controls.ready(p)) return;
        teleportPending = false;
        // A client in a new place looks for the ground anew. The server's player still names the block it stood on before,
        // and the next step of its physics would read that place, whose chunk nothing keeps here (#778).
        p.mainSupportingBlockPos = Optional.empty();
        //? if >=26.3 {
        /*// 26.3: the client confirms with the position it now has (the server's teleport target), and the server moves the
        // player there as a movement packet, checked against the position at its listener's last tick start. The bot's
        // listener does not tick: start from where the player is now, as a client's reply in a later tick would, or the
        // check would compare with a stale position (moved too quickly), teleport back and the bot would confirm again.
        ((ServerGamePacketListenerImpl) connection.getPacketListener()).resetPosition();
        send(new ServerboundAcceptTeleportationPacket(teleportId, p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot()));
        *///?} else
        send(new ServerboundAcceptTeleportationPacket(teleportId));
    }

    /**
     * A chat line the bot received. The sender's UUID goes with it, so an agent reads it only if that player may reach
     * the agent (its trust floor: {@code Api} filters the feed and the bot's inbox the same way).
     */
    private void chat(ChatType.Bound type, String text, UUID sender) {
        String kind = type.chatType().unwrapKey().map(k -> Mc.id(k).getPath()).orElse("chat");
        JsonObject m = mail(kind.startsWith("msg_command") || kind.startsWith("team_msg") ? "whisper" : "chat", text, type.name().getString());
        m.addProperty("chat_type", kind);
        if (sender != null) m.addProperty("uuid", sender.toString());
        // A whisper to the bot goes to the GM: otherwise the feed hides private messages.
        if (kind.equals("msg_command_incoming") || kind.equals("team_msg_command_incoming")) {
            JsonObject d = new JsonObject();
            d.addProperty("bot", name);
            d.addProperty("from", type.name().getString());
            d.addProperty("text", text);
            if (sender != null) d.addProperty("uuid", sender.toString());
            JsonArray untrusted = new JsonArray();
            untrusted.add("text");
            untrusted.add("from");
            d.add("untrusted", untrusted);
            bots.feed("bot_chat", d);
        }
    }

    /** The last act the rights refused, as the inbox has it, and why alone. */
    record Refusal(String text, String why) {}

    /** The last refusal, once: for the click that asked ({@link Walk}) or the step it fell in ({@link Program}); null: none. */
    Refusal takeRefusal() {
        Refusal last = refusal;
        refusal = null;
        return last;
    }

    /** A world act the rights refused: cancelled at its event, told in the inbox as the server's own line. */
    void refused(String act, String why) {
        String text = act + ": " + why;
        refusal = new Refusal(text, why);
        // Holding a key repeats the act every few ticks: one line per refusal, not per repeat.
        if (!inbox.isEmpty() && "refused".equals(inbox.peekLast().get("kind").getAsString())
                && text.equals(inbox.peekLast().get("text").getAsString())) return;
        line("refused", text, null);
    }

    /** What a bot hears was written by players or by whatever sent it (tellraw, titles, signs): data. */
    private JsonObject mail(String kind, String text, String from) {
        JsonObject m = line(kind, text, from);
        if (!text.isEmpty()) m.add("untrusted", from != null ? Inbox.untrusted("text", "from") : Inbox.untrusted("text"));
        return m;
    }

    private JsonObject line(String kind, String text, String from) {
        JsonObject m = new JsonObject();
        m.addProperty("n", ++inboxSeq);
        m.addProperty("tick", bots.tickNow());
        m.addProperty("kind", kind);
        if (from != null) m.addProperty("from", from);
        m.addProperty("text", text);
        inbox.addLast(m);
        while (inbox.size() > INBOX) inbox.removeFirst();
        return m;
    }

    private void hear(String sound, String source, Vec3 pos, String entity, float volume) {
        heard.addLast(new Heard(bots.tickNow(), sound, source, pos, entity, volume));
        while (heard.size() > SOUNDS) heard.removeFirst();
    }

    /** Sounds from the last {@code ticks} ticks, newest first. */
    List<Heard> heard(int ticks) {
        long since = bots.tickNow() - ticks;
        List<Heard> out = new ArrayList<>();
        heard.descendingIterator().forEachRemaining(h -> {
            if (h.tick() >= since) out.add(h);
        });
        return out;
    }

    /** Chat message time: never earlier than the previous one (the clock may have moved backward). */
    Instant chatTime() {
        Instant now = Instant.now();
        if (now.isBefore(lastChat)) now = lastChat;
        lastChat = now;
        return now;
    }

    int takeChatAcks() {
        int n = chatAcks;
        chatAcks = 0;
        return n;
    }

    /** Summary for the bot list. */
    JsonObject brief() {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("online", channel.isOpen());
        if (channel.isOpen()) {
            ServerPlayer p = player();
            o.addProperty("dimension", Mc.id(p.level().dimension()).toString());
            o.add("pos", Observe.vec(p.position()));
            o.addProperty("health", Math.round(p.getHealth() * 10) / 10.0);
            if (p.isDeadOrDying()) o.addProperty("dead", true);
        }
        o.addProperty("marked", marked);
        if (scope != null) o.addProperty("scope", scope);
        o.add("keys", keys());
        if (current != null) o.addProperty("running", true);
        // With the running one, unlike the state: saved scripts go by it, more than 0 means at work.
        o.addProperty("programs_queued", programs.size() + (current != null ? 1 : 0));
        return o;
    }

    /** Details: body (like {@code player}), open menu, keys, programs and inbox after {@code after}. */
    public JsonObject describe(long after) {
        return describe(after, id -> true);
    }

    /** What {@link #describe} adds to a player's own details, and what of those is at hand without a look round or the whole bag. */
    static final Set<String> LIGHT = Set.of("health", "food", "gamemode", "dimension", "pos", "yaw", "pitch", "dead", "xp_level", "carries",
            "keys", "on_ground", "in_water", "on_fire", "using_item", "attack_strength", "vehicle");
    static final Set<String> HEAVY = Set.of("name", "uuid", "op_level", "ping_ms", "selected_slot", "inventory", "effects", "respawn", "looking_at", "menu");

    /**
     * What the conditions of its program see of it: its state without programs, mail and what is written for a reader.
     * {@code all}: they ask for more than {@link #LIGHT}, and the whole of it is worked out.
     */
    JsonObject fields(boolean all) {
        ServerPlayer p = player();
        JsonObject o;
        if (all) {
            o = body();
            o.remove("inventory_slots");
        } else {
            o = new JsonObject();
            o.addProperty("health", Observe.round(p.getHealth(), 1));
            o.addProperty("food", p.getFoodData().getFoodLevel());
            o.addProperty("gamemode", p.gameMode.getGameModeForPlayer().getName());
            o.addProperty("dimension", Mc.id(p.level().dimension()).toString());
            o.add("pos", Observe.vec(p.position()));
            o.addProperty("yaw", Observe.round(p.getYRot(), 1));
            o.addProperty("pitch", Observe.round(p.getXRot(), 1));
            if (p.isDeadOrDying()) o.addProperty("dead", true);
            o.addProperty("xp_level", p.experienceLevel);
            now(p, o);
        }
        return o;
    }

    private JsonObject body() {
        ServerPlayer p = player();
        JsonObject o = Observe.details(Mc.server(p), p, true);
        now(p, o);
        o.add("menu", menu(p.containerMenu));
        return o;
    }

    private void now(ServerPlayer p, JsonObject o) {
        o.add("keys", keys());
        o.addProperty("on_ground", p.onGround());
        if (p.isInWater()) o.addProperty("in_water", true);
        if (p.isOnFire()) o.addProperty("on_fire", true);
        if (p.isUsingItem()) o.addProperty("using_item", true);
        // The client's own bar under the crosshair: 1 is a full blow.
        o.addProperty("attack_strength", Observe.round(p.getAttackStrengthScale(0), 2));
        JsonObject vehicle = vehicles.describe(p);
        if (vehicle != null) o.add("vehicle", vehicle);
        Set<String> has = new java.util.LinkedHashSet<>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            ItemStack stack = p.getInventory().getItem(i);
            if (!stack.isEmpty()) has.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        }
        JsonArray carries = new JsonArray();
        has.forEach(carries::add);
        o.add("carries", carries);
    }

    /** Whether the running program's caller may know where other players are (a rule's and the console's program: the owner's). */
    boolean seesPlayers() {
        Program p = current != null ? current : programs.peek();
        return bots.seesPlayers(agent(), requester(), p == null ? scope : p.scope);
    }

    /** The bot's state; chat in its inbox only from players {@code heard} lets the reading agent hear. */
    public JsonObject describe(long after, Predicate<UUID> heard) {
        JsonObject o = body();
        o.addProperty("bot", true);
        o.addProperty("marked", marked);
        o.addProperty("auto_respawn", autoRespawn);
        JsonObject leases = new JsonObject();
        controls.leases().forEach((k, left) -> leases.addProperty(k.id(), left));
        if (!leases.isEmpty()) o.add("keys_ticks_left", leases);
        if (teleportPending) o.addProperty("loading", "waiting for the chunks at its position to load; stands still until they are ready");
        if (current != null) o.add("program", current.describe());
        if (last != null) o.add("last_program", last.describe());
        o.addProperty("programs_queued", programs.size());
        JsonArray mail = new JsonArray();
        for (JsonObject m : inbox) {
            if (m.get("n").getAsLong() <= after) continue;
            if (m.has("uuid") && !heard.test(UUID.fromString(m.get("uuid").getAsString()))) continue;
            mail.add(m.deepCopy());
        }
        o.add("inbox", mail);
        o.addProperty("inbox_next", inboxSeq);
        // It keeps the newest lines: what the reader asked for and will not find.
        long first = inbox.isEmpty() ? inboxSeq + 1 : inbox.peekFirst().get("n").getAsLong();
        if (first > after + 1) o.addProperty("inbox_dropped", first - after - 1);
        return o;
    }

    private JsonArray keys() {
        JsonArray keys = new JsonArray();
        controls.held().forEach(k -> keys.add(k.id()));
        return keys;
    }

    /** Open menu: type, id, nonempty slots by index for the {@code menu} step, and item held by the mouse. */
    static JsonObject menu(AbstractContainerMenu menu) {
        JsonObject o = new JsonObject();
        o.addProperty("container_id", menu.containerId);
        MenuType<?> type = menu.containerId == 0 ? null : menuType(menu);
        o.addProperty("type", type == null ? "inventory" : String.valueOf(BuiltInRegistries.MENU.getKey(type)));
        o.addProperty("slots", menu.slots.size());
        JsonArray items = new JsonArray();
        for (Slot slot : menu.slots) {
            if (!slot.hasItem()) continue;
            JsonObject s = shown(slot.getItem());
            s.addProperty("slot", slot.index);
            s.addProperty("of", slot.container == null ? "?" : slot.container.getClass().getSimpleName().toLowerCase(Locale.ROOT));
            items.add(s);
        }
        o.add("items", items);
        o.add("carried", Steps.item(menu.getCarried()));
        // What the screen says beside its slots, and a choice is made by.
        if (menu instanceof net.minecraft.world.inventory.MerchantMenu trader) {
            JsonArray offers = new JsonArray();
            for (net.minecraft.world.item.trading.MerchantOffer offer : trader.getOffers()) {
                JsonObject one = new JsonObject();
                JsonArray wants = new JsonArray();
                wants.add(shown(offer.getCostA()));
                if (!offer.getCostB().isEmpty()) wants.add(shown(offer.getCostB()));
                one.add("wants", wants);
                one.add("gives", shown(offer.getResult()));
                if (offer.isOutOfStock()) one.addProperty("out_of_stock", true);
                offers.add(one);
            }
            o.add("offers", offers);
        }
        if (menu instanceof net.minecraft.world.inventory.AnvilMenu anvil) o.addProperty("cost", anvil.getCost());
        if (menu instanceof net.minecraft.world.inventory.EnchantmentMenu table) {
            JsonArray costs = new JsonArray();
            for (int cost : table.costs) costs.add(cost);
            o.add("costs", costs);
        }
        if (menu.containerId == 0) o.addProperty("layout", "0 crafting result, 1–4 crafting grid, 5–8 armor (head…feet), 9–35 main inventory, 36–44 hotbar, 45 offhand");
        return o;
    }

    /** An item as whoever looks at it sees it: what is written on it, and its enchantments, which tell one book from another. */
    private static JsonObject shown(ItemStack stack) {
        JsonObject o = Steps.item(stack).getAsJsonObject();
        worded(o, stack);
        JsonObject levels = new JsonObject();
        for (var kind : List.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS)) {
            var of = stack.get(kind);
            if (of != null) for (var e : of.entrySet()) levels.addProperty(e.getKey().getRegisteredName(), e.getIntValue());
        }
        if (!levels.isEmpty()) o.add("enchantments", levels);
        return o;
    }

    /** What is written on an item (its given name, its lore): in a menu a plugin or datapack makes of items, that is what each does. */
    private static void worded(JsonObject o, ItemStack stack) {
        List<String> untrusted = new ArrayList<>();
        if (stack.has(DataComponents.CUSTOM_NAME) || stack.has(DataComponents.ITEM_NAME)
                && !stack.getHoverName().equals(stack.getItem().getDefaultInstance().getHoverName())) {
            o.addProperty("name", stack.getHoverName().getString());
            // The other kind is the item's own, or a datapack's.
            if (stack.has(DataComponents.CUSTOM_NAME)) untrusted.add("name");
        }
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            JsonArray lines = new JsonArray();
            for (Component line : lore.lines()) if (lines.size() < MAX_LORE) lines.add(line.getString());
            o.add("lore", lines);
            untrusted.add("lore");
        }
        if (!untrusted.isEmpty()) o.add("untrusted", Inbox.untrusted(untrusted.toArray(String[]::new)));
    }

    private static MenuType<?> menuType(AbstractContainerMenu menu) {
        try {
            return menu.getType();
        } catch (UnsupportedOperationException e) {
            return null;
        }
    }
}
