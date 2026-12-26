"""Generate or drift-check golden Step 05 SearchPlanV2 fixtures shared with Spring Boot."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
AI_SERVICE_DIR = ROOT / "ai-service"
sys.path.insert(0, str(AI_SERVICE_DIR))
sys.path.insert(0, str(AI_SERVICE_DIR / "tests"))

from app.search.planning.compiler import compile_search_plan  # noqa: E402
from app.core.config import DEFAULT_SEARCH_V2_MODEL  # noqa: E402
from test_search_v2_acceptance import ACCEPTANCE_CASES_PATH, build_draft_for_case  # noqa: E402

OUTPUT_DIR = ROOT / "backend" / "src" / "test" / "resources" / "fixtures" / "search_v2"

FIXTURE_SPECS: list[tuple[str, str]] = [
    ("Q01", "plan_q01_opening_ready.json"),
    ("Q05", "plan_q05_boolean_branches_ready.json"),
    ("Q38", "plan_q38_shared_activity_ready.json"),
    ("Q31", "plan_q31_ambiguous_duration_clarify.json"),
    ("Q32", "plan_q32_from_marrakech_clarify.json"),
]


def render_fixtures() -> dict[str, str]:
    raw_cases = json.loads(ACCEPTANCE_CASES_PATH.read_text(encoding="utf-8"))
    by_id = {item["id"]: item for item in raw_cases["cases"]}
    rendered: dict[str, str] = {}
    for case_id, filename in FIXTURE_SPECS:
        plan = compile_search_plan(
            by_id[case_id]["query"],
            build_draft_for_case(case_id),
            planner_model=DEFAULT_SEARCH_V2_MODEL,
        )
        rendered[filename] = json.dumps(plan.model_dump(), indent=2, ensure_ascii=False) + "\n"
    return rendered


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate or drift-check Step 05 golden fixtures.")
    parser.add_argument("--check", action="store_true", help="Fail if committed fixtures differ.")
    args = parser.parse_args()

    rendered = render_fixtures()
    if args.check:
        mismatches: list[str] = []
        for filename, expected in rendered.items():
            target = OUTPUT_DIR / filename
            if not target.exists():
                mismatches.append(f"missing:{filename}")
                continue
            actual = target.read_text(encoding="utf-8")
            if actual != expected:
                mismatches.append(f"drift:{filename}")
        if mismatches:
            print("Step 05 fixture drift detected:", ", ".join(mismatches), file=sys.stderr)
            return 1
        print("All Step 05 contract fixtures match current Step 05 code.")
        return 0

    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    for filename, content in rendered.items():
        (OUTPUT_DIR / filename).write_text(content, encoding="utf-8")
    print(f"Wrote {len(rendered)} Step 05 fixtures to {OUTPUT_DIR}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
