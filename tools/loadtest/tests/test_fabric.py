"""The load test on a Fabric node (G43): the node's versions, Fabric meta's installer, Modrinth's Fabric API file, the
run script, and the bots' game version.

  python3 -m unittest discover -s tools/loadtest/tests"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import loadtest  # noqa: E402


class FabricPrepareTest(unittest.TestCase):
    def test_node_props_read_the_nodes_versions(self):
        repo = tempfile.mkdtemp(prefix="lt-fab-")
        os.makedirs(os.path.join(repo, "versions", "26.1.2-fabric"))
        with open(os.path.join(repo, "versions", "26.1.2-fabric", "gradle.properties"), "w") as f:
            f.write("# a comment\nminecraft_version=26.1.2\nfabric_loader_version = 0.20.1\n"
                    "fabric_api_version=0.155.3+26.1.2\n\n")
        p = loadtest.node_props("26.1.2", "fabric", repo)
        self.assertEqual(p["minecraft_version"], "26.1.2")
        self.assertEqual(p["fabric_loader_version"], "0.20.1")
        self.assertEqual(p["fabric_api_version"], "0.155.3+26.1.2")
        with self.assertRaises(SystemExit):
            loadtest.node_props("26.3", "fabric", repo)

    def test_the_repos_fabric_node_has_what_prepare_reads(self):
        p = loadtest.node_props("26.1.2", "fabric")
        for k in ("minecraft_version", "fabric_loader_version", "fabric_api_version"):
            self.assertTrue(p.get(k), k)

    def test_newest_stable_installer(self):
        meta = [{"version": "1.2.0-beta", "stable": False}, {"version": "1.1.2", "stable": True},
                {"version": "1.1.1", "stable": True}]
        self.assertEqual(loadtest.stable_installer(meta), "1.1.2")
        with self.assertRaises(ValueError):
            loadtest.stable_installer([{"version": "x", "stable": False}])

    def test_launcher_url(self):
        self.assertEqual(loadtest.launcher_url("26.1.2", "0.20.1", "1.1.2"),
                         "https://meta.fabricmc.net/v2/versions/loader/26.1.2/0.20.1/1.1.2/server/jar")

    def test_modrinth_primary_file_of_the_exact_version(self):
        versions = [
            {"version_number": "0.155.4+26.1.2", "files": [{"url": "u4", "filename": "f4", "primary": True,
                                                            "hashes": {"sha512": "h4"}}]},
            {"version_number": "0.155.3+26.1.2", "files": [
                {"url": "src", "filename": "sources.jar", "primary": False, "hashes": {"sha512": "hs"}},
                {"url": "u3", "filename": "fabric-api-0.155.3+26.1.2.jar", "primary": True, "hashes": {"sha512": "h3"}}]},
        ]
        self.assertEqual(loadtest.modrinth_file(versions, "0.155.3+26.1.2"),
                         ("u3", "fabric-api-0.155.3+26.1.2.jar", "h3"))
        with self.assertRaises(ValueError):
            loadtest.modrinth_file(versions, "0.1.0+26.1.2")

    def test_run_script_starts_the_launcher_with_the_given_java(self):
        s = loadtest.fabric_run_script("/opt/jdk 25/bin/java")
        self.assertTrue(s.startswith("#!/usr/bin/env sh\n"))
        self.assertIn("exec '/opt/jdk 25/bin/java' @user_jvm_args.txt -jar fabric-server-launch.jar \"$@\"", s)

    def test_bots_get_the_game_version(self):
        self.assertEqual(loadtest.bots_env("127.0.0.1", 1, 2, None)["MC_VERSION"], "1.21.1")
        self.assertEqual(loadtest.bots_env("127.0.0.1", 1, 2, None, "26.1.2")["MC_VERSION"], "26.1.2")

    def test_prepare_takes_loader_and_run_takes_a_version(self):
        a = loadtest.parser().parse_args(["prepare", "--server", "x", "--jar", "j", "--loader", "fabric"])
        self.assertEqual((a.loader, a.mc), ("fabric", "26.1.2"))
        a = loadtest.parser().parse_args(["prepare", "--server", "x", "--jar", "j"])
        self.assertEqual(a.loader, "neoforge")
        a = loadtest.parser().parse_args(["run", "--server", "x", "--players", "1", "--tag", "t"])
        self.assertIsNone(a.mc_version)


if __name__ == "__main__":
    unittest.main()
