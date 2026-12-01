"""The api backend's own mechanisms (api.py), on stub transports: the tool loop, prompt-cache breakpoints and the
byte-stable prefix, suspend to disk and resume, the SDK's retries of 529/429/timeouts (the real SDK on a mock HTTP
transport), cost from usage, lanes, the MCP client and the settings. The runner's behaviour on this backend (cap,
retry, budget, handoff, consolidator...) is test_runner.py's *Api classes.
Run: python3 -m unittest discover -s mcp/gm/runner/tests (needs the anthropic and httpx packages)."""
import asyncio
import json
import os
import stat
import sys
import tempfile
import types
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import fakes  # noqa: E402
import api  # noqa: E402
import config  # noqa: E402
from sessions import Starts  # noqa: E402


try:
    import anthropic  # noqa: F401
    import httpx  # noqa: F401
    HAVE_SDK = True
except ImportError:
    HAVE_SDK = False
NEEDS_SDK = unittest.skipUnless(HAVE_SDK, "needs the anthropic and httpx packages (CI installs them)")


def msg(content, stop="end_turn", usage=None, model="claude-sonnet-5-5"):
    return types.SimpleNamespace(model=model, content=content, stop_reason=stop,
                                 usage=usage or {"input_tokens": 10, "output_tokens": 5})


class Scripted:
    """client.beta.messages.create answering from a list; every request kept (deep-copied as JSON)."""

    def __init__(self, answers):
        self.answers, self.requests = list(answers), []
        self.beta = self.messages = self

    async def create(self, **kw):
        self.requests.append(json.loads(json.dumps(kw)))
        await asyncio.sleep(0)
        a = self.answers.pop(0)
        if isinstance(a, Exception):
            raise a
        return a

    async def close(self):
        pass


def factory(answers, **kw):
    s = config.Settings(backend="api", state_dir=tempfile.mkdtemp(prefix="api-test-"), **kw)
    f = api.ApiFactory(s, "tok", "key", Starts(4), client=Scripted(answers), mcp=fakes.StubMcp(None))
    return f


SAY = {"type": "tool_use", "id": "t1", "name": "say", "input": {"text": "Hi Ann", "to": ["Ann"], "lease": "l1"}}


class ToolLoop(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.f = factory([msg([{"type": "thinking", "thinking": "", "signature": "s1"}, SAY], "tool_use"),
                          msg([{"type": "text", "text": "done"}])])
        await self.f.prepare()

    async def test_say_through_the_mod_then_end(self):
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann", handoff=self._handoff)
        await s.start()
        res = await s.turn("New message", 30)
        self.assertIsNone(res.err)
        self.assertTrue(res.said)
        self.assertEqual(1, res.tools)
        self.assertIsNotNone(res.say_s)
        self.assertEqual("done", res.final)
        self.assertEqual([("say", SAY["input"], "runner-front-Ann")], self.f.mcp.calls, "the session's own worker name")
        second = self.f.client.requests[1]["messages"]
        self.assertEqual({"type": "thinking", "thinking": "", "signature": "s1"}, second[1]["content"][0],
                         "thinking blocks go back unchanged")
        self.assertEqual("tool_result", second[2]["content"][0]["type"])
        self.assertEqual("t1", second[2]["content"][0]["tool_use_id"])
        # two calls of 10 in + 5 out at Sonnet 5.5's list price
        self.assertAlmostEqual(2 * (10 * 2 + 5 * 10) / 1e6, res.cost)
        self.assertEqual({"input_tokens": 20, "output_tokens": 10, "cache_read_input_tokens": 0,
                          "cache_creation_input_tokens": 0}, res.usage)

    async def test_parallel_tool_uses_answered_in_one_message(self):
        a = dict(SAY, id="a")
        b = {"type": "tool_use", "id": "b", "name": "command", "input": {"commands": ["time set day"]}}
        self.f.client.answers = [msg([a, b], "tool_use"), msg([{"type": "text", "text": ""}])]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        await s.turn("x", 30)
        results = self.f.client.requests[1]["messages"][2]["content"]
        self.assertEqual(["a", "b"], [r["tool_use_id"] for r in results])

    async def test_refusal_and_api_errors_are_failed_attempts(self):
        self.f.client.answers = [msg([], "refusal")]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        res = await s.turn("x", 30)
        self.assertIn("refusal", res.err)
        self.assertFalse(s.alive)

    async def test_max_tokens_is_a_failed_attempt(self):
        cut = {"type": "tool_use", "id": "c", "name": "build", "input": {}}
        self.f.client.answers = [msg([cut], "max_tokens")]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        res = await s.turn("x", 30)
        self.assertIn("max_tokens", res.err)
        self.assertEqual([], self.f.mcp.calls, "a truncated tool use never runs")

    async def test_a_cut_turn_is_never_saved_with_a_dangling_tool_use(self):
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        s.messages += [{"role": "user", "content": [{"type": "text", "text": "x"}]},
                       {"role": "assistant", "content": [SAY]}]
        await s.close()
        self.assertEqual(["user"], [m["role"] for m in self.f.store.load(s.session_id)])

    async def test_a_fallback_model_without_a_price_is_counted_and_logged(self):
        logged = []
        self.f.log = logged.append
        self.f.client.answers = [msg([{"type": "text", "text": "x"}], model="claude-future-1")]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        res = await s.turn("x", 30)
        self.assertAlmostEqual((10 * 2 + 5 * 10) / 1e6, res.cost, msg="at the lane model's price")
        self.assertEqual(1, len(logged))

    async def test_an_api_error_after_the_say_is_late(self):
        self.f.client.answers = [msg([SAY], "tool_use"), RuntimeError("overloaded")]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann")
        await s.start()
        res = await s.turn("x", 30)
        self.assertIsNone(res.err)
        self.assertIn("overloaded", res.late_error, "the player has the answer: not retried")

    async def test_handoff_is_the_runners_tool(self):
        ho = {"type": "tool_use", "id": "h", "name": "handoff", "input": {"task": "castle 30x30"}}
        self.f.client.answers = [msg([ho], "tool_use"), msg([{"type": "text", "text": ""}])]
        s = self.f.session("front", "CHAR", "front-Ann", player="Ann", handoff=self._handoff)
        await s.start()
        res = await s.turn("x", 30)
        self.assertTrue(res.handed_off)
        self.assertEqual(["castle 30x30"], self.tasks)
        self.assertEqual([], self.f.mcp.calls, "never sent to the mod")

    async def _handoff(self, task):
        self.tasks = getattr(self, "tasks", []) + [task]
        return "handed off: the master is on it"


class Caching(unittest.IsolatedAsyncioTestCase):
    async def test_one_byte_stable_prefix_and_breakpoints_on_the_last_two_user_turns(self):
        f = factory([msg([SAY], "tool_use"), msg([{"type": "text", "text": ""}]),
                     msg([SAY], "tool_use"), msg([{"type": "text", "text": ""}]),
                     msg([{"type": "text", "text": "hey"}])])
        await f.prepare()
        a = f.session("front", "CHAR+FRONT", "front-Ann", player="Ann", handoff=lambda t: None)
        b = f.session("front", "CHAR+FRONT", "front-Bob", player="Bob", handoff=lambda t: None)
        await a.start()
        await b.start()
        await a.turn("one", 30)
        await a.turn("two", 30)
        await b.turn("hello", 30)
        reqs = f.client.requests
        prefix = {json.dumps([r["tools"], r["system"]]) for r in reqs}
        self.assertEqual(1, len(prefix), "tools and system byte for byte the same in every request of the lane")
        self.assertEqual("handoff", reqs[0]["tools"][-1]["name"])
        self.assertEqual({"type": "ephemeral"}, reqs[0]["system"][-1]["cache_control"], "the prefix is cached")
        self.assertEqual(["status", "command", "say", "notes", "call", "handoff"], [t["name"] for t in reqs[0]["tools"]])
        self.assertIn("game master tools", reqs[0]["system"][-1]["text"], "the server's MCP instructions, as the CLI gets")
        last = reqs[3]["messages"]   # Ann's second turn, after its tool result
        marked = [i for i, m in enumerate(last) if any("cache_control" in c for c in m["content"])]
        self.assertEqual([4, 6], marked, "the newest two user turns (the new message and its tool result)")
        self.assertTrue(all(m["role"] == "user" for i, m in enumerate(last) if i in marked))
        # Each request starts with what the one before sent (breakpoints aside): the cached part is re-read.
        strip = lambda ms: [dict(m, content=[{k: v for k, v in c.items() if k != "cache_control"} for c in m["content"]])
                            for m in ms]
        for x, y in zip(reqs[:3], reqs[1:4]):
            self.assertEqual(strip(x["messages"]), strip(y["messages"])[:len(x["messages"])])
        self.assertFalse(any("cache_control" in c for m in a.messages for c in m["content"]), "kept history unmarked")

    async def test_master_has_no_handoff_and_its_own_lane(self):
        f = factory([msg([{"type": "text", "text": "ok"}], model="claude-opus-5-5")])
        await f.prepare()
        s = f.session("master", "CHAR+MASTER", "master-Ann-0", player="Ann")
        await s.start()
        await s.turn("task", 30)
        r = f.client.requests[0]
        self.assertNotIn("handoff", [t["name"] for t in r["tools"]])
        self.assertEqual(("claude-opus-5-5", {"effort": "medium"}), (r["model"], r["output_config"]))
        self.assertEqual("default", r["fallbacks"])

    async def test_lanes_and_fallbacks(self):
        f = factory([msg([{"type": "text", "text": "{}"}], model="claude-haiku-5-5"), msg([SAY], "tool_use"),
                     msg([{"type": "text", "text": ""}])])
        await f.prepare()
        text, dollars = await f.one_shot("consolidator", "SYS", "lines", "cons-Ann")
        r = f.client.requests[0]
        self.assertEqual(("claude-haiku-5-5", {"effort": "low"}), (r["model"], r["output_config"]))
        self.assertNotIn("fallbacks", r, "Haiku has no server-side fallback")
        self.assertEqual("{}", text)
        self.assertAlmostEqual((10 * 0.10 + 5 * 0.50) / 1e6, dollars)
        s = f.session("front", "C", "front-Ann", player="Ann")
        await s.start()
        await s.turn("x", 30)
        r = f.client.requests[1]
        self.assertEqual(("claude-sonnet-5-5", {"effort": "low"}), (r["model"], r["output_config"]))
        self.assertEqual(["server-side-fallback-2026-07-01"], r["betas"])


class Store(unittest.IsolatedAsyncioTestCase):
    async def test_suspend_writes_and_frees_resume_reads_the_same(self):
        f = factory([msg([SAY], "tool_use"), msg([{"type": "text", "text": ""}]), msg([{"type": "text", "text": "x"}])])
        await f.prepare()
        s = f.session("front", "C", "front-Ann", player="Ann")
        await s.start()
        await s.turn("one", 30)
        kept = json.loads(json.dumps(s.messages))
        self.assertGreater(s.bytes(), 0)
        self.assertEqual(1, f.describe()["api_live"])
        await s.close()
        self.assertIsNone(s.messages, "nothing in memory while suspended")
        self.assertEqual(0, f.describe()["api_live"])
        self.assertTrue(os.path.exists(f.store.path(s.session_id)))
        again = f.session("front", "C", "front-Ann", player="Ann", resume=s.session_id)
        await again.start()
        self.assertEqual(kept, again.messages)
        await again.turn("two", 30)
        sent = [dict(m, content=[{k: v for k, v in c.items() if k != "cache_control"} for c in m["content"]])
                for m in f.client.requests[2]["messages"][:len(kept)]]
        self.assertEqual(kept, sent, "the resumed request starts with the suspended history: its cache is re-read")

    async def test_a_new_conversation_drops_the_old_and_a_missing_file_fails_the_start(self):
        f = factory([])
        old = f.session("front", "C", "front-Ann", player="Ann")
        await old.start()
        old.messages = [{"role": "user", "content": [{"type": "text", "text": "x"}]}]
        await old.close()
        other = f.session("front", "C", "front-Ann_2", player="Ann 2")
        await other.start()
        other.messages = [{"role": "user", "content": [{"type": "text", "text": "y"}]}]
        await other.close()
        new = f.session("front", "C", "front-Ann", player="Ann")
        await new.start()
        self.assertFalse(os.path.exists(f.store.path(old.session_id)))
        self.assertTrue(os.path.exists(f.store.path(other.session_id)), "another player's (a key with the same start) stays")
        gone = f.session("front", "C", "front-Ann", player="Ann", resume=old.session_id)
        with self.assertRaises(RuntimeError):
            await gone.start()   # runtime.py: a failed attempt, retried as a new session from the mod's memory

    async def test_kill_drops_and_master_is_never_kept(self):
        f = factory([])
        s = f.session("front", "C", "front-Ann", player="Ann")
        await s.start()
        s.messages.append({"role": "user", "content": [{"type": "text", "text": "x"}]})
        f.store.save(s.session_id, s.messages)
        s.kill()
        self.assertFalse(os.path.exists(f.store.path(s.session_id)))
        m = f.session("master", "C", "master-Ann-0", player="Ann")
        await m.start()
        m.messages.append({"role": "user", "content": [{"type": "text", "text": "x"}]})
        await m.close()
        self.assertFalse(os.path.exists(f.store.path(m.session_id)))

    def test_prune(self):
        st = api.Store(tempfile.mkdtemp())
        st.save("front-a-1", [])
        st.save("front-b-2", [])
        os.utime(st.path("front-a-1"), (1000, 1000))
        st.prune(600, now=2000)
        self.assertFalse(os.path.exists(st.path("front-a-1")))
        self.assertTrue(os.path.exists(st.path("front-b-2")))


class Cost(unittest.TestCase):
    def test_list_prices_with_cache(self):
        u = {"input_tokens": 1000, "output_tokens": 400, "cache_read_input_tokens": 70000,
             "cache_creation_input_tokens": 1400}
        # Sonnet 5.5: $2 in, $10 out, $0.10 cache read, 1.25 x $2 cache write (per million)
        self.assertAlmostEqual((1000 * 2 + 400 * 10 + 70000 * 0.10 + 1400 * 2.5) / 1e6, api.cost("claude-sonnet-5-5", u))
        self.assertAlmostEqual((1000 * 4 + 400 * 20 + 70000 * 0.20 + 1400 * 5) / 1e6, api.cost("claude-opus-5-5", u))
        self.assertAlmostEqual((1000 * 0.1 + 400 * 0.5 + 70000 * 0.01 + 1400 * 0.125) / 1e6, api.cost("claude-haiku-5-5", u))

    def test_haiku_past_100k_and_owner_prices(self):
        u = {"input_tokens": 0, "output_tokens": 0, "cache_read_input_tokens": 100_001}
        self.assertAlmostEqual(100_001 * 0.05 / 1e6, api.cost("claude-haiku-5-5", u))
        with self.assertRaises(KeyError):
            api.cost("claude-new", u)
        self.assertAlmostEqual(100_001 * 0.3 / 1e6, api.cost("claude-new", u, {"claude-new": (3.0, 15.0, 0.3)}))


@NEEDS_SDK
class Retries(unittest.IsolatedAsyncioTestCase):
    """The real SDK on a mock HTTP transport: 529 (overloaded), 429 (rate limit) and a timeout are retried with backoff;
    a request still failing after `api_retries` is a failed attempt (test_runner.py: requeued, then the player told)."""

    def client(self, answers, retries=4):
        import anthropic
        import httpx2
        seen = []

        def handler(request):
            seen.append(request.url.path)
            a = answers.pop(0)
            if isinstance(a, Exception):
                raise a
            status, body = a
            return httpx2.Response(status, json=body, headers={"retry-after-ms": "1", "content-type": "application/json"})
        c = anthropic.AsyncAnthropic(api_key="sk-test", max_retries=retries, timeout=5.0,
                                     http_client=anthropic.DefaultAsyncHttpxClient(transport=httpx2.MockTransport(handler)))
        return c, seen

    OK = (200, {"id": "msg_1", "type": "message", "role": "assistant", "model": "claude-sonnet-5-5",
                "content": [{"type": "text", "text": "hi"}], "stop_reason": "end_turn", "stop_sequence": None,
                "usage": {"input_tokens": 12, "output_tokens": 3}})

    def err(self, status, kind):
        return (status, {"type": "error", "error": {"type": kind, "message": kind}})

    async def test_529_429_and_timeout_retried(self):
        import httpx2
        c, seen = self.client([self.err(529, "overloaded_error"), self.err(429, "rate_limit_error"),
                               httpx2.ReadTimeout("slow"), self.OK])
        s = config.Settings(backend="api", state_dir=tempfile.mkdtemp())
        f = api.ApiFactory(s, "tok", "sk-test", Starts(4), client=c, mcp=fakes.StubMcp(None))
        await f.prepare()
        sess = f.session("front", "C", "front-Ann", player="Ann")
        await sess.start()
        res = await sess.turn("x", 30)
        self.assertIsNone(res.err)
        self.assertEqual("hi", res.final)
        self.assertEqual(4, len(seen), "three failures, then the answer")
        self.assertAlmostEqual((12 * 2 + 3 * 10) / 1e6, res.cost)

    async def test_still_failing_is_a_failed_attempt(self):
        c, seen = self.client([self.err(529, "overloaded_error")] * 3, retries=2)
        s = config.Settings(backend="api", state_dir=tempfile.mkdtemp())
        f = api.ApiFactory(s, "tok", "sk-test", Starts(4), client=c, mcp=fakes.StubMcp(None))
        await f.prepare()
        sess = f.session("front", "C", "front-Ann", player="Ann")
        await sess.start()
        res = await sess.turn("x", 30)
        self.assertIn("529", res.err)
        self.assertEqual(3, len(seen))


@NEEDS_SDK
class McpClient(unittest.IsolatedAsyncioTestCase):
    async def test_list_call_and_busy(self):
        import httpx
        got = []
        answers = [(503, {"error": {"code": -32603, "message": "busy"}}),
                   (200, {"jsonrpc": "2.0", "id": 2, "result": {"content": [
                       {"type": "text", "text": "Said to Ann."}, {"type": "image", "data": "AAA", "mimeType": "image/png"}],
                       "isError": False}}),
                   (200, {"jsonrpc": "2.0", "id": 3, "result": {"tools": [
                       {"name": "say", "description": "Say.", "inputSchema": {"type": "object", "properties": {}}}]}}),
                   (200, {"jsonrpc": "2.0", "id": 4, "error": {"code": -32602, "message": "Unknown tool: x"}})]

        def handler(request):
            got.append((json.loads(request.content), dict(request.headers)))
            status, body = answers.pop(0)
            return httpx.Response(status, json=body)
        m = api.Mcp("http://b/mcp", "tok", client=httpx.AsyncClient(transport=httpx.MockTransport(handler)))
        out, err = await m.call("say", {"text": "hi"}, "runner-front-Ann")
        self.assertFalse(err)
        self.assertEqual({"type": "image", "source": {"type": "base64", "media_type": "image/png", "data": "AAA"}}, out[1])
        self.assertEqual(2, len(got), "a 503 (the bridge's pool full) is tried again")
        body, headers = got[1]
        self.assertEqual(("tools/call", {"name": "say", "arguments": {"text": "hi"}}), (body["method"], body["params"]))
        self.assertEqual("runner-front-Ann", headers["x-almighty-worker"])
        self.assertEqual("Bearer tok", headers["authorization"])
        tools = await m.tools("runner")
        self.assertEqual([{"name": "say", "description": "Say.", "input_schema": {"type": "object", "properties": {}}}], tools)
        out, err = await m.call("x", {}, "w")
        self.assertTrue(err, "a protocol error is the tool's error, which the model reads")

        def broken(request):
            raise httpx.ReadTimeout("lost")
        m2 = api.Mcp("http://b/mcp", "tok", client=httpx.AsyncClient(transport=httpx.MockTransport(broken)))
        out, err = await m2.call("build", {}, "w")
        self.assertTrue(err)
        self.assertIn("ReadTimeout", out[0]["text"], "a transport failure too: the turn goes on, never replayed whole")
        await m.close()


class Settings(unittest.TestCase):
    def write(self, text):
        f = tempfile.NamedTemporaryFile("w", suffix=".toml", delete=False)
        f.write(text)
        f.close()
        return f.name

    def test_api_defaults_and_owner_values(self):
        s = config.load(self.write('backend = "api"\n'), env={})
        self.assertEqual((400, 64), (s.max_live, s.max_workers), "a conversation is kilobytes: every player stays live")
        s = config.load(self.write('backend = "api"\nmax_live = 50\n'), env={})
        self.assertEqual(50, s.max_live)
        self.assertEqual(24, config.load(None, env={}).max_live, "the cli keeps its measured default")
        s = config.load(self.write('backend = "api"\n[prices]\n"claude-x" = [1, 2, 0.1]\n'), env={})
        self.assertEqual({"claude-x": (1.0, 2.0, 0.1)}, s.prices)

    def test_subscription_needs_the_cli(self):
        with self.assertRaises(ValueError) as e:
            config.load(self.write('backend = "api"\nauth = "subscription"\n'), env={})
        self.assertIn("cli", str(e.exception))
        with self.assertRaises(ValueError):
            config.load(self.write('backend = "rest"\n'), env={})

    def test_key_from_env_or_a_private_file(self):
        s = config.Settings(backend="api")
        self.assertEqual("sk-env", config.api_key(s, {"ANTHROPIC_API_KEY": "sk-env\n"}))
        with self.assertRaises(ValueError):
            config.api_key(s, {})
        with self.assertRaises(ValueError):
            config.api_key(config.Settings(backend="api", api_key_file="/nonexistent/key"), {})
        path = self.write("sk-file\n")
        os.chmod(path, 0o644)
        with self.assertRaises(ValueError) as e:
            config.api_key(config.Settings(backend="api", api_key_file=path), {})
        self.assertNotIn("sk-file", str(e.exception), "never in an error")
        os.chmod(path, stat.S_IRUSR | stat.S_IWUSR)
        self.assertEqual("sk-file", config.api_key(config.Settings(backend="api", api_key_file=path), {}))


if __name__ == "__main__":
    unittest.main()
