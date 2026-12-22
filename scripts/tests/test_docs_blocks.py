"""Unit tests of scripts/docs_blocks.py: blocks render from the build's files and a stale or missing one fails."""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import docs_blocks as db  # noqa: E402


def tree(root: Path):
    for name, props in {
        "1.21.1-neoforge": "java_version=21\nminecraft_version=1.21.1\nneo_version=21.1.268\n"
                           "neo_version_min=21.1.264\n",
        "26.3-fabric": "java_version=25\nminecraft_version=26.3\nfabric_loader_version=0.20.1\n"
                       "fabric_api_version=0.167.0+26.3\n",
        "26.3-neoforge": "# a comment\njava_version=25\nminecraft_version=26.3\nneo_version=26.3.0.118\n",
    }.items():
        (root / "versions" / name).mkdir(parents=True)
        (root / "versions" / name / "gradle.properties").write_text(props, encoding="utf-8")
    (root / "mcp/gm/host").mkdir(parents=True)
    (root / "mcp/gm/host/package.json").write_text('{"engines": {"node": ">=22.12"}}', encoding="utf-8")


class Render(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        tree(self.root)

    def tearDown(self):
        self.tmp.cleanup()

    def test_requirements_rows_in_order(self):
        table = db.requirements("en", self.root).split("\n")
        self.assertEqual("| Minecraft | Loader | Java | Jar |", table[0])
        self.assertEqual("| 1.21.1 | NeoForge 21.1.264 or newer | 21 | `almighty-<version>+1.21.1-neoforge.jar` |",
                         table[2])
        self.assertTrue(table[3].startswith("| 26.3 | NeoForge 26.3.0.118 or newer |"), "NeoForge before Fabric")
        self.assertIn("Fabric API](https://modrinth.com/mod/fabric-api) 0.167.0 or newer", table[4])
        self.assertIn("| Загрузчик |", db.requirements("ru", self.root))

    def test_store_lines_per_version(self):
        self.assertEqual("**Minecraft 1.21.1 · NeoForge 21.1.264+ · Java 21**\n\n"
                         "**Minecraft 26.3 · NeoForge 26.3.0.118+ or Fabric Loader 0.20.1+ with Fabric API 0.167.0+"
                         " · Java 25**", db.requirements_store("en", self.root))

    def test_version_parts_of_mixed_kinds_compare(self):
        self.assertEqual(["1.21.1", "26.3", "26.4", "26.4-pre1"],
                         sorted(["26.4-pre1", "26.4", "1.21.1", "26.3"], key=db.version_key))

    def test_host_node(self):
        self.assertEqual("22.12", db.host_node("en", self.root))

    def test_stale_block_is_rewritten(self):
        text = "Node.js <!-- generated:host-node -->20<!-- /generated --> or newer.\n"
        new, errors = db.rewrite("docs/x.md", text, self.root)
        self.assertEqual([], errors)
        self.assertEqual("Node.js <!-- generated:host-node -->22.12<!-- /generated --> or newer.\n", new)
        table, _ = db.rewrite("docs/ru/x.md", "<!-- generated:requirements -->\nold\n<!-- /generated -->\n", self.root)
        self.assertIn("\n| Minecraft | Загрузчик |", table)

    def test_unknown_block(self):
        _, errors = db.rewrite("docs/x.md", "<!-- generated:nope -->x<!-- /generated -->", self.root)
        self.assertTrue(errors)


class Tree(unittest.TestCase):
    def test_the_tree_is_current(self):
        self.assertEqual([], db.check())


if __name__ == "__main__":
    unittest.main()
