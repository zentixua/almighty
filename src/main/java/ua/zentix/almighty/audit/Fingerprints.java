package ua.zentix.almighty.audit;

import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

/**
 * What a container or an entity holds, as a hash the journal keeps beside a change (a container a build write left,
 * record type 8; what a summoned entity held, record type 7): an undo reverts such a thing only while its fingerprint
 * is still what the change left, so nothing a player put in since is destroyed.
 */
public final class Fingerprints {
    private Fingerprints() {}

    /**
     * What a container holds, as record type 8 keeps it ({@link Journal.Change#left}): 0 when empty, else a hash of every
     * slot's item, components and count (never 0); of one nobody has opened, its loot table and seed. Vanilla rolls the loot
     * at any look into the container ({@code isEmpty} too), so that is asked first: a journal's look must not open it.
     */
    public static int contents(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.world.Container box) {
        if (box instanceof net.minecraft.world.RandomizableContainer r && r.getLootTable() != null) return unrolled(r.getLootTable(), r.getLootTableSeed());
        if (box.isEmpty()) return 0;
        int h = 1;
        for (int i = 0; i < box.getContainerSize(); i++) {
            h = 31 * h + stack(registries, box.getItem(i));
        }
        return h == 0 ? 1 : h;
    }

    /** Loot still to roll, never 0: the same after a restart, so by the table's name. */
    private static int unrolled(net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> table, long seed) {
        int h = 31 * Mc.id(table).toString().hashCode() + Long.hashCode(seed);
        return h == 0 ? 1 : h;
    }

    /**
     * One stack, from its id and its components as they are saved: the same after a restart. Vanilla's {@code
     * hashItemAndComponents} is not (it hashes the item and component type objects themselves), so an undo after a restart
     * took every filled container for one someone had changed.
     */
    static int stack(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) return 0;
        int components = net.minecraft.core.component.DataComponentPatch.CODEC
                .encodeStart(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), stack.getComponentsPatch())
                .result().map(Object::hashCode).orElse(0);
        return (31 * net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().hashCode() + components) * 31 + stack.getCount();
    }

    /** Every slot {@code /item} can reach on an entity (vanilla's own slot names), but a player's ender chest and cursor. */
    private static volatile int[] entitySlots;

    private static int[] entitySlots() {
        int[] s = entitySlots;
        if (s != null) return s;
        java.util.TreeSet<Integer> all = new java.util.TreeSet<>();
        net.minecraft.world.inventory.SlotRanges.singleSlotNames().filter(n -> !n.startsWith("enderchest.") && !n.startsWith("player."))
                .forEach(n -> all.addAll(net.minecraft.world.inventory.SlotRanges.nameToIds(n).slots()));
        s = all.stream().mapToInt(Integer::intValue).toArray();
        entitySlots = s;
        return s;
    }

    /**
     * A fingerprint of the items an entity holds (equipment, a frame's item, a horse's saddle and chest, a villager's
     * inventory, a minecart's contents), through vanilla's slot access ({@code Entity.getSlot}, as {@code /item}).
     * An undo leaves a summoned entity whose fingerprint changed since: a player dressed the armour stand or loaded
     * the donkey, and discarding it would destroy their items. An item's wear is left out: a zombie's helmet burns away by
     * itself. The owner counts too: a horse is tamed by riding it, some time after the player's click ({@link #TOUCHED}).
     */
    public static int held(net.minecraft.world.entity.Entity e) {
        // A chest minecart or boat nobody has opened: a look into its slots would roll its loot (contents).
        if (e instanceof net.minecraft.world.entity.vehicle.ContainerEntity box) {
            //? if >=26.1 {
            /*var table = box.getContainerLootTable();
            long seed = box.getContainerLootTableSeed();
            *///?} else {
            var table = box.getLootTable();
            long seed = box.getLootTableSeed();
            //?}
            if (table != null) return unrolled(table, seed);
        }
        int h = 1;
        for (int slot : entitySlots()) {
            net.minecraft.world.entity.SlotAccess a = e.getSlot(slot);
            net.minecraft.world.item.ItemStack st = a == null ? net.minecraft.world.item.ItemStack.EMPTY : a.get();
            if (st.isDamaged()) {
                st = st.copy();
                st.setDamageValue(0);
            }
            h = 31 * h + stack(e.registryAccess(), st);
        }
        return e instanceof net.minecraft.world.entity.OwnableEntity o ? 31 * h + java.util.Objects.hashCode(Mc.ownerId(o)) : h;
    }

    /**
     * On a summoned entity a player's click changed (#575): a vanilla scoreboard tag, saved with the entity like
     * {@link Journal#summonTag} beside it.
     */
    public static final String TOUCHED = "almighty.touched";

    /**
     * Whether people changed a summoned entity since: a player's click changed it ({@link #touching}), or it holds other
     * items or has another owner than {@code held}. What a mob does by living (it walks, ages, burns, grows wool, picks a
     * target) is neither, so an undo still removes it.
     */
    public static boolean changed(net.minecraft.world.entity.Entity e, int held) {
        return Mc.tags(e).contains(TOUCHED) || held(e) != held;
    }

    /**
     * Run a player's click on an entity and mark a summoned one it changed. Its whole saved data is compared right before
     * and right after the click, within one tick, so only the click is seen, whatever it did and to whatever mob: a name
     * tag, a dye, shears, a lead, a saddle, food, a pet told to sit, a mod's own item or mob.
     */
    public static <T> T touching(net.minecraft.world.entity.Entity e, java.util.function.Supplier<T> click) {
        GmServer gm = e.level().getServer() == null ? null : GmServer.of(e.level().getServer());
        // Whose a named summon is rests on the journal's list, not on tags a command can fill up, write or remove.
        boolean listed = gm != null && gm.journal().lists(e.getUUID());
        if (!listed && (Mc.tags(e).stream().noneMatch(t -> t.startsWith(Journal.SUMMON_TAG)) || Mc.tags(e).contains(TOUCHED))) return click.get();
        var before = Mc.savedData(e);
        T out = click.get();
        if (!e.isRemoved() && !before.equals(Mc.savedData(e))) {
            e.addTag(TOUCHED);
            if (listed) gm.journal().unlist(e.getUUID());
        }
        return out;
    }
}
