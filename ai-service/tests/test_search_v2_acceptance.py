"""Executable acceptance tests for all 40 Step 05 cases (Q01-Q40), flawed-draft traps, and Step 04 key parity."""

from __future__ import annotations

import json
import unittest
from pathlib import Path

from pydantic import ValidationError

from app.search.planning.compiler import SearchPlanValidationError, compile_search_plan
from app.core.config import DEFAULT_SEARCH_V2_MODEL
from app.search.planning.schemas import (
    CertificationConditionV2,
    DraftBranch,
    DraftClarification,
    DraftCriterion,
    DraftGroup,
    EducationConditionV2,
    ExperienceDurationConditionV2,
    LanguageConditionV2,
    ResidenceConditionV2,
    RoleConditionV2,
    SearchPlanDraftV2,
    SearchPlanV2,
    SemanticCapabilityConditionV2,
    SkillConditionV2,
)
from app.search.planning.planner import _parse_strict_json_object
from app.search.planning.registry import canonicalize_language, canonicalize_location, canonicalize_skill

FIXTURES_DIR = Path(__file__).resolve().parent / "fixtures" / "search_v2"
ACCEPTANCE_CASES_PATH = FIXTURES_DIR / "acceptance_cases_v2.json"
STEP04_FIXTURES_DIR = (
    Path(__file__).resolve().parents[2]
    / "backend"
    / "src"
    / "test"
    / "resources"
    / "fixtures"
    / "cv_v2"
)


def _c(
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


def _g(*branches: list[str]) -> DraftGroup:
    return DraftGroup(any_of=[DraftBranch(all_of=list(b)) for b in branches])


def _ready(
    lang: str,
    criteria: list[DraftCriterion],
    req: list[DraftGroup],
    pref: list[DraftGroup] | None = None,
    unsupported: list[str] | None = None,
) -> SearchPlanDraftV2:
    return SearchPlanDraftV2(
        status="ready",
        query_language=lang,  # type: ignore[arg-type]
        clarification=None,
        criteria=criteria,
        required_groups=req,
        preference_groups=pref or [],
        unsupported_fragments=unsupported or [],
    )


def _clarify(lang: str, reason: str, question: str, options: list[str] | None = None) -> SearchPlanDraftV2:
    return SearchPlanDraftV2(
        status="needs_clarification",
        query_language=lang,  # type: ignore[arg-type]
        clarification=DraftClarification(
            reason_code=reason,  # type: ignore[arg-type]
            question=question,
            options=options or [],
        ),
        criteria=[],
        required_groups=[],
        preference_groups=[],
        unsupported_fragments=[],
    )


def build_draft_for_case(case_id: str) -> SearchPlanDraftV2:
    """Return a realistic LLM draft corresponding to each of the 40 acceptance cases."""
    drafts: dict[str, SearchPlanDraftV2] = {
        "Q01": _ready(
            "fr",
            [
                _c("c1", "role", ["développeur backend"], subject="développeur backend"),
                _c("c2", "residence", ["basé à Marrakech"], subject="Marrakech", location_relation="current_residence"),
                _c(
                    "c3",
                    "experience_duration",
                    ["au moins deux ans d'expérience salariée", "Java"],
                    subject="Java",
                    duration_text="au moins deux ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
                _c(
                    "c4",
                    "experience_duration",
                    ["au moins deux ans d'expérience salariée", "Kotlin"],
                    subject="Kotlin",
                    duration_text="au moins deux ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
                _c("c5", "language", ["Français B2 minimum"], subject="Français", language_level_raw="B2", language_comparison="gte"),
                _c("c6", "skill", ["Docker serait un plus"], subject="Docker", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"]), _g(["c3"], ["c4"]), _g(["c5"])],
            [_g(["c6"])],
        ),
        "Q02": _ready(
            "fr",
            [
                _c("c1", "skill", ["Compétences en Java"], subject="Java", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Docker"], subject="Docker", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q03": _ready(
            "en",
            [
                _c("c1", "skill", ["Java developer"], subject="Java", skill_evidence="practical_only"),
                _c("c2", "residence", ["based in Rabat"], subject="Rabat", location_relation="current_residence"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q04": _ready(
            "fr",
            [
                _c("c1", "skill", ["Java"], subject="Java", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Kotlin"], subject="Kotlin", skill_evidence="declared_or_practical"),
                _c("c3", "skill", ["PostgreSQL"], subject="PostgreSQL", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"], ["c2"]), _g(["c3"])],
        ),
        "Q05": _ready(
            "en",
            [
                _c("c1", "skill", ["Java"], subject="Java", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Spring Boot"], subject="Spring Boot", skill_evidence="declared_or_practical"),
                _c("c3", "skill", ["Python"], subject="Python", skill_evidence="declared_or_practical"),
                _c("c4", "skill", ["Django"], subject="Django", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1", "c2"], ["c3", "c4"])],
        ),
        "Q06": _ready(
            "fr",
            [
                _c("c1", "skill", ["Développeur React"], subject="React", skill_evidence="practical_only"),
                _c("c2", "skill", ["Angular"], subject="Angular", skill_evidence="practical_only"),
                _c("c3", "skill", ["Docker"], subject="Docker", skill_evidence="declared_or_practical"),
                _c("c4", "skill", ["Kubernetes"], subject="Kubernetes", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"], ["c2"])],
            [_g(["c3"], ["c4"])],
        ),
        "Q07": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Expérience salariée de 3 ans"],
                    subject=None,
                    duration_text="3 ans",
                    duration_comparison="gte",
                    duration_months=36,
                    activity_scopes=["employment"],
                ),
                _c("c2", "skill", ["compétences en Java"], subject="Java", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q08": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Au moins 3 ans d’expérience salariée en Java"],
                    subject="Java",
                    duration_text="Au moins 3 ans",
                    duration_comparison="gte",
                    duration_months=36,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q09": _ready(
            "en",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["At least 18 months of salaried Python work"],
                    subject="Python",
                    duration_text="At least 18 months",
                    duration_comparison="gte",
                    duration_months=18,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q10": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Au moins 1 an et 6 mois de stage en Java"],
                    subject="Java",
                    duration_text="Au moins 1 an et 6 mois",
                    duration_comparison="gte",
                    duration_months=18,
                    activity_scopes=["internship"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q11": _ready(
            "en",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["At least 1.5 years of freelance work in React"],
                    subject="React",
                    duration_text="At least 1.5 years",
                    duration_comparison="gte",
                    duration_months=18,
                    activity_scopes=["freelance"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q12": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Au moins 1,5 an d’expérience salariée en C#"],
                    subject="C#",
                    duration_text="Au moins 1,5 an",
                    duration_comparison="gte",
                    duration_months=18,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q13": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Au moins deux ans d'expérience Java", "projets académiques et emplois salariés acceptés"],
                    subject="Java",
                    duration_text="Au moins deux ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["project_academic", "employment"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q14": _ready(
            "fr",
            [
                _c("c1", "skill", ["Java 21"], subject="Java 21", version_text="21", skill_evidence="declared_or_practical"),
                _c("c2", "skill", [".NET 8"], subject=".NET 8", version_text="8", skill_evidence="declared_or_practical"),
                _c("c3", "language", ["anglais B2 minimum"], subject="anglais", language_level_raw="B2", language_comparison="gte"),
            ],
            [_g(["c1"]), _g(["c2"]), _g(["c3"])],
        ),
        "Q15": _ready(
            "fr",
            [
                _c("c1", "skill", ["C++"], subject="C++", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["C#"], subject="C#", skill_evidence="declared_or_practical"),
                _c("c3", "skill", [".NET"], subject=".NET", skill_evidence="declared_or_practical"),
                _c("c4", "skill", ["NodeJS"], subject="NodeJS", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"]), _g(["c3"]), _g(["c4"])],
        ),
        "Q16": _ready(
            "en",
            [
                _c("c1", "skill", ["React Native"], subject="React Native", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Postgres"], subject="Postgres", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q17": _ready(
            "fr",
            [
                _c("c1", "role", ["Développeur backend"], subject="Développeur backend"),
                _c("c2", "skill", ["Docker serait un plus"], subject="Docker", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"])],
            [_g(["c2"])],
        ),
        "Q18": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "role",
                    ["Intitulé exact du poste : Développeur Backend"],
                    subject="Développeur Backend",
                    exact_title_only=True,
                ),
            ],
            [_g(["c1"])],
        ),
        "Q19": _ready(
            "fr",
            [
                _c("c1", "residence", ["Réside à Marrakesh"], subject="Marrakesh", location_relation="current_residence"),
                _c("c2", "language", ["parle français couramment"], subject="français", language_level_raw="couramment"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q20": _ready(
            "en",
            [
                _c("c1", "language", ["English at least B2"], subject="English", language_level_raw="B2", language_comparison="gte"),
                _c("c2", "language", ["ideally French C1"], subject="French", language_level_raw="C1", language_comparison="gte"),
            ],
            [_g(["c1"])],
            [_g(["c2"])],
        ),
        "Q21": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "certification",
                    ["Certification AWS Certified Solutions Architect obligatoire"],
                    subject="AWS Certified Solutions Architect",
                ),
            ],
            [_g(["c1"])],
        ),
        "Q22": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "education",
                    ["Diplôme de master en informatique"],
                    subject="master",
                    capability_text="informatique",
                ),
                _c("c2", "skill", ["compétences en SQL"], subject="SQL", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q23": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "semantic_capability",
                    ["A déjà conçu une architecture distribuée avec communication asynchrone"],
                    capability_text="conçu une architecture distribuée avec communication asynchrone",
                ),
            ],
            [_g(["c1"])],
        ),
        "Q24": _ready(
            "fr",
            [
                _c("c1", "role", ["Comptable"], subject="Comptable"),
                _c("c2", "residence", ["basé à Casablanca"], subject="Casablanca", location_relation="current_residence"),
                _c("c3", "skill", ["compétences en Sage"], subject="Sage", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"]), _g(["c3"])],
        ),
        "Q25": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "skill",
                    ["Développeur senior en Python"],
                    subject="Python",
                    seniority_text="senior",
                    skill_evidence="practical_only",
                ),
            ],
            [_g(["c1"])],
        ),
        "Q26": _ready(
            "fr",
            [
                _c("c1", "residence", ["résidant à Rabat"], subject="Rabat", location_relation="current_residence"),
                _c("c2", "residence", ["résidant à", "Marrakech"], subject="Marrakech", location_relation="current_residence"),
            ],
            [_g(["c1"], ["c2"])],
        ),
        "Q27": _ready(
            "fr",
            [
                _c("c1", "skill", ["Compétences en Docker"], subject="Docker", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"])],
        ),
        "Q28": _ready(
            "en",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["At least two years of salaried work", "Java"],
                    subject="Java",
                    duration_text="At least two years",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
                _c(
                    "c2",
                    "experience_duration",
                    ["At least two years of salaried work", "Kotlin"],
                    subject="Kotlin",
                    duration_text="At least two years",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"], ["c2"])],
        ),
        "Q29": _ready(
            "fr",
            [
                _c("c1", "skill", ["JavaScript"], subject="JavaScript", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Java"], subject="Java", skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q30": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Au moins 6 mois de stage en Python"],
                    subject="Python",
                    duration_text="Au moins 6 mois",
                    duration_comparison="gte",
                    duration_months=6,
                    activity_scopes=["internship"],
                ),
                _c(
                    "c2",
                    "experience_duration",
                    ["2 ans d’emploi salarié en Java"],
                    subject="Java",
                    duration_text="2 ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
        "Q31": _clarify(
            "fr",
            "ambiguous_experience_scope",
            "Pour « 2 ans de Java », souhaitez-vous uniquement une expérience salariée ou les projets comptent-ils aussi ?",
            ["Expérience salariée uniquement", "Expérience salariée et projets"],
        ),
        "Q32": _clarify(
            "en",
            "ambiguous_location_origin_vs_residence",
            "Do you mean candidates currently based in Marrakech, or originally from Marrakech?",
            ["Currently based in Marrakech", "No residence filter"],
        ),
        "Q33": _clarify(
            "fr",
            "job_location_not_residence",
            "« Poste à Rabat » décrit le lieu du poste. Souhaitez-vous exiger une résidence actuelle à Rabat ?",
            ["Oui, exiger une résidence actuelle à Rabat", "Non, ne pas filtrer sur la résidence"],
        ),
        "Q34": _clarify(
            "fr",
            "preferences_only",
            "Votre recherche ne contient que des préférences. Veuillez préciser au moins un critère obligatoire.",
        ),
        "Q35": _clarify(
            "fr",
            "conflicting_constraints",
            "Les bornes demandées (minimum 36 mois et maximum 12 mois) sont contradictoires. Quelle durée souhaitez-vous ?",
        ),
        "Q36": _clarify(
            "fr",
            "unsupported_origin_criterion",
            "L'origine géographique n'est pas prise en charge par les faits de résidence. Souhaitez-vous filtrer par résidence actuelle à Fès ?",
            ["Filtrer par résidence actuelle à Fès", "Retirer le critère d'origine"],
        ),
        "Q37": _clarify(
            "fr",
            "no_valid_recruitment_criteria",
            "Aucun critère de recrutement n'a été identifié. Veuillez préciser le poste, les compétences ou l'expérience recherchés.",
        ),
        "Q38": _ready(
            "fr",
            [
                _c(
                    "c1",
                    "skill",
                    ["Java", "utilisés ensemble sur un même projet"],
                    subject="Java",
                    skill_evidence="practical_only",
                    activity_scopes=["project_any"],
                    shared_activity_group="proj_pair",
                ),
                _c(
                    "c2",
                    "skill",
                    ["Spring Boot", "utilisés ensemble sur un même projet"],
                    subject="Spring Boot",
                    skill_evidence="practical_only",
                    activity_scopes=["project_any"],
                    shared_activity_group="proj_pair",
                ),
            ],
            [_g(["c1", "c2"])],
        ),
        "Q39": _ready(
            "en",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["More than two years of salaried Java experience"],
                    subject="Java",
                    duration_text="More than two years",
                    duration_comparison="gt",
                    duration_months=24,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"])],
        ),
        "Q40": _ready(
            "fr",
            [
                _c("c1", "skill", ["Développeur Python"], subject="Python", skill_evidence="practical_only"),
                _c("c2", "skill", ["sans Django"], subject="Django", negated=True, skill_evidence="declared_or_practical"),
            ],
            [_g(["c1"]), _g(["c2"])],
        ),
    }
    return drafts[case_id]


class AcceptanceSuite40CasesTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        raw = json.loads(ACCEPTANCE_CASES_PATH.read_text(encoding="utf-8"))
        cls.cases: dict[str, dict] = {item["id"]: item for item in raw["cases"]}

    def _compile(self, case_id: str) -> SearchPlanV2:
        case = self.cases[case_id]
        plan = compile_search_plan(
            case["query"],
            build_draft_for_case(case_id),
            planner_model=DEFAULT_SEARCH_V2_MODEL,
        )
        # Round-trip Pydantic JSON validation to guarantee strict wire serialization.
        reparsed = SearchPlanV2.model_validate_json(plan.model_dump_json())
        self.assertEqual(reparsed, plan)
        return plan

    def test_all_40_cases_present_and_typed_assertions_pass(self) -> None:
        self.assertEqual(len(self.cases), 40)
        for idx in range(1, 41):
            cid = f"Q{idx:02d}"
            self.assertIn(cid, self.cases)

        # Q01: Opening query
        p = self._compile("Q01")
        self.assertEqual(p.status, "ready")
        self.assertEqual(len(p.required_groups), 4)
        self.assertEqual(len(p.preference_groups), 1)
        self.assertEqual(len(p.required_groups[2].any_of), 2)
        atoms = {a.id: a for a in p.atoms}
        self.assertIsInstance(atoms["r1"].condition, RoleConditionV2)
        assert isinstance(atoms["r1"].condition, RoleConditionV2)
        self.assertEqual(atoms["r1"].condition.role_family, "backend")
        self.assertTrue(atoms["r1"].condition.requires_activity_evidence)
        assert isinstance(atoms["r2"].condition, ResidenceConditionV2)
        self.assertEqual(atoms["r2"].condition.city_key, "marrakech")
        assert isinstance(atoms["r3"].condition, ExperienceDurationConditionV2)
        assert isinstance(atoms["r4"].condition, ExperienceDurationConditionV2)
        self.assertEqual((atoms["r3"].condition.subject_skill_key, atoms["r3"].condition.months), ("java", 24))
        self.assertEqual((atoms["r4"].condition.subject_skill_key, atoms["r4"].condition.months), ("raw:kotlin", 24))
        self.assertEqual(atoms["r3"].condition.allowed_relationships, ["employment"])
        self.assertEqual(atoms["r4"].condition.allowed_relationships, ["employment"])
        assert isinstance(atoms["r5"].condition, LanguageConditionV2)
        self.assertEqual(atoms["r5"].condition.language_code, "fr")
        self.assertEqual(atoms["r5"].condition.ordered_allowed_cefr, ["B2", "C1", "C2"])
        assert isinstance(atoms["r6"].condition, SkillConditionV2)
        self.assertEqual(atoms["r6"].condition.canonical_key, "docker")
        self.assertEqual(p.preference_groups[0].any_of[0].all_of, ["r6"])

        # Q02: Java & Docker declared skills
        p = self._compile("Q02")
        self.assertEqual(len(p.required_groups), 2)
        for atom in p.atoms:
            assert isinstance(atom.condition, SkillConditionV2)
            self.assertTrue(atom.condition.allow_declared)
            self.assertIn("declared_skill", atom.condition.allowed_contexts)

        # Q03: Java developer based in Rabat
        p = self._compile("Q03")
        assert isinstance(p.atoms[0].condition, SkillConditionV2)
        self.assertFalse(p.atoms[0].condition.allow_declared)
        self.assertNotIn("declared_skill", p.atoms[0].condition.allowed_contexts)
        assert isinstance(p.atoms[1].condition, ResidenceConditionV2)
        self.assertEqual(p.atoms[1].condition.city_key, "rabat")

        # Q04: (Java OR Kotlin) AND PostgreSQL
        p = self._compile("Q04")
        self.assertEqual(len(p.required_groups), 2)
        self.assertEqual(len(p.required_groups[0].any_of), 2)
        self.assertEqual(len(p.required_groups[1].any_of), 1)

        # Q05: (Java AND Spring Boot) OR (Python AND Django)
        p = self._compile("Q05")
        self.assertEqual(len(p.required_groups), 1)
        self.assertEqual(
            [b.all_of for b in p.required_groups[0].any_of],
            [["r1", "r2"], ["r3", "r4"]],
        )
        # Semantic hints keep opposing branches separate!
        self.assertEqual(len(p.semantic_hints), 2)
        self.assertEqual(p.semantic_hints[0].branch_index, 0)
        self.assertEqual(p.semantic_hints[1].branch_index, 1)

        # Q06: (React OR Angular practical) + optional (Docker OR Kubernetes)
        p = self._compile("Q06")
        self.assertEqual(len(p.required_groups), 1)
        self.assertEqual(len(p.required_groups[0].any_of), 2)
        self.assertEqual(len(p.preference_groups), 1)
        self.assertEqual(len(p.preference_groups[0].any_of), 2)

        # Q07: 36m general employment AND separate Java skill
        p = self._compile("Q07")
        assert isinstance(p.atoms[0].condition, ExperienceDurationConditionV2)
        self.assertIsNone(p.atoms[0].condition.subject_skill_key)
        self.assertEqual(p.atoms[0].condition.months, 36)
        assert isinstance(p.atoms[1].condition, SkillConditionV2)
        self.assertEqual(p.atoms[1].condition.canonical_key, "java")

        # Q08-Q12: Duration scopes and decimal/compound parsing
        for cid, key, months, rels in [
            ("Q08", "java", 36, ["employment"]),
            ("Q09", "python", 18, ["employment"]),
            ("Q10", "java", 18, ["internship"]),
            ("Q11", "react", 18, ["freelance"]),
            ("Q12", "csharp", 18, ["employment"]),
        ]:
            p = self._compile(cid)
            assert isinstance(p.atoms[0].condition, ExperienceDurationConditionV2)
            self.assertEqual(p.atoms[0].condition.subject_skill_key, key)
            self.assertEqual(p.atoms[0].condition.months, months)
            self.assertEqual(p.atoms[0].condition.allowed_relationships, rels)
            self.assertEqual(p.atoms[0].condition.allowed_project_categories, [])

        # Q13: academic projects + employment only
        p = self._compile("Q13")
        assert isinstance(p.atoms[0].condition, ExperienceDurationConditionV2)
        self.assertEqual(p.atoms[0].condition.months, 24)
        self.assertEqual(p.atoms[0].condition.allowed_relationships, ["employment"])
        self.assertEqual(p.atoms[0].condition.allowed_project_categories, ["academic"])

        # Q14: Java 21, .NET 8, English B2+ (NO duration!)
        p = self._compile("Q14")
        self.assertFalse(any(a.kind == "experience_duration" for a in p.atoms))
        assert isinstance(p.atoms[0].condition, SkillConditionV2)
        assert isinstance(p.atoms[1].condition, SkillConditionV2)
        self.assertEqual((p.atoms[0].condition.canonical_key, p.atoms[0].condition.version_constraint), ("java", "21"))
        self.assertEqual((p.atoms[1].condition.canonical_key, p.atoms[1].condition.version_constraint), ("dotnet", "8"))
        self.assertTrue(p.atoms[0].condition.requires_verification)
        assert isinstance(p.atoms[2].condition, LanguageConditionV2)
        self.assertEqual(p.atoms[2].condition.language_code, "en")
        self.assertEqual(p.atoms[2].condition.ordered_allowed_cefr, ["B2", "C1", "C2"])

        # Q15 & Q16: Distinct canonical skill keys
        p15 = self._compile("Q15")
        self.assertEqual([a.condition.canonical_key for a in p15.atoms], ["cpp", "csharp", "dotnet", "nodejs"])  # type: ignore[union-attr]
        p16 = self._compile("Q16")
        self.assertEqual([a.condition.canonical_key for a in p16.atoms], ["react_native", "postgresql"])  # type: ignore[union-attr]

        # Q17 vs Q18: practical role vs exact declared title
        p17 = self._compile("Q17")
        assert isinstance(p17.atoms[0].condition, RoleConditionV2)
        self.assertEqual(p17.atoms[0].condition.match_mode, "practical_capability")
        self.assertIn("backend_compatible", p17.atoms[0].condition.allowed_role_signals)
        p18 = self._compile("Q18")
        assert isinstance(p18.atoms[0].condition, RoleConditionV2)
        self.assertEqual(p18.atoms[0].condition.match_mode, "exact_declared_title")
        self.assertEqual(p18.atoms[0].condition.allowed_role_signals, [])
        self.assertEqual(p18.atoms[0].evidence_policy, "declared_title_exact")

        # Q19: Marrakesh -> marrakech; français couramment -> cefr_level=None
        p19 = self._compile("Q19")
        assert isinstance(p19.atoms[0].condition, ResidenceConditionV2)
        self.assertEqual(p19.atoms[0].condition.city_key, "marrakech")
        assert isinstance(p19.atoms[1].condition, LanguageConditionV2)
        self.assertEqual(p19.atoms[1].condition.language_code, "fr")
        self.assertIsNone(p19.atoms[1].condition.cefr_level)
        self.assertEqual(p19.atoms[1].condition.descriptive_level, "couramment")

        # Q20: English B2+ mandatory, French C1 optional
        p20 = self._compile("Q20")
        self.assertEqual(len(p20.required_groups), 1)
        self.assertEqual(len(p20.preference_groups), 1)

        # Q21: Certification credential
        p21 = self._compile("Q21")
        assert isinstance(p21.atoms[0].condition, CertificationConditionV2)
        self.assertEqual(p21.atoms[0].v9_target, "cv_certifications")
        self.assertTrue(p21.atoms[0].condition.requires_explicit_credential)

        # Q22: Master education + SQL (distinct from PostgreSQL)
        p22 = self._compile("Q22")
        assert isinstance(p22.atoms[0].condition, EducationConditionV2)
        self.assertEqual(p22.atoms[0].condition.qualification_label, "Master")
        self.assertTrue(p22.atoms[0].condition.no_automatic_equivalence)
        assert isinstance(p22.atoms[1].condition, SkillConditionV2)
        self.assertEqual(p22.atoms[1].condition.canonical_key, "sql")

        # Q23: Semantic capability without inventing Kafka/RabbitMQ
        p23 = self._compile("Q23")
        assert isinstance(p23.atoms[0].condition, SemanticCapabilityConditionV2)
        self.assertEqual(p23.atoms[0].v9_target, "cv_passages")
        self.assertEqual(len(p23.semantic_hints), 1)
        self.assertNotIn("kafka", p23.semantic_hints[0].text.casefold())
        self.assertNotIn("rabbitmq", p23.semantic_hints[0].text.casefold())

        # Q24: Non-IT role (Comptable) + Casablanca + Sage
        p24 = self._compile("Q24")
        assert isinstance(p24.atoms[0].condition, RoleConditionV2)
        self.assertEqual(p24.atoms[0].condition.normalized_text, "Comptable")
        self.assertIsNone(p24.atoms[0].condition.role_family)
        assert isinstance(p24.atoms[2].condition, SkillConditionV2)
        self.assertEqual(p24.atoms[2].condition.canonical_key, "raw:sage")

        # Q25: Senior Python developer (no invented years!)
        p25 = self._compile("Q25")
        self.assertFalse(any(a.kind == "experience_duration" for a in p25.atoms))
        assert isinstance(p25.atoms[0].condition, SkillConditionV2)
        self.assertEqual(p25.atoms[0].condition.seniority_text, "senior")
        self.assertTrue(p25.atoms[0].condition.requires_verification)

        # Q26: Pure residence OR group with empty semantic hints
        p26 = self._compile("Q26")
        self.assertEqual(len(p26.required_groups), 1)
        self.assertEqual(len(p26.required_groups[0].any_of), 2)
        self.assertEqual(p26.semantic_hints, [])

        # Q27: Docker skills, sans expérience obligatoire (NO duration, NO exclusion)
        p27 = self._compile("Q27")
        self.assertEqual(len(p27.atoms), 1)
        self.assertEqual(p27.atoms[0].polarity, "positive")
        assert isinstance(p27.atoms[0].condition, SkillConditionV2)
        self.assertEqual(p27.atoms[0].condition.canonical_key, "docker")

        # Q28: Two separate >=24m employment alternatives
        p28 = self._compile("Q28")
        self.assertEqual(len(p28.required_groups), 1)
        self.assertEqual(len(p28.required_groups[0].any_of), 2)

        # Q29: JavaScript != Java
        p29 = self._compile("Q29")
        self.assertEqual([a.condition.canonical_key for a in p29.atoms], ["javascript", "java"])  # type: ignore[union-attr]

        # Q30: 6m Python internship AND 24m Java employment
        p30 = self._compile("Q30")
        assert isinstance(p30.atoms[0].condition, ExperienceDurationConditionV2)
        assert isinstance(p30.atoms[1].condition, ExperienceDurationConditionV2)
        self.assertEqual((p30.atoms[0].condition.subject_skill_key, p30.atoms[0].condition.months, p30.atoms[0].condition.allowed_relationships), ("python", 6, ["internship"]))
        self.assertEqual((p30.atoms[1].condition.subject_skill_key, p30.atoms[1].condition.months, p30.atoms[1].condition.allowed_relationships), ("java", 24, ["employment"]))

        # Q31-Q37: Clarifications
        for cid, expected_lang, expected_reason in [
            ("Q31", "fr", "ambiguous_experience_scope"),
            ("Q32", "en", "ambiguous_location_origin_vs_residence"),
            ("Q33", "fr", "job_location_not_residence"),
            ("Q34", "fr", "preferences_only"),
            ("Q35", "fr", "conflicting_constraints"),
            ("Q36", "fr", "unsupported_origin_criterion"),
            ("Q37", "fr", "no_valid_recruitment_criteria"),
        ]:
            p = self._compile(cid)
            self.assertEqual(p.status, "needs_clarification", cid)
            self.assertEqual(p.query_language, expected_lang, cid)
            assert p.clarification is not None
            self.assertEqual(p.clarification.reason_code, expected_reason, cid)
            self.assertEqual(p.required_groups, [])
            self.assertEqual(p.atoms, [])
            self.assertEqual(p.semantic_hints, [])

        # Q38: Shared project binding
        p38 = self._compile("Q38")
        self.assertEqual(p38.status, "ready")
        self.assertEqual(len(p38.shared_activity_constraints), 1)
        self.assertEqual(p38.shared_activity_constraints[0].atom_ids, ["r1", "r2"])
        self.assertEqual(p38.shared_activity_constraints[0].allowed_activity_kinds, ["project"])

        # Q39: Strict greater-than (> 24 months)
        p39 = self._compile("Q39")
        assert isinstance(p39.atoms[0].condition, ExperienceDurationConditionV2)
        self.assertEqual(p39.atoms[0].condition.comparison, "gt")
        self.assertEqual(p39.atoms[0].condition.months, 24)

        # Q40: Genuine exclusion (Python without Django)
        p40 = self._compile("Q40")
        self.assertEqual(p40.atoms[0].polarity, "positive")
        self.assertEqual(p40.atoms[1].polarity, "exclude")
        assert isinstance(p40.atoms[1].condition, SkillConditionV2)
        self.assertEqual(p40.atoms[1].condition.canonical_key, "django")

    def test_flawed_draft_injections_are_caught_by_compiler(self) -> None:
        # 1. LLM guesses employment for ambiguous "2 ans de Java" (Q31) -> compiler forces clarification!
        q31 = self.cases["Q31"]["query"]
        flawed_q31 = _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["2 ans de Java"],
                    subject="Java",
                    duration_text="2 ans",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                )
            ],
            [_g(["c1"])],
        )
        plan = compile_search_plan(q31, flawed_q31, planner_model=DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(plan.status, "needs_clarification")
        assert plan.clarification is not None
        self.assertEqual(plan.clarification.reason_code, "ambiguous_experience_scope")

        # 2. LLM treats "from Marrakech" (Q32) as current_residence -> compiler forces clarification!
        q32 = self.cases["Q32"]["query"]
        flawed_q32 = _ready(
            "en",
            [
                _c("c1", "role", ["backend developer"], subject="backend developer"),
                _c("c2", "residence", ["from Marrakech"], subject="Marrakech", location_relation="current_residence"),
            ],
            [_g(["c1"]), _g(["c2"])],
        )
        plan = compile_search_plan(q32, flawed_q32, planner_model=DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(plan.status, "needs_clarification")
        assert plan.clarification is not None
        self.assertEqual(plan.clarification.reason_code, "ambiguous_location_origin_vs_residence")

        # 3. LLM treats "Poste à Rabat" (Q33) as residence -> compiler forces clarification!
        q33 = self.cases["Q33"]["query"]
        flawed_q33 = _ready(
            "fr",
            [
                _c("c1", "residence", ["Poste à Rabat"], subject="Rabat", location_relation="current_residence"),
                _c("c2", "skill", ["développeur Java"], subject="Java", skill_evidence="practical_only"),
            ],
            [_g(["c1"]), _g(["c2"])],
        )
        plan = compile_search_plan(q33, flawed_q33, planner_model=DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(plan.status, "needs_clarification")
        assert plan.clarification is not None
        self.assertEqual(plan.clarification.reason_code, "job_location_not_residence")

        # 4. LLM marks preferences-only (Q34) as ready -> compiler forces clarification!
        q34 = self.cases["Q34"]["query"]
        flawed_q34 = _ready(
            "fr",
            [
                _c("c1", "skill", ["Docker"], subject="Docker", skill_evidence="declared_or_practical"),
                _c("c2", "skill", ["Kubernetes"], subject="Kubernetes", skill_evidence="declared_or_practical"),
            ],
            [],
            [_g(["c1"]), _g(["c2"])],
        )
        plan = compile_search_plan(q34, flawed_q34, planner_model=DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(plan.status, "needs_clarification")
        assert plan.clarification is not None
        self.assertEqual(plan.clarification.reason_code, "preferences_only")

        # 5. LLM emits conflicting bounds min 36 & max 12 (Q35) as ready -> compiler forces clarification!
        q35 = self.cases["Q35"]["query"]
        flawed_q35 = _ready(
            "fr",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["Minimum 36 mois", "expérience salariée en Python"],
                    subject="Python",
                    duration_text="Minimum 36 mois",
                    duration_comparison="gte",
                    duration_months=36,
                    activity_scopes=["employment"],
                ),
                _c(
                    "c2",
                    "experience_duration",
                    ["maximum 12 mois", "expérience salariée en Python"],
                    subject="Python",
                    duration_text="maximum 12 mois",
                    duration_comparison="lte",
                    duration_months=12,
                    activity_scopes=["employment"],
                ),
            ],
            [_g(["c1"]), _g(["c2"])],
        )
        plan = compile_search_plan(q35, flawed_q35, planner_model=DEFAULT_SEARCH_V2_MODEL)
        self.assertEqual(plan.status, "needs_clarification")
        assert plan.clarification is not None
        self.assertEqual(plan.clarification.reason_code, "conflicting_constraints")

        # 6. LLM converts "couramment" into invented "C1" (Q19) -> rejected!
        q19 = self.cases["Q19"]["query"]
        flawed_q19 = _ready(
            "fr",
            [
                _c("c1", "residence", ["Réside à Marrakesh"], subject="Marrakesh", location_relation="current_residence"),
                _c("c2", "language", ["parle français couramment"], subject="français", language_level_raw="C1", language_comparison="gte"),
            ],
            [_g(["c1"]), _g(["c2"])],
        )
        with self.assertRaises(SearchPlanValidationError):
            compile_search_plan(q19, flawed_q19, planner_model=DEFAULT_SEARCH_V2_MODEL)

        # 7. LLM weakens "More than two years" (Q39) to gte -> rejected!
        q39 = self.cases["Q39"]["query"]
        flawed_q39 = _ready(
            "en",
            [
                _c(
                    "c1",
                    "experience_duration",
                    ["More than two years of salaried Java experience"],
                    subject="Java",
                    duration_text="More than two years",
                    duration_comparison="gte",
                    duration_months=24,
                    activity_scopes=["employment"],
                )
            ],
            [_g(["c1"])],
        )
        with self.assertRaises(SearchPlanValidationError):
            compile_search_plan(q39, flawed_q39, planner_model=DEFAULT_SEARCH_V2_MODEL)

        # 8. LLM drops exclusion in "Développeur Python sans Django" (Q40) -> rejected!
        q40 = self.cases["Q40"]["query"]
        flawed_q40 = _ready(
            "fr",
            [_c("c1", "skill", ["Développeur Python"], subject="Python", skill_evidence="practical_only")],
            [_g(["c1"])],
        )
        with self.assertRaises(SearchPlanValidationError):
            compile_search_plan(q40, flawed_q40, planner_model=DEFAULT_SEARCH_V2_MODEL)

        # 9. LLM fails to bind "sur un même projet" (Q38) -> rejected!
        q38 = self.cases["Q38"]["query"]
        flawed_q38 = _ready(
            "fr",
            [
                _c("c1", "skill", ["Java"], subject="Java", skill_evidence="practical_only"),
                _c("c2", "skill", ["Spring Boot"], subject="Spring Boot", skill_evidence="practical_only"),
            ],
            [_g(["c1"]), _g(["c2"])],
        )
        with self.assertRaises(SearchPlanValidationError):
            compile_search_plan(q38, flawed_q38, planner_model=DEFAULT_SEARCH_V2_MODEL)

        # 10. LLM invents RabbitMQ on Q23 -> rejected!
        q23 = self.cases["Q23"]["query"]
        flawed_q23 = _ready(
            "fr",
            [_c("c1", "skill", ["communication asynchrone"], subject="RabbitMQ", skill_evidence="practical_only")],
            [_g(["c1"])],
        )
        with self.assertRaises(SearchPlanValidationError):
            compile_search_plan(q23, flawed_q23, planner_model=DEFAULT_SEARCH_V2_MODEL)

        # 11. Duplicate JSON keys & extra SQL fields rejected by strict parser/schema!
        with self.assertRaises(ValueError):
            _parse_strict_json_object('{"status":"ready","status":"needs_clarification"}')
        with self.assertRaises(ValidationError):
            SearchPlanDraftV2.model_validate({"status": "ready", "sql": "SELECT * FROM candidates"})

    def test_step03_and_step04_canonical_key_parity_against_real_fixtures(self) -> None:
        salma = json.loads((STEP04_FIXTURES_DIR / "fixture_salma_v2.json").read_text(encoding="utf-8"))
        multijob = json.loads((STEP04_FIXTURES_DIR / "fixture_multijob_v2.json").read_text(encoding="utf-8"))

        salma_norm = salma["profile"]["extraction_v2"]["normalized"]
        multijob_norm = multijob["profile"]["extraction_v2"]["normalized"]

        salma_skill_keys = {item["canonical_key"] for item in salma_norm["skills"]}
        multijob_skill_keys = {item["canonical_key"] for item in multijob_norm["skills"]}

        for query_term in ("Java", "Spring Boot", "PostgreSQL", "Docker", "React"):
            key, _, _, _ = canonicalize_skill(query_term)
            self.assertIn(key, salma_skill_keys)

        # Unknown literal skill parity (raw:proprietarytool-x)
        raw_key, _, known, _ = canonicalize_skill("ProprietaryTool-X")
        self.assertFalse(known)
        self.assertIn(raw_key, multijob_skill_keys)

        # City and language parity
        city_key, _, _, _ = canonicalize_location("Marrakesh")
        self.assertEqual(city_key, salma_norm["residence"]["city_key"])
        rabat_key, _, _, _ = canonicalize_location("Rabat")
        self.assertEqual(rabat_key, multijob_norm["residence"]["city_key"])
        fr_code, _, _, _, _, _, _ = canonicalize_language("Français", "B2", "gte")
        self.assertIn(fr_code, {lang["code"] for lang in salma_norm["languages"]})


if __name__ == "__main__":
    unittest.main()


def test_work_in_technology_does_not_imply_a_job_location() -> None:
    draft = build_draft_for_case("Q11")
    query = "At least 1.5 years of freelance work in React"
    plan = compile_search_plan(query, draft, planner_model=DEFAULT_SEARCH_V2_MODEL)
    assert plan.status == "ready"
    condition = plan.atoms[0].condition
    assert isinstance(condition, ExperienceDurationConditionV2)
    assert (condition.subject_skill_key, condition.months, condition.allowed_relationships) == (
        "react", 18, ["freelance"],
    )

    # An actual workplace cue must still ask for clarification, even after a technology.
    for workplace in ("work in Rabat", "work in an unfamiliar city", "job in Rabat"):
        plan = compile_search_plan(
            f"{query}; {workplace}", draft, planner_model=DEFAULT_SEARCH_V2_MODEL,
        )
        assert plan.status == "needs_clarification"
        assert plan.clarification is not None
        assert plan.clarification.reason_code == "job_location_not_residence"
