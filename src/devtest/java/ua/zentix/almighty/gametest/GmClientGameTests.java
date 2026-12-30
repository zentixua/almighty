package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mcp.Tools;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiPayload;
import ua.zentix.almighty.ui.UiProtocol;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Programs on players' clients from the server's side ({@code clients/Clients}): what each client is sent, what the answer
 * says of whom, that a client is never believed beyond what was asked of it, whose client whose rights reach, and that a
 * stop, a pause, an undo and a join all leave the clients with what they should run. The clients here are the test's own:
 * it reads what the server would send and answers in their place.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmClientGameTests {
    private GmClientGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32), "cl-other", "o".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test"), OTHER = new Caller(AGENTS.get("cl-other"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static JsonObject json(String s) {
        return JsonParser.parseString(s.replace('\'', '"')).getAsJsonObject();
    }

    /** The test's clients: what each player was sent, oldest first. */
    private static final class Wires implements UiChannel.Transport, AutoCloseable {
        final GameTestHelper h;
        final UiChannel.Transport real = UiChannel.transport();
        final Policy policy;
        final Map<UUID, List<JsonObject>> sent = new HashMap<>();
        final List<ServerPlayer> players = new ArrayList<>();

        Wires(GameTestHelper h) {
            this.h = h;
            this.policy = gm(h).policies().current();
            UiChannel.transport(this);
        }

        /** A player whose client runs programs, or has the client part without them. */
        ServerPlayer client(String name, boolean programs) {
            ServerPlayer p = player(h, name, UUID.randomUUID());
            players.add(p);
            sent.put(p.getUUID(), new ArrayList<>());
            hello(p, programs);
            return p;
        }

        void hello(ServerPlayer p, boolean programs) {
            UiChannel.receive(p, UiProtocol.hello(programs ? List.of("voice", "program") : List.of("voice")));
        }

        @Override
        public boolean has(ServerPlayer player) {
            return sent.containsKey(player.getUUID());
        }

        @Override
        public void send(ServerPlayer player, UiPayload payload) {
            sent.get(player.getUUID()).add(JsonParser.parseString(payload.json()).getAsJsonObject());
        }

        /** What this client was sent about programs since this was last asked. */
        List<JsonObject> news(ServerPlayer p) {
            List<JsonObject> out = sent.get(p.getUUID()).stream().filter(o -> o.get("type").getAsString().startsWith("program.")).toList();
            sent.get(p.getUUID()).clear();
            return out;
        }

        /** The one thing it was sent since, of this type. */
        JsonObject one(ServerPlayer p, String type) {
            List<JsonObject> news = news(p);
            check(news.size() == 1 && news.get(0).get("type").getAsString().equals(type), Mc.name(p.getGameProfile()) + ": one " + type + ", not " + news);
            return news.get(0);
        }

        void state(ServerPlayer p, JsonObject put, String state, String reason) {
            JsonObject o = new JsonObject();
            o.add("name", put.get("name"));
            o.add("rev", put.get("rev"));
            o.addProperty("state", state);
            if (reason != null) o.addProperty("reason", reason);
            UiChannel.receive(p, UiProtocol.emit("program.state", o));
        }

        void says(ServerPlayer p, String type, String fields) {
            UiChannel.receive(p, UiProtocol.emit(type, json(fields)));
        }

        @Override
        public void close() {
            UiChannel.transport(real);
            GmServer gm = gm(h);
            gm.policies().set(policy);
            gm.clients().removeIn(scope -> true);
            for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
        }
    }

    /** A tool call as a model makes it, through the tool's own routing. */
    private static CompletableFuture<JsonElement> tool(GmServer gm, Caller c, String tool, String args) {
        try {
            Tools.Call call = Tools.route(tool, json(args));
            return gm.dispatch().invoke(c, call.method(), call.params());
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        } catch (Tools.ToolError e) {
            throw new GameTestAssertException(tool + ": " + e.getMessage());
        }
    }

    private static JsonObject done(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "not answered yet");
        return f.join().getAsJsonObject();
    }

    private static int refused(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "not answered yet");
        try {
            f.join();
            return 0;
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r.status();
            throw e;
        }
    }

    private static List<JsonObject> stream(GmServer gm, String name, long after) {
        return gm.streams().stream("client/" + name, after);
    }

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p) {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm a program please");
        for (JsonObject o : gm.streams().stream("player/" + Mc.name(p.getGameProfile()), after)) if (o.has("ticket")) return o.get("ticket").getAsString();
        throw new GameTestAssertException("no /gm line of " + Mc.name(p.getGameProfile()));
    }

    /**
     * "file on client/<name>: a program kept running; the answer: running, failed, without": sent to whom it names, the
     * answer waits for the clients and says who runs it; data alone goes as a patch, code starts it anew; a join gets it
     * again as it is now; undo and an empty text leave the clients so too.
     */
    @GameTest(template = "floor", batch = "gm_client_file")
    public static void aProgramRunsWhereItIsSent(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cl-ann", true), bob = w.client("cl-bob", false), cid = w.client("cl-cid", true), dan = w.client("cl-dan", true);
            long after = gm.streams().last();
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':{'players':['cl-ann','cl-bob','cl-cid'],'code':'emit(1)','data':{'price':3,'no':null}}}");
            JsonObject put = w.one(ann, "program.put"), cids = w.one(cid, "program.put");
            check(put.get("code").getAsString().equals("emit(1)") && put.get("data").equals(json("{'price':3}")), "as it was written: " + put);
            check(w.news(bob).isEmpty() && w.news(dan).isEmpty(), "nobody else hears of it");
            w.state(ann, put, "running", null);
            check(!asked.isDone(), "the answer waits for the other client");
            w.state(cid, cids, "ended", "SyntaxError");
            JsonObject r = done(asked);
            check(r.get("running").toString().equals("[\"cl-ann\"]") && r.get("without").toString().equals("[\"cl-bob\"]")
                    && r.get("failed").toString().equals("[{\"player\":\"cl-cid\",\"reason\":\"SyntaxError\"}]"), "who runs it and who does not: " + r);
            List<JsonObject> told = stream(gm, "shop", after);
            check(told.size() == 2 && told.get(0).get("type").getAsString().equals("running") && told.get(1).get("reason").getAsString().equals("SyntaxError")
                    && told.get(1).get("player").getAsString().equals("cl-cid"), "on its stream: " + told);

            r = done(tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':'{\\'data\\':{\\'price\\':4,\\'left\\':{\\'bread\\':1}}}'}"));
            check(w.one(ann, "program.data").get("patch").equals(json("{'price':4,'left':{'bread':1}}")), "only what changed");
            check(w.news(cid).isEmpty(), "nothing to a program that ended");
            check(r.get("running").toString().equals("[\"cl-ann\"]"), "it goes on: " + r);
            done(tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':{'data':{'price':4}}}"));
            check(w.news(ann).isEmpty(), "the same data sends nothing");

            // Back in the game: the program as it is now, on a client that knows nothing.
            w.hello(ann, true);
            JsonObject again = w.one(ann, "program.put");
            check(again.get("data").equals(json("{'price':4,'left':{'bread':1}}")), "with the data of now: " + again);
            w.state(ann, again, "running", null);

            asked = tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':{'code':'emit(1)'}}");
            put = w.one(ann, "program.put");
            check(put.get("rev").getAsLong() != again.get("rev").getAsLong() && put.get("data").equals(again.get("data")), "code starts it again, its data stays: " + put);
            w.state(ann, put, "running", null);
            w.state(cid, w.one(cid, "program.put"), "running", null);
            check(done(asked).get("running").getAsJsonArray().size() == 2, "a new start is a new chance");

            JsonObject read = done(tool(gm, GM, "file", "{'action':'read','path':'client/shop'}"));
            check(read.get("code").getAsString().equals("emit(1)") && read.get("data").equals(put.get("data")) && read.get("players").getAsJsonArray().size() == 3, "read: " + read);
            check(done(tool(gm, GM, "file", "{'path':'client'}")).toString().contains("\"name\":\"shop\""), "listed");

            done(tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':{'data':{'left':null}}}"));
            check(w.one(ann, "program.data").get("patch").toString().equals("{\"left\":null}"), "a field taken out");
            done(tool(gm, GM, "file", "{'action':'undo','path':'client/shop'}"));
            check(w.one(ann, "program.data").get("patch").equals(json("{'left':{'bread':1}}")), "undo puts it back without a restart");

            w.news(cid);
            done(tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':''}"));
            w.one(ann, "program.stop");
            w.one(cid, "program.stop");
            check(refused(tool(gm, GM, "file", "{'action':'read','path':'client/shop'}")) == 404, "gone");
            var back = tool(gm, GM, "file", "{'action':'undo','path':'client/shop'}");
            w.state(ann, w.one(ann, "program.put"), "running", null);
            w.state(cid, w.one(cid, "program.put"), "running", null);
            check(done(back).get("running").getAsJsonArray().size() == 2, "undo runs a removed one again");
            done(tool(gm, GM, "file", "{'action':'purge','path':'client/shop'}"));
            check(refused(tool(gm, GM, "file", "{'action':'undo','path':'client/shop'}")) == 404, "a purge keeps nothing to go back to");
        }
        h.succeed();
    }

    /** The journal's undo of the call that wrote a program takes it off the clients: a program is what a change points at. */
    @GameTest(template = "floor", batch = "gm_client_undo")
    public static void undoOfTheCallEndsTheProgram(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cu-ann", true);
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/cu','text':{'players':'all','code':'1'}}");
            w.state(ann, w.one(ann, "program.put"), "running", null);
            done(asked);
            long change = -1;
            for (JsonElement e : gm.journal().list(20)) if (change < 0 && e.getAsJsonObject().get("method").getAsString().equals("client")) change = e.getAsJsonObject().get("id").getAsLong();
            check(change > 0, "the write is a change");
            JsonObject r = done(tool(gm, GM, "build", "{'undo_change':" + change + "}"));
            w.one(ann, "program.stop");
            check(gm.clients().scoped().isEmpty(), "nothing is left of it: " + r);
        }
        h.succeed();
    }

    /**
     * "A client is never believed": an event counts only from a player the program was sent to, while it runs there, in a
     * bounded size and number; a state only for the start it names; a run's value only from the client that was asked.
     */
    @GameTest(template = "floor", batch = "gm_client_forged")
    public static void aClientIsNeverBelieved(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cf-ann", true), bob = w.client("cf-bob", true);
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/quiz','text':{'players':['cf-ann'],'code':'1'}}");
            JsonObject put = w.one(ann, "program.put");
            long after = gm.streams().last();
            w.state(bob, put, "running", null);
            w.says(bob, "program.event", "{'name':'quiz','event':'forged'}");
            w.says(ann, "program.event", "{'name':'other','event':'no such program'}");
            w.says(ann, "program.state", "{'name':'quiz','rev':-7,'state':'running'}");
            w.says(ann, "program.state", "{'name':'quiz'}");
            w.says(ann, "program.event", "{'name':'quiz'}");
            check(stream(gm, "quiz", after).isEmpty() && !asked.isDone(), "nothing of it counts: " + stream(gm, "quiz", after));

            w.state(ann, put, "running", null);
            done(asked);
            after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'quiz','event':{'answer':4},'player':'cf-bob','by':'agent:x'}");
            w.says(ann, "program.event", "{'name':'quiz','event':{'log':'hi'}}");
            List<JsonObject> told = stream(gm, "quiz", after);
            JsonObject e = told.get(0);
            check(told.size() == 2 && e.get("player").getAsString().equals("cf-ann") && e.get("uuid").getAsString().equals(ann.getUUID().toString())
                    && e.getAsJsonObject("source").get("name").getAsString().equals("cf-ann") && e.get("event").equals(json("{'answer':4}"))
                    && e.get("untrusted").toString().contains("event") && e.get("by").getAsString().equals("agent:gm"), "the server says who it was: " + told);
            check(told.get(1).get("type").getAsString().equals("log") && told.get(1).get("text").getAsString().equals("hi"), "console.log: " + told);

            // Too deep, then a flood: the rest is dropped, and the next one says how many.
            after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'quiz','event':" + "[".repeat(80) + "]".repeat(80) + "}");
            for (int i = 0; i < 1000; i++) w.says(ann, "program.event", "{'name':'quiz','event':" + i + "}");
            int kept = stream(gm, "quiz", after).size();
            check(kept > 20 && kept < 500 && stream(gm, "quiz", after).get(0).get("dropped").getAsInt() == 1, "bounded: " + kept);

            // Nothing after it ended there, nor once it is gone.
            w.state(ann, put, "ended", "closed");
            after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'quiz','event':'late'}");
            w.state(ann, put, "running", null);
            check(stream(gm, "quiz", after).isEmpty(), "an ended program says nothing: " + stream(gm, "quiz", after));

            var run = tool(gm, GM, "script", "{'on':'cf-ann','code':'return 1'}");
            JsonObject sent = w.one(ann, "program.run");
            check(sent.get("code").getAsString().equals("return 1"), "the code: " + sent);
            w.says(bob, "program.result", "{'id':" + sent.get("id") + ",'value':'forged'}");
            w.says(ann, "program.result", "{'id':999999,'value':'another'}");
            check(!run.isDone(), "only the client that was asked answers");
            w.says(ann, "program.result", "{'id':" + sent.get("id") + ",'value':{'n':[1,2]}}");
            check(done(run).equals(json("{'value':{'n':[1,2]}}")), "its value: " + done(run));
        }
        h.succeed();
    }

    /** script {on}: an error comes back as one, and so does a client that left or has no client part. */
    @GameTest(template = "floor", batch = "gm_client_run")
    public static void aRunAlwaysAnswers(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cr-ann", true), bob = w.client("cr-bob", false);
            var run = tool(gm, GM, "script", "{'on':'cr-ann','code':'throw 1'}");
            w.says(ann, "program.result", "{'id':" + w.one(ann, "program.run").get("id") + ",'error':'Error: 1','log':['a','b']}");
            check(done(run).equals(json("{'error':'Error: 1','log':'a\\nb'}")), "its error: " + done(run));
            check(done(tool(gm, GM, "script", "{'on':'cr-bob','code':'1'}")).get("error").getAsString().contains("client part") && w.news(bob).isEmpty(), "said of a client without programs");
            check(refused(tool(gm, GM, "script", "{'on':'cr-nobody','code':'1'}")) == 404, "nobody of that name");
            run = tool(gm, GM, "script", "{'on':'cr-ann','code':'1'}");
            check(!run.isDone(), "asked");
            h.getLevel().getServer().getPlayerList().remove(ann);
            check(done(run).get("error").getAsString().contains("left"), "they left: " + done(run));
        }
        h.succeed();
    }

    /**
     * "almighty.client: other players' clients, admin by default; almighty.client.self: the asking player's own, member":
     * a member's request reaches their own client and no other, neither by a new program, a wider one, a run nor somebody
     * else's program; a right that goes takes the program off the client, and its return puts it back.
     */
    @GameTest(template = "floor", batch = "gm_client_rights")
    public static void whoseClientWhoseRight(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cg-ann", true), bob = w.client("cg-bob", true);
            Policy members = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"");
            gm.policies().set(members);
            Nodes.refresh(h.getLevel().getServer());
            String t = "'for':'" + ticket(h, gm, ann) + "'";
            for (String to : List.of("'all'", "['cg-bob']", "['cg-ann','cg-bob']")) {
                check(refused(tool(gm, GM, "file", "{'action':'write','path':'client/mine','text':{'players':" + to + ",'code':'1'}," + t + "}")) == 403, "a member's program for " + to);
            }
            check(refused(tool(gm, GM, "script", "{'on':'cg-bob','code':'1'," + t + "}")) == 403, "nor a run there");
            check(refused(tool(gm, GM, "file", "{'action':'write','path':'client/mine','text':{'players':['cg-ann'],'code':'1'}}")) == 403, "nor the agent unasked at its floor");
            check(w.news(ann).isEmpty() && w.news(bob).isEmpty(), "nothing was sent");

            // Their own, without naming anyone: the one who asks.
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/mine','text':{'code':'1'}," + t + "}");
            w.state(ann, w.one(ann, "program.put"), "running", null);
            check(done(asked).get("running").toString().equals("[\"cg-ann\"]") && w.news(bob).isEmpty(), "on their own client: " + done(asked));
            var run = tool(gm, GM, "script", "{'on':'cg-ann','code':'1'," + t + "}");
            w.says(ann, "program.result", "{'id':" + w.one(ann, "program.run").get("id") + ",'value':1}");
            done(run);
            check(refused(tool(gm, GM, "file", "{'action':'write','path':'client/mine','text':{'players':'all'}," + t + "}")) == 403, "it grows to nobody else");

            // Ann's is not Bob's to change, end, read or undo.
            String other = "'for':'" + ticket(h, gm, bob) + "'";
            for (String call : List.of("'action':'write','text':{'data':{'a':1}}", "'action':'write','text':''", "'action':'undo'", "'action':'purge'", "'action':'read'", "'action':'history'")) {
                check(refused(tool(gm, GM, "file", "{'path':'client/mine'," + call + "," + other + "}")) == 403, "Bob's request: " + call);
            }
            check(!done(tool(gm, GM, "file", "{'path':'client'," + other + "}")).toString().contains("mine"), "nor does his list name it");
            check(w.news(ann).isEmpty(), "Ann's client heard nothing of it");

            // The right goes: off the client within a second; it returns: on again.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"guest\"\nfloor = \"guest\""));
            gm.clients().tick();
            w.one(ann, "program.stop");
            long after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'mine','event':1}");
            check(stream(gm, "mine", after).isEmpty(), "a held program says nothing");
            check(gm.clients().scoped().containsKey("mine"), "it waits");
            gm.policies().set(members);
            gm.clients().tick();
            w.one(ann, "program.put");
        }
        h.succeed();
    }

    /**
     * A program joins the scope of the call that made it: a pause takes it off the clients until the resume, a stop ends it
     * in that tick, and a player's {@code /gm stop} ends what serves them and leaves a neighbour's.
     */
    @GameTest(template = "floor", batch = "gm_client_scope")
    public static void aScopesPauseAndStopReachTheClients(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer ann = null;
        try (Wires w = new Wires(h)) {
            ann = w.client("cs-ann", true);
            ServerPlayer bob = w.client("cs-bob", true);
            tool(gm, GM, "file", "{'action':'write','path':'client/duel','text':{'players':['cs-ann'],'code':'1'},'scope':'duel'}");
            w.one(ann, "program.put");
            done(tool(gm, GM, "scope", "{'action':'pause','name':'duel'}"));
            gm.clients().tick();
            w.one(ann, "program.stop");
            done(tool(gm, GM, "scope", "{'action':'resume','name':'duel'}"));
            gm.clients().tick();
            w.one(ann, "program.put");
            JsonObject stopped = done(tool(gm, GM, "scope", "{'action':'stop','name':'duel'}"));
            w.one(ann, "program.stop");
            check(stopped.getAsJsonObject("removed").getAsJsonArray("client").toString().equals("[\"duel\"]") && gm.clients().scoped().isEmpty(), "ended: " + stopped);

            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\""));
            Nodes.refresh(h.getLevel().getServer());
            tool(gm, GM, "file", "{'action':'write','path':'client/anns','text':{'code':'1'},'for':'" + ticket(h, gm, ann) + "'}");
            tool(gm, GM, "file", "{'action':'write','path':'client/bobs','text':{'code':'1'},'for':'" + ticket(h, gm, bob) + "'}");
            w.one(ann, "program.put");
            w.one(bob, "program.put");
            h.getLevel().getServer().getCommands().performPrefixedCommand(ann.createCommandSourceStack(), "gm stop");
            w.one(ann, "program.stop");
            check(w.news(bob).isEmpty() && gm.clients().scoped().keySet().equals(java.util.Set.of("bobs")), "Bob's goes on: " + gm.clients().scoped());
        } finally {
            if (ann != null) gm.scopes().heard(ann.getUUID());
        }
        h.succeed();
    }

    /**
     * "rules hear them": a rule answers a program's event with new data, no model between, the event's fields as values;
     * another agent's rule and reader hear nothing of it.
     */
    @GameTest(template = "floor", batch = "gm_client_rule", timeoutTicks = 200)
    public static void aRuleAnswersAProgram(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        ServerPlayer ann = w.client("ce-ann", true);
        gm.policies().set(Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"admin\"\n[agents.cl-other]\nceiling = \"builder\"\nfloor = \"builder\""));
        tool(gm, GM, "file", "{'action':'write','path':'client/till','text':{'players':['ce-ann'],'code':'1','data':{'sold':0}}}");
        w.state(ann, w.one(ann, "program.put"), "running", null);
        done(tool(gm, GM, "rule", "{'action':'add','name':'cl-till','on':'client/till','when':{'type':'event'},'then':[{'file':{'path':'client/till','set':{'data':{'sold':'{event.n}','to':'{player}'}}}}]}"));
        done(tool(gm, OTHER, "rule", "{'action':'add','name':'cl-spy','on':'client/*','then':[{'file':{'path':'world/cl-spy.md','append':'heard'}}]}"));
        long after = gm.streams().last();
        w.says(ann, "program.event", "{'name':'till','event':{'n':3}}");
        Runnable end = () -> {
            gm.rules().removeIn(scope -> scope != null, "test");
            w.close();
        };
        // An agent hears only players who hold what it has unasked: at the lowest floor both hear Ann, and the maker alone reads this.
        Policy low = Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"\n[agents.cl-other]\nceiling = \"builder\"\nfloor = \"guest\"");
        h.runAtTickTime(190, end);
        h.startSequence()
                .thenWaitUntil(() -> check(w.sent.get(ann.getUUID()).stream().anyMatch(o -> o.get("type").getAsString().equals("program.data")), "no answer yet"))
                .thenExecute(() -> {
                    check(w.one(ann, "program.data").get("patch").equals(json("{'sold':3,'to':'ce-ann'}")), "the number stays a number");
                    gm.policies().set(low);
                    JsonObject mine = done(tool(gm, GM, "events", "{'streams':['client/*'],'after':" + after + "}"));
                    JsonObject theirs = done(tool(gm, OTHER, "events", "{'streams':['client/*'],'after':" + after + "}"));
                    check(mine.getAsJsonArray("events").size() == 1 && theirs.getAsJsonArray("events").isEmpty(), "read by its maker alone: " + mine + theirs);
                    check(gm.streams().stream("file/world/cl-spy.md", after).isEmpty(), "another's rule hears nothing");
                    end.run();
                })
                .thenSucceed();
    }

    /** The world keeps them: a server that starts reads the programs of its world, removed ones to undo too. */
    @GameTest(template = "floor", batch = "gm_client_restart")
    public static void aRestartKeepsThePrograms(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("ck-ann", true);
            tool(gm, GM, "file", "{'action':'write','path':'client/kept','text':{'players':['ck-ann'],'code':'1'}}");
            w.one(ann, "program.put");
            var world = h.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("almighty");
            check(new ua.zentix.almighty.clients.Clients(gm, world).scoped().containsKey("kept"), "read at the next start");
        }
        h.succeed();
    }
}
