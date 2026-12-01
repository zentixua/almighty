"""The load test against a server someone else runs (lab, X8): reading its directory, the live-port guard, the owner's
policy lines, finding its JVM, the agent tokens, the preflight's verdicts and the run's defaults.

  python3 -m unittest discover -s tools/loadtest/tests"""
import os
import stat
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import lab  # noqa: E402
import loadtest  # noqa: E402


def put(path, text):
    with open(path, "w") as f:
        f.write(text)


def get(path):
    with open(path) as f:
        return f.read()


def server_dir(props=None, common=None, policy=None):
    d = tempfile.mkdtemp(prefix="lt-lab-")
    if props is not None:
        put(os.path.join(d, "server.properties"), props)
    os.makedirs(os.path.join(d, "config", "almighty"))
    if common is not None:
        put(os.path.join(d, "config", "almighty-common.toml"), common)
    if policy is not None:
        put(os.path.join(d, "config", "almighty", "policy.toml"), policy)
    return d


GOOD = {"mc_port": 25595, "online_mode": False, "players": 10, "mem_avail_mb": 8000, "cpus": 8, "node": "/n", "uv": "/u",
        "bridge_url": "http://127.0.0.1:25695", "gm_floor": "member",
        "driver_status": {"rights": {"floor": "owner"}, "connection": {"preset": "friends", "identity": "offline"},
                          "profile": {"name": "survival-friends"}, "tps": 20.0, "mspt": 3.1,
                          "requests": {"queued": 0, "leased": 0}},
        "observer_status": {"rights": {"floor": "guest"}}}


def verdicts(**over):
    f = dict(GOOD, **over)
    return {what: s for s, what, _ in lab.judge(f)}


class ServerDirTest(unittest.TestCase):
    def test_properties_as_java_reads_them(self):
        p = lab.read_properties("# c\n! c\nlevel-type=minecraft\\:flat\nserver-port = 25595\nmotd:a=b\nempty=\n")
        self.assertEqual(p["level-type"], "minecraft:flat")
        self.assertEqual(p["server-port"], "25595")
        self.assertEqual(p["motd"], "a=b")
        self.assertEqual(p["empty"], "")

    def test_endpoints_from_the_owners_files(self):
        d = server_dir("server-port=25595\nonline-mode=false\nserver-ip=\n",
                       "[bridge]\n\thost = \"0.0.0.0\"\n\tport = 25695\n")
        e = lab.endpoints(d)
        self.assertEqual((e["mc_host"], e["mc_port"], e["online_mode"]), ("127.0.0.1", 25595, False))
        self.assertEqual(e["bridge_url"], "http://127.0.0.1:25695")

    def test_endpoints_default_to_the_games_and_mods_defaults(self):
        e = lab.endpoints(server_dir())
        self.assertEqual((e["mc_port"], e["bridge_port"], e["online_mode"], e["properties"]), (25565, 25650, True, False))

    def test_tls_bridge_is_https(self):
        d = server_dir("server-port=25595\n", "[bridge]\nport = 25695\ntls_cert = \"c.pem\"\ntls_key = \"k.pem\"\n")
        self.assertEqual(lab.endpoints(d)["bridge_url"], "https://127.0.0.1:25695")


class GuardTest(unittest.TestCase):
    def test_live_port_refused_unless_known(self):
        self.assertIn("25565", lab.port_guard(25565))
        self.assertIsNone(lab.port_guard(25565, i_know=True))
        self.assertIsNone(lab.port_guard(25595))

    def test_external_run_refuses_the_live_port(self):
        d = server_dir("server-port=25565\n")
        a = loadtest.defaults(loadtest.parser().parse_args(
            ["run", "--server", d, "--external", "--players", "1", "--tag", "t", "--out", tempfile.mkdtemp()]))
        with self.assertRaises(SystemExit) as e:
            loadtest.Run(a)
        self.assertIn("25565", str(e.exception))

    def test_external_prepare_refuses_the_live_port(self):
        d = server_dir("server-port=25565\n")
        with self.assertRaises(SystemExit):
            loadtest.main(["prepare", "--server", d, "--external"])
        self.assertFalse(os.path.exists(lab.token_path(d, "driver")))


class PolicyTest(unittest.TestCase):
    def test_empty_policy_needs_everything(self):
        top, tables = lab.policy_needs(None)
        self.assertEqual(top, ['identity = "offline"'])
        self.assertEqual(tables, ["[agents.driver]", 'ceiling = "owner"', 'floor = "owner"', "",
                                  "[agents.observer]", 'ceiling = "guest"', 'floor = "guest"'])

    def test_complete_policy_needs_nothing(self):
        p = {"preset": "friends", "identity": "offline", "agents": {"driver": {"ceiling": "owner", "floor": "owner"},
                                                                    "observer": {"ceiling": "guest", "floor": "guest"}}}
        self.assertEqual(lab.policy_needs(p), ([], []))

    def test_private_preset_and_a_wrong_floor_named(self):
        top, tables = lab.policy_needs({"preset": "private", "identity": "offline",
                                        "agents": {"driver": {"ceiling": "owner", "floor": "owner"},
                                                   "observer": {"ceiling": "guest", "floor": "member"}}})
        self.assertEqual(top, ['preset = "friends"'])
        self.assertEqual(tables[0], "[agents.observer]")

    def test_instructions_name_the_real_reload_and_online_mode(self):
        d = server_dir("online-mode=true\n", policy='preset = "friends"\n')
        text = lab.instructions(d, lab.read_policy(d), lab.endpoints(d))
        self.assertIn("/almighty reload", text)
        self.assertIn("online-mode=false", text)
        self.assertIn("[agents.driver]", text)
        self.assertIn('identity = "offline"', text)

    def test_prepare_external_writes_only_tokens(self):
        policy = 'preset = "private"\n'
        d = server_dir("server-port=25595\nonline-mode=true\n", policy=policy)
        before = get(os.path.join(d, "server.properties"))
        loadtest.main(["prepare", "--server", d, "--external"])
        self.assertEqual(get(os.path.join(d, "config", "almighty", "policy.toml")), policy)
        self.assertEqual(get(os.path.join(d, "server.properties")), before)
        self.assertFalse(os.path.exists(os.path.join(d, "world")))
        self.assertFalse(os.path.exists(os.path.join(d, "loadtest.json")))


class TokensTest(unittest.TestCase):
    def test_written_once_private(self):
        d = server_dir()
        first = lab.write_tokens(d)
        self.assertEqual([c for _, _, c in first], [True, True])
        tok = get(lab.token_path(d, "driver"))
        self.assertEqual(len(tok), 64)
        self.assertEqual(stat.S_IMODE(os.stat(lab.token_path(d, "driver")).st_mode), 0o600)
        again = lab.write_tokens(d)
        self.assertEqual([c for _, _, c in again], [False, False])
        self.assertEqual(get(lab.token_path(d, "driver")), tok)


class PidTest(unittest.TestCase):
    def test_the_jvm_in_the_server_directory(self):
        d = tempfile.mkdtemp()
        ps = {10: (1, d, "/usr/bin/crafty"), 11: (10, d, "/bin/sh ./run.sh nogui"),
              12: (11, d, "java @user_jvm_args.txt @libraries/net/neoforged/neoforge/21.1.264/unix_args.txt nogui"),
              13: (12, d, "java -version"), 20: (1, "/elsewhere", "java -jar other.jar"), 21: (1, None, "java")}
        self.assertEqual(lab.find_server_pid(d + "/", ps), (12, None))

    def test_none_or_several_ask_for_the_pid(self):
        d = tempfile.mkdtemp()
        pid, why = lab.find_server_pid(d, {5: (1, "/x", "java")})
        self.assertIsNone(pid)
        self.assertIn("--server-pid", why)
        pid, why = lab.find_server_pid(d, {5: (1, d, "/usr/lib/jvm/bin/java a"), 6: (1, d, "java b")})
        self.assertIsNone(pid)
        self.assertIn("5, 6", why)

    def test_this_process_is_found_by_its_directory(self):
        d = tempfile.mkdtemp()
        ps = {os.getpid(): (os.getppid(), d, "java fake")}
        self.assertEqual(lab.find_server_pid(d, ps)[0], os.getpid())
        self.assertIn(os.getpid(), lab.proc_table())


class JudgeTest(unittest.TestCase):
    def test_a_ready_lab_passes(self):
        text, fails = lab.report(lab.judge(dict(GOOD)))
        self.assertEqual(fails, 0, text)

    def test_live_port_fails_unless_known(self):
        self.assertEqual(verdicts(mc_port=25565)["game port"], "FAIL")
        self.assertEqual(verdicts(mc_port=25565, i_know=True)["game port"], "PASS")

    def test_online_mode_and_unreachable_bridge_fail(self):
        v = verdicts(online_mode=True, driver_status=None, driver_error="refused")
        self.assertEqual(v["online-mode=false"], "FAIL")
        self.assertEqual(v["bridge reachable with the driver's token"], "FAIL")
        self.assertEqual(v["driver at owner floor"], "FAIL")

    def test_gm_must_hear_the_bots(self):
        st = dict(GOOD["driver_status"], connection={"preset": "friends", "identity": "auto"})
        v = verdicts(driver_status=st)
        self.assertEqual(v["the runner's gm hears the bots"], "FAIL")   # unverified bots are guests; gm floor member
        self.assertEqual(verdicts(driver_status=st, gm_floor="guest")["the runner's gm hears the bots"], "PASS")

    def test_setup_pending_fails_other_profile_warns(self):
        st = dict(GOOD["driver_status"], setup={"pending": True}, profile={"name": "creative-friends"})
        v = verdicts(driver_status=st)
        self.assertEqual(v["world setup done"], "FAIL")
        self.assertEqual(v["profile"], "WARN")

    def test_ram_cores_and_probe(self):
        v = verdicts(mem_avail_mb=1000, cpus=2, probe={"ok": False, "detail": "kicked"})
        self.assertEqual((v["free RAM"], v["cores"], v["a bot logs in"]), ("FAIL", "FAIL", "FAIL"))
        self.assertEqual(lab.need_mem_mb(10), 3524)


class RunDefaultsTest(unittest.TestCase):
    def args(self, *extra):
        return loadtest.defaults(loadtest.parser().parse_args(["run", "--server", "s", "--players", "2", "--tag", "t", *extra]))

    def test_external_defaults(self):
        a = self.args("--external")
        self.assertEqual((a.server_cpus, a.z0, a.y0), (None, 100000, 200))
        a = self.args("--external", "--server-cpus", "0-1", "--z0", "5", "--server-pid", "42")
        self.assertEqual((a.server_cpus, a.z0, a.server_pid), ("0-1", 5, 42))

    def test_local_defaults_as_in_x7(self):
        a = self.args()
        self.assertEqual((a.server_cpus, a.z0, a.y0), ("0-1", 2000, -60))

    def test_external_only_flags(self):
        with self.assertRaises(SystemExit):
            self.args("--server-pid", "42")
        with self.assertRaises(SystemExit):
            loadtest.defaults(loadtest.parser().parse_args(["prepare", "--server", "s"]))

    def test_kicks_name_why_a_player_is_not_online(self):
        b = loadtest.Bots(1)
        b.req = lambda path, body=None, timeout=45: [
            {"player": "a", "kind": "spawn"}, {"player": "a", "kind": "kicked", "reason": "mods missing"},
            {"player": "b", "kind": "error", "reason": "refused"}, {"player": "c", "kind": "kicked", "reason": "x"}]
        self.assertEqual(b.kicks({"a", "b"}), {"a": "mods missing", "b": "refused"})
        self.assertTrue(callable(loadtest.Bots.req))
        env = loadtest.bots_env("10.0.0.2", 25595, 25715, None)
        self.assertEqual((env["MC_HOST"], env["MC_PORT"], env["BOTS_PORT"]), ("10.0.0.2", "25595", "25715"))

    def test_rules_given_back(self):
        res = [{"ok": True, "result": 1}, {"ok": True, "result": 0}, {"ok": False}]
        self.assertEqual(lab.restore_commands(res), ["gamerule doDaylightCycle true", "gamerule doWeatherCycle false"])
        self.assertEqual(lab.restore_commands(None), [])


if __name__ == "__main__":
    unittest.main()
