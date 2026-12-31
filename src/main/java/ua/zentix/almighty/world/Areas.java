package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
//? if >=26.1 {
/*import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.TicketStorage;
import ua.zentix.almighty.Almighty;
*///?} else {
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.util.SortedArraySet;

import java.lang.reflect.Field;
//?}
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chunks held by the game master for building, undo and prepared areas ({@code area.prepare}). Each lease is a
 * chunk rectangle with a one-chunk neighbor ring: block writes read neighbors (neighbor shapes, neighbor updates,
 * Sable up to two blocks away), and a neighboring chunk that is not full would load synchronously.
 *
 * <p>Each chunk gets a vanilla radius-0 region ticket ({@code ServerChunkCache.addRegionTicket}) at level 33:
 * the chunk becomes full ({@code getChunkNow}) without ticking blocks, block entities or entities (level 33 is also
 * below ticking in {@code TickingTracker}); generation and disk reads run in the background. A radius above 0 would
 * start ticking immediately without ready neighbors. The entry point is shared by mod tickets: mods managing their
 * own chunks refuse tickets there (Sable rejects tickets on ship plots: it inserts and removes their holders in
 * vanilla's chunk map itself; a vanilla ticket bypassing that entry point, {@code DistanceManager.addTicket}, starts
 * generation there, and the generation task cannot find a holder removed by Sable: NPE in
 * {@code ChunkMap.acquireGeneration}, stopping the server). Ticket acceptance is visible only in vanilla's ticket
 * queue ({@code DistanceManager.tickets}, read-only): a lease remembers a chunk without its ticket as refused and
 * does not remove the ticket there. Removing a nonexistent ticket still recalculates the chunk's ticket level
 * ({@code DistanceManager.removeTicket}), which would unload the ship holder that tickets do not retain.
 * A lease cannot await a refused, unready chunk: jobs refuse immediately ({@link Lease#refusal}).
 * NeoForge's {@code TicketController.forceChunk} loads chunks synchronously. Identical vanilla tickets merge, so
 * leases are counted here: the first lease adds the chunk ticket, and the release queue removes it after the last.
 *
 * <p>Release at most {@value #RELEASE_PER_TICK} chunks per tick: vanilla unloads over 2000 holders at once in a
 * single tick (Incoming salvo shutdown: a 6.8 s tick). Server shutdown removes everything immediately
 * ({@link #releaseAll}) in {@code ServerStoppingEvent}, before Incoming's {@code StopDrain}; otherwise it would
 * wait for generation under GM tickets. Server thread only.
 *
 * <p>26.x: the same ticket is a registered ticket type ({@code TICKET}, registered by the loader as
 * {@code TICKET_ID}) that only loads: no {@code FLAG_SIMULATION} (the chunk does not tick), no {@code FLAG_PERSIST}
 * (it is not saved with the level's {@code TicketStorage}), no timeout; radius 0 is level 33 as before
 * ({@code ServerChunkCache.addTicketWithRadius}). Acceptance is read from the level's {@code TicketStorage}
 * ({@code getTickets}, public).
 */
public final class Areas {
    //? if >=26.1 {
    /*// The loading-only ticket type; the loader registers it under TICKET_ID before the game freezes registries.
    public static final TicketType TICKET = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
    public static final ResourceLocation TICKET_ID = ResourceLocation.fromNamespaceAndPath(Almighty.ID, "area");
    *///?} else {
    private static final TicketType<Long> TICKET = TicketType.create("almighty", Long::compare);
    //?}
    /** Region ticket radius: 0 means level 33, a full chunk without ticking. */
    private static final int RADIUS = 0;
    private static final Logger LOG = LogUtils.getLogger();
    //? if <26.1 {
    /** Vanilla ticket queue; if the field is unavailable, every ticket is considered accepted (refusals are not checked). */
    private static final Field TICKETS = ticketsField();
    //?}
    static final int RELEASE_PER_TICK = 64;
    /**
     * A prepared area nobody has used for this long gives its chunks to work that finds too few left: as long as an area is
     * held by default ({@code area.prepare ttl_seconds}).
     */
    static final long IDLE_TICKS = 300 * 20L;
    /** Neighbor ring around the lease rectangle, in chunks. */
    static final int MARGIN = 1;

    /** Lease: chunk rectangle with a ring. Expiry is a server tick; {@link Long#MAX_VALUE} means until released. */
    public final class Lease {
        private final long id;
        private final ServerLevel level;
        private String owner;
        private final int minX, minZ, maxX, maxZ;
        private long expires;
        /** When the game master's work last read or wrote in it, or it was made (server tick). */
        private long used = now;
        private boolean released;

        private Lease(long id, ServerLevel level, String owner, int minX, int minZ, int maxX, int maxZ, long expires) {
            this.id = id;
            this.level = level;
            this.owner = owner;
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.expires = expires;
        }

        public long id() {
            return id;
        }

        public int chunks() {
            return (maxX - minX + 1) * (maxZ - minZ + 1);
        }

        /** How many leased chunks (including the ring) are already full. */
        public int ready() {
            int n = 0;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (level.getChunkSource().getChunkNow(x, z) != null) n++;
                }
            }
            return n;
        }

        /** The chunk last found missing: asked first, so that asking again and again while they load costs one look. */
        private int missing;

        public boolean isReady() {
            int wide = maxX - minX + 1, all = chunks();
            for (int i = 0; i < all; i++) {
                int at = (missing + i) % all;
                if (level.getChunkSource().getChunkNow(minX + at % wide, minZ + at / wide) == null) {
                    missing = at;
                    return false;
                }
            }
            return true;
        }

        /** Whether the entities of every leased chunk are there too: vanilla loads them apart from its blocks, some ticks later. */
        public boolean hasEntities() {
            for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++) if (!level.areEntitiesLoaded(Mc.chunkKey(x, z))) return false;
            return true;
        }

        /** How many leased chunks refused the ticket (managed by another mod). */
        public int refused() {
            return count(false);
        }

        /** Why the lease cannot await its chunks (refused and unready), or {@code null}. */
        public String refusal() {
            int n = count(true);
            if (n == 0) return null;
            return n + " of " + chunks() + " chunks (with the ring of neighbours) refuse loading because another mod manages them"
                    + " (for example, a ship plot): a job will not wait for them; use commands there, in chunks that are already loaded";
        }

        private int count(boolean unready) {
            LongOpenHashSet set = refused.get(level);
            if (set == null || set.isEmpty()) return 0;
            int n = 0;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (set.contains(Mc.chunkKey(x, z)) && !(unready && level.getChunkSource().getChunkNow(x, z) != null)) n++;
                }
            }
            return n;
        }

        /** Lease owner in the {@code areas} list. */
        public void owner(String owner) {
            this.owner = owner;
        }

        public String ownerName() {
            return owner;
        }

        /** The agent that prepared this area ({@code area.prepare}); null for a build's, a bot's or an undo's lease. */
        private String agent;

        public void agent(String agent) {
            this.agent = agent;
        }

        public String agent() {
            return agent;
        }

        /** The scope its {@code area.prepare} joined ({@code scope/Scopes}): a stop of it releases the area. */
        private String scope;

        public void scope(String scope) {
            this.scope = scope;
        }

        public String scope() {
            return scope;
        }

        public boolean released() {
            return released;
        }

        /** How long nobody has used it, in ticks. */
        public long idle() {
            return now - used;
        }

        private boolean givesWay() {
            return agent != null && idle() >= IDLE_TICKS;
        }

        private boolean meets(ServerLevel l, int x1, int z1, int x2, int z2) {
            return l == level && x1 <= maxX && x2 >= minX && z1 <= maxZ && z2 >= minZ;
        }

        public void release() {
            Areas.this.release(this);
        }

        public JsonObject describe() {
            JsonObject out = new JsonObject();
            out.addProperty("id", id);
            out.addProperty("owner", owner);
            if (scope != null) out.addProperty("scope", scope);
            out.addProperty("dimension", Mc.id(level.dimension()).toString());
            out.add("chunk_from", Observe.ints(minX + MARGIN, minZ + MARGIN));
            out.add("chunk_to", Observe.ints(maxX - MARGIN, maxZ - MARGIN));
            out.addProperty("chunks", chunks());
            out.addProperty("ready", ready());
            int no = refused();
            if (no > 0) out.addProperty("refused", no);
            String refusal = refusal();
            if (refusal != null) out.addProperty("refusal", refusal);
            if (expires != Long.MAX_VALUE) out.addProperty("expires_in_ticks", Math.max(0, expires - now));
            if (agent != null) out.addProperty("unused_s", idle() / 20);
            return out;
        }
    }

    private final int maxChunks;
    private final Map<ServerLevel, Long2IntOpenHashMap> refs = new HashMap<>();
    /** Chunks without leases whose tickets remain, in release order. */
    private final Map<ServerLevel, LongLinkedOpenHashSet> releasing = new HashMap<>();
    /** Leased chunks where tickets were refused: do not remove them. */
    private final Map<ServerLevel, LongOpenHashSet> refused = new HashMap<>();
    private final Map<Long, Lease> leases = new LinkedHashMap<>();
    private long nextId = 1;
    private long now;
    /** Hears of each prepared area that gave way ({@link #makeRoom}). */
    private java.util.function.Consumer<Lease> gaveWay = l -> { };

    public void gaveWay(java.util.function.Consumer<Lease> listener) {
        gaveWay = listener;
    }

    /** The game master's work reads or writes blocks {@code [x1..x2] x [z1..z2]} (any order): the areas there are in use. */
    public void used(ServerLevel level, int x1, int z1, int x2, int z2) {
        int minX = Math.min(x1, x2) >> 4, maxX = Math.max(x1, x2) >> 4, minZ = Math.min(z1, z2) >> 4, maxZ = Math.max(z1, z2) >> 4;
        for (Lease l : leases.values()) if (l.meets(level, minX, minZ, maxX, maxZ)) l.used = now;
    }

    public Areas(int maxChunks) {
        this.maxChunks = maxChunks;
    }

    /**
     * Acquire chunks containing blocks {@code [x1..x2] x [z1..z2]}, with a neighbor ring. Duration is in ticks;
     * {@code 0} means until released.
     */
    public Lease acquire(ServerLevel level, String owner, int x1, int z1, int x2, int z2, long ttlTicks) throws RpcException {
        int minX = (Math.min(x1, x2) >> 4) - MARGIN, maxX = (Math.max(x1, x2) >> 4) + MARGIN;
        int minZ = (Math.min(z1, z2) >> 4) - MARGIN, maxZ = (Math.max(z1, z2) >> 4) + MARGIN;
        long area = (long) (maxX - minX + 1) * (maxZ - minZ + 1);
        used(level, x1, z1, x2, z2);
        Long2IntOpenHashMap counts = refs.computeIfAbsent(level, l -> new Long2IntOpenHashMap());
        long fresh = area > maxChunks ? area : fresh(counts, minX, minZ, maxX, maxZ);
        if (area > maxChunks || held() + fresh > maxChunks && !makeRoom(level, minX, minZ, maxX, maxZ)) {
            throw RpcException.conflict("The game master holds " + held() + " chunks and asks for " + fresh
                    + " more (with the ring of neighbours); the limit is " + maxChunks + ", and the prepared areas unused for " + IDLE_TICKS / 1200 + " minutes do not make room enough: release areas nobody needs any more (area.release; area {action: \"list\"} says whose each is) or take a smaller one");
        }
        LongLinkedOpenHashSet queue = releasing.computeIfAbsent(level, l -> new LongLinkedOpenHashSet());
        LongOpenHashSet no = refused.computeIfAbsent(level, l -> new LongOpenHashSet());
        ServerChunkCache chunks = level.getChunkSource();
        //? if >=26.1 {
        /*TicketStorage tickets = chunks.getDataStorage().get(TicketStorage.TYPE);
        *///?} else {
        Long2ObjectMap<SortedArraySet<Ticket<?>>> tickets = TICKETS == null ? null : tickets(chunks);
        //?}
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                long chunk = Mc.chunkKey(x, z);
                int before = counts.addTo(chunk, 1);
                // The ticket still exists if the chunk was waiting for release.
                if (before == 0 && !queue.remove(chunk)) {
                    add(chunks, chunk, RADIUS);
                    //? if >=26.1 {
                    /*if (tickets != null && !has(tickets.getTickets(chunk))) no.add(chunk);
                    *///?} else {
                    if (tickets != null && !has(tickets.get(chunk))) no.add(chunk);
                    //?}
                }
            }
        }
        Lease lease = new Lease(nextId++, level, owner, minX, minZ, maxX, maxZ,
                ttlTicks <= 0 ? Long.MAX_VALUE : now + ttlTicks);
        leases.put(lease.id, lease);
        return lease;
    }

    /** How many chunks of a rectangle no lease holds yet. */
    private static long fresh(Long2IntOpenHashMap counts, int minX, int minZ, int maxX, int maxZ) {
        long n = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) if (!counts.containsKey(Mc.chunkKey(x, z))) n++;
        }
        return n;
    }

    /**
     * Room for these chunks from the prepared areas nobody uses ({@link #IDLE_TICKS}), the longest unused first and no more than it
     * takes: what is held and not used gives way to what is wanted, whoever holds it. False, with nothing released, when all of them would
     * not be enough. Each one's owner is told.
     */
    private boolean makeRoom(ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
        List<Lease> idle = leases.values().stream().filter(Lease::givesWay).sorted(java.util.Comparator.comparingLong(l -> l.used)).toList();
        if (idle.isEmpty()) return false;
        Map<ServerLevel, LongOpenHashSet> stay = new HashMap<>();
        for (Lease l : leases.values()) if (!l.givesWay()) keys(stay, l.level, l.minX, l.minZ, l.maxX, l.maxZ);
        keys(stay, level, minX, minZ, maxX, maxZ);
        if (stay.values().stream().mapToLong(LongOpenHashSet::size).sum() > maxChunks) return false;
        for (Lease l : idle) {
            if (held() + fresh(refs.get(level), minX, minZ, maxX, maxZ) <= maxChunks) break;
            release(l);
            gaveWay.accept(l);
        }
        return true;
    }

    private static void keys(Map<ServerLevel, LongOpenHashSet> into, ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
        LongOpenHashSet set = into.computeIfAbsent(level, l -> new LongOpenHashSet());
        for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++) set.add(Mc.chunkKey(x, z));
    }

    /** Prepared areas still held, by id, with the scope each joined (a scope's list). */
    public Map<String, String> scoped() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Lease l : leases.values()) if (l.agent() != null && l.scope != null && !l.released()) out.put(String.valueOf(l.id), l.scope);
        return out;
    }

    /** A scope's stop: release the prepared areas whose scope {@code in} accepts; their ids. */
    public java.util.List<String> releaseIn(java.util.function.Predicate<String> in) {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (Lease l : java.util.List.copyOf(leases.values())) {
            if (l.agent() == null || l.released() || !in.test(l.scope)) continue;
            l.release();
            ids.add(String.valueOf(l.id));
        }
        return ids;
    }

    /** Areas {@code agent} prepared that are still held ({@code area.prepare}). */
    public int preparedBy(String agent) {
        int n = 0;
        for (Lease l : leases.values()) if (agent.equals(l.agent()) && !l.released()) n++;
        return n;
    }

    public Lease get(long id) {
        return leases.get(id);
    }

    /**
     * Holds one chunk while a search on its own thread waits for it to reach {@code status} ({@code act/Searches}), until
     * {@link #letGo}: a ticket at that status' own level, so nothing around it generates. Server thread.
     */
    public static void hold(ServerLevel level, int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status) {
        add(level.getChunkSource(), Mc.chunkKey(x, z), radius(status));
    }

    public static void letGo(ServerLevel level, int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status) {
        remove(level.getChunkSource(), Mc.chunkKey(x, z), radius(status));
    }

    /** The radius vanilla's ticket call takes for a status: below 0 for one before a full chunk (radius {@value #RADIUS}). */
    private static int radius(net.minecraft.world.level.chunk.status.ChunkStatus status) {
        return net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.server.level.FullChunkStatus.FULL) - net.minecraft.server.level.ChunkLevel.byStatus(status);
    }

    private static void add(ServerChunkCache chunks, long chunk, int radius) {
        //? if >=26.1 {
        /*chunks.addTicketWithRadius(TICKET, Mc.chunkPos(chunk), radius);
        *///?} else {
        chunks.addRegionTicket(TICKET, Mc.chunkPos(chunk), radius, chunk);
        //?}
    }

    private static void remove(ServerChunkCache chunks, long chunk, int radius) {
        //? if >=26.1 {
        /*chunks.removeTicketWithRadius(TICKET, Mc.chunkPos(chunk), radius);
        *///?} else {
        chunks.removeRegionTicket(TICKET, Mc.chunkPos(chunk), radius, chunk);
        //?}
    }

    //? if >=26.1 {
    /*private static boolean has(java.util.List<Ticket> set) {
        for (Ticket t : set) if (t.getType() == TICKET) return true;
        return false;
    }
    *///?} else {
    private static Field ticketsField() {
        try {
            return ua.zentix.almighty.platform.Reflect.field(DistanceManager.class, "tickets");
        } catch (RuntimeException | LinkageError e) {
            LOG.error("GM: DistanceManager.tickets not found; leases cannot see where a mod refused a ticket (Sable ship plots)"
                    + " and remove tickets there too", e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Long2ObjectMap<SortedArraySet<Ticket<?>>> tickets(ServerChunkCache chunks) {
        try {
            return (Long2ObjectMap<SortedArraySet<Ticket<?>>>) TICKETS.get(chunks.chunkMap.getDistanceManager());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean has(SortedArraySet<Ticket<?>> set) {
        if (set != null) {
            for (Ticket<?> t : set) if (t.getType() == TICKET) return true;
        }
        return false;
    }
    //?}

    private void release(Lease lease) {
        if (lease.released) return;
        lease.released = true;
        leases.remove(lease.id);
        Long2IntOpenHashMap counts = refs.get(lease.level);
        LongLinkedOpenHashSet queue = releasing.get(lease.level);
        LongOpenHashSet no = refused.get(lease.level);
        for (int x = lease.minX; x <= lease.maxX; x++) {
            for (int z = lease.minZ; z <= lease.maxZ; z++) {
                long chunk = Mc.chunkKey(x, z);
                if (counts.addTo(chunk, -1) == 1) {
                    counts.remove(chunk);
                    if (!no.remove(chunk)) queue.add(chunk);
                }
            }
        }
    }

    /** Server tick end: lease expiry and queued release. */
    public void tick(long gameTick) {
        now = gameTick;
        List<Lease> expired = new ArrayList<>();
        for (Lease lease : leases.values()) if (lease.expires <= now) expired.add(lease);
        expired.forEach(this::release);
        int budget = RELEASE_PER_TICK;
        for (Map.Entry<ServerLevel, LongLinkedOpenHashSet> e : releasing.entrySet()) {
            ServerChunkCache chunks = e.getKey().getChunkSource();
            for (Iterator<Long> it = e.getValue().iterator(); it.hasNext() && budget > 0; budget--) {
                long chunk = it.next();
                it.remove();
                remove(chunks, chunk, RADIUS);
            }
        }
    }

    /** Server shutdown: remove all tickets immediately and release all leases. */
    public void releaseAll() {
        for (Lease lease : leases.values()) lease.released = true;
        leases.clear();
        for (Map.Entry<ServerLevel, Long2IntOpenHashMap> e : refs.entrySet()) {
            ServerChunkCache chunks = e.getKey().getChunkSource();
            LongOpenHashSet no = refused.get(e.getKey());
            for (long chunk : e.getValue().keySet()) {
                if (no == null || !no.contains(chunk)) remove(chunks, chunk, RADIUS);
            }
        }
        for (Map.Entry<ServerLevel, LongLinkedOpenHashSet> e : releasing.entrySet()) {
            ServerChunkCache chunks = e.getKey().getChunkSource();
            for (long chunk : e.getValue()) remove(chunks, chunk, RADIUS);
        }
        refs.clear();
        releasing.clear();
        refused.clear();
    }

    /** Leased chunks (including those where tickets were refused). */
    public int held() {
        int n = 0;
        for (Long2IntOpenHashMap counts : refs.values()) n += counts.size();
        return n;
    }

    /** Tickets still present: leased and awaiting release. */
    public int ticketed() {
        int n = held();
        for (LongOpenHashSet no : refused.values()) n -= no.size();
        for (LongLinkedOpenHashSet queue : releasing.values()) n += queue.size();
        return n;
    }

    public JsonArray describe() {
        JsonArray out = new JsonArray();
        for (Lease lease : leases.values()) out.add(lease.describe());
        return out;
    }
}
