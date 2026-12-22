package ua.zentix.almighty.compat.ledger;

import com.github.quiltservertools.ledger.Ledger;
import com.github.quiltservertools.ledger.actions.ActionType;
import com.github.quiltservertools.ledger.actionutils.ActionSearchParams;
import com.github.quiltservertools.ledger.utility.Negatable;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.WorldHistory;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Ledger (Fabric) and Neo-Ledger, its NeoForge port with the same mod id and the same {@code LedgerApi}, which is all
 * this class uses.
 */
public final class LedgerHistory implements WorldHistory.Source {
    public static final String MOD_ID = "ledger";

    @Override
    public String name() {
        return "Ledger";
    }

    @Override
    public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
        return Ledger.getApi().searchActions(params(q), page).thenApply(r ->
                new WorldHistory.Page(r.getActions().stream().map(LedgerHistory::row).toList(), r.getPage(), r.getPages()));
    }

    /** No filter on action kinds: the logger answers nothing at all when one of them was never logged yet. */
    private static ActionSearchParams params(WorldHistory.Query q) {
        Set<Negatable<ResourceLocation>> worlds = new HashSet<>(Set.of(Negatable.allow(ResourceLocation.parse(q.dim()))));
        Set<Negatable<UUID>> players = q.player() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.player())));
        Set<Negatable<String>> sources = q.source() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.source())));
        return new ActionSearchParams(BoundingBox.fromCorners(q.from(), q.to()), q.until(), q.since(), null, null, null, sources, players, worlds);
    }

    private static WorldHistory.Row row(ActionType a) {
        String action = a.getIdentifier();
        String object = a.getObjectIdentifier().toString(), old = a.getOldObjectIdentifier().toString();
        boolean broken = action.equals("block-break");
        var who = a.getSourceProfile();
        return new WorldHistory.Row(a.getTimestamp(), action, who == null ? null : Mc.id(who), who == null ? null : Mc.name(who),
                a.getSourceName(), a.getPos(), broken ? old : object,
                action.startsWith("block-") && !broken && !old.equals(object) && !old.equals("minecraft:air") ? old : null,
                action.startsWith("item-") ? count(a.getExtraData()) : 1, a.getRolledBack());
    }

    /** How many items a row moved: its data is the item stack as SNBT. */
    private static int count(String snbt) {
        if (snbt == null || snbt.isEmpty()) return 1;
        try {
            //? if >=26.1 {
            /*return TagParser.parseCompoundFully(snbt).getIntOr("count", 1);
            *///?} else {
            CompoundTag stack = TagParser.parseTag(snbt);
            return stack.contains("count") ? stack.getInt("count") : 1;
            //?}
        } catch (CommandSyntaxException e) {
            return 1;
        }
    }
}
