package ua.zentix.almighty.neoforge;

import com.mojang.logging.LogUtils;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.neoforged.fml.ModLoader;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The configuration phase of a bot's login: the tasks mods register in {@link RegisterConfigurationTasksEvent}, where
 * they load a player's data before the player is in the world (LuckPerms) or refuse them, run one after another as
 * vanilla runs them. Our own queue, because vanilla's ({@code startConfiguration}) begins with a handshake and vanilla's
 * tasks (registries, resource pack, join) that only a client's packets finish.
 * <p>
 * Left out for the same reason: NeoForge's own tasks, which agree with a client on what the bot's connection already has
 * ({@code NetworkRegistry.configureMockConnection}). Another mod's task that asks the client something and waits for the
 * answer cannot be told from one still loading, so all such tasks together get {@link #ANSWER_MS} (each at least
 * {@link #ANSWER_MIN_MS}), then the login goes on without them. A task that sent nothing is waited for (the login's deadline is {@code Bots}'). Server thread, except
 * where a method says otherwise.
 */
final class BotConfiguration extends ServerConfigurationPacketListenerImpl {
    private static final Logger LOG = LogUtils.getLogger();
    /** How long a bot's login waits in all for tasks that sent the client something: no client is there to answer. */
    private static final long ANSWER_MS = 1000, ANSWER_MIN_MS = 200;

    private final Queue<ConfigurationTask> tasks = new ArrayDeque<>();
    private final CompletableFuture<Void> done = new CompletableFuture<>();
    private ConfigurationTask current;
    /** When the running task first sent the client something ({@link System#nanoTime}), or null. */
    private Long askedAt;
    private long patience = TimeUnit.MILLISECONDS.toNanos(ANSWER_MS);

    private BotConfiguration(MinecraftServer server, Connection connection, CommonListenerCookie cookie) {
        super(server, connection, cookie);
    }

    static CompletableFuture<Void> run(MinecraftServer server, Connection connection, CommonListenerCookie cookie) {
        BotConfiguration login = new BotConfiguration(server, connection, cookie);
        connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, login);
        for (ConfigurationTask task : ModLoader.postEventWithReturn(new RegisterConfigurationTasksEvent(login)).getConfigurationTasks()) {
            if (!task.type().id().toString().startsWith("neoforge:")) login.tasks.add(task);
        }
        login.next();
        return login.done;
    }

    private void next() {
        while (current == null && !done.isDone()) {
            ConfigurationTask task = connection.isConnected() ? tasks.poll() : null;
            if (task == null) {
                done.complete(null);
                return;
            }
            current = task;
            askedAt = null;
            try {
                task.start(packet -> {
                    connection.send(packet);
                    onMain(() -> asked(task));
                });
            } catch (Exception e) {
                done.completeExceptionally(e);
            }
        }
    }

    /** From any thread: mods finish a task where their work ended. */
    @Override
    public void finishCurrentTask(ConfigurationTask.Type type) {
        if (!server.isSameThread()) {
            server.execute(() -> finishCurrentTask(type));
            return;
        }
        // Not the running one: a task given up on, finishing late.
        if (current == null || !current.type().equals(type)) return;
        if (askedAt != null) patience -= System.nanoTime() - askedAt;
        current = null;
        next();
    }

    /** To the bot's sink, unchecked: the client it goes to does not exist. From any thread. */
    @Override
    //? if >=26.1 {
    /*public void send(Packet<?> packet, io.netty.channel.ChannelFutureListener listener) {
    *///?} else {
    public void send(Packet<?> packet, net.minecraft.network.PacketSendListener listener) {
    //?}
        connection.send(packet, listener);
        // Past the consumer its task was given: the running one's, as far as anyone can tell.
        onMain(() -> asked(current));
    }

    private void onMain(Runnable step) {
        if (server.isSameThread()) step.run();
        else server.execute(step);
    }

    /** {@code task} sent the client something; one given up already may still do so while another runs. */
    private void asked(ConfigurationTask task) {
        if (task == null || task != current || askedAt != null) return;
        askedAt = System.nanoTime();
        CompletableFuture.delayedExecutor(Math.max(TimeUnit.MILLISECONDS.toNanos(ANSWER_MIN_MS), patience), TimeUnit.NANOSECONDS, server).execute(() -> {
            if (current != task) return;
            LOG.debug("Bot login: went on without {}, which waits for a client's answer", task.type().id());
            finishCurrentTask(task.type());
        });
    }
}
