"""Offline regressions for grounded skills, logic, duration and residence."""

from datetime import date, timedelta

import pytest

from app.search.planning.compiler import SearchPlanValidationError, compile_search_plan
from app.search.verification.schemas import VerifyCandidateV2Request
from test_search_v2_acceptance import _c, _g, _ready
from test_search_v2_verification import _custom_candidate, verify_candidate_v2

AS_OF = date(2025, 1, 1)


def compile_plan(query, criteria, groups, **kwargs):
    draft = _ready("fr", criteria, [_g(*branches) for branches in groups])
    return compile_search_plan(query, draft, planner_model="qa-model", **kwargs)


def verify(plan, **candidate):
    profile, blocks = _custom_candidate(email=None, phone=None, **candidate)
    result = verify_candidate_v2(VerifyCandidateV2Request(
        candidate_id=1, plan=plan, as_of=AS_OF, profile=profile, blocks=blocks, max_paid_attempts=0,
    ))
    assert result.paid_model_attempts == 0
    return result


def occupation(*technologies, **extra):
    return {"position": "Technicien QA", "employment_type_raw": "CDI", "technologies": list(technologies), **extra}


def test_professional_powershell_grounded_and_literal():
    query = "Un profil ayant une expérience professionnelle avec PowerShell"
    plan = compile_plan(query, [_c("pw", "skill", ["PowerShell"], subject="PowerShell.")], [[["pw"]]])
    atom = plan.atoms[0]
    assert atom.condition.canonical_key == "raw:powershell"
    assert atom.condition.allowed_contexts == ["employment"]
    established = verify(plan, experiences=[occupation("PowerShell")]).atom_results[0]
    assert established.verdict == "satisfied"
    assert established.evidence[0].quote == "PowerShell"
    assert established.evidence[0].activity_id == "exp_s0"
    for witness in (
        {"declared_skills": ["PowerShell"]},
        {"projects": [{"name": "Projet universitaire", "project_type_raw": "Académique",
                       "technologies": ["PowerShell"]}]},
        {"experiences": [occupation("PowerShell", responsibilities=["Sans PowerShell"])]},
    ):
        assert verify(plan, **witness).atom_results[0].verdict != "satisfied"


@pytest.mark.parametrize(("context", "conjunction", "disjunction", "same"), [
    ("dans ses expériences professionnelles", "et", "ou", "dans le même poste"),
    ("in professional experience", "and", "or", "in the same job"),
])
def test_simple_connectors_and_shared_activity(context, conjunction, disjunction, same):
    criteria = [
        _c(key, "skill", [name], subject=name, skill_evidence="practical_only",
           activity_scopes=["employment"], shared_activity_group="pair")
        for key, name in (("a", "PowerShell"), ("b", "VMware"))
    ]
    both = [[["a", "b"]]]
    either = [[["a"], ["b"]]]
    query_and = f"PowerShell {conjunction} VMware {context}"
    query_or = f"PowerShell {disjunction} VMware {context}"
    split_jobs = [occupation("PowerShell"), occupation("VMware")]
    independent = compile_plan(query_and, criteria, both)
    assert not independent.shared_activity_constraints
    assert verify(independent, experiences=split_jobs).required_group_results[0].verdict == "satisfied"
    alternative = compile_plan(query_or, criteria, either)
    assert not alternative.shared_activity_constraints
    assert verify(alternative, experiences=[split_jobs[0]]).required_group_results[0].verdict == "satisfied"
    for query, invalid in ((query_and, either), (query_or, both)):
        with pytest.raises(SearchPlanValidationError, match="AND/OR"):
            compile_plan(query, criteria, invalid)
    explicit = compile_plan(f"{query_and}, {same}", criteria, both)
    assert explicit.shared_activity_constraints[0].allowed_activity_kinds == ["experience"]
    assert verify(explicit, experiences=split_jobs).shared_activity_results[0].verdict == "not_established"
    assert verify(explicit, experiences=[occupation("PowerShell", "VMware")]).shared_activity_results[0].verdict == "satisfied"
    optional_link = "pas nécessairement dans le même poste" if conjunction == "et" else "not necessarily in the same job"
    assert not compile_plan(f"{query_and}, {optional_link}", criteria, both).shared_activity_constraints


def test_residence_alternative_and_workplace_stay_distinct():
    query = "Réside à Marrakech ou Casablanca, poste basé à Rabat"
    criteria = [
        _c(key, "residence", [city], subject=city, location_relation="current_residence")
        for key, city in (("a", "Marrakech"), ("b", "Casablanca"))
    ]
    plan = compile_plan(query, criteria, [[["a"], ["b"]]])
    for city in ("Marrakech", "Casablanca"):
        result = verify(plan, header_text=f"Originaire de Fès, réside à {city} et travaille à Rabat",
                        residence_city=city, residence_country=None,
                        experiences=[occupation(work_city="Rabat")])
        assert result.required_group_results[0].verdict == "satisfied"
        established, = [atom for atom in result.atom_results if atom.verdict == "satisfied"]
        assert established.evidence[0].quote == city
    for header in ("Casablanca", "Bureau basé à Casablanca", "Réside à Casablanca ou Marrakech"):
        assert verify(plan, header_text=header, residence_city="Casablanca", residence_country=None,
                      experiences=[occupation(work_city="Casablanca")]).required_group_results[0].verdict != "satisfied"
    mistaken = [_c("work", "residence", ["Rabat"], subject="Rabat", location_relation="current_residence")]
    assert compile_plan(query, mistaken, [[["work"]]]).clarification.reason_code == "job_location_not_residence"
    with pytest.raises(SearchPlanValidationError, match="workplace"):
        compile_plan(query, mistaken, [[["work"]]], force_ready=True)


def test_skill_fragments_preserve_technology_and_original_quote():
    raw = "2024, 3.11, v3.11, ---, Python 3.11, C++, .NET, PL/SQL., OutilRare."
    profile, _ = _custom_candidate(experiences=[occupation(raw)])
    skills = profile["extraction_v2"]["normalized"]["skills"]
    assert {item["display_name"] for item in skills} == {"Python", "C++", ".NET", "PL/SQL", "OutilRare"}
    python = next(item for item in skills if item["canonical_key"] == "python")
    assert python["occurrences"][0]["evidence_ref"]["json_pointer"] == "/sections/0/experience/technologies/0"
    assert profile["extraction_v2"]["draft"]["sections"][0]["experience"]["technologies"][0]["text"] == raw


def exact_job(months):
    end = date(2021 + months // 12, 1 + months % 12, 1) - timedelta(days=1)
    return occupation(start_raw="2021-01-01", end_raw=end.isoformat())


@pytest.mark.parametrize(("operator", "wording", "matching"), [
    ("eq", "exactement", {36}),
    ("gte", "au moins", {36, 37}),
    ("gt", "plus de", {37}),
    ("lt", "moins de", {35}),
])
def test_duration_35_36_37_months(operator, wording, matching):
    query = f"{wording} 36 mois d’emploi"
    criterion = _c("d", "experience_duration", [query], duration_text="36 mois",
                   duration_months=36, duration_comparison=operator, activity_scopes=["employment"])
    plan = compile_plan(query, [criterion], [[["d"]]])
    for months in (35, 36, 37):
        atom = verify(plan, experiences=[exact_job(months)]).atom_results[0]
        assert atom.duration_audit.guaranteed_months == months
        assert atom.duration_audit.possible_months == months
        assert (atom.verdict == "satisfied") is (months in matching)


def test_duration_range_overlap_unknown_and_zero():
    query = "Entre 35 et 37 mois d’emploi"
    criteria = [
        _c(key, "experience_duration", [query], duration_text=str(months),
           duration_months=months, duration_comparison=operator, activity_scopes=["employment"])
        for key, months, operator in (("min", 35, "gte"), ("max", 37, "lte"))
    ]
    plan = compile_plan(query, criteria, [[["min", "max"]]])
    with pytest.raises(SearchPlanValidationError, match="both bounds"):
        compile_plan(query, criteria, [[["min"], ["max"]]])
    for months in (34, 35, 36, 37, 38):
        result = verify(plan, experiences=[exact_job(months)])
        assert (result.required_group_results[0].verdict == "satisfied") is (35 <= months <= 37)
    overlapping = verify(plan, experiences=[exact_job(36), exact_job(12)])
    assert overlapping.atom_results[0].duration_audit.guaranteed_months == 36
    incomplete = verify(plan, experiences=[occupation(start_raw="2021-01-01")])
    assert incomplete.atom_results[0].duration_audit.possible_months is None
    assert incomplete.atom_results[1].verdict == "uncertain"
    zero = "Exactement 0 mois d’emploi"
    strict = compile_plan(zero, [_c("d", "experience_duration", [zero], duration_text=zero,
                                    duration_months=0, duration_comparison="eq",
                                    activity_scopes=["employment"])], [[["d"]]])
    assert verify(strict, projects=[{"name": "Projet académique", "project_type_raw": "Académique"}]
                  ).atom_results[0].verdict != "satisfied"
    assert verify(strict, experiences=[exact_job(1)]).atom_results[0].verdict == "not_established"
    optional = "Compétences Java, aucune expérience requise"
    optional_plan = compile_plan(optional, [_c("s", "skill", ["Java"], subject="Java")], [[["s"]]])
    assert verify(optional_plan, declared_skills=["Java"]).atom_results[0].verdict == "satisfied"


def test_shared_job_duration_is_not_pooled_across_jobs():
    query = "Au moins 36 mois d’emploi et PowerShell dans le même poste"
    criteria = [
        _c("d", "experience_duration", ["Au moins 36 mois d’emploi"], duration_text="Au moins 36 mois",
           duration_months=36, duration_comparison="gte", activity_scopes=["employment"], shared_activity_group="job"),
        _c("s", "skill", ["PowerShell"], subject="PowerShell", activity_scopes=["employment"],
           skill_evidence="practical_only", shared_activity_group="job"),
    ]
    plan = compile_plan(query, criteria, [[["d", "s"]]])
    first = {**exact_job(18), "technologies": ["PowerShell"]}
    second = occupation(start_raw="2022-07-01", end_raw="2023-12-31")
    split = verify(plan, experiences=[first, second])
    assert split.atom_results[0].duration_audit.guaranteed_months == 36
    assert split.atom_results[0].verdict == "satisfied"
    assert split.shared_activity_results[0].verdict == "not_established"
    single = verify(plan, experiences=[{**exact_job(36), "technologies": ["PowerShell"]}])
    assert single.shared_activity_results[0].verdict == "satisfied"
