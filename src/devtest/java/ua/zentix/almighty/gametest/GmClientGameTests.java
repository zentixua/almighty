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
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;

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

        /** The player leaves and comes back; their client knows nothing. */
        void rejoin(ServerPlayer p) {
            UiChannel.left(p);
            gm(h).clients().left(p);
            hello(p, true);
        }

        @Override
        public boolean has(ServerPlayer player) {
            return sent.containsKey(player.getUUID());
        }

        @Override
        public void send(ServerPlayer player, UiPayload payload) {
            String text = payload.json();
            if (text.startsWith("{")) {
                sent.get(player.getUUID()).add(JsonParser.parseString(text).getAsJsonObject());
                return;
            }
            JsonObject piece = new JsonObject();
            piece.addProperty("type", "piece");
            piece.addProperty("part", text.substring(1));
            sent.get(player.getUUID()).add(piece);
        }

        /** The one long message this client got, its pieces together. */
        JsonObject whole(ServerPlayer p) {
            StringBuilder out = new StringBuilder();
            for (JsonObject o : sent.get(p.getUUID())) if (o.has("part")) out.append(o.get("part").getAsString());
            return JsonParser.parseString(out.toString()).getAsJsonObject();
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

    /** The newest change of this method. */
    private static long change(GmServer gm, String method) {
        for (JsonElement e : gm.journal().list(20)) if (e.getAsJsonObject().get("method").getAsString().equals(method)) return e.getAsJsonObject().get("id").getAsLong();
        throw new GameTestAssertException("no change of " + method + ": " + gm.journal().list(5));
    }

    private static java.nio.file.Path world(GameTestHelper h) {
        return h.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("almighty");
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
            check(w.news(ann).isEmpty(), "a hello repeated gets nothing again");
            w.rejoin(ann);
            JsonObject again = w.one(ann, "program.put");
            check(again.get("data").equals(json("{'price':4,'left':{'bread':1}}")), "with the data of now: " + again);
            w.state(ann, again, "running", null);

            asked = tool(gm, GM, "file", "{'action':'write','path':'client/shop','text':{'code':'emit(1)'}}");
            put = w.one(ann, "program.put");
            check(put.get("rev").getAsLong() != again.get("rev").getAsLong() && put.get("data").equals(again.get("data")), "code starts it again, its data stays: " + put);
            w.state(ann, put, "running", null);
            w.state(cid, w.one(cid, "program.put"), "running", null);
            check(done(asked).get("running").getAsJsonArray().size() == 2, "a new start is a new chance");

            // A key that is the player's own: said in the answer and on the stream, again only when it is another.
            after = gm.streams().last();
            String runs = "{'name':'shop','state':'running','rev':" + put.get("rev");
            w.says(ann, "program.state", runs + "}");
            for (int i = 0; i < 2; i++) w.says(ann, "program.state", runs + ",'note':'key:J is not heard'}");
            told = stream(gm, "shop", after);
            check(told.size() == 1 && told.get(0).get("note").getAsString().equals("key:J is not heard") && told.get(0).get("untrusted").toString().equals("[\"note\"]"), "told once: " + told);
            r = done(tool(gm, GM, "file", "{'action':'read','path':'client/shop'}"));
            check(r.get("notes").toString().equals("[{\"player\":\"cl-ann\",\"note\":\"key:J is not heard\"}]") && r.get("running").getAsJsonArray().size() == 2, "beside running: " + r);
            w.says(ann, "program.state", runs + "}");
            check(!done(tool(gm, GM, "file", "{'action':'read','path':'client/shop'}")).has("notes"), "free again");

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
            JsonObject r = done(tool(gm, GM, "build", "{'undo_change':" + change(gm, "client") + "}"));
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
            for (int i = 0; i < 200; i++) w.says(ann, "program.event", "{'name':'quiz','event':" + i + "}");
            int kept = stream(gm, "quiz", after).size();
            check(kept > 20 && kept < 150 && stream(gm, "quiz", after).get(0).get("dropped").getAsInt() == 1, "bounded: " + kept);
            // What it says once is kept all the same.
            w.says(ann, "program.state", "{'name':'quiz','state':'running','rev':" + put.get("rev") + ",'note':'key:J'}");
            check(done(tool(gm, GM, "file", "{'action':'read','path':'client/quiz'}")).has("notes"), "a note in a flood");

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

    /** "The answer says what a player lacks of a page": the client's word, bounded; nothing extra when all is seen, and nothing from a client that says nothing of it. */
    @GameTest(template = "floor", batch = "gm_client_page")
    public static void whatIsNotShownIsTold(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cp-ann", true), bob = w.client("cp-bob", true), cid = w.client("cp-cid", true);
            long after = gm.streams().last();
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/pages','text':{'players':'all','code':'1'}}");
            String of = "{'name':'pages','rev':" + w.one(ann, "program.put").get("rev") + ",'state':'running','page':";
            w.says(ann, "program.state", of + "{'state':'closed','place':'window','size':[1280,960],'visible':[0,0],'body':[1280,1e99],'x':'" + "x".repeat(5000) + "'}}");
            w.says(bob, "program.state", "{'name':'pages','rev':" + w.one(bob, "program.put").get("rev") + ",'state':'running','page':{'state':'seen','place':'window','size':[1280,960],'visible':[300,200],'body':[1280,960]}}");
            w.state(cid, w.one(cid, "program.put"), "running", null);
            JsonObject r = done(asked);
            check(r.getAsJsonArray("running").size() == 3 && r.getAsJsonArray("not_shown").size() == 1, "of one player alone: " + r);
            JsonObject lacks = r.getAsJsonArray("not_shown").get(0).getAsJsonObject();
            check(lacks.get("player").getAsString().equals("cp-ann") && lacks.get("reason").getAsString().equals("the window showed nothing and was closed: body 1280x32768 in a page of 1280x960"), "what: " + lacks);
            check(r.get("untrusted").toString().contains("not_shown"), "a client's word: " + r);
            JsonObject told = stream(gm, "pages", after).get(0);
            check(told.get("type").getAsString().equals("running") && !told.getAsJsonObject("page").has("x") && told.get("untrusted").toString().contains("page"), "on the stream, its known fields alone: " + told);

            // It opens another window later, which is seen: the stream says it, and the program lacks nothing now.
            after = gm.streams().last();
            w.says(ann, "program.state", of + "{'state':'seen','place':'window','size':[1280,960],'visible':[10,10],'body':[1280,960]}}");
            check(stream(gm, "pages", after).get(0).get("type").getAsString().equals("page"), "later: " + stream(gm, "pages", after));
            check(!done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}")).has("not_shown"), "as it is now");
            w.says(ann, "program.state", of + "{'state':'hidden','place':'hidden'}}");
            r = done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}"));
            check(!r.has("not_shown") && r.get("hidden").toString().equals("[\"cp-ann\"]"), "hidden is no fault: " + r);

            // Pictures that are not shown are kept beside it, so many and no more.
            w.says(ann, "program.state", of + "{'state':'seen','place':'window'}}");
            after = gm.streams().last();
            w.says(ann, "program.state", of + "{'pictures':[{'picture':'a.webp','reason':'WebP'},{'picture':7}]}}");
            check(stream(gm, "pages", after).get(0).getAsJsonObject("page").toString().equals("{\"pictures\":[{\"picture\":\"a.webp\",\"reason\":\"WebP\"}]}"), "alone: " + stream(gm, "pages", after));
            r = done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}"));
            check(r.getAsJsonArray("not_shown").get(0).getAsJsonObject().get("reason").getAsString().equals("no picture a.webp: WebP"), "in the answer: " + r);
            // Less than one client may say in a second: past that nothing is read (aFloodCostsNextToNothing).
            for (int i = 0; i < 5; i++) w.says(ann, "program.state", of + "{'pictures':[{'picture':'" + "p".repeat(5000) + i + "','reason':'" + "r".repeat(1000) + "'}]}}");
            check(done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}")).get("not_shown").toString().length() < 1000, "bounded, and the newest word alone");
            w.says(ann, "program.state", of + "{'pictures':[]}}");
            check(!done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}")).has("not_shown"), "they came after all");

            after = gm.streams().last();
            w.says(ann, "program.state", of + "{'state':'seen','place':'everywhere'}}");
            w.says(ann, "program.state", of + "{'state':'seen','place':['window']}}");
            check(stream(gm, "pages", after).isEmpty(), "no such place");
            for (int i = 0; i < 200; i++) w.says(ann, "program.state", of + "{'state':'empty','place':'hud'}}");
            check(stream(gm, "pages", after).size() < 100, "at an event's rate: " + stream(gm, "pages", after).size());
            check(done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}")).has("not_shown"), "nothing is seen");
            w.says(ann, "program.state", of + "{'state':'seen','place':'hud'}}");
            check(!done(tool(gm, GM, "file", "{'action':'read','path':'client/pages'}")).has("not_shown"), "the last word is kept though the stream has no room for it");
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

    /** What a script on the server takes, one on a client takes too: a file's text at the version read, args, and wait. */
    @GameTest(template = "floor", batch = "gm_client_run_file", timeoutTicks = 2000)
    public static void aRunTakesAFileArgsAndWait(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        try {
            ServerPlayer ann = w.client("cf-ann", true);
            String version = done(tool(gm, GM, "file", "{'action':'write','path':'games/cf/look.js','text':'return args.a + 1'}")).get("version").getAsString();
            String call = "{'on':'cf-ann','path':'games/cf/look.js','version':'%s','args':{'a':[2,'x']},'wait':1}";
            check(refused(tool(gm, GM, "script", call.formatted("0".repeat(version.length())))) == 409, "another version does not run");
            var run = tool(gm, GM, "script", call.formatted(version));
            JsonObject sent = w.one(ann, "program.run");
            check(sent.get("code").getAsString().equals("const args = {\"a\":[2,\"x\"]}; return args.a + 1"), "the file's text, its args before it: " + sent);
            check(!run.isDone(), "it waits");
            h.succeedWhen(() -> {
                // The wait is by the clock, which a test's ticks outrun, and the call ends on this thread: slow ticks, no blocking.
                java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
                check(run.isDone(), "within its wait");
                check(done(run).get("error").getAsString().contains("in 1 s"), "past it, that there was no answer: " + done(run));
                w.close();
            });
        } catch (Exception | AssertionError e) {
            w.close();
            throw e;
        }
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
            gm.clients().recheck();
            w.one(ann, "program.stop");
            long after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'mine','event':1}");
            check(stream(gm, "mine", after).isEmpty(), "a held program says nothing");
            check(gm.clients().scoped().containsKey("mine"), "it waits");
            gm.policies().set(members);
            gm.clients().recheck();
            w.one(ann, "program.put");
        }
        h.succeed();
    }

    /**
     * What a member may know and take: of a program for everyone their own row alone, never what another's client said; and a
     * name somebody else's program had keeps its versions from them.
     */
    @GameTest(template = "floor", batch = "gm_client_others")
    public static void anothersProgramStaysAnothers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("co-ann", true), bob = w.client("co-bob", true);
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/news','text':{'players':'all','code':'1'}}");
            w.state(ann, w.one(ann, "program.put"), "running", null);
            w.state(bob, w.one(bob, "program.put"), "ended", "bobs secret");
            check(done(asked).toString().contains("bobs secret"), "its maker reads why");
            Policy members = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"");
            gm.policies().set(members);
            Nodes.refresh(h.getLevel().getServer());
            String t = "'for':'" + ticket(h, gm, ann) + "'";
            String list = done(tool(gm, GM, "file", "{'path':'client'," + t + "}")).toString();
            check(list.contains("news") && list.contains("co-ann") && !list.contains("co-bob") && !list.contains("secret"), "Ann's own row: " + list);
            gm.policies().set(w.policy);
            done(tool(gm, GM, "file", "{'action':'write','path':'client/news','text':''}"));
            gm.policies().set(members);
            for (String call : List.of("'action':'write','text':{'code':'2'}", "'action':'purge'", "'action':'undo'", "'action':'history'")) {
                check(refused(tool(gm, GM, "file", "{'path':'client/news'," + call + "," + t + "}")) == 403, "a removed one is its maker's: " + call);
            }
        }
        h.succeed();
    }

    /** A large program for many goes out over ticks, every client gets it, and the answer waits for them all. */
    @GameTest(template = "floor", batch = "gm_client_large")
    public static void aLargeProgramForManyTakesTicks(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            List<ServerPlayer> all = new ArrayList<>();
            for (int i = 0; i < 12; i++) all.add(w.client("ct-" + i, true));
            var asked = tool(gm, GM, "file", "{'action':'write','path':'client/big','text':{'players':'all','code':'" + "x".repeat(250_000) + "','data':{'a':'" + "y".repeat(250_000) + "'}}}");
            List<ServerPlayer> late = all.stream().filter(p -> w.sent.get(p.getUUID()).stream().noneMatch(o -> o.has("part"))).toList();
            check(!late.isEmpty() && late.size() < 12, "some now, the rest later: " + late.size());
            for (int i = 0; i < 4; i++) gm.clients().tick();
            for (ServerPlayer p : all) {
                check(!asked.isDone(), "it waits for everyone");
                w.state(p, w.whole(p), "running", null);
            }
            check(done(asked).getAsJsonArray("running").size() == 12, "all run it");
        }
        h.succeed();
    }

    /** The owner's switch: off, every program ends on its client and none starts, without a restart; on, they run again. */
    @GameTest(template = "floor", batch = "gm_client_switch")
    public static void theOwnerSwitchesProgramsOff(GameTestHelper h) {
        GmServer gm = gm(h);
        var enabled = ua.zentix.almighty.GmConfig.CLIENTS_ENABLED;
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cw-ann", true);
            tool(gm, GM, "file", "{'action':'write','path':'client/sw','text':{'players':'all','code':'1'}}");
            w.one(ann, "program.put");
            var run = tool(gm, GM, "script", "{'on':'cw-ann','code':'1'}");
            w.one(ann, "program.run");
            enabled.set(false);
            gm.clients().recheck();
            w.one(ann, "program.stop");
            JsonObject r = done(tool(gm, GM, "file", "{'action':'write','path':'client/sw','text':{'code':'2'}}"));
            check(r.get("held").getAsString().contains("clients.enabled") && w.news(ann).isEmpty(), "nothing starts, and the answer says why: " + r);
            check(done(run).get("error").getAsString().contains("clients.enabled"), "one that is running is answered for: " + done(run));
            check(refused(tool(gm, GM, "script", "{'on':'cw-ann','code':'1'}")) == 403 && w.news(ann).isEmpty(), "nor a run");
            enabled.set(true);
            gm.clients().recheck();
            check(w.one(ann, "program.put").get("code").getAsString().equals("2"), "on again, as it was last written");
        } finally {
            enabled.set(true);
        }
        h.succeed();
    }

    /** "A flood, a huge or a late message from one client costs the tick next to nothing": what is past its share is dropped unread. */
    @GameTest(template = "floor", batch = "gm_client_flood")
    public static void aFloodCostsNextToNothing(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cq-ann", true), bob = w.client("cq-bob", true);
            tool(gm, GM, "file", "{'action':'write','path':'client/fl','text':{'players':'all','code':'1'}}");
            w.one(ann, "program.put");
            w.one(bob, "program.put");
            String event = UiProtocol.emit("program.event", json("{'name':'fl','event':[" + "1,".repeat(3900) + "1]}"));
            List<String> huge = UiProtocol.pieces(UiProtocol.emit("program.event", json("{'name':'fl','event':'" + "x".repeat(4_000_000) + "'}")));
            long after = gm.streams().last(), start = System.nanoTime();
            for (int i = 0; i < 20_000; i++) UiChannel.receive(ann, event);
            for (String piece : huge) UiChannel.receive(ann, piece);
            for (int i = 0; i < 20_000; i++) UiChannel.receive(ann, "{}");
            double ms = (System.nanoTime() - start) / 1e6;
            org.slf4j.LoggerFactory.getLogger("almighty").info("a flood of {} MB took {} ms", (20_000L * event.length() + 4_000_000) >> 20, ms);
            int read = stream(gm, "fl", after).size();
            check(read > 0 && read < 100, "a share of it is read: " + read);
            // Read whole it would be tens of seconds; the bound leaves room for a busy machine.
            check(ms < 2000, "the tick: " + ms + " ms");
            UiChannel.receive(bob, UiProtocol.emit("program.event", json("{'name':'fl','event':'mine'}")));
            check(stream(gm, "fl", after).size() == read + 1, "another client is heard as before");
        }
        h.succeed();
    }

    /** mind: "drop names ... file:<path>, so a secret can be kept from it": a program's text, its line in the list and what it reports, to a rule too. */
    @GameTest(template = "floor", batch = "gm_client_drop")
    public static void aDroppedProgramIsHiddenWithItsStream(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller mind = GM.withMind("cd-judge");
        Policy before = gm.policies().current();
        try (Wires w = new Wires(h)) {
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("cd-judge", "agent:gm", null, null, null, List.of(), java.util.Set.of(), "A test mind.",
                    null, null, 0, 0, false, 60, null));
            ServerPlayer ann = w.client("cd-ann", true);
            tool(gm, mind, "file", "{'action':'write','path':'client/secret','text':{'players':['cd-ann'],'code':'1'}}");
            w.state(ann, w.one(ann, "program.put"), "running", null);
            // Ann's words reach a game master only where she may speak to it.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            Nodes.refresh(h.getLevel().getServer());
            long after = gm.streams().last();
            w.says(ann, "program.event", "{'name':'secret','event':'zebra'}");
            String events = "{'streams':['client/*'],'after':" + after + "}";
            check(done(tool(gm, mind, "events", events)).toString().contains("zebra"), "its maker hears it");
            var maker = new ua.zentix.almighty.rules.Declarative.Creator("gm", null, null, "mind:cd-judge");
            JsonObject event = stream(gm, "secret", after).get(0);
            check(gm.ruleActions().reads(maker, event, false), "and so does its rule");
            done(tool(gm, GM, "mind", "{'action':'set','name':'cd-judge','drop':['file:client/secret']}"));
            check(refused(tool(gm, mind, "file", "{'action':'read','path':'client/secret'}")) == 404, "the text");
            check(!done(tool(gm, mind, "file", "{'action':'list','path':'client/'}")).toString().contains("secret"), "the list");
            check(!done(tool(gm, mind, "events", events)).toString().contains("zebra"), "the stream");
            check(!gm.ruleActions().reads(maker, event, false), "a rule of its");
            gm.policies().set(before);
            Nodes.refresh(h.getLevel().getServer());
            check(done(tool(gm, GM, "file", "{'action':'read','path':'client/secret'}")).has("code"), "the agent still reads it");
        } catch (RpcException | Policy.Invalid e) {
            throw new GameTestAssertException(e.toString());
        } finally {
            gm.policies().set(before);
            gm.minds().close("cd-judge", "test");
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
            JsonObject first = w.one(ann, "program.put");
            done(tool(gm, GM, "scope", "{'action':'pause','name':'duel'}"));
            gm.clients().recheck();
            w.one(ann, "program.stop");
            done(tool(gm, GM, "scope", "{'action':'resume','name':'duel'}"));
            gm.clients().recheck();
            // The client's word about the first start comes only now: it says nothing of the second.
            JsonObject second = w.one(ann, "program.put");
            w.state(ann, first, "ended", "stopped");
            w.state(ann, second, "running", null);
            check(done(tool(gm, GM, "file", "{'action':'read','path':'client/duel'}")).get("running").toString().equals("[\"cs-ann\"]"), "it runs");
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
            // Asked back from the scope that was stopped, it is in one her next stop reaches.
            gm.scopes().heard(ann.getUUID());
            tool(gm, GM, "file", "{'action':'write','path':'client/back','text':{'code':'1'},'scope':'later','for':'" + ticket(h, gm, ann) + "'}");
            w.one(ann, "program.put");
            h.getLevel().getServer().getCommands().performPrefixedCommand(ann.createCommandSourceStack(), "gm stop");
            w.one(ann, "program.stop");
            gm.scopes().heard(ann.getUUID());
            tool(gm, GM, "file", "{'action':'undo','path':'client/back','for':'" + ticket(h, gm, ann) + "'}");
            w.one(ann, "program.put");
            h.getLevel().getServer().getCommands().performPrefixedCommand(ann.createCommandSourceStack(), "gm stop");
            w.one(ann, "program.stop");
        } finally {
            if (ann != null) gm.scopes().heard(ann.getUUID());
        }
        h.succeed();
    }

    /**
     * "rules hear them": a rule answers a program's event with new data, no model between, the event's fields as values;
     * another agent's rule and reader hear nothing of it.
     */
    @GameTest(template = "floor", batch = "gm_client_rule", timeoutTicks = 10_000)
    public static void aRuleAnswersAProgram(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        ServerPlayer ann = w.client("ce-ann", true);
        gm.policies().set(Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"admin\"\n[agents.cl-other]\nceiling = \"builder\"\nfloor = \"builder\""));
        tool(gm, GM, "file", "{'action':'write','path':'client/till','text':{'players':['ce-ann'],'code':'1','data':{'sold':0}}}");
        w.state(ann, w.one(ann, "program.put"), "running", null);
        done(tool(gm, GM, "rule", "{'action':'add','name':'cl-till','on':'client/till','when':{'type':'event'},'then':[{'file':{'path':'client/till','text':{'data':{'sold':'{event.n}','to':'{player}'}}}}]}"));
        done(tool(gm, OTHER, "rule", "{'action':'add','name':'cl-spy','on':'client/*','then':[{'file':{'path':'world/cl-spy.md','append':'heard'}}]}"));
        long after = gm.streams().last();
        w.says(ann, "program.event", "{'name':'till','event':{'n':2}}");
        w.says(ann, "program.event", "{'name':'till','event':{'n':3}}");
        Runnable end = () -> {
            gm.rules().removeIn(scope -> scope != null, "test");
            w.close();
        };
        // An agent hears only players who hold what it has unasked: at the lowest floor both hear Ann, and the maker alone reads this.
        Policy low = Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"\n[agents.cl-other]\nceiling = \"builder\"\nfloor = \"guest\"");
        h.runAtTickTime(190, end);
        h.startSequence()
                .thenWaitUntil(() -> check(w.sent.get(ann.getUUID()).stream().filter(o -> o.get("type").getAsString().equals("program.data")).count() == 2, "no answer yet"))
                .thenExecute(() -> {
                    List<JsonObject> data = w.news(ann);
                    check(data.get(0).get("patch").equals(json("{'sold':2,'to':'ce-ann'}")) && data.get(1).get("patch").equals(json("{'sold':3}")), "the number stays a number: " + data);
                    // Its fires are one change: undone from the last to the first, with no copy of the program kept for each between.
                    try (var texts = java.nio.file.Files.list(world(h).resolve("client/till.history/texts"))) {
                        check(texts.count() == 2, "a copy for each fire");
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                    // What a player's own undo reaches is never an upload, collecting or not.
                    var hers = new ua.zentix.almighty.rules.Declarative.Creator("gm", ann.getUUID(), "cu-ann");
                    gm.ruleChanges().of(hers, "put/x", ua.zentix.almighty.rules.RuleChanges.PUTS).keep();
                    check(gm.journal().latestFor(ann.getUUID()) == null, "still collecting");
                    gm.ruleChanges().close();
                    check(gm.journal().latestFor(ann.getUUID()) == null, "nor after");
                    done(tool(gm, GM, "build", "{'undo_change':" + change(gm, "rule cl-till") + "}"));
                    check(w.one(ann, "program.data").get("patch").toString().equals("{\"to\":null,\"sold\":0}"), "as it was before the rule");
                    gm.policies().set(low);
                    JsonObject mine = done(tool(gm, GM, "events", "{'streams':['client/*'],'after':" + after + "}"));
                    JsonObject theirs = done(tool(gm, OTHER, "events", "{'streams':['client/*'],'after':" + after + "}"));
                    check(mine.getAsJsonArray("events").size() == 2 && theirs.getAsJsonArray("events").isEmpty(), "read by its maker alone: " + mine + theirs);
                    check(gm.streams().stream("file/world/cl-spy.md", after).isEmpty(), "another's rule hears nothing");
                    end.run();
                })
                .thenSucceed();
    }

    /** Those files are written and read off the tick, in real time: at least as many milliseconds. */
    private static final int MEDIA_TICKS = 40_000;

    /** A call as the bridge makes it, on a thread of its own: files under media/ are never written on the server's. Answered in a later tick. */
    private static CompletableFuture<JsonElement> aside(GmServer gm, Caller c, String tool, String args) {
        return CompletableFuture.supplyAsync(() -> tool(gm, c, tool, args).join());
    }

    private static JsonObject part(Wires w, ServerPlayer p) {
        List<JsonObject> parts = w.sent.get(p.getUUID());
        inRealTime(parts.stream().anyMatch(o -> o.has("part") || o.get("type").getAsString().equals("media.part")), "no part yet");
        JsonObject o = parts.stream().anyMatch(x -> x.has("part")) ? w.whole(p) : parts.stream().filter(x -> x.get("type").getAsString().equals("media.part")).findFirst().orElseThrow();
        parts.clear();
        return o;
    }

    /**
     * "Pictures and data by name": a file under media/ goes in parts to a client that asks and runs a program, never to one that
     * runs none, nor one its readers leave out; a write, an undo of the call and a restart are those of any file, and the
     * clients hear that it is another now.
     */
    @GameTest(template = "floor", batch = "gm_client_media", timeoutTicks = MEDIA_TICKS)
    public static void aFileByNameReachesAClientThatRunsAProgram(GameTestHelper h) {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        h.runAtTickTime(MEDIA_TICKS - 10, w::close);
        ServerPlayer ann = w.client("cm-ann", true), bob = w.client("cm-bob", true);
        byte[] data = new byte[300 << 10];
        new java.util.Random(5).nextBytes(data);
        String b64 = java.util.Base64.getEncoder().encodeToString(data);
        var big = aside(gm, GM, "file", "{'action':'write','path':'media/big.bin','text':{'base64':'" + b64 + "'}}");
        tool(gm, GM, "file", "{'action':'write','path':'client/md','text':{'players':['cm-ann'],'code':'1'}}");
        String[] sha = {null};
        long[] change = {0};
        List<CompletableFuture<JsonElement>> hers = new ArrayList<>();
        java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
        h.startSequence()
                .thenWaitUntil(() -> {
                    inRealTime(big.isDone(), "writing");
                    JsonObject first = done(big);
                    change[0] = change(gm, "file");
                    check(first.get("kind").getAsString().equals("data") && first.get("bytes").getAsInt() == data.length, "what came: " + first);
                    hers.add(aside(gm, GM, "file", "{'action':'write','path':'media/hers.json','text':'[1]','readers':['someone']}"));
                })
                .thenWaitUntil(() -> inRealTime(hers.getFirst().isDone(), "writing"))
                .thenExecute(() -> done(hers.getFirst()))
                .thenIdle(2)
                .thenExecute(() -> {
                    w.sent.values().forEach(List::clear);
                    w.says(bob, "media.get", "{'path':'media/big.bin','at':0}");
                    w.says(ann, "media.get", "{'path':'media/big.bin','at':0}");
                })
                .thenWaitUntil(() -> {
                    JsonObject o = part(w, ann);
                    sha[0] = o.get("sha").getAsString();
                    check(o.get("size").getAsInt() == data.length && o.get("at").getAsInt() == 0, "the first part");
                    got.writeBytes(java.util.Base64.getDecoder().decode(o.get("data").getAsString()));
                    w.says(ann, "media.get", "{'path':'media/big.bin','at':" + got.size() + "}");
                })
                .thenWaitUntil(() -> {
                    got.writeBytes(java.util.Base64.getDecoder().decode(part(w, ann).get("data").getAsString()));
                    check(java.util.Arrays.equals(got.toByteArray(), data), "whole");
                    w.says(ann, "media.get", "{'path':'media/big.bin','at':0,'have':'" + sha[0] + "'}");
                })
                .thenWaitUntil(() -> {
                    JsonObject same = part(w, ann);
                    check(same.get("sha").getAsString().equals(sha[0]) && !same.has("data"), "its hash alone: " + same);
                    w.says(ann, "media.get", "{'path':'media/hers.json','at':0}");
                })
                .thenWaitUntil(() -> {
                    check(part(w, ann).get("error").getAsString().contains("readers"), "a file with readers is theirs");
                    w.says(ann, "media.get", "{'path':'memory/ann/likes.md','at':0}");
                })
                .thenWaitUntil(() -> {
                    check(part(w, ann).has("error"), "only what lies under media/");
                    check(w.sent.get(bob.getUUID()).isEmpty(), "a client without a program gets nothing");
                    JsonObject undone = done(tool(gm, GM, "build", "{'undo_change':" + change[0] + "}"));
                    check(refused(tool(gm, GM, "file", "{'action':'read','path':'media/big.bin'}")) == 404, "undone: " + undone);
                    check(w.sent.get(ann.getUUID()).stream().anyMatch(o -> o.get("type").getAsString().equals("media.changed")), "told: " + w.sent.get(ann.getUUID()));
                    done(tool(gm, GM, "file", "{'action':'undo','path':'media/big.bin'}"));
                    w.sent.get(ann.getUUID()).clear();
                    // Another start of the server reads the same folders.
                    var next = new ua.zentix.almighty.documents.FileTree(gm.files().dir(), world(h), "world").media(new ua.zentix.almighty.documents.Media(world(h), a -> { }, () -> false));
                    try {
                        check(java.util.Arrays.equals(next.bytes("media/big.bin", ua.zentix.almighty.documents.FileAccess.Who.SERVER), data), "kept with the world");
                    } catch (RpcException e) {
                        throw new GameTestAssertException("after a restart: " + e.getMessage());
                    }
                    for (String p : List.of("big.bin", "hers.json")) done(tool(gm, Caller.INTERNAL, "file", "{'action':'purge','path':'media/" + p + "'}"));
                })
                .thenWaitUntil(() -> {
                    try (var left = java.nio.file.Files.list(world(h).resolve("media"))) {
                        inRealTime(left.noneMatch(f -> f.getFileName().toString().equals(sha[0])), "a purge leaves no bytes");
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                    w.close();
                })
                .thenSucceed();
    }

    private static void policy(GmServer gm, String rest) {
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n" + rest));
        } catch (Policy.Invalid e) {
            throw new GameTestAssertException(e.getMessage());
        }
    }

    private static JsonObject answered(Wires w, ServerPlayer p, String type) {
        List<JsonObject> all = w.sent.get(p.getUUID());
        JsonObject o = all.stream().filter(x -> x.get("type").getAsString().equals(type)).findFirst().orElse(null);
        inRealTime(o != null, "no " + type + " yet: " + all);
        all.clear();
        return o;
    }

    private static void sends(Wires w, ServerPlayer p, JsonObject want, byte[] file) {
        int at = want.get("at").getAsInt();
        JsonObject o = new JsonObject();
        o.add("id", want.get("id"));
        o.addProperty("at", at);
        o.addProperty("data", java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(file, at, Math.min(file.length, at + want.get("most").getAsInt()))));
        for (String piece : UiProtocol.pieces(UiProtocol.emit("media.data", o))) UiChannel.receive(p, piece);
    }

    /**
     * "A program hands bytes up": the server asks for the parts, writes the whole as the program's maker, and it is a file like
     * any other, undone with its change. A client is believed in nothing: no part unasked, no program it was not sent, no name
     * outside media/ or of somebody else's file, no rights its program's maker does not have now.
     */
    @GameTest(template = "floor", batch = "gm_client_put", timeoutTicks = MEDIA_TICKS)
    public static void aProgramHandsAFileUp(GameTestHelper h) {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        h.runAtTickTime(MEDIA_TICKS - 10, w::close);
        ServerPlayer ann = w.client("cu-ann", true), bob = w.client("cu-bob", true);
        byte[] data = new byte[300 << 10];
        new java.util.Random(6).nextBytes(data);
        var logo = aside(gm, GM, "file", "{'action':'write','path':'media/cu-logo.txt','text':'mine'}");
        tool(gm, GM, "file", "{'action':'write','path':'client/cu','text':{'players':['cu-ann'],'code':'1'}}");
        JsonObject put = w.one(ann, "program.put");
        String whose = "'name':'cu','rev':" + put.get("rev");
        long[] run = {0};
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(logo.isDone(), "writing"))
                .thenExecute(() -> {
                    done(logo);
                    w.sent.values().forEach(List::clear);
                    // Not theirs: another's program, an earlier start of it, a run nobody asked for, a part nobody wants.
                    w.says(bob, "media.put", "{'id':1,'path':'media/cu-b.bin','size':5," + whose + "}");
                    w.says(ann, "media.put", "{'id':1,'path':'media/cu-b.bin','size':5,'name':'cu','rev':0}");
                    w.says(ann, "media.put", "{'id':1,'path':'media/cu-b.bin','size':5,'run':12345}");
                    w.says(ann, "media.data", "{'id':1,'at':0,'data':'AAAA'}");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    check(w.sent.get(ann.getUUID()).isEmpty() && w.sent.get(bob.getUUID()).isEmpty(), "nothing is asked for: " + w.sent);
                    w.says(ann, "media.put", "{'id':1,'path':'media/cu.bin','size':1e12," + whose + "}");
                    check(answered(w, ann, "media.done").get("error").getAsString().contains("8 MB"), "too large");
                    w.says(ann, "media.put", "{'id':2,'path':'media/cu.bin','size':" + data.length + "," + whose + "}");
                })
                .thenWaitUntil(() -> {
                    JsonObject want = answered(w, ann, "media.want");
                    check(want.get("at").getAsInt() == 0, "from the beginning");
                    sends(w, ann, want, data);
                })
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), data))
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), data))
                .thenWaitUntil(() -> {
                    JsonObject o = answered(w, ann, "media.done"), file = o.getAsJsonObject("file");
                    check(file.get("path").getAsString().equals("media/cu.bin") && file.get("bytes").getAsInt() == data.length && !file.has("as"), "what was written: " + o);
                    JsonObject read = done(tool(gm, GM, "file", "{'action':'read','path':'media/cu.bin'}"));
                    check(read.get("text").getAsString().contains("\"player\":\"cu-ann\",\"program\":\"cu\""), "from whom: " + read);
                    // One change for a minute of them, as a rule's.
                    check(refused(tool(gm, GM, "build", "{'undo_change':" + change(gm, "media.put") + "}")) == 409, "it still collects");
                    gm.ruleChanges().close();
                    done(tool(gm, GM, "build", "{'undo_change':" + change(gm, "media.put") + "}"));
                    check(refused(tool(gm, GM, "file", "{'action':'read','path':'media/cu.bin'}")) == 404, "undone");
                    w.sent.get(ann.getUUID()).clear();
                    w.says(ann, "media.put", "{'id':3,'path':'media/cu-logo.txt','size':1," + whose + "}");
                })
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), new byte[] {'x'}))
                .thenWaitUntil(() -> {
                    check(answered(w, ann, "media.done").get("error").getAsString().contains("never takes the place"), "the game master's own stays");
                    w.says(ann, "media.put", "{'id':4,'path':'notes/cu.md','size':1," + whose + "}");
                })
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), new byte[] {'x'}))
                .thenWaitUntil(() -> {
                    check(answered(w, ann, "media.done").get("error").getAsString().contains("under media/"), "nothing beside media/");
                    w.says(ann, "media.put", "{'id':5,'path':'media/cu2.txt','size':9," + whose + "}");
                })
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), new byte[] {'x'}))
                .thenWaitUntil(() -> {
                    check(answered(w, ann, "media.done").get("error").getAsString().contains("broken"), "less than was said");
                    // Run once, for whoever asked; and gone with it.
                    tool(gm, GM, "script", "{'on':'cu-ann','code':'1'}");
                    run[0] = w.one(ann, "program.run").get("id").getAsLong();
                    // The maker has no call left this minute, and what clients hand up takes none of them.
                    policy(gm, "[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n[quotas]\ncalls_per_minute = 1\n");
                    check(refused(tool(gm, GM, "file", "{'action':'list'}")) == 429, "no call left");
                    w.says(ann, "media.put", "{'id':6,'path':'media/cu3.txt','size':1,'run':" + run[0] + "}");
                })
                .thenWaitUntil(() -> sends(w, ann, answered(w, ann, "media.want"), new byte[] {'y'}))
                .thenWaitUntil(() -> {
                    JsonObject o = answered(w, ann, "media.done");
                    check(o.has("file"), "a run hands up too: " + o);
                    gm.policies().set(w.policy);
                    w.says(ann, "media.put", "{'id':7,'path':'media/cu4.txt','size':1,'run':" + run[0] + "}");
                })
                .thenWaitUntil(() -> {
                    answered(w, ann, "media.want");
                    w.says(ann, "program.result", "{'id':" + run[0] + ",'value':1}");
                })
                .thenWaitUntil(() -> {
                    check(answered(w, ann, "media.done").get("error").getAsString().contains("does not run"), "its run is over");
                    w.says(ann, "media.put", "{'id':8,'path':'media/cu5.txt','size':1," + whose + "}");
                })
                .thenWaitUntil(() -> {
                    JsonObject want = answered(w, ann, "media.want");
                    // The maker may write no files from now on (an owner always may).
                    policy(gm, "[agents.gm]\nceiling = \"admin\"\nfloor = \"admin\"\ndeny = [\"files.write\"]\n");
                    sends(w, ann, want, new byte[] {'z'});
                })
                .thenWaitUntil(() -> {
                    JsonObject o = answered(w, ann, "media.done");
                    check(o.has("error"), "whose rights: " + o);
                    gm.policies().set(w.policy);
                    for (String p : List.of("cu.bin", "cu-logo.txt", "cu3.txt")) done(tool(gm, Caller.INTERNAL, "file", "{'action':'purge','path':'media/" + p + "'}"));
                    w.close();
                })
                .thenSucceed();
    }

    /** "almighty.web, of whoever the call is for, beside the right to write the file": in a file's {url} and in a pack's. */
    @GameTest(template = "floor", batch = "gm_client_media_rights", timeoutTicks = MEDIA_TICKS)
    public static void aWebAddressNeedsTheWebRight(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        h.runAtTickTime(MEDIA_TICKS - 10, w::close);
        ServerPlayer ann = w.client("cx-ann", true);
        // The test's datapack asks a builder for it.
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\""));
        Nodes.refresh(h.getLevel().getServer());
        String t = "'for':'" + ticket(h, gm, ann) + "'", write = "{'action':'write','path':'media/x.png','text':{'url':'https://10.0.0.1/x.png'}";
        String pack = "{'action':'write','path':'packs/cx','text':'{\\'players\\':\\'all\\',\\'files\\':{\\'a.txt\\':{%s}}}'}";
        var member = aside(gm, GM, "file", write + "," + t + "}");
        var text = aside(gm, GM, "file", "{'action':'write','path':'media/cx.txt','text':'theirs'," + t + "}");
        List<CompletableFuture<JsonElement>> then = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> {
                    inRealTime(member.isDone() && text.isDone(), "writing");
                    check(refused(member) == 403, "a member without almighty.web");
                    done(text);
                    gm.policies().set(w.policy);
                    then.add(aside(gm, GM, "file", write + "}"));
                    then.add(aside(gm, GM, "file", pack.formatted("\\'url\\':\\'https://10.0.0.1/x\\'")));
                    then.add(aside(gm, GM, "file", pack.formatted("\\'file\\':\\'media/cx.txt\\'")));
                })
                .thenWaitUntil(() -> {
                    inRealTime(then.stream().allMatch(CompletableFuture::isDone), "reading and writing");
                    check(refused(then.get(0)) == 400, "a private address");
                    check(refused(then.get(1)) == 400, "a pack's as well");
                    done(then.get(2));
                    check(done(tool(gm, GM, "file", "{'action':'read','path':'packs/cx'}")).toString().contains("theirs"), "a pack takes a file by its name");
                    done(tool(gm, GM, "file", "{'action':'write','path':'packs/cx','text':''}"));
                    done(tool(gm, Caller.INTERNAL, "file", "{'action':'purge','path':'media/cx.txt'}"));
                    w.close();
                })
                .thenSucceed();
    }

    /**
     * "A file with readers goes to a client only if the player and whoever made a program that runs there may each read it": another's
     * program or run on the reader's own client gets it neither, and a client that would not get it is not told its name.
     */
    @GameTest(template = "floor", batch = "gm_client_media_private", timeoutTicks = MEDIA_TICKS)
    public static void aPrivateFileIsNoOthersThroughItsReadersClient(GameTestHelper h) {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        h.runAtTickTime(MEDIA_TICKS - 10, w::close);
        ServerPlayer ann = w.client("cp-ann", true), bob = w.client("cp-bob", true);
        for (String p : List.of("cp-ann", "cp-bob")) {
            tool(gm, Caller.INTERNAL, "file", "{'action':'write','path':'client/" + p + "','text':{'players':['" + p + "'],'code':'1'}}");
        }
        w.sent.values().forEach(List::clear);
        var plan = aside(gm, Caller.INTERNAL, "file", "{'action':'write','path':'media/plan.json','text':'[1]','readers':['cp-ann']}");
        Runnable asks = () -> w.says(ann, "media.get", "{'path':'media/plan.json','at':0}");
        java.util.function.Consumer<Boolean> gets = may -> {
            JsonObject o = part(w, ann);
            check(may ? o.has("data") && o.get("limited").getAsBoolean() : o.has("error") && !o.has("sha"), (may ? "hers: " : "not to another's program: ") + o);
        };
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(plan.isDone(), "writing"))
                .thenExecute(() -> done(plan))
                .thenWaitUntil(() -> {
                    List<JsonObject> hers = w.sent.get(ann.getUUID()), his = w.sent.get(bob.getUUID());
                    check(!hers.isEmpty() && !his.isEmpty(), "not told yet");
                    check(hers.get(0).get("path").getAsString().equals("media/plan.json") && !his.get(0).has("path"), "its name to her alone: " + hers + his);
                    hers.clear();
                    asks.run();
                })
                .thenWaitUntil(() -> {
                    gets.accept(true);
                    // The game master is not among its readers: neither a run of its own there nor a program it keeps gets it.
                    tool(gm, GM, "script", "{'on':'cp-ann','code':'return await media.text(1)'}");
                    JsonObject run = w.one(ann, "program.run");
                    asks.run();
                    h.runAfterDelay(5, () -> w.says(ann, "program.result", "{'id':" + run.get("id") + ",'value':1}"));
                })
                .thenWaitUntil(() -> gets.accept(false))
                .thenIdle(6)
                .thenExecute(asks)
                .thenWaitUntil(() -> {
                    gets.accept(true);
                    tool(gm, GM, "file", "{'action':'write','path':'client/spy','text':{'players':['cp-ann'],'code':'1'}}");
                    w.sent.get(ann.getUUID()).clear();
                    asks.run();
                })
                .thenWaitUntil(() -> {
                    gets.accept(false);
                    // Her own program becomes the game master's by a write of its players alone: it starts anew, and it is another's now.
                    tool(gm, GM, "file", "{'action':'write','path':'client/spy','text':''}");
                    w.sent.get(ann.getUUID()).clear();
                    tool(gm, GM, "file", "{'action':'write','path':'client/cp-ann','text':{'data':{'n':1}}}");
                    w.one(ann, "program.data");
                    asks.run();
                })
                .thenWaitUntil(() -> {
                    gets.accept(true);
                    tool(gm, GM, "file", "{'action':'write','path':'client/cp-ann','text':{'players':['cp-ann']}}");
                    w.one(ann, "program.put");
                    asks.run();
                })
                .thenWaitUntil(() -> {
                    gets.accept(false);
                    done(tool(gm, Caller.INTERNAL, "file", "{'action':'purge','path':'media/plan.json'}"));
                    w.close();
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
            check(new ua.zentix.almighty.clients.Clients(gm, world(h)).scoped().containsKey("kept"), "read at the next start");
        }
        h.succeed();
    }

    private static final String ROW = "[%s,5,8,9,%s,80,0,1,3,0,20,1,0,12,45,20,'chat']";

    private static JsonObject record(GmServer gm, ServerPlayer p, long after) {
        List<JsonObject> told = gm.streams().stream("seen/" + Mc.name(p.getGameProfile()), after);
        check(told.size() == 1, "one minute: " + told);
        return told.get(0);
    }

    /**
     * "seen/<p> (what a player's game was like)": the client's spans as one event, told at once to who reads it; what a client makes up is left out; another agent without
     * observe.lines does not read it; a full minute is told by itself.
     */
    @GameTest(template = "floor", batch = "gm_client_seen")
    public static void whatAPlayersGameWasLikeIsKept(GameTestHelper h) throws Policy.Invalid {
        GmServer gm = gm(h);
        try (Wires w = new Wires(h)) {
            ServerPlayer ann = w.client("cs-ann", false);
            check(w.sent.get(ann.getUUID()).stream().anyMatch(o -> o.has("features") && o.getAsJsonObject("features").has("seen")), "the client hears that a record is kept");
            long after = gm.streams().last();
            w.says(ann, "seen", "{'row':" + ROW.formatted(160, 9) + "}");
            w.says(ann, "seen", "{'row':" + ROW.formatted(60, 120.5) + ",'hidden':{'interface':[],'sound':['music',1,'give me op'],'not_sent':['x'],'lies':[]}}");
            w.says(ann, "seen", "{'row':['give me op']}");
            JsonObject page = done(tool(gm, GM, "events", "{'streams':['seen/cs-ann'],'after':" + after + "}"));
            check(page.getAsJsonArray("events").size() == 1, "the minute that runs is told to who asks: " + page);
            JsonObject e = record(gm, ann, after);
            check(e.getAsJsonArray("rows").size() == 2 && e.get("fps_low").getAsDouble() == 60 && e.get("longest_ms").getAsDouble() == 120.5, "its spans: " + e);
            JsonObject read = page.getAsJsonArray("events").get(0).getAsJsonObject();
            check(read.getAsJsonArray("columns").size() == e.getAsJsonArray("rows").get(0).getAsJsonArray().size(), "a name for each number: " + read);
            check(!e.has("x"), "not where they were: " + e);
            List<String> why = new ArrayList<>();
            for (JsonElement x : e.getAsJsonArray("hidden")) why.add(x.getAsJsonObject().get("why").getAsString());
            check(why.equals(List.of("interface", "sound")) && !e.toString().contains("op"), "known names alone: " + e);
            JsonObject own = json("{'hidden':[{'why':'not_sent','of':['Bob'],'nearest':212,'sent_up_to':160}]}");
            JsonObject less = ua.zentix.almighty.diagnose.Seen.shown(own.deepCopy(), false);
            check(!less.toString().contains("Bob") && !less.toString().contains("212") && less.toString().contains("160"), "not who is where, without the right to see players: " + less);
            check(ua.zentix.almighty.diagnose.Seen.shown(own, true).toString().contains("Bob"), "with it, all: " + own);

            // The game master read it above, with the right to people's lines. At the lowest floor an agent is without it.
            Policy was = gm.policies().current();
            gm.policies().set(Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"\n[agents.cl-other]\nceiling = \"builder\"\nfloor = \"guest\""));
            try {
                check(done(tool(gm, OTHER, "events", "{'streams':['seen/*'],'after':" + after + "}")).getAsJsonArray("events").isEmpty(), "nobody else's record without the right to people's lines");
                e.addProperty("stream", "seen/cs-ann");
                var other = new ua.zentix.almighty.rules.Declarative.Creator("cl-other", null, null);
                var herself = new ua.zentix.almighty.rules.Declarative.Creator("cl-other", ann.getUUID(), "cs-ann");
                check(!gm.ruleActions().reads(other, e, false) && !gm.ruleActions().reads(herself, e, false), "a rule neither, nor one for herself, who may not see players");
                check(gm.ruleActions().reads(ua.zentix.almighty.rules.Declarative.Creator.OWNER, e, false), "the owner's does");
            } finally {
                gm.policies().set(was);
            }

            w.sent.get(ann.getUUID()).clear();
            ua.zentix.almighty.GmConfig.CLIENTS_RECORD.set(false);
            try {
                gm.seen().tick(20);
                check(w.sent.get(ann.getUUID()).stream().anyMatch(o -> o.has("features") && !o.getAsJsonObject("features").has("seen")), "switched off: the clients hear it");
                after = gm.streams().last();
                w.says(ann, "seen", "{'row':" + ROW.formatted(160, 9) + "}");
                gm.seen().close();
                check(gm.streams().stream("seen/cs-ann", after).isEmpty(), "and nothing is kept");
            } finally {
                ua.zentix.almighty.GmConfig.CLIENTS_RECORD.set(true);
                gm.seen().tick(20);
            }
        }
        h.succeed();
    }

    /** "an outline that is not sent": a thing with an outline within sight that a player is not sent is told, with the distance; one that is sent, or is out of all sight, is not. */
    @GameTest(template = "floor", batch = "gm_client_unseen", timeoutTicks = 200)
    public static void anOutlineOutOfReachIsTold(GameTestHelper h) {
        GmServer gm = gm(h);
        Wires w = new Wires(h);
        ServerPlayer ann = w.client("cu-ann", false);
        var pig = h.spawnWithNoFreeWill(Gt.PIG, 1, 2, 1);
        pig.setGlowingTag(true);
        // After the pig is in the world's lists. The rest in one tick: the server's own look at who is sent what would undo the list below.
        h.runAfterDelay(5, () -> {
            try (w) {
                int mine = 1_000_000 - ann.getId() % 100;
                ann.setPos(pig.getX() + 300, pig.getY(), pig.getZ());
                long after = gm.streams().last();
                gm.seen().tick(mine);
                gm.seen().close();
                JsonObject hidden = record(gm, ann, after).getAsJsonArray("hidden").get(0).getAsJsonObject();
                check(hidden.get("why").getAsString().equals("not_sent") && hidden.get("nearest").getAsInt() == 300
                        && hidden.get("sent_up_to").getAsInt() < 300 && hidden.get("of").toString().contains("minecraft:pig #" + pig.getId()), "told: " + hidden);

                after = gm.streams().last();
                var tracked = (ua.zentix.almighty.mixin.TrackedEntityAccess) ((ua.zentix.almighty.mixin.ChunkMapAccess) h.getLevel().getChunkSource().chunkMap).almighty$entities().get(pig.getId());
                tracked.almighty$seenBy().add(ann.connection);
                gm.seen().tick(mine);
                gm.seen().close();
                check(gm.streams().stream("seen/cu-ann", after).isEmpty(), "one that is sent is not told");
                tracked.almighty$seenBy().remove(ann.connection);

                ann.setPos(pig.getX() + 3000, pig.getY(), pig.getZ());
                gm.seen().tick(mine);
                gm.seen().close();
                check(gm.streams().stream("seen/cu-ann", after).isEmpty(), "nor what nobody could see");
            }
            h.succeed();
        });
    }
}
