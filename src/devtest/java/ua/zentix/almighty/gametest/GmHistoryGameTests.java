package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.Claims;
import ua.zentix.almighty.world.WorldHistory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The world's history (#744) with a source standing in for the logging mod ({@code GmLedgerGameTests} has the real one):
 * who may read whose rows, one call at a time with a limit, and a logger with another interface. Each test puts the
 * server's own source back in the tick it replaced it.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmHistoryGameTests {
    private GmHistoryGameTests() {}

    // The agent a /gm line's ticket is minted for.
    static final Caller GM = agent("gm");

    private static Caller agent(String name) {
        return new Caller(Agents.of(Map.of(name, "h".repeat(32))).get(name), "test");
    }

    /** A logger these tests only read from ({@code GmHistoryUndoGameTests} rolls back). */
    private interface ReadOnly extends WorldHistory.Source {
        @Override
        default CompletableFuture<Integer> unwritten(WorldHistory.Query q) {
            return CompletableFuture.completedFuture(0);
        }

        @Override
        default CompletableFuture<Long> count(WorldHistory.Query q, boolean rolledBack) {
            throw new UnsupportedOperationException();
        }

        @Override
        default CompletableFuture<WorldHistory.Taken> take(WorldHistory.Query q) {
            throw new UnsupportedOperationException();
        }

        @Override
        default CompletableFuture<Void> giveBack(WorldHistory.Query q) {
            throw new UnsupportedOperationException();
        }
    }

    private record Fake(List<WorldHistory.Row> rows, List<WorldHistory.Query> asked) implements ReadOnly {
        @Override
        public String name() {
            return "Fake logger";
        }

        @Override
        public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
            asked.add(q);
            return CompletableFuture.completedFuture(new WorldHistory.Page(rows, page, 1));
        }
    }

    private static CompletableFuture<JsonElement> call(GmServer gm, BlockPos at, String extra) {
        return call(gm, GM, at, extra);
    }

    private static CompletableFuture<JsonElement> call(GmServer gm, Caller caller, BlockPos at, String extra) {
        try {
            return gm.dispatch().invoke(caller, "history", params(String.format(Locale.ROOT, "{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":3600%s}",
                    at.getX(), at.getY(), at.getZ(), at.getX(), at.getY(), at.getZ(), extra)));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static RpcException refusal(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "answered at once");
        try {
            throw new GameTestAssertException("allowed: " + f.join());
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException("not a refusal: " + e.getCause());
        }
    }

    static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm who did this");
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.toString().contains(p.getUUID().toString())) return o.get("ticket").getAsString();
        }
        throw new GameTestAssertException("no /gm event");
    }

    /** docs/features/views.md: while the logger is still writing, the answer says that it may lack the newest. */
    @GameTest(template = "floor", batch = "gm_history")
    public static void aLogStillBeingWrittenIsSaid(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        int[] left = {345_000};
        WorldHistory.Source own = gm.history().swap(new ReadOnly() {
            @Override
            public String name() {
                return "Slow logger";
            }

            @Override
            public CompletableFuture<Integer> unwritten(WorldHistory.Query q) {
                return CompletableFuture.completedFuture(left[0]);
            }

            @Override
            public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
                return CompletableFuture.completedFuture(new WorldHistory.Page(List.of(), page, 1));
            }
        });
        try {
            JsonObject writing = now(call(gm, Caller.INTERNAL, at, "")).getAsJsonObject();
            check(writing.has("incomplete") && writing.get("incomplete").getAsString().contains("345000"), "said: " + writing);
            left[0] = 5;
            check(!now(call(gm, Caller.INTERNAL, at, "")).getAsJsonObject().has("incomplete"), "the few rows any busy server has in hand are not worth asking again");
        } finally {
            gm.history().swap(own);
        }
        h.succeed();
    }

    /**
     * docs/admin/privacy.md: a player reads their own rows, of any kind; others' rows only in a box inside their own
     * claim, and there only what happened to blocks and containers; anything else is refused with who can allow it.
     * docs/features/views.md: the game master's own builds, not in the log, are named there, whoever asked for them.
     */
    @GameTest(template = "floor", batch = "gm_history")
    public static void aPlayerReadsTheirOwnAndTheirClaim(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        UUID ann = UUID.randomUUID(), thief = UUID.randomUUID();
        Instant then = Instant.now().minusSeconds(100);
        List<WorldHistory.Row> rows = List.of(
                new WorldHistory.Row(then, "item-remove", thief, "Thief", "player", at, "minecraft:diamond", null, 5, false),
                new WorldHistory.Row(then, "entity-kill", thief, "Thief", "player", at, "minecraft:cow", null, 1, false));
        Fake fake = new Fake(rows, new ArrayList<>());
        now(GmGameTests.call(h, "command", params(String.format(Locale.ROOT, "{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}",
                at.getX(), at.getY(), at.getZ()))));
        Policy before = gm.policies().current();
        ServerPlayer p = player(h, "hist-ann", ann);
        WorldHistory.Source own = gm.history().swap(fake);
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\""));
            String as = ",\"for\":\"" + ticket(h, gm, p) + "\"";
            RpcException no = refusal(call(gm, at, as));
            check(no.status() == 403 && no.getMessage().contains("observe.players") && no.details().has("who_can_allow")
                    && no.details().get("plain").getAsString().contains("can allow it"), "others' rows: who can allow it: " + no.details());
            check(refusal(call(gm, at, as + ",\"by\":\"" + thief + "\"")).status() == 403, "another player's rows");
            check(refusal(call(gm, at, as + ",\"by\":\"@tnt\"")).status() == 403, "a cause's rows name others");
            check(fake.asked().isEmpty(), "nothing refused reached the logger: " + fake.asked());
            JsonObject mine = now(call(gm, at, as + ",\"by\":\"hist-ann\"")).getAsJsonObject();
            check(ann.equals(fake.asked().getLast().player()) && !mine.has("only"), "their own rows, asked by their id, of any kind: " + mine);
            check(!mine.has("own_changes"), "a change made for someone else is not theirs: " + mine);
            // Another's claim, then their own.
            for (boolean theirs : new boolean[]{false, true}) {
                Claims.testSource(new Claims.Source() {
                    @Override
                    public String name() {
                        return "test claims";
                    }

                    @Override
                    public boolean mayBuild(UUID player, ServerLevel level, int cx, int cz) {
                        return theirs && ann.equals(player);
                    }
                });
                if (!theirs) {
                    check(refusal(call(gm, at, as)).status() == 403, "someone else's claim");
                    continue;
                }
                JsonObject claim = now(call(gm, at, as)).getAsJsonObject();
                check(claim.getAsJsonArray("entries").size() == 1 && claim.get("rows").getAsInt() == 1 && claim.has("only"),
                        "their claim: what happened to blocks and containers: " + claim);
                check(claim.has("own_changes"), "what the game master changed in their claim for someone else: " + claim);
                JsonObject e = claim.getAsJsonArray("entries").get(0).getAsJsonObject();
                check(e.get("who").getAsString().equals("Thief") && e.get("count").getAsInt() == 5, "who and how many: " + e);
            }
        } finally {
            gm.history().swap(own);
            Claims.testSource(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** Without a logging mod the answer says so and what the owner can do; status names the source. */
    @GameTest(template = "floor", batch = "gm_history")
    public static void withoutALoggerItSaysWhatToAdd(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        WorldHistory.Source own = gm.history().swap(null);
        try {
            RpcException none = refusal(call(gm, at, ""));
            check(none.status() == 503 && none.getMessage().contains("No block logging mod"), "no logger: " + none.getMessage());
            JsonObject status = now(GmGameTests.call(h, "status", params("{\"detail\":[\"connection\"]}"))).getAsJsonObject();
            check(status.getAsJsonObject("connection").get("history").getAsString().equals("none"), "status: " + status.get("connection"));
        } finally {
            gm.history().swap(own);
        }
        h.succeed();
    }

    /** A logger whose interface has changed fails inside its own future: the call fails, the source goes off, the server runs on. */
    @GameTest(template = "floor", batch = "gm_history")
    public static void aLoggerWithAnotherInterfaceIsTurnedOff(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        WorldHistory.Source own = gm.history().swap(new ReadOnly() {
            @Override
            public String name() {
                return "Changed logger";
            }

            @Override
            public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
                return CompletableFuture.completedFuture(0).thenApply(x -> {
                    throw new NoSuchMethodError("getRolledBack");
                });
            }
        });
        try {
            RpcException e = refusal(call(gm, at, ""));
            check(e.status() == 503 && e.getMessage().contains("Changed logger"), "the call: " + e.getMessage());
            check(gm.history().name() == null, "turned off");
        } finally {
            gm.history().swap(own);
        }
        h.succeed();
    }

    /** One call at a time per mind (another mind of the same agent has its own), and none waits for the logger longer than its limit (10 s of real time; an idle test server has run a million ticks in less). A batch of its own: a call another test has going would go on to the silent logger while it stands in for the real one. */
    @GameTest(template = "floor", batch = "gm_history_silent", timeoutTicks = 20_000_000)
    public static void oneCallAtATimeAndNeverForever(GameTestHelper h) throws RpcException {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        // Its own agent: its call goes on while other tests make theirs.
        Caller patient = agent("gm-history");
        CompletableFuture<JsonElement> stuck;
        WorldHistory.Source own = gm.history().swap(new ReadOnly() {
            @Override
            public String name() {
                return "Silent logger";
            }

            @Override
            public int seconds() {
                return 2;
            }

            @Override
            public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
                return new CompletableFuture<>();
            }
        });
        try {
            stuck = call(gm, patient, at, "");
            check(!stuck.isDone(), "waits for the logger");
            RpcException second = refusal(call(gm, patient, at, ""));
            check(second.status() == 429 && second.code().equals("limit"), "a second one: " + second.getMessage());
            String[] minds = {"hist-one", "hist-two"};
            for (String m : minds) {
                gm.minds().open(new Minds.Opening(m, "agent:gm", null, null, null, List.of(), Set.of(), "A test mind.", null, null, 0, 0,
                        false, 60, null));
            }
            check(!call(gm, GM.withMind(minds[0]), at, "").isDone(), "one mind's call waits");
            CompletableFuture<JsonElement> other = call(gm, GM.withMind(minds[1]), at, "");
            check(!other.isDone(), "another mind's is asked too, not refused");
        } finally {
            gm.history().swap(own);
            for (String m : new String[]{"hist-one", "hist-two"}) gm.minds().close(m, "test");
        }
        h.succeedWhen(() -> {
            check(stuck.isDone(), "still waiting");
            RpcException e = refusal(stuck);
            check(e.status() == 503 && e.getMessage().contains("did not answer in 2 seconds"), "the limit: " + e.getMessage());
        });
    }
}
