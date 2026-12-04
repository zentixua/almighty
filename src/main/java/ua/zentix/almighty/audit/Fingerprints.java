package ua.zentix.almighty.audit;

/**
 * What a container or an entity holds, as a hash the journal keeps beside a change (a container a build write left,
 * record type 8; what a summoned entity held, record type 7): an undo reverts such a thing only while its fingerprint
 * is still what the change left, so nothing a player put in since is destroyed.
 */
public final class Fingerprints {
    private Fingerprints() {}

    /**
     * What a container holds, as record type 8 keeps it ({@link Journal.Change#left}): 0 when empty, else a hash of every
     * slot's item, components and count (never 0).
     */
    public static int contents(net.minecraft.world.Container box) {
        if (box.isEmpty()) return 0;
        int h = 1;
        for (int i = 0; i < box.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack stack = box.getItem(i);
            h = 31 * h + (stack.isEmpty() ? 0 : net.minecraft.world.item.ItemStack.hashItemAndComponents(stack) * 31 + stack.getCount());
        }
        return h == 0 ? 1 : h;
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
     * the donkey, and discarding it would destroy their items.
     */
    public static int held(net.minecraft.world.entity.Entity e) {
        int h = 1;
        for (int slot : entitySlots()) {
            net.minecraft.world.entity.SlotAccess a = e.getSlot(slot);
            net.minecraft.world.item.ItemStack st = a == null ? net.minecraft.world.item.ItemStack.EMPTY : a.get();
            h = 31 * h + (st.isEmpty() ? 0 : net.minecraft.world.item.ItemStack.hashItemAndComponents(st) * 31 + st.getCount());
        }
        return h;
    }
}
