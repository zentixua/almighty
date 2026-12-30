package ua.zentix.almighty.packs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.CommandContent;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.Effects;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What a game master's datapack defines, classified when it is written (E6.4, ADR-8, review I1): packs are the owner's by
 * default, and the kinds must exist before anyone lifts that row, since a recipe can output a command block and a
 * {@code #minecraft:tick} function runs at level 2 every tick outside any call. Read with the classifiers the rest of
 * the mod uses, never a second list:
 * <ul>
 * <li>recipe results and loot-table item entries: the item as vanilla decodes it ({@code ItemStack.CODEC}), checked by
 * {@link ContentLimits#item(MinecraftServer, String, ItemStack)} (never given, spawn eggs, components beyond survival);
 * a loot function that writes components or data ({@code set_components}, {@code set_custom_data}, {@code set_nbt},
 * {@code copy_*}) is {@code items.custom};</li>
 * <li>function lines: each line parsed by vanilla's dispatcher with an owner's source, read into effect kinds
 * with every content kind it carries ({@link Effects#read}); a macro line ({@code $}) is
 * {@code content.unchecked}: its text is known only when it runs;</li>
 * <li>function tags the pack joins: {@code minecraft:tick} and {@code minecraft:load} name which functions run on
 * their own ({@code runs}).</li>
 * </ul>
 * Pure over the pack's files and the server's registries and dispatcher; server thread (the dispatcher and the tags).
 */
public final class PackKinds {
    private PackKinds() {}

    /** Loot functions that write what a survival item does not carry. */
    private static final Set<String> CUSTOM_FUNCTIONS = Set.of("set_components", "set_custom_data", "set_nbt", "copy_components",
            "copy_custom_data", "copy_nbt", "set_attributes", "set_enchantments", "enchant_with_levels", "set_contents",
            "modify_contents", "set_written_book_pages", "set_writable_book_pages", "set_book_cover", "set_potion",
            "set_stew_effect", "set_instrument", "set_ominous_bottle_amplifier", "set_banner_pattern", "set_firework_explosion",
            "set_fireworks", "toggle_tooltips");

    /**
     * Classify a pack's {@code files} (paths to texts, as the document holds them): {@code kinds} (every kind any file
     * has), {@code files} (path → its kinds), {@code runs} ({@code tick}/{@code load}/{@code reward} → functions the pack runs there).
     * {@code nanos}: the clock its share of the tick is measured by.
     */
    public static JsonObject classify(MinecraftServer server, Effects effects, JsonObject files, java.util.function.LongSupplier nanos) {
        Budget budget = new Budget(nanos);
        Map<String, Set<String>> byFile = new TreeMap<>();
        Map<String, Set<String>> runs = new TreeMap<>();
        CommandSourceStack source = server.createCommandSourceStack().withSuppressedOutput();
        for (var f : files.entrySet()) {
            String path = f.getKey();
            String text = java.util.Objects.requireNonNullElse(ua.zentix.almighty.platform.JsonFields.string(f.getValue()), "");
            String[] seg = path.split("/", 4);
            if (seg.length < 4) continue;
            Set<String> kinds = new LinkedHashSet<>();
            String folder = seg[2];
            JsonElement json = path.endsWith(".json") ? json(text) : null;
            // #890: what a command may name by its id holds the tick as the same written inline does.
            if (CommandContent.rolls(json) > CommandContent.MAX_ROLLS || searches(json)) kinds.add(ContentLimits.UNCHECKED);
            // Start-up data acts at the next start, where a bad one stops it: the owner's code (G99).
            if (DataPacks.startUp(path)) kinds.add("code");
            if (folder.equals("recipe") || folder.equals("recipes")) {
                recipe(server, json, kinds);
            } else if (folder.equals("loot_table") || folder.equals("loot_tables") || folder.equals("item_modifier") || folder.equals("item_modifiers")) {
                // G127: an item modifier is loot functions, read as a loot table's are.
                loot(server, json, kinds, 0);
            } else if (folder.equals("advancement") || folder.equals("advancements")) {
                // G127: an advancement's rewards are given to whoever earns it: a loot table's roll, experience to
                // players (any player, whoever is online when it is written).
                if (json instanceof JsonObject o && o.get("rewards") instanceof JsonObject r) {
                    if (r.get("loot") instanceof JsonArray l && !l.isEmpty()) kinds.add(ContentLimits.LOOT);
                    if (r.get("experience") instanceof JsonElement x && x.isJsonPrimitive() && x.getAsDouble() > 0) kinds.add("others.give");
                    if (r.get("recipes") instanceof JsonArray rs && !rs.isEmpty()) kinds.add("others.give");
                    // Its function runs as the player who earns it, as a tick or load function runs (review of #542).
                    if (ua.zentix.almighty.platform.JsonFields.string(r, "function") instanceof String fn) {
                        runs.computeIfAbsent("reward", k -> new LinkedHashSet<>()).add(fn);
                    }
                }
            } else if ((folder.equals("function") || folder.equals("functions")) && path.endsWith(".mcfunction")) {
                function(server, effects, source, text, kinds, budget);
            } else if (folder.equals("tags") && seg[1].equals("minecraft") && (seg[3].startsWith("function/") || seg[3].startsWith("functions/"))) {
                String tag = seg[3].substring(seg[3].indexOf('/') + 1);
                if (tag.equals("tick.json") || tag.equals("load.json")) {
                    String when = tag.substring(0, tag.length() - ".json".length());
                    if (json instanceof JsonObject o && o.get("values") instanceof JsonArray values) {
                        for (JsonElement v : values) {
                            String id = v.isJsonPrimitive() ? v.getAsString() : v instanceof JsonObject vo ? ua.zentix.almighty.platform.JsonFields.string(vo, "id") : null;
                            if (id != null) runs.computeIfAbsent(when, k -> new LinkedHashSet<>()).add(id);
                        }
                    }
                }
            }
            if (!kinds.isEmpty()) byFile.put(path, kinds);
        }
        JsonObject out = new JsonObject();
        Set<String> all = new java.util.TreeSet<>();
        byFile.values().forEach(all::addAll);
        JsonArray k = new JsonArray();
        all.forEach(k::add);
        out.add("kinds", k);
        JsonObject perFile = new JsonObject();
        byFile.forEach((p, s) -> {
            JsonArray a = new JsonArray();
            s.forEach(a::add);
            perFile.add(p, a);
        });
        out.add("files", perFile);
        JsonObject r = new JsonObject();
        runs.forEach((when, ids) -> {
            JsonArray a = new JsonArray();
            ids.forEach(a::add);
            r.add(when, a);
        });
        out.add("runs", r);
        if (budget.cut) out.addProperty("cut_short", "past " + MAX_LINES + " function lines or " + BUDGET_NANOS / 1_000_000
                + " ms of the server thread: the rest is content.unchecked");
        return out;
    }

    private static void recipe(MinecraftServer server, JsonElement json, Set<String> kinds) {
        if (!(json instanceof JsonObject o)) return;
        JsonElement result = o.get("result");
        if (result == null) return;
        JsonObject stack;
        if (result.isJsonPrimitive()) {
            stack = new JsonObject();
            stack.addProperty("id", result.getAsString());
        } else if (result instanceof JsonObject ro) {
            stack = ro.deepCopy();
            // 1.20-style results name the item "item"; vanilla's codec reads "id".
            if (!stack.has("id") && stack.has("item")) stack.add("id", stack.remove("item"));
        } else {
            return;
        }
        if (!stack.has("count")) stack.addProperty("count", 1);
        item(server, stack, "recipe result", kinds);
    }

    /**
     * The content kinds a loot table, function or modifier carries (G104: an inline {@code item modify} function in a
     * command is read as a pack's): custom-writing functions, the items its entries or {@code set_item} name.
     */
    public static Set<String> lootKinds(MinecraftServer server, JsonElement e) {
        Set<String> kinds = new java.util.LinkedHashSet<>();
        loot(server, e, kinds, 0);
        return kinds;
    }

    /** The path of vanilla's id under {@code key}, as the game reads one ({@code x}, {@code minecraft:x}, {@code :x}); "" for any other. */
    public static String vanilla(JsonObject o, String key) {
        String id = ua.zentix.almighty.platform.JsonFields.string(o, key);
        var at = id == null ? null : net.minecraft.resources.ResourceLocation.tryParse(id);
        return at != null && at.getNamespace().equals("minecraft") ? at.getPath() : "";
    }

    /**
     * Whether {@code e} makes an explorer map, anywhere in it (#890): it searches ring by ring on the tick until it finds
     * its structure. Measured on 1.21.1 for one that is not there (spacing 32): 0.6 s at a search_radius of 2, 4 s at 10,
     * 16 s at 20, and past the watchdog's minute at 50, the game's default; so no radius is safe.
     */
    public static boolean searches(JsonElement e) {
        if (e instanceof JsonArray a) {
            for (JsonElement x : a) if (searches(x)) return true;
            return false;
        }
        if (!(e instanceof JsonObject o)) return false;
        if (vanilla(o, "function").equals("exploration_map") || vanilla(o, "type").equals("exploration_map")) return true;
        for (var x : o.entrySet()) if (searches(x.getValue())) return true;
        return false;
    }

    private static void loot(MinecraftServer server, JsonElement e, Set<String> kinds, int depth) {
        if (e == null || depth > 64) return;
        if (e instanceof JsonArray a) {
            for (JsonElement x : a) loot(server, x, kinds, depth + 1);
            return;
        }
        if (!(e instanceof JsonObject o)) return;
        // A function is named by "function" (up to 26.1.2) or "type" (from 26.3); the game ignores the other key.
        String type = vanilla(o, "type"), function = vanilla(o, "function");
        if (CUSTOM_FUNCTIONS.contains(function) || CUSTOM_FUNCTIONS.contains(type)) kinds.add(ContentLimits.ITEMS_CUSTOM);
        // set_item turns the stack into another item: that item is checked as an entry's is.
        if ((function.equals("set_item") || type.equals("set_item")) && ua.zentix.almighty.platform.JsonFields.string(o, "item") instanceof String it) {
            JsonObject stack = new JsonObject();
            stack.addProperty("id", it);
            stack.addProperty("count", 1);
            item(server, stack, "set_item", kinds);
        }
        if (type.equals("item") && ua.zentix.almighty.platform.JsonFields.string(o, "name") instanceof String n) {
            JsonObject stack = new JsonObject();
            stack.addProperty("id", n);
            stack.addProperty("count", 1);
            item(server, stack, "loot entry", kinds);
        }
        for (var x : o.entrySet()) loot(server, x.getValue(), kinds, depth + 1);
    }

    /** The item as vanilla decodes it, then every content kind it has (an item that does not decode: unchecked). */
    private static void item(MinecraftServer server, JsonObject json, String what, Set<String> kinds) {
        var ops = server.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
        var decoded = ItemStack.CODEC.parse(ops, json).result();
        if (decoded.isEmpty()) {
            // An item of a mod not installed, or a format the codec does not read: nothing can be checked first.
            kinds.add(ContentLimits.UNCHECKED);
            return;
        }
        ItemStack stack = decoded.get();
        var c = ContentLimits.collect(() -> {
            try {
                ContentLimits.item(server, what + " " + json.get("id").getAsString(), stack);
                return true;
            } catch (RpcException e) {
                return false;
            }
        });
        kinds.addAll(c.found().keySet());
        if (!c.value()) kinds.add(ContentLimits.UNCHECKED);
    }

    /**
     * A bound on one classification, which runs on the server thread: a pack may hold 1 MB of function text. Past it
     * the rest is {@code content.unchecked} (nothing can be said of it first), never a stalled tick.
     */
    static final int MAX_LINES = 2048;
    static final long BUDGET_NANOS = 50_000_000L;

    private static final class Budget {
        final ua.zentix.almighty.work.Budget time;
        int lines;
        boolean cut;

        Budget(java.util.function.LongSupplier nanos) {
            this.time = new ua.zentix.almighty.work.Budget(nanos, BUDGET_NANOS);
        }

        boolean spent() {
            if (++lines > MAX_LINES || !time.left()) cut = true;
            return cut;
        }
    }

    private static void function(MinecraftServer server, Effects effects, CommandSourceStack source, String text, Set<String> kinds,
                                 Budget budget) {
        var table = effects.table();
        for (String raw : ua.zentix.almighty.policy.FunctionLines.of(text)) {
            String line = ua.zentix.almighty.policy.FunctionLines.command(raw);
            if (line == null) continue;
            if (ua.zentix.almighty.policy.FunctionLines.macro(line)) {
                kinds.add(ContentLimits.UNCHECKED);
                continue;
            }
            if (budget.spent()) {
                kinds.add(ContentLimits.UNCHECKED);
                break;
            }
            Effect e = effects.read(source, List.of(line), null).get(0);
            kinds.addAll(e.content().keySet());
            // Refused below the owner whatever rights there are (text the server never sends, too many forks, an argument
            // past its table's cap): only the owner's to install.
            if (e.refusal() != null) kinds.add(ContentLimits.UNCHECKED);
            if (e.kind() != null) kinds.add(e.kind());
            kinds.addAll(e.also());
            // Whom a selector matches depends on who is online when the pack is written (with nobody on, "kill @a" reads
            // as the source's own): a pack runs later, for whoever is there, so every kind its table entry names for any
            // target counts (review of E6.4).
            var match = e.path() == null ? null : table.lookup(e.path());
            if (match != null) {
                if (match.entry().kind() != null) kinds.add(match.entry().kind());
                kinds.addAll(match.entry().byTarget().values());
            }
            // D4: what a pack's functions do is never recorded by the journal (they run on the tick, not as the GM's own
            // operation), so a line that changes anything, for any target it may meet when it runs, is principle 5's:
            // the row undoable.none, which the owner decides. Only reads and chat are not.
            java.util.Set<String> its = new java.util.HashSet<>(e.kinds());
            if (e.kind() != null) its.add(e.kind());
            if (match != null) {
                if (match.entry().kind() != null) its.add(match.entry().kind());
                its.addAll(match.entry().byTarget().values());
            }
            if (its.stream().anyMatch(k -> !ua.zentix.almighty.policy.effect.EffectTable.readLike(k) && !k.equals(Effect.UNRESTORABLE))) {
                kinds.add(Effect.UNRESTORABLE);
            }
        }
    }

    private static JsonElement json(String text) {
        try {
            return JsonParser.parseString(text);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
