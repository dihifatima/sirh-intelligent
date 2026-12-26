"""Opt-in live OpenRouter smoke script for STEP 05 V2 search query planning.

Never executed by automated tests. Consumes OpenRouter credits only when run
explicitly by a developer with OPENROUTER_API_KEY configured.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "ai-service"))

from app.core.config import load_search_v2_settings  # noqa: E402
from app.search.planning.planner import prepare_search_plan_v2  # noqa: E402

DEFAULT_SYNTHETIC_QUERIES = [
    "Je cherche un développeur backend basé à Marrakech, avec au moins deux ans d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus.",
    "Je cherche quelqu’un avec 2 ans de Java.",
]


def main() -> int:
    parser = argparse.ArgumentParser(description="Opt-in live OpenRouter smoke check for STEP 05.")
    parser.add_argument(
        "--query",
        action="append",
        help="Recruiter query to interpret (repeatable; defaults to 2 synthetic queries).",
    )
    args = parser.parse_args()
    queries = args.query or DEFAULT_SYNTHETIC_QUERIES
    settings = load_search_v2_settings()
    for query in queries:
        result = prepare_search_plan_v2(query, settings=settings)
        print(
            json.dumps(
                {
                    "telemetry": {
                        "model": result.model,
                        "prompt_version": result.prompt_version,
                        "attempts": result.attempts,
                        "usage": result.usage,
                        "elapsed_ms": result.elapsed_ms,
                    },
                    "plan": result.plan.model_dump(),
                },
                indent=2,
                ensure_ascii=False,
            )
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
