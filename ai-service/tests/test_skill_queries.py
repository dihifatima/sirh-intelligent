"""Explicit skill queries are declared-skill checks, not practical experience."""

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


def php_experience_requirement(**overrides) -> Requirement:
    values = dict(
        id="r1", source_text="skills php", criterion="Practical experience with PHP",
        kind="experience", importance="mandatory", evidence_scope="practical_activity",
        minimum_months=None, applies_to=None, subject="PHP", experience_scope="unspecified",
    )
    values.update(overrides)
    return Requirement(**values)


def php_skill_requirement() -> Requirement:
    return Requirement(
        id="r1", source_text="skills php", criterion="Compétence PHP",
        kind="skill", importance="mandatory", evidence_scope="declared_skill",
        minimum_months=None, applies_to=None, subject=None, experience_scope=None,
    )


def draft_with(requirement: Requirement) -> QueryDraft:
    return QueryDraft(needs_clarification=False, clarification=None, requirements=[requirement])


def satisfied_verdict(quote: str) -> CandidateDraft:
    return CandidateDraft(assessments=[RequirementVerdict(
        requirement_id="r1", status="satisfied", reason="The CV lists the skill.",
        evidence=[EvidenceClaim(evidence_id="s0", quote=quote)],
    )])


def skills_profile(text: str = "Langages : PHP, Python") -> dict:
    return {"sections": [{"kind": "skills", "text": text, "block_ids": [1], "pages": [1]}]}


class ExplicitSkillExtractionTests(unittest.TestCase):
    def test_skills_word_turns_named_subject_into_declared_skill(self):
        with patch("app.cv_mvp.verification._completion",
                   return_value=draft_with(php_experience_requirement())):
            result = extract_requirements("Je recherche un développeur qui skills php")
        requirement = result.requirements[0]
        self.assertEqual(requirement.kind, "skill")
        self.assertEqual(requirement.evidence_scope, "declared_skill")
        self.assertIsNone(requirement.subject)
        self.assertIsNone(requirement.experience_scope)
        self.assertEqual(requirement.criterion, "Compétence PHP")
        self.assertFalse(result.needs_clarification)

    def test_french_competences_word_also_requests_a_declared_skill(self):
        with patch("app.cv_mvp.verification._completion", return_value=draft_with(
                php_experience_requirement(source_text="compétences php",
                                           criterion="Expérience pratique avec PHP"))):
            result = extract_requirements("Je cherche un développeur avec des compétences php")
        requirement = result.requirements[0]
        self.assertEqual(requirement.kind, "skill")
        self.assertEqual(requirement.evidence_scope, "declared_skill")
        self.assertEqual(requirement.criterion, "Compétence PHP")

    def test_developer_role_without_skill_word_stays_practical(self):
        with patch("app.cv_mvp.verification._completion", return_value=draft_with(
                php_experience_requirement(source_text="développeur PHP"))):
            result = extract_requirements("Je recherche un développeur PHP")
        self.assertEqual(result.requirements[0].kind, "experience")

    def test_developer_role_keeps_the_explicit_skill_instead_of_a_capability(self):
        with patch("app.cv_mvp.verification._completion", return_value=draft_with(
                php_skill_requirement().model_copy(update={
                    "source_text": "développeur avec skills php"}))):
            result = extract_requirements("Je recherche un développeur avec skills php")
        self.assertEqual(result.requirements[0].kind, "skill")
        self.assertEqual(result.requirements[0].evidence_scope, "declared_skill")

    def test_explicit_experience_wording_is_not_downgraded_to_a_skill(self):
        with patch("app.cv_mvp.verification._completion", return_value=draft_with(
                php_experience_requirement(source_text="expérience en PHP"))):
            result = extract_requirements("Je recherche un développeur avec de l'expérience en PHP")
        self.assertEqual(result.requirements[0].kind, "experience")
        self.assertEqual(result.requirements[0].evidence_scope, "practical_activity")


class DeclaredSkillVerificationTests(unittest.TestCase):
    def test_skills_section_satisfies_a_declared_skill(self):
        with patch("app.cv_mvp.verification._completion",
                   return_value=satisfied_verdict("PHP")):
            result = verify_candidate([php_skill_requirement()], skills_profile())
        self.assertEqual(result[0]["status"], "satisfied")
        self.assertEqual(result[0]["supporting_passages"][0]["section"], "skills")

    def test_skills_section_cannot_satisfy_practical_experience(self):
        with patch("app.cv_mvp.verification._completion",
                   return_value=satisfied_verdict("PHP")):
            result = verify_candidate([php_experience_requirement()], skills_profile())
        self.assertEqual(result[0]["status"], "not_established")
        self.assertEqual(result[0]["reason"], "No cited work section names the required subject.")


if __name__ == "__main__":
    unittest.main()
