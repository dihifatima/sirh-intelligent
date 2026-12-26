"""Transport, API contract, call-bound, and isolation tests for POST /prepare-search-v2."""

from __future__ import annotations

import json
import os
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.api import app
from app.core.errors import PipelineError
from app.core.config import (
    DEFAULT_SEARCH_V2_MAX_TOKENS,
    DEFAULT_SEARCH_V2_MODEL,
    SearchV2ConfigurationError,
    load_search_v2_settings,
)
from app.search.planning.schemas import (
    DraftBranch,
    DraftClarification,
    DraftCriterion,
    DraftGroup,
    SearchPlanDraftV2,
)
from app.search.planning.planner import prepare_search_plan_v2


def _criterion(
    temp_id: str,
    kind: str,
    source_spans: list[str],
    *,
    subject: str | None = None,
    negated: bool = False,
    exact_title_only: bool = False,
    seniority_text: str | None = None,
    version_text: str | None = None,
    duration_text: str | None = None,
    duration_comparison: str | None = None,
    duration_months: int | None = None,
    activity_scopes: list[str] | None = None,
    shared_activity_group: str | None = None,
    skill_evidence: str | None = None,
    location_relation: str | None = None,
    language_level_raw: str | None = None,
    language_comparison: str | None = None,
    capability_text: str | None = None,
) -> DraftCriterion:
    return DraftCriterion(
        temp_id=temp_id,
        kind=kind,  # type: ignore[arg-type]
        source_spans=source_spans,
        subject=subject,
        negated=negated,
        exact_title_only=exact_title_only,
        seniority_text=seniority_text,
        version_text=version_text,
        duration_text=duration_text,
        duration_comparison=duration_comparison,  # type: ignore[arg-type]
        duration_months=duration_months,
        activity_scopes=activity_scopes or [],  # type: ignore[arg-type]
        shared_activity_group=shared_activity_group,
        skill_evidence=skill_evidence,  # type: ignore[arg-type]
        location_relation=location_relation,  # type: ignore[arg-type]
        language_level_raw=language_level_raw,
        language_comparison=language_comparison,  # type: ignore[arg-type]
        capability_text=capability_text,
    )


OPENING_QUERY = (
    "Je cherche un développeur backend basé à Marrakech, avec au moins deux ans "
    "d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus."
)


def _opening_ready_draft_json() -> str:
    draft = SearchPlanDraftV2(
        status="ready",
        query_language="fr",
        clarification=None,
        criteria=[
            _criterion("c1", "role", ["développeur backend"], subject="développeur backend"),
            _criterion(
                "c2",
                "residence",
                ["basé à Marrakech"],
                subject="Marrakech",
                location_relation="current_residence",
            ),
            _criterion(
                "c3",
                "experience_duration",
                ["au moins deux ans d'expérience salariée", "Java"],
                subject="Java",
                duration_text="au moins deux ans",
                duration_comparison="gte",
                duration_months=24,
                activity_scopes=["employment"],
            ),
            _criterion(
                "c4",
                "experience_duration",
                ["au moins deux ans d'expérience salariée", "Kotlin"],
                subject="Kotlin",
                duration_text="au moins deux ans",
                duration_comparison="gte",
                duration_months=24,
                activity_scopes=["employment"],
            ),
            _criterion(
                "c5",
                "language",
                ["Français B2 minimum"],
                subject="Français",
                language_level_raw="B2",
                language_comparison="gte",
            ),
            _criterion(
                "c6",
                "skill",
                ["Docker serait un plus"],
                subject="Docker",
                skill_evidence="declared_or_practical",
            ),
        ],
        required_groups=[
            DraftGroup(any_of=[DraftBranch(all_of=["c1"])]),
            DraftGroup(any_of=[DraftBranch(all_of=["c2"])]),
            DraftGroup(any_of=[DraftBranch(all_of=["c3"]), DraftBranch(all_of=["c4"])]),
            DraftGroup(any_of=[DraftBranch(all_of=["c5"])]),
        ],
        preference_groups=[
            DraftGroup(any_of=[DraftBranch(all_of=["c6"])]),
        ],
        unsupported_fragments=[],
    )
    return draft.model_dump_json()


class SearchV2ConfigTests(unittest.TestCase):
    def test_defaults_and_overrides(self) -> None:
        settings = load_search_v2_settings({})
        self.assertEqual(settings.model, DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(settings.model, "deepseek/deepseek-v4.1-flash-1214")
        self.assertEqual(settings.max_tokens, DEFAULT_SEARCH_V2_MAX_TOKENS)
        custom = load_search_v2_settings(
            {"SEARCH_V2_MODEL": "deepseek/deepseek-v4.1-flash-1214", "SEARCH_V2_MAX_TOKENS": "2048"}
        )
        self.assertEqual(custom.max_tokens, 2048)

    def test_invalid_search_v2_config_rejected(self) -> None:
        with self.assertRaises(SearchV2ConfigurationError):
            load_search_v2_settings({"SEARCH_V2_MODEL": "deepseek/deepseek:latest"})
        with self.assertRaises(SearchV2ConfigurationError):
            load_search_v2_settings({"SEARCH_V2_MAX_TOKENS": "999999"})
        with self.assertRaises(SearchV2ConfigurationError):
            load_search_v2_settings({"SEARCH_V2_MAX_TOKENS": "not-an-int"})


class _FakeHttpResponse:
    def __init__(self, status_code: int, body: dict):
        self.status_code = status_code
        self._body = body

    @property
    def is_success(self) -> bool:
        return 200 <= self.status_code < 300

    def json(self) -> dict:
        return self._body


class SearchV2TransportAndApiTests(unittest.TestCase):
    def setUp(self) -> None:
        self.client = TestClient(app)

    def test_openrouter_wire_payload_model_and_single_call_on_ready(self) -> None:
        captured: list[dict] = []

        class _FakeClient:
            def __init__(self, *args, **kwargs):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def post(self, url, headers=None, json=None):
                captured.append({"url": url, "headers": headers, "json": json})
                return _FakeHttpResponse(
                    200,
                    {
                        "choices": [
                            {
                                "message": {"content": _opening_ready_draft_json()},
                                "finish_reason": "stop",
                            }
                        ],
                        "usage": {"prompt_tokens": 300, "completion_tokens": 180, "total_tokens": 480},
                    },
                )

        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch("httpx.Client", _FakeClient),
            patch("app.core.embedding_client.embed_texts") as mock_embed,
        ):
            response = self.client.post("/prepare-search-v2", json={"query": OPENING_QUERY})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(len(captured), 1)
        mock_embed.assert_not_called()

        wire = captured[0]["json"]
        self.assertEqual(wire["model"], "deepseek/deepseek-v4.1-flash-1214")
        self.assertEqual(wire["temperature"], 0)
        self.assertFalse(wire["stream"])
        self.assertEqual(wire["reasoning"], {"enabled": False})
        self.assertEqual(wire["provider"], {"require_parameters": True})
        self.assertEqual(wire["response_format"]["type"], "json_schema")
        self.assertTrue(wire["response_format"]["json_schema"]["strict"])
        self.assertEqual(wire["messages"][1], {"role": "user", "content": OPENING_QUERY})

        body = response.json()
        self.assertEqual(body["schema_version"], "search_plan.v2")
        self.assertEqual(body["status"], "ready")
        self.assertEqual(body["planner_model"], "deepseek/deepseek-v4.1-flash-1214")
        self.assertEqual(len(body["required_groups"]), 4)
        self.assertEqual(len(body["preference_groups"]), 1)
        self.assertEqual(len(body["atoms"]), 6)

    def test_genuine_clarification_uses_single_ai_call(self) -> None:
        clarify_draft = SearchPlanDraftV2(
            status="needs_clarification",
            query_language="fr",
            clarification=DraftClarification(
                reason_code="ambiguous_experience_scope",
                question="Pour « 2 ans de Java », souhaitez-vous uniquement une expérience salariée ou les projets comptent-ils aussi ?",
                options=["Expérience salariée uniquement", "Expérience salariée et projets"],
            ),
            criteria=[],
            required_groups=[],
            preference_groups=[],
            unsupported_fragments=[],
        ).model_dump_json()

        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch("app.search.planning.planner.openrouter_completion", return_value=(clarify_draft, "stop")) as mock_call,
        ):
            response = self.client.post(
                "/prepare-search-v2",
                json={"query": "Je cherche quelqu’un avec 2 ans de Java."},
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(mock_call.call_count, 1)
        body = response.json()
        self.assertEqual(body["status"], "needs_clarification")
        self.assertEqual(body["clarification"]["reason_code"], "ambiguous_experience_scope")
        self.assertEqual(body["required_groups"], [])
        self.assertEqual(body["atoms"], [])
        self.assertEqual(body["semantic_hints"], [])

    def test_single_corrective_retry_recovers_from_flawed_first_draft(self) -> None:
        query = "More than two years of salaried Java experience."
        flawed = SearchPlanDraftV2(
            status="ready",
            query_language="en",
            clarification=None,
            criteria=[
                _criterion(
                    "c1",
                    "experience_duration",
                    ["More than two years of salaried Java experience"],
                    subject="Java",
                    duration_text="More than two years",
                    duration_comparison="gte",  # Flawed: weakened '>' to '>='!
                    duration_months=24,
                    activity_scopes=["employment"],
                )
            ],
            required_groups=[DraftGroup(any_of=[DraftBranch(all_of=["c1"])])],
            preference_groups=[],
            unsupported_fragments=[],
        ).model_dump_json()
        fixed = json.loads(flawed)
        fixed["criteria"][0]["duration_comparison"] = "gt"

        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch(
                "app.search.planning.planner.openrouter_completion",
                side_effect=[(flawed, "stop"), (json.dumps(fixed), "stop")],
            ) as mock_call,
        ):
            result = prepare_search_plan_v2(query)

        self.assertEqual(mock_call.call_count, 2)
        self.assertEqual(result.attempts, 2)
        self.assertEqual(result.plan.status, "ready")
        self.assertEqual(result.plan.atoms[0].condition.comparison, "gt")  # type: ignore[union-attr]

    def test_double_invalid_draft_returns_502_not_fake_clarification(self) -> None:
        bad_json = '{"status": "ready", "extra_sql": "SELECT * FROM candidates"}'
        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch(
                "app.search.planning.planner.openrouter_completion",
                side_effect=[(bad_json, "stop"), (bad_json, "stop")],
            ) as mock_call,
        ):
            response = self.client.post("/prepare-search-v2", json={"query": "Java developer"})

        self.assertEqual(mock_call.call_count, 2)
        self.assertEqual(response.status_code, 502)

    def test_provider_error_refusal_and_length_cutoff_never_retry(self) -> None:
        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch(
                "app.search.planning.planner.openrouter_completion",
                side_effect=PipelineError("OpenRouter declined this extraction request."),
            ) as mock_call,
        ):
            resp = self.client.post("/prepare-search-v2", json={"query": "Java developer"})
        self.assertEqual(resp.status_code, 502)
        self.assertEqual(mock_call.call_count, 1)

        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch(
                "app.search.planning.planner.openrouter_completion",
                return_value=(_opening_ready_draft_json(), "length"),
            ) as mock_len,
        ):
            resp2 = self.client.post("/prepare-search-v2", json={"query": OPENING_QUERY})
        self.assertEqual(resp2.status_code, 502)
        self.assertEqual(mock_len.call_count, 1)

    def test_request_validation_rejects_blank_oversized_and_extra_fields(self) -> None:
        with patch("app.search.planning.planner.openrouter_completion") as mock_call:
            self.assertEqual(self.client.post("/prepare-search-v2", json={"query": ""}).status_code, 422)
            self.assertEqual(self.client.post("/prepare-search-v2", json={"query": "   \t\n "}).status_code, 422)
            self.assertEqual(self.client.post("/prepare-search-v2", json={"query": "a" * 1501}).status_code, 422)
            self.assertEqual(
                self.client.post("/prepare-search-v2", json={"query": "Java", "sql": "SELECT 1"}).status_code,
                422,
            )
            mock_call.assert_not_called()

    def test_needs_clarification_with_null_or_blank_question_uses_deterministic_fallback(self) -> None:
        from app.search.planning.compiler import compile_search_plan
        from app.search.planning.schemas import DraftClarification, SearchPlanDraftV2

        draft_null = SearchPlanDraftV2(
            status="needs_clarification",
            query_language="fr",
            clarification=None,
            criteria=[],
            required_groups=[],
            preference_groups=[],
            unsupported_fragments=[],
        )
        plan1 = compile_search_plan("Je cherche 2 ans de Java", draft_null, planner_model="deepseek/deepseek-v4.1-flash-1214")
        self.assertEqual(plan1.status, "needs_clarification")
        self.assertIsNotNone(plan1.clarification)
        self.assertEqual(plan1.clarification.reason_code, "ambiguous_experience_scope")
        self.assertTrue(plan1.clarification.question.strip())

        draft_blank = SearchPlanDraftV2(
            status="needs_clarification",
            query_language="en",
            clarification=DraftClarification(reason_code="preferences_only", question="   ", options=[]),
            criteria=[],
            required_groups=[],
            preference_groups=[],
            unsupported_fragments=[],
        )
        plan2 = compile_search_plan("Ideally Docker", draft_blank, planner_model="deepseek/deepseek-v4.1-flash-1214")
        self.assertEqual(plan2.status, "needs_clarification")
        self.assertEqual(plan2.clarification.reason_code, "preferences_only")
        self.assertTrue(plan2.clarification.question.strip())

    def test_clarification_anti_loop_guardrails_structured_options_and_force_ready(self) -> None:
        from app.search.planning.compiler import compile_search_plan
        from app.search.planning.schemas import ClarificationAnswerV2

        # 1. Structured options carry machine-readable values
        clarify_draft = SearchPlanDraftV2(
            status="needs_clarification",
            query_language="fr",
            clarification=DraftClarification(
                reason_code="ambiguous_experience_scope",
                question="Souhaitez-vous uniquement une expérience salariée ?",
                options=["Expérience salariée uniquement", "Expérience salariée et projets"],
            ),
            criteria=[],
            required_groups=[],
            preference_groups=[],
            unsupported_fragments=[],
        )
        plan_c = compile_search_plan(
            "Je cherche 2 ans de Java",
            clarify_draft,
            planner_model="deepseek/deepseek-v4.1-flash-1214",
        )
        self.assertEqual(plan_c.status, "needs_clarification")
        self.assertIsNotNone(plan_c.clarification)
        self.assertEqual(
            [opt.value for opt in plan_c.clarification.structured_options],
            ["activity_scopes=employment", "activity_scopes=employment,project_any"],
        )

        # 2. Answering ambiguous_experience_scope resolves scope deterministically even if draft says unspecified
        answer = ClarificationAnswerV2(
            reason_code="ambiguous_experience_scope",
            question="Souhaitez-vous uniquement une expérience salariée ?",
            selected_option="Expérience salariée uniquement",
            option_value="activity_scopes=employment",
        )
        ready_draft_unspecified = SearchPlanDraftV2(
            status="ready",
            query_language="fr",
            clarification=None,
            criteria=[
                _criterion(
                    "c1",
                    "experience_duration",
                    ["2 ans de Java"],
                    subject="Java",
                    duration_text="2 ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["unspecified"],
                )
            ],
            required_groups=[DraftGroup(any_of=[DraftBranch(all_of=["c1"])])],
            preference_groups=[],
            unsupported_fragments=[],
        )
        resolved_plan = compile_search_plan(
            "Je cherche 2 ans de Java (Expérience salariée uniquement)",
            ready_draft_unspecified,
            planner_model="deepseek/deepseek-v4.1-flash-1214",
            clarifications=[answer],
        )
        self.assertEqual(resolved_plan.status, "ready")
        self.assertEqual(resolved_plan.atoms[0].condition.allowed_relationships, ["employment"])  # type: ignore[union-attr]

        # 3. Attempting to re-ask an already-answered reason_code triggers corrective retry -> succeeds
        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch(
                "app.search.planning.planner.openrouter_completion",
                side_effect=[
                    (clarify_draft.model_dump_json(), "stop"),
                    (ready_draft_unspecified.model_dump_json(), "stop"),
                ],
            ) as mock_call,
        ):
            resp = self.client.post(
                "/prepare-search-v2",
                json={
                    "query": "Je cherche 2 ans de Java",
                    "clarifications": [answer.model_dump()],
                },
            )
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(mock_call.call_count, 2)
        body = resp.json()
        self.assertEqual(body["status"], "ready")
        self.assertEqual(body["atoms"][0]["condition"]["allowed_relationships"], ["employment"])

        # 4. force_ready=True forces broad grounded plan instead of re-clarifying
        forced_plan = compile_search_plan(
            "Je cherche 2 ans de Java",
            ready_draft_unspecified,
            planner_model="deepseek/deepseek-v4.1-flash-1214",
            force_ready=True,
        )
        self.assertEqual(forced_plan.status, "ready")
        self.assertIn("employment", forced_plan.atoms[0].condition.allowed_relationships)  # type: ignore[union-attr]
        self.assertIn("academic", forced_plan.atoms[0].condition.allowed_project_categories)  # type: ignore[union-attr]


if __name__ == "__main__":
    unittest.main()
