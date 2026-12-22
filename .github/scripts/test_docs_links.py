"""Generated metadata and link checks for the documentation site.

Run after npm run docs:build with:
python3 -B -m unittest discover -s .github/scripts -p 'test_docs_links.py'
"""

from collections import defaultdict
from html.parser import HTMLParser
import json
from pathlib import Path
import unittest
from urllib.parse import unquote


DIST = Path(__file__).resolve().parents[2] / "docs" / ".vuepress" / "dist"
DOCS = Path(__file__).resolve().parents[2] / "docs"
PAGES = ("ai-agents", "pentest-checks", "security-checks", "ci", "ci/framework-tests", "ci/reference")
SITE = "https://www.julien-dubois.com/boot-ui/"


class PageHead(HTMLParser):
    def __init__(self):
        super().__init__()
        self.fields = defaultdict(list)
        self.text_field = None

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "meta":
            self.fields[attrs.get("property") or attrs.get("name")].append(attrs.get("content"))
        elif tag == "link" and attrs.get("rel") == "canonical":
            self.fields["canonical"].append(attrs["href"])
        elif tag == "title" or (tag == "script" and attrs.get("type") == "application/ld+json"):
            self.text_field = tag

    def handle_data(self, data):
        if self.text_field:
            self.fields[self.text_field].append(data)

    def handle_endtag(self, tag):
        self.text_field = None


class PageLinks(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = set()
        self.fragments = set()
        self.headings = set()
        self.links = set()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if "id" in attrs:
            self.ids.add(attrs["id"])
            if tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
                self.headings.add(attrs["id"])
        if tag == "a" and attrs.get("href", "").startswith("#"):
            fragment = unquote(attrs["href"][1:])
            if fragment:
                self.fragments.add(fragment)
        if tag == "a" and attrs.get("href", "").startswith("/boot-ui/"):
            self.links.add(attrs["href"])


class DocumentationLinksTests(unittest.TestCase):
    def test_page_metadata_is_specific_and_unambiguous(self):
        for name in ("index", "setup", "features/database", "guides/spring-boot-properties", "spring-checks"):
            with self.subTest(page=name):
                html = (DIST / f"{name}.html").read_text(encoding="utf-8")
                head = PageHead()
                head.feed(html.partition("</head>")[0])
                fields = head.fields
                url = SITE if name == "index" else SITE + name
                self.assertEqual(fields["canonical"], [url])
                self.assertEqual(fields["og:url"], [url])
                self.assertEqual(fields["og:type"], ["website" if name == "index" else "article"])
                for key in ("og:title", "description", "og:image"):
                    self.assertEqual(len(fields[key]), 1, key)
                    self.assertTrue(fields[key][0], key)
                self.assertEqual(fields["title"], [fields["og:title"][0] + " | BootUI"])
                self.assertEqual(fields["og:description"], fields["description"])
                self.assertTrue(fields["og:image"][0].startswith("https://"))
                if name == "index":
                    self.assertIn("Spring Boot", fields["description"][0])
                    self.assertEqual(json.loads(fields["script"][0])["name"], fields["og:title"][0])
                if name == "spring-checks":
                    self.assertEqual(html.count('class="rule-index"'), 1)

    def test_home_links_directly_to_debugging_guides(self):
        page = self.read_page("index")
        for guide in ("spring-boot-properties", "hibernate-n-plus-one", "slow-rest-endpoints"):
            self.assertIn(f"/boot-ui/guides/{guide}", page.links)
            self.assertTrue((DIST / f"guides/{guide}.html").is_file())

    def read_page(self, name):
        page = PageLinks()
        page.feed((DIST / f"{name}.html").read_text(encoding="utf-8"))
        self.assertTrue(page.headings, f"{name}: generated page has no headings")
        self.assertTrue(page.fragments, f"{name}: generated page has no fragment links")
        return page

    def test_same_page_links_resolve_in_generated_html(self):
        for name in PAGES:
            with self.subTest(page=name):
                page = self.read_page(name)
                self.assertEqual(page.fragments - page.ids, set())

    def test_repaired_targets_are_linked_headings(self):
        targets = {
            "ai-agents": {"connect-an-agent-to-the-bootui-mcp-server"},
            "pentest-checks": {
                "platform-specific-metadata-coverage",
                "bootui-s-own-actuator-defaults-are-never-flagged",
            },
        }
        for name, expected in targets.items():
            with self.subTest(page=name):
                page = self.read_page(name)
                self.assertLessEqual(expected, page.headings)
                self.assertLessEqual(expected, page.fragments)

    def test_ci_entry_points_and_legacy_anchors_resolve(self):
        page = self.read_page("ci")
        self.assertLessEqual(
            {
                "framework-managed-test-lifecycles",
                "spring-boot-add-bootui-only-to-the-diagnostic-build",
                "quarkus-development-mode-target",
                "attach-run-assess-and-publish",
                "quick-start-github-actions",
                "results",
                "try-a-complete-sample",
            },
            page.ids,
        )
        self.assertIn("/boot-ui/ci/framework-tests", page.links)
        self.assertIn("/boot-ui/ci/reference", page.links)

    def test_workshop_and_guide_pages_and_internal_targets_are_generated(self):
        for source in [*DOCS.glob("workshop/*.md"), *DOCS.glob("guides/*.md")]:
            group = source.parent.name
            name = group if source.name == "README.md" else f"{group}/{source.stem}"
            with self.subTest(page=name):
                page = self.read_page(name)
                self.assertEqual(page.fragments - page.ids, set())
                for href in page.links:
                    pathname, _, fragment = unquote(href).partition("#")
                    route = pathname.removeprefix("/boot-ui/").split("?")[0]
                    if Path(route).suffix:
                        target = DIST / route
                    else:
                        target = DIST / (f"{route.rstrip('/')}.html" if route.rstrip("/") else "index.html")
                    self.assertTrue(target.is_file(), f"{name}: missing generated target {href}")
                    if fragment and target.suffix == ".html":
                        linked_page = PageLinks()
                        linked_page.feed(target.read_text(encoding="utf-8"))
                        self.assertIn(fragment, linked_page.ids, f"{name}: missing fragment {href}")


if __name__ == "__main__":
    unittest.main()
