package ua.zentix.almighty.neoforge;

import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** {@link GameEvents} over {@link NeoForge#EVENT_BUS} and FML scan data ({@link EventTypes}). */
final class NeoForgeEvents implements GameEvents {
    @Override
    public Command command(Object event) {
        //? if >=26.4 {
        /*return event instanceof net.neoforged.neoforge.event.CommandEvent c ? new Command(c.getExecutionContext(), c.getParseResults().commandString()) : null;
        *///?} else {
        return event instanceof net.neoforged.neoforge.event.CommandEvent c
                ? new Command(c.getParseResults().getContext().getSource(), c.getParseResults().getReader().getString()) : null;
        //?}
    }

    private final IEventBus bus = NeoForge.EVENT_BUS;

    @Override
    public Found resolve(String name) throws RpcException {
        return EventTypes.resolve(name);
    }

    @Override
    public List<Map<String, Object>> search(String query, int limit) {
        return EventTypes.search(query, limit);
    }

    @Override
    public Map<String, String> all() {
        return EventTypes.all();
    }

    @Override
    public java.util.Set<String> fields(Found event) {
        return net.neoforged.neoforge.event.CommandEvent.class.isAssignableFrom(event.type()) ? java.util.Set.of("command")
                : ua.zentix.almighty.script.Json.properties(event.type());
    }

    @Override
    public boolean subtypeHas(Found event, String property) {
        return EventTypes.below(event.type()).anyMatch(t -> ua.zentix.almighty.script.Json.properties(t).contains(property));
    }

    @Override
    public Object subscribe(Found event, Priority priority, boolean receiveCanceled, Consumer<Object> listener) {
        return add(event.type().asSubclass(Event.class), EventPriority.valueOf(priority.name()), receiveCanceled, listener);
    }

    private <T extends Event> Consumer<T> add(Class<T> type, EventPriority priority, boolean receiveCanceled, Consumer<Object> listener) {
        Consumer<T> c = listener::accept;
        bus.addListener(priority, receiveCanceled, type, c);
        return c;
    }

    @Override
    public void unsubscribe(Object handle) {
        bus.unregister(handle);
    }

    @Override
    public boolean cancellable(Object event) {
        return event instanceof ICancellableEvent;
    }

    @Override
    public void cancel(Object event) {
        ((ICancellableEvent) event).setCanceled(true);
    }

    @Override
    public boolean plain(Object value) {
        //? if <26.1 {
        if (value instanceof net.neoforged.neoforge.common.EffectCure) return true;
        //?}
        return value instanceof net.neoforged.neoforge.common.util.BlockSnapshot s && s.getTag() == null
                || value instanceof net.neoforged.neoforge.common.ItemAbility;
    }

    @Override
    public boolean isEvent(Object value) {
        return value instanceof Event;
    }

    @Override
    public Class<?> base() {
        return Event.class;
    }

    @Override
    public Place place(Object e) {
        // An interaction's place is the block it targets, not where the player stands.
        if (e instanceof PlayerInteractEvent pi && pi.getLevel() instanceof ServerLevel l) return new Place(l, pi.getPos());
        if (e instanceof BlockEvent b && b.getLevel() instanceof ServerLevel l) return new Place(l, b.getPos());
        if (e instanceof ContainerClickEvent c) return c.getPos() != null && c.getEntity().level() instanceof ServerLevel l ? new Place(l, c.getPos()) : null;
        if (e instanceof ExplosionEvent x && x.getLevel() instanceof ServerLevel l) return new Place(l, net.minecraft.core.BlockPos.containing(x.getExplosion().center()));
        // An attack's place is its target. Any other player event is about the acting player, whose position is
        // not a place (as on Fabric): a cancel there would follow the player into any claim.
        if (e instanceof net.neoforged.neoforge.event.entity.player.AttackEntityEvent a) {
            return a.getTarget() != null && a.getTarget().level() instanceof ServerLevel l ? new Place(l, a.getTarget().blockPosition()) : null;
        }
        if (e instanceof net.neoforged.neoforge.event.entity.player.PlayerEvent) return null;
        if (e instanceof EntityEvent ee && ee.getEntity() != null && ee.getEntity().level() instanceof ServerLevel l) {
            return new Place(l, ee.getEntity().blockPosition());
        }
        return null;
    }

    @Override
    public Place actor(Object e) {
        if (e instanceof net.neoforged.neoforge.event.entity.player.PlayerEvent pe && pe.getEntity() != null
                && pe.getEntity().level() instanceof ServerLevel l) {
            return new Place(l, pe.getEntity().blockPosition());
        }
        //? if >=26.1 {
        /*if (e instanceof net.neoforged.neoforge.event.entity.player.CustomClickActionEvent ce && ce.getPlayer() != null) {
            return new Place(ce.getPlayer().level(), ce.getPlayer().blockPosition());
        }
        *///?}
        return null;
    }

    @Override
    public net.minecraft.world.entity.player.Player player(Object e) {
        if (e instanceof net.neoforged.neoforge.event.entity.player.PlayerEvent pe) return pe.getEntity();
        //? if >=26.1 {
        /*if (e instanceof net.neoforged.neoforge.event.entity.player.CustomClickActionEvent ce) return ce.getPlayer();
        if (e instanceof net.neoforged.neoforge.event.level.block.BreakBlockEvent be) return be.getPlayer();
        *///?} else {
        if (e instanceof BlockEvent.BreakEvent be) return be.getPlayer();
        //?}
        if (e instanceof BlockEvent.EntityPlaceEvent pe && pe.getEntity() instanceof net.minecraft.world.entity.player.Player p) return p;
        return null;
    }

    @Override
    public boolean click(Object e) {
        //? if >=26.1 {
        /*if (e instanceof net.neoforged.neoforge.event.entity.player.CustomClickActionEvent) return true;
        *///?}
        return e instanceof ContainerClickEvent;
    }

    @Override
    public boolean joins(Object e) {
        return e instanceof net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;
    }

    @Override
    public boolean placed(Class<?> type) {
        if (type == ContainerClickEvent.class || PlayerInteractEvent.class.isAssignableFrom(type) || BlockEvent.class.isAssignableFrom(type)
                || ExplosionEvent.class.isAssignableFrom(type)
                || net.neoforged.neoforge.event.entity.player.AttackEntityEvent.class.isAssignableFrom(type)) return true;
        return EntityEvent.class.isAssignableFrom(type) && !net.neoforged.neoforge.event.entity.player.PlayerEvent.class.isAssignableFrom(type);
    }
}
