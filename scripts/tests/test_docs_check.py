"""Unit tests of scripts/docs_check.py: each check fails on the mistake it names."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import docs_check as dc  # noqa: E402

EN = "docs/admin/hosting.md"
RU = "docs/ru/admin/hosting.md"
EN_TEXT = """# Hosting

English · [Русский](../ru/admin/hosting.md)

Run it at home; see [Safety](safety.md#threats) and the [GM
host](../../mcp/gm/host/README.md).

## Ports

| Port | Use |
|---|---|
| 25650 | Bridge |

```sh
ss -ltn
```

![The console](../images/hosting-console.png)
"""
RU_TEXT = """# Хостинг

[English](../../admin/hosting.md) · Русский

Запустите дома; смотрите [Безопасность](safety.md#угрозы) и [хост
ведущего](../../../mcp/gm/host/README.md).

## Порты

| Порт | Для чего |
|---|---|
| 25650 | Мост |

```sh
ss -ltn
```

![Консоль](../../images/hosting-console.png)
"""
PAGES = {EN, RU, "docs/admin/safety.md", "docs/ru/admin/safety.md"}


class Twins(unittest.TestCase):
    def test_paths(self):
        self.assertEqual(dc.twin(EN), RU)
        self.assertEqual(dc.twin(RU), EN)
        self.assertIsNone(dc.twin("docs/develop/cli.md"))
        self.assertIsNone(dc.twin("docs/reference/tools.md"))

    def test_consistent_twins_pass(self):
        self.assertEqual(dc.check_page(EN, EN_TEXT, PAGES), [])
        self.assertEqual(dc.check_page(RU, RU_TEXT, PAGES), [])
        self.assertEqual(dc.check_twins(EN, EN_TEXT, RU, RU_TEXT), [])

    def test_missing_twin(self):
        errors = dc.check_page(EN, EN_TEXT, PAGES - {RU})
        self.assertTrue(any("no Russian twin" in e for e in errors), errors)

    def test_language_line(self):
        errors = dc.check_page(EN, EN_TEXT.replace("../ru/admin/hosting.md", "hosting.ru.md"), PAGES)
        self.assertTrue(any("language line" in e for e in errors), errors)
        errors = dc.check_page(RU, RU_TEXT.replace("[English](../../admin/hosting.md) · Русский\n", ""), PAGES)
        self.assertTrue(any("language line" in e for e in errors), errors)

    def test_language_line_without_h1(self):
        # Release notes start with the language line: the GitHub release gives the title.
        text = "English · [Русский](../ru/releases/1.0.0.md)\n\nNotes.\n"
        self.assertEqual(dc.check_page("docs/releases/1.0.0.md", text, {"docs/releases/1.0.0.md",
                                                                         "docs/ru/releases/1.0.0.md"}), [])

    def test_english_only_page_has_no_language_line(self):
        text = "# CLI\n\nEnglish · [Русский](../ru/develop/cli.md)\n"
        self.assertTrue(dc.check_page("docs/develop/cli.md", text, {"docs/develop/cli.md"}))
        self.assertEqual(dc.check_page("docs/develop/cli.md", "# CLI\n\nText.\n", {"docs/develop/cli.md"}), [])

    def test_cyrillic(self):
        errors = dc.check_page(EN, EN_TEXT + "\nОсталось по-русски.\n", PAGES)
        self.assertTrue(any("Cyrillic in an English page" in e for e in errors), errors)
        # Quoted Russian (a name players type) and code are fine.
        self.assertEqual(dc.check_page(EN, EN_TEXT + '\nIt answers to "алмайти" and `кнопка`.\n', PAGES), [])
        english_body = "# Hosting\n\n[English](../../admin/hosting.md) · Русский\n\nAll English.\n"
        errors = dc.check_page(RU, english_body, PAGES)
        self.assertTrue(any("no Russian text" in e for e in errors), errors)


class Structure(unittest.TestCase):
    def test_heading_counts(self):
        errors = dc.check_twins(EN, EN_TEXT + "\n## Extra\n", RU, RU_TEXT)
        self.assertTrue(any("headings differ" in e for e in errors), errors)

    def test_table_rows_code_blocks_images(self):
        self.assertTrue(any("table rows" in e for e in dc.check_twins(EN, EN_TEXT + "\n| a | b |\n", RU, RU_TEXT)))
        self.assertTrue(any("code blocks" in e for e in dc.check_twins(EN, EN_TEXT + "\n```text\nx\n```\n", RU,
                                                                      RU_TEXT)))
        self.assertTrue(any("images" in e for e in dc.check_twins(EN, EN_TEXT + "\n![x](../images/x.png)\n", RU,
                                                                 RU_TEXT)))

    def test_stale_code_block(self):
        errors = dc.check_twins(EN, EN_TEXT.replace("ss -ltn", "ss -ltnp"), RU, RU_TEXT)
        self.assertTrue(any("code block 1" in e for e in errors), errors)
        # A translated example block is not stale.
        en = EN_TEXT.replace("ss -ltn", "Ask the game master")
        ru = RU_TEXT.replace("ss -ltn", "Попросите ведущего")
        self.assertEqual(dc.check_twins(EN, en, RU, ru), [])

    def test_link_targets(self):
        errors = dc.check_twins(EN, EN_TEXT, RU, RU_TEXT.replace("safety.md#угрозы", "permissions.md"))
        self.assertTrue(any("links no page for docs/admin/safety.md" in e for e in errors), errors)
        self.assertTrue(any("links docs/admin/permissions.md" in e for e in errors), errors)

    def test_russian_page_links_russian_twin(self):
        errors = dc.check_twins(EN, EN_TEXT, RU, RU_TEXT.replace("(safety.md#угрозы)", "(../../admin/safety.md)"))
        self.assertTrue(any("link its Russian twin docs/ru/admin/safety.md" in e for e in errors), errors)


class PullRequest(unittest.TestCase):
    def test_one_twin_changed(self):
        # docs/ru/... exists in the repository for any page; use a real pair.
        errors = dc.check_pr(["docs/connect/codex.md"], "")
        self.assertTrue(any("docs/ru/connect/codex.md" in e for e in errors), errors)
        self.assertEqual(dc.check_pr(["docs/connect/codex.md", "docs/ru/connect/codex.md"], ""), [])
        self.assertEqual(dc.check_pr(["docs/connect/codex.md"], "Fix a typo.\n\nDocs-twin: none\n"), [])
        self.assertEqual(dc.check_pr(["docs/reference/tools.md", "src/Main.java"], ""), [])


class Changelog(unittest.TestCase):
    def test_source_change_needs_both_lines(self):
        errors = dc.check_changelog(["src/main/java/A.java"], "")
        self.assertTrue(any("docs/releases/unreleased.md and docs/ru/releases/unreleased.md" in e for e in errors),
                        errors)
        errors = dc.check_changelog(["mcp/gm/host/src/a.ts", "docs/releases/unreleased.md"], "")
        self.assertTrue(any("docs/ru/releases/unreleased.md" in e for e in errors), errors)
        self.assertEqual(dc.check_changelog(["plugin/x.md", *dc.UNRELEASED], ""), [])
        # The CLI and a node's minimum loader versions are visible too.
        self.assertTrue(dc.check_changelog(["mcp/almighty.py"], ""))
        self.assertTrue(dc.check_changelog(["versions/26.3-fabric/gradle.properties"], ""))
        self.assertEqual(dc.check_changelog(["gradle.properties", "mcp/tests/test_x.py"], ""), [])

    def test_message_counts_others(self):
        self.assertNotIn("more)", dc.check_changelog(["src/main/A.java"], "")[0])
        self.assertIn("(and 1 more)", dc.check_changelog(["src/main/A.java", "src/main/B.java"], "")[0])

    def test_only_a_pull_request_into_main_needs_its_line(self):
        self.assertEqual(dc.check_changelog(["src/main/java/A.java"], "", "polish"), [])
        self.assertTrue(dc.check_changelog(["src/main/java/A.java"], "", "main"))

    def test_changelog_none_and_other_files(self):
        self.assertEqual(dc.check_changelog(["src/main/java/A.java"], "Refactor.\n\nChangelog: none\n"), [])
        # The template's comment mentions the line without being it.
        comment = '<!-- write a line "Changelog: none" here instead -->'
        self.assertTrue(dc.check_changelog(["src/main/java/A.java"], comment))
        self.assertEqual(dc.check_changelog(["src/test/java/T.java", "scripts/x.py", "docs/help/faq.md"], ""), [])


class Images(unittest.TestCase):
    def test_limits(self):
        import struct
        import tempfile
        with tempfile.TemporaryDirectory(dir=dc.ROOT) as tmp:
            wide = Path(tmp) / "wide.png"
            wide.write_bytes(b"\x89PNG\r\n\x1a\n" + b"\0\0\0\rIHDR" + struct.pack(">II", 2000, 100) + b"\0" * 10)
            big = Path(tmp) / "big.png"
            big.write_bytes(b"\x89PNG\r\n\x1a\n" + b"\0\0\0\rIHDR" + struct.pack(">II", 100, 100)
                            + b"\0" * (dc.IMAGE_BYTES + 1))
            rel = [str(p.relative_to(dc.ROOT)) for p in (wide, big)]
            errors = dc.check_images(rel)
            self.assertTrue(any("2000 px wide" in e for e in errors), errors)
            self.assertTrue(any("KB, over 300 KB" in e for e in errors), errors)


class Navigation(unittest.TestCase):
    def tree(self, **extra):
        texts = {
            "docs/README.md": "# Docs\n\n[Admin](admin/README.md), [FAQ](help/faq.md)\n",
            "docs/admin/README.md": "# Admin\n\n[Hosting](hosting.md)\n",
            "docs/admin/hosting.md": "# Hosting\n\nSee [the FAQ](../help/faq.md).\n",
            "docs/help/faq.md": "# FAQ\n",
        }
        texts.update(extra)
        return texts

    def test_listed_tree_passes(self):
        self.assertEqual(dc.check_navigation(self.tree()), [])

    def test_page_missing_from_its_index(self):
        errors = dc.check_navigation(self.tree(**{"docs/admin/limits.md": "# Limits\n"}))
        self.assertEqual(errors, ["docs/admin/limits.md: not listed in its folder index docs/admin/README.md"])

    def test_folder_without_index_falls_back_to_home(self):
        errors = dc.check_navigation(self.tree(**{"docs/guide/a.md": "# A\n"}))
        self.assertEqual(errors, ["docs/guide/a.md: not listed in its folder index docs/README.md"])

    def test_subfolder_index_listed_by_home(self):
        texts = self.tree()
        texts["docs/README.md"] = "# Docs\n\n[FAQ](help/faq.md)\n"
        self.assertEqual(dc.check_navigation(texts),
                         ["docs/admin/README.md: not listed in its folder index docs/README.md"])

    def test_relative_link_out_of_docs(self):
        errors = dc.check_navigation(self.tree(**{"docs/help/faq.md": "# FAQ\n\n[Host](../../mcp/README.md)\n"}))
        self.assertTrue(any("outside docs/" in e for e in errors), errors)


class CodeLinks(unittest.TestCase):
    def test_slug_as_github(self):
        self.assertEqual("your-apps-own-tools", dc.slug("Your app's own tools"))
        self.assertEqual("собственные-инструменты-приложения", dc.slug("Собственные инструменты приложения"))
        self.assertEqual("agentsname", dc.slug("`[agents.<name>]`"))
        self.assertEqual("the-gm-host", dc.slug("The [GM host](gm-host.md)"))

    def test_anchors_skip_code_and_number_repeats(self):
        text = "# Page\n\n## Steps\n\n```sh\n# not a heading\n```\n\n## Steps\n"
        self.assertEqual({"page", "steps", "steps-1"}, dc.anchors(text))

    def test_missing_file_and_anchor(self):
        self.assertEqual([], dc.target_errors("x", "docs/admin/safety.md", "your-apps-own-tools"))
        self.assertTrue(dc.target_errors("x", "docs/admin/safety.md", "no-such-heading"))
        self.assertTrue(dc.target_errors("x", "docs/admin/no-such-page.md", ""))

    def test_the_tree_links_resolve(self):
        self.assertEqual([], dc.check_code_links())


if __name__ == "__main__":
    unittest.main()
