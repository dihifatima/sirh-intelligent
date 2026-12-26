"""Opt-in live OpenRouter smoke check for V2 CV extraction using synthetic fixtures only.

Excluded from unittest/pytest discovery and CI. Requires an explicit
``--confirm-live`` flag and an existing ``OPENROUTER_API_KEY`` environment
variable so no API credits are ever spent accidentally.

Usage (from ai-service/):
    python scripts/live_v2_smoke_check.py --confirm-live
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dotenv import dotenv_values  # noqa: E402

from app.core.errors import PipelineError  # noqa: E402
from app.cv.adapter import extract_profile_v2  # noqa: E402
from app.core.config import CvConfigurationError, load_cv_extraction_settings  # noqa: E402

FIXTURE_BLOCKS = ROOT / "tests" / "fixtures" / "cv_v2" / "example_blocks.json"
ROOT_DOTENV = ROOT.parent / ".env"


def _ensure_api_key() -> bool:
    if os.getenv("OPENROUTER_API_KEY", "").strip():
        return True
    if ROOT_DOTENV.exists():
        values = dotenv_values(ROOT_DOTENV, interpolate=False, encoding="utf-8-sig")
        key = (values.get("OPENROUTER_API_KEY") or "").strip()
        if key:
            os.environ["OPENROUTER_API_KEY"] = key
            return True
    return False


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Run a single opt-in live OpenRouter V2 extraction smoke check on synthetic blocks."
    )
    parser.add_argument(
        "--confirm-live",
        action="store_true",
        help="Required confirmation flag acknowledging live OpenRouter API usage.",
    )
    args = parser.parse_args()

    if not args.confirm_live:
        print("Aborted: pass --confirm-live to explicitly authorize a live OpenRouter call.")
        return 2

    if not _ensure_api_key():
        print("Aborted: OPENROUTER_API_KEY is not set.")
        return 2

    env = dict(os.environ)
    env["CV_EXTRACTION_VERSION"] = "v2"
    try:
        settings = load_cv_extraction_settings(env)
    except CvConfigurationError as error:
        print(f"Configuration error: {error}")
        return 2

    blocks = json.loads(FIXTURE_BLOCKS.read_text(encoding="utf-8"))
    try:
        result = extract_profile_v2(blocks, folder=None, settings=settings)
    except PipelineError as error:
        print(
            json.dumps(
                {
                    "live_check": "failed",
                    "model": settings.v2_model,
                    "max_tokens": settings.v2_max_tokens,
                    "error": str(error),
                },
                indent=2,
            )
        )
        return 1

    extraction = result.extraction
    print(
        json.dumps(
            {
                "live_check": "passed",
                "strict_schema_accepted": True,
                "validation_outcome": "valid",
                "model": extraction.model,
                "schema_version": extraction.schema_version,
                "call_count": extraction.attempts,
                "latency_ms": extraction.elapsed_ms,
                "usage": extraction.usage,
                "section_count": len(extraction.draft.sections),
                "unassigned_block_ids": extraction.unassigned_block_ids,
                "location_projected": result.profile.get("location") is not None,
            },
            indent=2,
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
