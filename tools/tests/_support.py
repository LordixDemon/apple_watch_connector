"""Shared path and import helpers for repository Python tooling tests."""

from __future__ import annotations

import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
TOOLS_DIR = TESTS_DIR.parent
ROOT = TOOLS_DIR.parent


def ensure_tools_on_path() -> Path:
    """Ensure ``tools/`` is importable without shadowing ``tools/tests/``."""
    tools_str = str(TOOLS_DIR)
    if tools_str not in sys.path:
        sys.path.append(tools_str)
    return TOOLS_DIR


ensure_tools_on_path()
