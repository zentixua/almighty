package ua.zentix.almighty.client.diagnose;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.diagnose.Hidden;
import ua.zentix.almighty.diagnose.Profile;
import ua.zentix.almighty.diagnose.Span;
import ua.zentix.almighty.ui.UiProtocol;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Tells the server every {@link Span#SECONDS} seconds how the player's game ran and what it was doing, and what in it hides what a
 * server puts before them ({@link Hidden}). Only to a server that keeps such a record, and only while the player's own setting
 * allows it. Client thread.
 *
 * <p>{@link DiagnosePart} says which mod is slow, with Java's own recorder, once somebody asks: that costs too much to run all the
 * time. These are counters the game has anyway and the lengths of {@link Profile#FRAMES}.
 */
public final class Recorder {
    /** Collectors that report their whole work beside the game and not only the pauses. */
    private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans().stream()
            .filter(c -> !c.getName().contains("Cycles") && !c.getName().contains("Concurrent")).toList();
    private static final int NAMED = 8;

    private static Consumer<String> send = m -> { };
    private static boolean taken, on;
    private static int ticks, cards, blocks, chunks;
    private static long began, collected, programs;
    private static double card, moved, pitch, pace;
    private static Vec3 at;
    private static final Map<Hidden, Set<JsonPrimitive>> HIDDEN = new EnumMap<>(Hidden.class);
    private static long best = Long.MAX_VALUE;
    /** Keeps the bit of work from being left out as useless. */
    private static int worked;

    private Recorder() {}

    public static void init(Consumer<String> sender) {
        send = sender;
    }

    /** Whether the server keeps the record. */
    public static void taken(boolean by) {
        taken = by;
    }

    public static boolean on() {
        return on;
    }

    public static void blocks(int n) {
        blocks += n;
    }

    public static void chunk() {
        chunks++;
    }

    /** Time the server's programs took on the game's thread. */
    public static void programs(long nanos) {
        programs += nanos;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        boolean now = taken && player != null && mc.level != null && ClientConfig.RECORD.get();
        if (now != on) {
            on = now;
            Profile.FRAMES.keep(on);
            begin();
        }
        if (!on) return;
        double busy = mc.getGpuUtilization();
        if (busy > 0) {
            card += Math.min(100, busy);
            cards++;
        }
        if (at != null) moved += at.distanceTo(player.position());
        at = player.position();
        pitch += player.getXRot();
        if (++ticks % 20 == 0) {
            pace = Math.max(pace, pace());
            hides(mc);
        }
        if (System.nanoTime() - began < Span.SECONDS * 1_000_000_000L) return;
        double[] frames = Profile.FRAMES.take();
        if (frames.length > 0) send.accept(UiProtocol.emit(UiProtocol.SEEN, span(mc, frames)));
        begin();
    }

    private static JsonObject span(Minecraft mc, double[] frames) {
        double[] row = java.util.Arrays.copyOf(Span.frames(frames), Span.NUMBERS.size());
        put(row, "card", cards == 0 ? Double.NaN : card / cards);
        put(row, "gc_ms", collected() - collected);
        put(row, "pace", pace);
        put(row, "blocks", blocks);
        put(row, "chunks", chunks);
        put(row, "entities", mc.level.getEntityCount());
        put(row, "particles", particles(mc.particleEngine.countParticles()));
        put(row, "programs_ms", programs / 1e6);
        put(row, "moved", Math.round(moved));
        put(row, "pitch", Math.round(pitch / ticks));
        put(row, "seconds", (System.nanoTime() - began) / 1e9);
        JsonObject o = new JsonObject();
        o.add("row", Span.row(row, doing(mc)));
        if (HIDDEN.isEmpty()) return o;
        JsonObject hidden = new JsonObject();
        HIDDEN.forEach((why, of) -> {
            JsonArray a = new JsonArray();
            of.forEach(a::add);
            hidden.add(why.key(), a);
        });
        o.add("hidden", hidden);
        return o;
    }

    private static Span.Doing doing(Minecraft mc) {
        if (!mc.isWindowActive()) return Span.Doing.BACKGROUND;
        if (Programs.hasWindow()) return Span.Doing.PROGRAM;
        return switch (ClientMc.screen(mc)) {
            case null -> null;
            case ChatScreen c -> Span.Doing.CHAT;
            case AbstractContainerScreen<?> c -> Span.Doing.CONTAINER;
            case PauseScreen p -> Span.Doing.PAUSE;
            default -> Span.Doing.OTHER_SCREEN;
        };
    }

    private static void put(double[] row, String name, double value) {
        row[Span.NUMBERS.indexOf(name)] = value;
    }

    /** The total in the game's F3 text: what it begins with, from 26.1 on what follows its T (some mods add their own behind it). */
    private static double particles(String text) {
        //? if >=26.1
        /*text = text.substring(text.lastIndexOf("T ") + 2);*/
        int end = 0;
        while (end < text.length() && end < 9 && Character.isDigit(text.charAt(end))) end++;
        return end == 0 ? Double.NaN : Integer.parseInt(text.substring(0, end));
    }

    private static void begin() {
        ticks = cards = blocks = chunks = 0;
        programs = 0;
        card = moved = pitch = pace = 0;
        at = null;
        HIDDEN.clear();
        began = System.nanoTime();
        collected = collected();
    }

    /** One reading of the game's state: what in it keeps from the player what a server sends, whatever that is. */
    private static void hides(Minecraft mc) {
        if (ClientMc.hudHidden()) hidden(Hidden.INTERFACE);
        if (mc.options.chatVisibility().get() != net.minecraft.world.entity.player.ChatVisiblity.FULL) hidden(Hidden.CHAT);
        for (SoundSource s : SoundSource.values()) if (mc.options.getSoundSourceVolume(s) <= 0) hidden(Hidden.SOUND).add(new JsonPrimitive(s.getName()));
        // The class of the setting moved between versions; its names did not.
        if (mc.options.particles().get().name().equals("MINIMAL")) hidden(Hidden.PARTICLES);
        //? if <26.1
        if (!mc.levelRenderer.shouldShowEntityOutlines()) hidden(Hidden.OUTLINES);
        Entity eyes = mc.getCameraEntity();
        if (eyes == null) return;
        for (Entity e : mc.level.entitiesForRendering()) {
            // The player's own body is not in their sight.
            if (e == eyes || !e.isCurrentlyGlowing() || e.shouldRenderAtSqrDistance(e.distanceToSqr(eyes))) continue;
            Set<JsonPrimitive> of = hidden(Hidden.TOO_SMALL);
            if (of.size() < NAMED) of.add(new JsonPrimitive(e.getId()));
        }
    }

    private static Set<JsonPrimitive> hidden(Hidden why) {
        return HIDDEN.computeIfAbsent(why, k -> new LinkedHashSet<>());
    }

    private static long collected() {
        long ms = 0;
        for (GarbageCollectorMXBean c : COLLECTORS) ms += Math.max(0, c.getCollectionTime());
        return ms;
    }

    /**
     * How many times longer than at its best the same small work takes now: no system tells a program how fast its processor
     * runs at the moment. The best of three, so that a thread put aside for a moment does not count; some 20 µs.
     */
    private static double pace() {
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long from = System.nanoTime();
            int x = worked;
            for (int k = 0; k < 5000; k++) x = x * 31 + (x >>> 7) + k;
            worked = x;
            least = Math.min(least, System.nanoTime() - from);
        }
        best = Math.min(best, least);
        return (double) least / best;
    }
}
