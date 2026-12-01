package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.ServerLevelData;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SPIKE (vision plan Q5, throwaway): what the journal does not record today, kept in memory per change and reverted
 * with it: (a) global settings (time, weather, game rules, difficulty, world border, scoreboard objectives) as a value
 * before/after around a call; (c) block-entity-only edits (container slots, {@code data merge block}) as the block
 * entity's data before its first edit in the change; (d) entities the change killed, as their full NBT. Not persisted
 * (a real version is one more record type in {@code <id>.bin}). Toggles are static so a GameTest turns them on only
 * for itself.
 */
public final class SpikeUndo {
    private SpikeUndo() {}

    public static volatile boolean GLOBALS = false;
    public static volatile boolean BLOCK_ENTITIES = false;
    public static volatile boolean KILLS = false;

    // ---------- (a) globals ----------

    /** Every global setting the lane knows, plus scoreboard objectives; {@code rules}: a copy of the game rules. */
    public record Globals(long dayTime, long gameTime, boolean raining, boolean thundering, int clearTime, int rainTime, int thunderTime,
                          GameRules rules, Map<String, String> ruleText, Difficulty difficulty, double borderSize, double borderX,
                          double borderZ, Set<String> objectives) {}

    public static final Map<Long, Globals[]> GLOBAL = new ConcurrentHashMap<>();
    public static long captures, captureNanos;

    public static Globals capture(MinecraftServer server) {
        long t0 = System.nanoTime();
        ServerLevel level = server.overworld();
        ServerLevelData data = (ServerLevelData) level.getLevelData();
        GameRules rules = level.getGameRules();
        Map<String, String> text = new LinkedHashMap<>();
        GameRules.visitGameRuleTypes(new GameRules.GameRuleTypeVisitor() {
            @Override
            public <T extends GameRules.Value<T>> void visit(GameRules.Key<T> key, GameRules.Type<T> type) {
                text.put(key.getId(), rules.getRule(key).serialize());
            }
        });
        Globals g = new Globals(level.getDayTime(), level.getGameTime(), data.isRaining(), data.isThundering(), data.getClearWeatherTime(),
                data.getRainTime(), data.getThunderTime(), rules.copy(), text, server.getWorldData().getDifficulty(),
                level.getWorldBorder().getSize(), level.getWorldBorder().getCenterX(), level.getWorldBorder().getCenterZ(),
                new TreeSet<>(server.getScoreboard().getObjectiveNames()));
        captureNanos += System.nanoTime() - t0;
        captures++;
        return g;
    }

    /** Around a call with effects (as {@link PlayerSnapshot#around}): kept only when a global differs. */
    public static <T, E extends Exception> T around(MinecraftServer server, Journal.Change change,
                                                    ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        if (!GLOBALS || change == null || server == null || GLOBAL.containsKey(change.id)) return work.get();
        Globals before = capture(server);
        try {
            return work.get();
        } finally {
            Globals after = capture(server);
            if (differs(before, after)) {
                GLOBAL.put(change.id, new Globals[]{before, after});
                change.keep();
            }
        }
    }

    static boolean differs(Globals a, Globals b) {
        // Time: a set, not the clock running on (day time moved other than by the game time).
        return (b.dayTime - a.dayTime) != (b.gameTime - a.gameTime) || a.raining != b.raining || a.thundering != b.thundering
                || !a.ruleText.equals(b.ruleText) || a.difficulty != b.difficulty || a.borderSize != b.borderSize
                || a.borderX != b.borderX || a.borderZ != b.borderZ || !a.objectives.equals(b.objectives);
    }

    /** Put back each global this change set that still holds what it set (conflict-aware, as block writes). */
    public static JsonObject revertGlobals(MinecraftServer server, long id) {
        Globals[] ba = GLOBAL.remove(id);
        if (ba == null) return null;
        Globals before = ba[0], after = ba[1], now = capture(server);
        ServerLevel level = server.overworld();
        int restored = 0, conflicts = 0, partial = 0;
        List<String> what = new ArrayList<>();
        // Time: only if nobody set it since (the clock alone moved it); the ticks elapsed since stay.
        if ((after.dayTime - before.dayTime) != (after.gameTime - before.gameTime)) {
            if (now.dayTime - after.dayTime == now.gameTime - after.gameTime || now.dayTime == after.dayTime) {
                level.setDayTime(before.dayTime + (now.dayTime - after.dayTime));
                restored++;
                what.add("time");
            } else conflicts++;
        }
        if (before.raining != after.raining || before.thundering != after.thundering) {
            if (now.raining == after.raining && now.thundering == after.thundering) {
                level.setWeatherParameters(before.clearTime, before.raining ? before.rainTime : 0, before.raining, before.thundering);
                restored++;
                what.add("weather");
            } else conflicts++;
        }
        GameRules rules = level.getGameRules();
        for (var e : before.ruleText.entrySet()) {
            String b = e.getValue(), a = after.ruleText.get(e.getKey());
            if (b.equals(a)) continue;
            if (!a.equals(now.ruleText.get(e.getKey()))) {
                conflicts++;
                continue;
            }
            GameRules.visitGameRuleTypes(new GameRules.GameRuleTypeVisitor() {
                @Override
                public <T extends GameRules.Value<T>> void visit(GameRules.Key<T> key, GameRules.Type<T> type) {
                    if (key.getId().equals(e.getKey())) rules.getRule(key).setFrom(before.rules.getRule(key), server);
                }
            });
            restored++;
            what.add("gamerule " + e.getKey());
        }
        if (before.difficulty != after.difficulty) {
            if (now.difficulty == after.difficulty) {
                server.setDifficulty(before.difficulty, true);
                restored++;
                what.add("difficulty");
            } else conflicts++;
        }
        if (before.borderSize != after.borderSize || before.borderX != after.borderX || before.borderZ != after.borderZ) {
            if (now.borderSize == after.borderSize && now.borderX == after.borderX && now.borderZ == after.borderZ) {
                level.getWorldBorder().setCenter(before.borderX, before.borderZ);
                level.getWorldBorder().setSize(before.borderSize);
                restored++;
                what.add("worldborder");
            } else conflicts++;
        }
        for (String o : after.objectives) {
            if (before.objectives.contains(o)) continue;
            var obj = server.getScoreboard().getObjective(o);
            if (obj != null) {
                server.getScoreboard().removeObjective(obj);
                restored++;
                what.add("objective -" + o);
            }
        }
        // A removed objective's criteria, display and scores are gone: not restorable from names alone.
        for (String o : before.objectives) if (!after.objectives.contains(o)) partial++;
        JsonObject out = new JsonObject();
        out.addProperty("restored", restored);
        if (conflicts > 0) out.addProperty("conflicts", conflicts);
        if (partial > 0) out.addProperty("not_restorable", partial);
        out.addProperty("what", String.join(", ", what));
        return out;
    }

    // ---------- (c) block entities ----------

    /** change → (dim|pos) → data before the first edit. */
    public static final Map<Long, Map<String, CompoundTag>> BE = new ConcurrentHashMap<>();
    /** Edits seen through setChanged at positions no before-hook snapshotted (coverage gap), per change. */
    public static final Map<Long, Integer> UNCOVERED = new ConcurrentHashMap<>();
    public static long beSnapshots, beSnapshotNanos;

    /** Before a block entity's data changes (container slot, data load): keep its data once per position per change. */
    public static void beforeEdit(BlockEntity be) {
        if (!BLOCK_ENTITIES || !Journal.recording() || be.getLevel() == null || be.getLevel().isClientSide()) return;
        Journal.Change c = Journal.current();
        if (c == null) return;
        Map<String, CompoundTag> m = BE.computeIfAbsent(c.id, k -> new HashMap<>());
        String key = Mc.id(be.getLevel().dimension()) + "|" + be.getBlockPos().asLong();
        if (m.containsKey(key)) return;
        c.keep();
        long t0 = System.nanoTime();
        m.put(key, be.saveWithFullMetadata(be.getLevel().registryAccess()));
        beSnapshotNanos += System.nanoTime() - t0;
        beSnapshots++;
    }

    /** setChanged while recording: counts an edit no before-hook saw. */
    public static void changed(BlockEntity be) {
        if (!BLOCK_ENTITIES || !Journal.recording() || be.getLevel() == null || be.getLevel().isClientSide()) return;
        Journal.Change c = Journal.current();
        if (c == null) return;
        Map<String, CompoundTag> m = BE.get(c.id);
        String key = Mc.id(be.getLevel().dimension()) + "|" + be.getBlockPos().asLong();
        if (m == null || !m.containsKey(key)) UNCOVERED.merge(c.id, 1, Integer::sum);
    }

    public static JsonObject revertBlockEntities(MinecraftServer server, long id, java.util.Set<String> writtenByJournal) {
        Map<String, CompoundTag> m = BE.remove(id);
        if (m == null) return null;
        int restored = 0, skipped = 0;
        for (var e : m.entrySet()) {
            if (writtenByJournal.contains(e.getKey())) {
                skipped++;
                continue;
            }
            String[] parts = e.getKey().split("\\|");
            ServerLevel level = PlayerSnapshot.level(server, parts[0]);
            BlockPos pos = BlockPos.of(Long.parseLong(parts[1]));
            BlockEntity be = level == null ? null : level.getBlockEntity(pos);
            if (be == null) {
                skipped++;
                continue;
            }
            // Loading into the live entity merges (a name added since stays): a fresh entity from the saved data replaces it.
            BlockEntity fresh = BlockEntity.loadStatic(pos, be.getBlockState(), e.getValue(), level.registryAccess());
            if (fresh == null) {
                skipped++;
                continue;
            }
            level.setBlockEntity(fresh);
            fresh.setChanged();
            be = fresh;
            level.sendBlockUpdated(pos, be.getBlockState(), be.getBlockState(), 3);
            restored++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("restored", restored);
        if (skipped > 0) out.addProperty("skipped", skipped);
        return out;
    }

    // ---------- (d) killed entities ----------

    public record Killed(String dim, CompoundTag tag) {}

    public static final Map<Long, List<Killed>> KILLED = new ConcurrentHashMap<>();
    public static long killSaves, killSaveNanos;

    public static void dying(Entity e) {
        if (!KILLS || !Journal.recording() || e.level().isClientSide() || e instanceof net.minecraft.world.entity.player.Player) return;
        Journal.Change c = Journal.current();
        if (c == null) return;
        long t0 = System.nanoTime();
        CompoundTag tag = new CompoundTag();
        tag.putString("id", EntityType.getKey(e.getType()).toString());
        e.saveWithoutId(tag);
        c.keep();
        KILLED.computeIfAbsent(c.id, k -> new ArrayList<>()).add(new Killed(Mc.id(e.level().dimension()).toString(), tag));
        killSaveNanos += System.nanoTime() - t0;
        killSaves++;
    }

    public static JsonObject revertKills(MinecraftServer server, long id) {
        List<Killed> list = KILLED.remove(id);
        if (list == null) return null;
        int back = 0, failed = 0, unloaded = 0;
        for (int i = list.size() - 1; i >= 0; i--) {
            Killed k = list.get(i);
            ServerLevel level = PlayerSnapshot.level(server, k.dim());
            CompoundTag tag = k.tag().copy();
            // Saved as it died: alive again at full health.
            tag.remove("DeathTime");
            tag.remove("Health");
            net.minecraft.nbt.ListTag p = tag.getList("Pos", net.minecraft.nbt.Tag.TAG_DOUBLE);
            BlockPos at = BlockPos.containing(p.getDouble(0), p.getDouble(1), p.getDouble(2));
            if (level == null || level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) == null) {
                unloaded++;
                continue;
            }
            Entity e = EntityType.loadEntityRecursive(tag, level, x -> x);
            if (e instanceof LivingEntity l) l.setHealth(l.getMaxHealth());
            if (e != null && level.addFreshEntity(e)) back++;
            else failed++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("restored", back);
        if (failed > 0) out.addProperty("failed", failed);
        if (unloaded > 0) out.addProperty("unloaded", unloaded);
        return out;
    }

    /** All spike reverts for a change; null if it has none. */
    public static JsonObject revert(MinecraftServer server, long id, java.util.Set<String> written) {
        JsonObject out = new JsonObject();
        JsonObject g = revertGlobals(server, id), b = revertBlockEntities(server, id, written), k = revertKills(server, id);
        if (g != null) out.add("globals", g);
        if (b != null) out.add("block_entities", b);
        if (k != null) out.add("killed", k);
        return out.isEmpty() ? null : out;
    }

    public static boolean has(long id) {
        return GLOBAL.containsKey(id) || BE.containsKey(id) || KILLED.containsKey(id);
    }
}
