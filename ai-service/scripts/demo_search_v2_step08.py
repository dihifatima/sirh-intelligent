"""Offline STEP 08 end-to-end verification demonstration & Python/Java golden contract sync.

Runs completely locally with ZERO OpenRouter network calls, ZERO database access,
and deterministic mocked DeepSeek transport, exercising the real Step 03 normalizer,
Step 03 calendar-month interval calculator, Step 08 deterministic verifier, smart
AND/OR short-circuiting, selective DeepSeek citation validator, and ranking.

Usage:
    python ai-service/scripts/demo_search_v2_step08.py
    python ai-service/scripts/demo_search_v2_step08.py --write-golden
    python ai-service/scripts/demo_search_v2_step08.py --check-golden
"""

from __future__ import annotations

import argparse
import json
import sys
import time
from datetime import date
from pathlib import Path
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[2]
AI_SERVICE_ROOT = REPO_ROOT / "ai-service"
if str(AI_SERVICE_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_SERVICE_ROOT))

from app.core.errors import PipelineError
from app.cv.adapter import adapt_v2_to_legacy_profile
from app.cv.extractor import V2ExtractionResult
from app.cv.schemas import ProfileDraftV2
from app.search.verification.ai_verifier import verify_candidate_v2
from app.search.planning.schemas import (
    ExperienceDurationConditionV2,
    LanguageConditionV2,
    PlanAtomV2,
    PlanBranchV2,
    PlanGroupV2,
    ResidenceConditionV2,
    RoleConditionV2,
    SearchPlanV2,
    SemanticCapabilityConditionV2,
    SkillConditionV2,
    SourceSpanV2,
)
from app.search.verification.schemas import VerifyCandidateV2Request

GOLDEN_FIXTURE_PATH = (
    REPO_ROOT
    / "backend"
    / "src"
    / "test"
    / "resources"
    / "fixtures"
    / "search_v2"
    / "step08_golden_verify_response.json"
)
AS_OF = date(2025, 1, 1)


def _span(query: str, phrase: str) -> SourceSpanV2:
    idx = query.find(phrase)
    assert idx >= 0
    return SourceSpanV2(text=phrase, start=idx, end=idx + len(phrase))


def build_demo_plan() -> SearchPlanV2:
    q = (
        "Développeur backend basé à Marrakech, Français B2 minimum, "
        "expérience en systèmes distribués (ou compétence Kubernetes), "
        "idéalement Docker."
    )
    return SearchPlanV2(
        planner_model="deepseek/deepseek-v4.1-flash-1214",
        prompt_version="2026-12-25.v1",
        normalization_rules_version="1",
        query_language="fr",
        original_query=q,
        status="ready",
        required_groups=[
            PlanGroupV2(id="g1", any_of=[PlanBranchV2(all_of=["r1"])]),
            PlanGroupV2(id="g2", any_of=[PlanBranchV2(all_of=["r2"])]),
            PlanGroupV2(id="g3", any_of=[PlanBranchV2(all_of=["r3"])]),
            PlanGroupV2(id="g4", any_of=[PlanBranchV2(all_of=["r4"]), PlanBranchV2(all_of=["r5"])]),
        ],
        preference_groups=[
            PlanGroupV2(id="p1", any_of=[PlanBranchV2(all_of=["r6"])]),
        ],
        atoms=[
            PlanAtomV2(
                id="r1", kind="residence", polarity="positive",
                source_spans=[_span(q, "basé à Marrakech")],
                evidence_policy="approved_residence", retrieval_mode="structured_only",
                v9_target="cv_residences",
                condition=ResidenceConditionV2(city_key="marrakech", city_display="Marrakech"),
            ),
            PlanAtomV2(
                id="r2", kind="language", polarity="positive",
                source_spans=[_span(q, "Français B2 minimum")],
                evidence_policy="explicit_language", retrieval_mode="structured_only",
                v9_target="cv_languages",
                condition=LanguageConditionV2(
                    language_code="fr", display_name="Français", known_code=True,
                    cefr_level="B2", cefr_comparison="gte", ordered_allowed_cefr=["B2", "C1", "C2"],
                ),
            ),
            PlanAtomV2(
                id="r3", kind="role", polarity="positive",
                source_spans=[_span(q, "Développeur backend")],
                evidence_policy="practical_activity", retrieval_mode="hybrid_structured_and_semantic",
                v9_target="cv_roles",
                condition=RoleConditionV2(
                    normalized_text="développeur backend", role_family="backend",
                    match_mode="practical_capability", allowed_role_signals=["backend_compatible"],
                    requires_activity_evidence=True,
                ),
            ),
            PlanAtomV2(
                id="r4", kind="semantic_capability", polarity="positive",
                source_spans=[_span(q, "systèmes distribués")],
                evidence_policy="semantic_passage", retrieval_mode="semantic_and_verification",
                v9_target="cv_passages",
                condition=SemanticCapabilityConditionV2(capability_text="systèmes distribués"),
            ),
            PlanAtomV2(
                id="r5", kind="skill", polarity="positive",
                source_spans=[_span(q, "Kubernetes")],
                evidence_policy="declared_skill", retrieval_mode="structured_only",
                v9_target="cv_skill_occurrences",
                condition=SkillConditionV2(
                    canonical_key="kubernetes", display_name="Kubernetes", known_alias=True,
                    allow_declared=True, allowed_contexts=["declared_skill", "employment", "project"],
                ),
            ),
            PlanAtomV2(
                id="r6", kind="skill", polarity="positive",
                source_spans=[_span(q, "Docker")],
                evidence_policy="declared_skill", retrieval_mode="structured_only",
                v9_target="cv_skill_occurrences",
                condition=SkillConditionV2(
                    canonical_key="docker", display_name="Docker", known_alias=True,
                    allow_declared=True, allowed_contexts=["declared_skill", "employment", "project"],
                ),
            ),
        ],
        shared_activity_constraints=[],
        semantic_hints=[],
    )


def build_deterministic_plan() -> SearchPlanV2:
    q = "Basé à Marrakech, Français B2 minimum et compétence Docker"
    return SearchPlanV2(
        planner_model="deepseek/deepseek-v4.1-flash-1214",
        prompt_version="2026-12-25.v1",
        normalization_rules_version="1",
        query_language="fr",
        original_query=q,
        status="ready",
        required_groups=[
            PlanGroupV2(id="g1", any_of=[PlanBranchV2(all_of=["r1"])]),
            PlanGroupV2(id="g2", any_of=[PlanBranchV2(all_of=["r2"])]),
            PlanGroupV2(id="g3", any_of=[PlanBranchV2(all_of=["r3"])]),
        ],
        preference_groups=[],
        atoms=[
            PlanAtomV2(
                id="r1", kind="residence", polarity="positive",
                source_spans=[_span(q, "Basé à Marrakech")],
                evidence_policy="approved_residence", retrieval_mode="structured_only",
                v9_target="cv_residences",
                condition=ResidenceConditionV2(city_key="marrakech", city_display="Marrakech"),
            ),
            PlanAtomV2(
                id="r2", kind="language", polarity="positive",
                source_spans=[_span(q, "Français B2 minimum")],
                evidence_policy="explicit_language", retrieval_mode="structured_only",
                v9_target="cv_languages",
                condition=LanguageConditionV2(
                    language_code="fr", display_name="Français", known_code=True,
                    cefr_level="B2", cefr_comparison="gte", ordered_allowed_cefr=["B2", "C1", "C2"],
                ),
            ),
            PlanAtomV2(
                id="r3", kind="skill", polarity="positive",
                source_spans=[_span(q, "Docker")],
                evidence_policy="declared_skill", retrieval_mode="structured_only",
                v9_target="cv_skill_occurrences",
                condition=SkillConditionV2(
                    canonical_key="docker", display_name="Docker", known_alias=True,
                    allow_declared=True, allowed_contexts=["declared_skill", "employment", "project"],
                ),
            ),
        ],
        shared_activity_constraints=[],
        semantic_hints=[],
    )


def _mk_candidate(
    *,
    header: str,
    residence_city: str | None,
    lang_level: str,
    skills: list[str],
    project_activity: str,
) -> tuple[dict, list[dict]]:
    blocks = [
        {"id": 1, "text": header, "pages": [1], "docling_ref": "#/texts/1"},
        {"id": 2, "text": f"Projet Cloud | {project_activity}", "pages": [1], "docling_ref": "#/texts/2"},
        {"id": 3, "text": "Compétences : " + ", ".join(skills), "pages": [1], "docling_ref": "#/texts/3"},
        {"id": 4, "text": f"Français : {lang_level}", "pages": [1], "docling_ref": "#/texts/4"},
    ]
    draft = ProfileDraftV2.model_validate(
        {
            "name": None,
            "email": None,
            "phone": None,
            "residence_city": {"text": residence_city, "block_id": 1} if residence_city else None,
            "residence_country": None,
            "declared_titles": [],
            "identity_block_ids": [1],
            "sections": [
                {
                    "kind": "project",
                    "block_ids": [2],
                    "experience": None,
                    "project": {
                        "name": {"text": "Projet Cloud", "block_id": 2},
                        "project_type_raw": None,
                        "start_raw": None,
                        "end_raw": None,
                        "technologies": [],
                        "activities": [{"text": project_activity, "block_id": 2}],
                    },
                    "declared_skills": [],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
                {
                    "kind": "skills",
                    "block_ids": [3],
                    "experience": None,
                    "project": None,
                    "declared_skills": [{"text": s, "block_id": 3} for s in skills],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
                {
                    "kind": "languages",
                    "block_ids": [4],
                    "experience": None,
                    "project": None,
                    "declared_skills": [],
                    "languages": [
                        {
                            "name": {"text": "Français", "block_id": 4},
                            "level_raw": {"text": lang_level, "block_id": 4},
                        }
                    ],
                    "education": [],
                    "certifications": [],
                },
            ],
        }
    )
    ext = V2ExtractionResult(
        draft=draft,
        unassigned_block_ids=[],
        schema_version="cv_v2.1",
        model="deepseek/deepseek-v4.1-flash-1214",
        prompt_version="demo.v1",
        attempts=1,
        usage={},
        elapsed_ms=1,
    )
    return adapt_v2_to_legacy_profile(ext, blocks, include_extraction_v2=True), blocks


def build_golden_contract_payload() -> dict:
    """Produce deterministic Python VerifyCandidateV2Response + plan for Java contract tests."""
    plan = build_demo_plan()
    profile, blocks = _mk_candidate(
        header="Réside à Marrakech — secret.demo@example.invalid",
        residence_city="Marrakech",
        lang_level="C1",
        skills=["Docker", "Java"],
        project_activity="Développement d'API backend Java et conception de systèmes distribués Kafka",
    )
    mock_ai = json.dumps(
        {
            "assessments": [
                {
                    "criterion_id": "r3",
                    "status": "satisfied",
                    "reason": "Le projet documente le développement d'API backend Java.",
                    "demonstrated_action": "Développement d'API backend Java",
                    "evidence": [{"evidence_id": "s0", "quote": "Développement d'API backend Java"}],
                },
                {
                    "criterion_id": "r4",
                    "status": "satisfied",
                    "reason": "Le projet décrit la conception de systèmes distribués Kafka.",
                    "demonstrated_action": "Conception de systèmes distribués",
                    "evidence": [{"evidence_id": "s0", "quote": "conception de systèmes distribués Kafka"}],
                },
            ]
        },
        ensure_ascii=False,
    )
    with patch("app.search.verification.ai_verifier.openrouter_api_key", return_value="demo-key"), \
         patch("app.search.verification.ai_verifier.openrouter_completion", return_value=(mock_ai, "stop")):
        resp = verify_candidate_v2(
            VerifyCandidateV2Request(candidate_id=102, plan=plan, as_of=AS_OF, profile=profile, blocks=blocks)
        )
    resp_dict = resp.model_dump(mode="json")
    # Pin elapsed_ms to 0 for reproducible golden diff checks.
    resp_dict["elapsed_ms"] = 0
    return {
        "plan": plan.model_dump(mode="json"),
        "as_of": AS_OF.isoformat(),
        "candidate_id": 102,
        "response": resp_dict,
    }


def run_demo() -> dict:
    t0 = time.monotonic()
    det_plan = build_deterministic_plan()
    rich_plan = build_demo_plan()

    # 1. Pure deterministic match (0 paid calls)
    p1, b1 = _mk_candidate(
        header="Réside à Marrakech",
        residence_city="Marrakech",
        lang_level="C1",
        skills=["Docker"],
        project_activity="API REST Spring Boot",
    )
    r_det = verify_candidate_v2(VerifyCandidateV2Request(candidate_id=201, plan=det_plan, as_of=AS_OF, profile=p1, blocks=b1))

    # 2. Contextual match: residence + French + Docker settled by rules; role + distributed systems batched in 1 LLM call
    p2, b2 = _mk_candidate(
        header="Réside à Marrakech",
        residence_city="Marrakech",
        lang_level="C1",
        skills=["Docker", "Java"],
        project_activity="Développement d'API backend Java et conception de systèmes distribués Kafka",
    )
    mock_c2 = json.dumps({
        "assessments": [
            {
                "criterion_id": "r3",
                "status": "satisfied",
                "reason": "Le projet documente le développement d'API backend Java.",
                "demonstrated_action": "API backend Java",
                "evidence": [{"evidence_id": "s0", "quote": "Développement d'API backend Java"}],
            },
            {
                "criterion_id": "r4",
                "status": "satisfied",
                "reason": "Le projet documente des systèmes distribués Kafka.",
                "demonstrated_action": "systèmes distribués Kafka",
                "evidence": [{"evidence_id": "s0", "quote": "systèmes distribués Kafka"}],
            },
        ]
    })
    with patch("app.search.verification.ai_verifier.openrouter_api_key", return_value="demo-key"), \
         patch("app.search.verification.ai_verifier.openrouter_completion", return_value=(mock_c2, "stop")):
        r_ctx = verify_candidate_v2(VerifyCandidateV2Request(candidate_id=202, plan=rich_plan, as_of=AS_OF, profile=p2, blocks=b2))

    # 3. OR short-circuit: Kubernetes satisfies g4 deterministically -> only r3 sent to AI, r4 skipped!
    p3, b3 = _mk_candidate(
        header="Réside à Marrakech",
        residence_city="Marrakech",
        lang_level="B2",
        skills=["Kubernetes"],
        project_activity="Développement d'API backend Spring Boot",
    )
    mock_c3 = json.dumps({
        "assessments": [
            {
                "criterion_id": "r3",
                "status": "satisfied",
                "reason": "Développement d'API backend Spring Boot documenté.",
                "demonstrated_action": "API backend",
                "evidence": [{"evidence_id": "s0", "quote": "Développement d'API backend Spring Boot"}],
            }
        ]
    })
    with patch("app.search.verification.ai_verifier.openrouter_api_key", return_value="demo-key"), \
         patch("app.search.verification.ai_verifier.openrouter_completion", return_value=(mock_c3, "stop")):
        r_or = verify_candidate_v2(VerifyCandidateV2Request(candidate_id=203, plan=rich_plan, as_of=AS_OF, profile=p3, blocks=b3))

    # 4. Simulated provider timeout -> technical_error (never negative verdict!)
    with patch("app.search.verification.ai_verifier.openrouter_api_key", return_value="demo-key"), \
         patch("app.search.verification.ai_verifier.openrouter_completion", side_effect=PipelineError("OpenRouter timed out.")):
        r_err = verify_candidate_v2(VerifyCandidateV2Request(candidate_id=204, plan=rich_plan, as_of=AS_OF, profile=p2, blocks=b2))

    elapsed_ms = int((time.monotonic() - t0) * 1000)
    summary = {
        "demo": "STEP 08 offline Python verification",
        "elapsed_ms": elapsed_ms,
        "planner_calls": 0,
        "embedding_calls": 0,
        "results": [
            {
                "candidate_id": r_det.candidate_id,
                "case": "deterministic_match",
                "operational_status": r_det.operational_status,
                "final_status": r_det.final_status,
                "paid_model_attempts": r_det.paid_model_attempts,
            },
            {
                "candidate_id": r_ctx.candidate_id,
                "case": "batched_two_contextual_atoms",
                "operational_status": r_ctx.operational_status,
                "final_status": r_ctx.final_status,
                "paid_model_attempts": r_ctx.paid_model_attempts,
                "satisfied_preference_groups": r_ctx.satisfied_preference_groups,
            },
            {
                "candidate_id": r_or.candidate_id,
                "case": "or_short_circuit_skips_r4",
                "operational_status": r_or.operational_status,
                "final_status": r_or.final_status,
                "paid_model_attempts": r_or.paid_model_attempts,
                "r4_method": next(a.decision_method for a in r_or.atom_results if a.atom_id == "r4"),
            },
            {
                "candidate_id": r_err.candidate_id,
                "case": "provider_timeout_isolated",
                "operational_status": r_err.operational_status,
                "final_status": r_err.final_status,
                "error_category": r_err.error_category,
                "paid_model_attempts": r_err.paid_model_attempts,
            },
        ],
    }
    return summary


def main() -> int:
    parser = argparse.ArgumentParser(description="STEP 08 offline verification demo & golden fixture sync")
    parser.add_argument("--write-golden", action="store_true", help="Write shared Python/Java golden fixture")
    parser.add_argument("--check-golden", action="store_true", help="Check shared golden fixture has zero drift")
    args = parser.parse_args()

    if args.write_golden:
        payload = build_golden_contract_payload()
        GOLDEN_FIXTURE_PATH.parent.mkdir(parents=True, exist_ok=True)
        GOLDEN_FIXTURE_PATH.write_text(
            json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        print(f"Wrote golden contract fixture to {GOLDEN_FIXTURE_PATH}")
        return 0

    if args.check_golden:
        expected = json.dumps(build_golden_contract_payload(), ensure_ascii=False, indent=2) + "\n"
        actual = GOLDEN_FIXTURE_PATH.read_text(encoding="utf-8")
        if actual != expected:
            print("ERROR: Golden STEP 08 verification fixture drift detected!", file=sys.stderr)
            return 1
        print("OK: Golden STEP 08 verification fixture matches with 0 drift.")
        return 0

    print(json.dumps(run_demo(), ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
