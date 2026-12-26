"""Tests verifying WATCH_FEATURE_REGISTRY.md invariants and local markdown link integrity."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

from _support import ROOT

DOCS_DIR = ROOT / "docs"
VALID_STATUSES = {"R", "I", "H", "E"}
FEATURE_ROW_RE = re.compile(r"^\|\s*(G\d+\.[a-z0-9_]+)\s*\|\s*[^|]+\|\s*([^|\s]+)\s*\|")
MARKDOWN_LINK_RE = re.compile(r"!?\[[^\]]*\]\(([^)]+)\)")


def _strip_code_fences(text: str) -> str:
    """Remove fenced code blocks so example syntax is not mistaken for real markdown links."""
    lines = []
    in_fence = False
    for line in text.splitlines():
        if line.lstrip().startswith("```"):
            in_fence = not in_fence
            continue
        if not in_fence:
            lines.append(line)
    return "\n".join(lines)


class DocsRegistryAndLinksTest(unittest.TestCase):
    def test_watch_feature_registry_rows_have_unique_ids_valid_statuses_and_expected_g18(self) -> None:
        registry_path = DOCS_DIR / "WATCH_FEATURE_REGISTRY.md"
        self.assertTrue(registry_path.is_file(), f"Missing registry file: {registry_path}")
        text = registry_path.read_text(encoding="utf-8")

        seen: dict[str, str] = {}
        for line_no, raw_line in enumerate(text.splitlines(), start=1):
            line = raw_line.strip()
            match = FEATURE_ROW_RE.match(line)
            if not match:
                continue
            feature_id, status = match.group(1), match.group(2)
            self.assertNotIn(
                feature_id,
                seen,
                f"Duplicate feature ID {feature_id} at {registry_path}:{line_no}",
            )
            self.assertIn(
                status,
                VALID_STATUSES,
                f"Invalid status {status!r} for {feature_id} at {registry_path}:{line_no}",
            )
            seen[feature_id] = status

        self.assertGreater(len(seen), 50, "Expected full WATCH_FEATURE_REGISTRY feature table")

        expected_g18 = {
            "G18.catalog": "I",
            "G18.storage": "I",
            "G18.install": "I",
            "G18.update": "I",
            "G18.remove": "I",
            "G18.connectivity": "I",
            "G18.store": "R",
        }
        for feature_id, expected_status in expected_g18.items():
            self.assertIn(feature_id, seen, f"Missing {feature_id} row in WATCH_FEATURE_REGISTRY.md")
            self.assertEqual(
                seen[feature_id],
                expected_status,
                f"Expected {feature_id} status {expected_status}, found {seen[feature_id]}",
            )

    def test_m5_and_m6_docs_local_relative_links_resolve_on_disk(self) -> None:
        checked_docs = [
            DOCS_DIR / "README.md",
            DOCS_DIR / "WATCH_CONNECTIVITY_SDK.md",
            DOCS_DIR / "WATCH_APPS_ACCEPTANCE.md",
        ]
        total_local_links = 0
        for doc_path in checked_docs:
            self.assertTrue(doc_path.is_file(), f"Missing doc file: {doc_path}")
            stripped = _strip_code_fences(doc_path.read_text(encoding="utf-8"))
            for match in MARKDOWN_LINK_RE.finditer(stripped):
                target = match.group(1).strip()
                if not target or target.startswith("#"):
                    continue
                if target.startswith(("http://", "https://", "mailto:")):
                    continue
                # Strip optional markdown link title or fragment anchor.
                target_path_str = target.split("#", 1)[0].split(" ", 1)[0].strip()
                if not target_path_str:
                    continue
                resolved = (doc_path.parent / target_path_str).resolve()
                self.assertTrue(
                    resolved.exists(),
                    f"Broken relative markdown link {target!r} in {doc_path.relative_to(ROOT)} -> {resolved}",
                )
                total_local_links += 1

        self.assertGreater(total_local_links, 10, "Expected local relative links across checked docs")


if __name__ == "__main__":
    unittest.main()
