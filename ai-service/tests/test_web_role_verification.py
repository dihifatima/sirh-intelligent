"""Regression tests for generic web roles versus named technologies."""

import unittest
from unittest.mock import patch

from app.cv_mvp.verification import (
    CandidateDraft,
    EvidenceClaim,
    QueryDraft,
    Requirement,
    RequirementVerdict,
    extract_requirements,
    verify_candidate,
)


def web_requirement() -> Requirement:
    return Requirement(
        id="r1", source_text="web developper", criterion="Web development activity",
        kind="capability", importance="mandatory", evidence_scope="practical_activity",
        minimum_months=None, applies_to=None, subject=None, experience_scope=None,
    )


def project_profile(text: str) -> dict:
    return {"sections": [{"kind": "project", "text": text,
                          "block_ids": [1], "pages": [1]}]}


def draft_with_quote(quote: str) -> CandidateDraft:
    return CandidateDraft(assessments=[RequirementVerdict(
        requirement_id="r1", status="satisfied", reason="The project describes the activity.",
        evidence=[EvidenceClaim(evidence_id="s0", quote=quote)],
    )])


class WebRoleVerificationTests(unittest.TestCase):
    def test_french_frontend_query_grounds_subject_and_location(self):
        query = ("Je recherche un développeur Frontend React et TypeScript "
                 "avec au moins 3 ans d’expérience à Marrakech.")
        draft = QueryDraft(needs_clarification=False, clarification=None, requirements=[
            Requirement(id="r1", source_text="développeur Frontend React et TypeScript avec au moins 3 ans d’expérience",
                        criterion="At least 3 years of frontend React and TypeScript experience",
                        kind="experience", importance="mandatory", evidence_scope="practical_activity",
                        minimum_months=36, applies_to=None,
                        subject="Frontend development with React and TypeScript",
                        experience_scope="unspecified"),
            Requirement(id="r2", source_text="à Marrakech", criterion="Located in Marrakech",
                        kind="skill", importance="mandatory", evidence_scope="declared_skill",
                        minimum_months=None, applies_to=None, subject="Marrakech", experience_scope=None),
        ])
        with patch("app.cv_mvp.verification._completion", return_value=draft) as completion:
            result = extract_requirements(query)
        completion.assert_called_once()
        self.assertEqual(result.requirements[0].subject, "Frontend React et TypeScript")
        self.assertEqual(result.requirements[1].kind, "location")
        self.assertEqual(result.requirements[1].evidence_scope, "explicit_location")
        self.assertTrue(result.needs_clarification)  # Projects versus employment is unspecified.

    def test_failed_recheck_keeps_first_valid_french_requirements(self):
        query = ("Je recherche un développeur Frontend React et TypeScript "
                 "avec au moins 3 ans d’expérience à Marrakech.")
        first = QueryDraft(needs_clarification=True, clarification="Les projets comptent-ils ?",
                           requirements=[
            Requirement(id="r1", source_text="développeur Frontend React et TypeScript",
                        criterion="Frontend React et TypeScript", kind="skill",
                        importance="mandatory", evidence_scope="declared_skill",
                        minimum_months=None, applies_to=None, subject=None,
                        experience_scope=None),
            Requirement(id="r2", source_text="avec au moins 3 ans d’expérience",
                        criterion="3 ans d’expérience", kind="experience",
                        importance="mandatory", evidence_scope="practical_activity",
                        minimum_months=36, applies_to=None,
                        subject="Frontend React et TypeScript",
                        experience_scope="unspecified"),
            Requirement(id="r3", source_text="à Marrakech", criterion="Réside à Marrakech",
                        kind="location", importance="mandatory",
                        evidence_scope="explicit_location", minimum_months=None,
                        applies_to=None, subject="Marrakech", experience_scope=None),
        ])
        invalid_retry = QueryDraft(needs_clarification=False, clarification=None,
                                   requirements=[Requirement(
            id="r1", source_text="React", criterion="Angular experience",
            kind="experience", importance="mandatory",
            evidence_scope="practical_activity", minimum_months=None,
            applies_to=None, subject="Angular", experience_scope="unspecified")])
        with patch("app.cv_mvp.verification._completion",
                   side_effect=[first, invalid_retry]) as completion:
            result = extract_requirements(query)
        self.assertEqual(completion.call_count, 2)
        self.assertEqual(len(result.requirements), 3)
        self.assertEqual(result.requirements[0].kind, "capability")
        self.assertTrue(result.needs_clarification)
        self.assertIn("projets", result.clarification.lower())
    def test_extra_subject_on_skill_is_removed_only_when_grounded(self):
        draft = QueryDraft(needs_clarification=False, clarification=None, requirements=[
            Requirement(id="r1", source_text="React", criterion="React skill",
                        kind="skill", importance="mandatory", evidence_scope="declared_skill",
                        minimum_months=None, applies_to=None, subject="React",
                        experience_scope="unspecified"),
        ])
        with patch("app.cv_mvp.verification._completion", return_value=draft):
            result = extract_requirements("React et TypeScript")
        self.assertIsNone(result.requirements[0].subject)
        self.assertIsNone(result.requirements[0].experience_scope)

    def test_invented_subject_fails_closed_after_model_retry(self):
        draft = QueryDraft(needs_clarification=False, clarification=None, requirements=[
            Requirement(id="r1", source_text="React", criterion="React and Angular experience",
                        kind="experience", importance="mandatory", evidence_scope="practical_activity",
                        minimum_months=None, applies_to=None, subject="React and Angular",
                        experience_scope="unspecified"),
        ])
        with patch("app.cv_mvp.verification._completion", return_value=draft) as completion:
            result = extract_requirements("React developer")
        self.assertEqual(completion.call_count, 2)
        self.assertTrue(result.needs_clarification)
        self.assertEqual(result.requirements, [])

    def test_web_developer_is_a_capability_even_when_model_calls_it_experience(self):
        query = "profile of a web developper"
        requirement = Requirement(
            id="r1", source_text="web developper", criterion="Web development activity",
            kind="experience", importance="mandatory", evidence_scope="practical_activity",
            minimum_months=None, applies_to=None, subject="Web", experience_scope="unspecified",
        )
        with patch("app.cv_mvp.verification._completion", return_value=QueryDraft(
                needs_clarification=False, clarification=None, requirements=[requirement])):
            result = extract_requirements(query)
        self.assertEqual(result.requirements[0].kind, "capability")
        self.assertEqual(result.requirements[0].source_text, "web developper")
        self.assertIsNone(result.requirements[0].subject)

    def test_described_web_platform_project_can_satisfy_web_role(self):
        text = ("Développement d'une plateforme de gestion des voyages et réservations. "
                "Module voyageur : recherche, réservation et paiement. "
                "API REST sécurisées. Technologies : Spring Boot · Next.js · TypeScript")
        quote = "Développement d'une plateforme de gestion des voyages et réservations."
        with patch("app.cv_mvp.verification._completion", return_value=draft_with_quote(quote)):
            result = verify_candidate([web_requirement()], project_profile(text))
        self.assertEqual(result[0]["status"], "satisfied")
        self.assertEqual(result[0]["supporting_passages"][0]["page_refs"][0]["pages"], [1])

    def test_skills_list_alone_still_cannot_satisfy_web_role(self):
        profile = {"sections": [{"kind": "skills", "text": "Web, Next.js",
                                 "block_ids": [1], "pages": [1]}]}
        with patch("app.cv_mvp.verification._completion", return_value=draft_with_quote("Web")):
            result = verify_candidate([web_requirement()], profile)
        self.assertEqual(result[0]["status"], "not_established")

    def test_java_developer_still_requires_java_in_work_section(self):
        requirement = Requirement(
            id="r1", source_text="Java developer", criterion="Java development activity",
            kind="experience", importance="mandatory", evidence_scope="practical_activity",
            minimum_months=None, applies_to=None, subject="Java", experience_scope="unspecified",
        )
        with patch("app.cv_mvp.verification._completion", return_value=draft_with_quote("Spring Boot")):
            result = verify_candidate([requirement], project_profile(
                "Development of a booking platform. Technologies: Spring Boot and Next.js"))
        self.assertEqual(result[0]["status"], "not_established")


if __name__ == "__main__":
    unittest.main()
