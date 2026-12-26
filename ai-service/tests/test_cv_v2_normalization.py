"""Unit tests for Step 03 deterministic date, alias, entity, and profile normalization."""

from __future__ import annotations

import copy
import json
import unittest
from pathlib import Path
from typing import Any

from app.cv import (
    EvidenceRef,
    NORMALIZATION_RULES_VERSION,
    NORMALIZATION_VERSION,
    ProfileDraftV2,
    normalize_profile_v2,
    resolve_draft_pointer,
)
from app.cv.adapter import re_normalize_stored_draft, resolve_current_residence_city
from app.normalization.aliases import (
    normalize_employment_signals,
    normalize_language_name,
    normalize_language_proficiency,
    normalize_project_category,
    normalize_skill_name,
    normalize_title_and_signals,
)
from app.normalization.dates import parse_date_endpoint, parse_date_range

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "cv_v2"


def _load_fixture() -> tuple[list[dict[str, Any]], dict[str, Any]]:
    blocks = json.loads((FIXTURE_DIR / "example_blocks.json").read_text(encoding="utf-8"))
    draft = json.loads((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
    return blocks, draft


def _fact(text: str, block_id: int) -> dict[str, Any]:
    return {"text": text, "block_id": block_id}


def _section(kind: str, block_ids: list[int], **overrides: Any) -> dict[str, Any]:
    base: dict[str, Any] = {
        "kind": kind,
        "block_ids": block_ids,
        "experience": None,
        "project": None,
        "declared_skills": [],
        "languages": [],
        "education": [],
        "certifications": [],
    }
    base.update(overrides)
    return base


class DateParsingTests(unittest.TestCase):
    def test_supported_exact_and_ongoing_formats(self):
        cases = [
            ("2025", False, "exact", "2025", "year"),
            ("2025-06", False, "exact", "2025-06", "month"),
            ("2025/06", False, "exact", "2025-06", "month"),
            ("06/2025", False, "exact", "2025-06", "month"),
            ("2025-06-15", False, "exact", "2025-06-15", "day"),
            ("2024-02-29", False, "exact", "2024-02-29", "day"),
            ("juin 2025", False, "exact", "2025-06", "month"),
            ("févr. 2024", False, "exact", "2024-02", "month"),
            ("Sept. 2025", False, "exact", "2025-09", "month"),
            ("March 2022", False, "exact", "2022-03", "month"),
            ("15 juin 2025", False, "exact", "2025-06-15", "day"),
            ("June 15, 2025", False, "exact", "2025-06-15", "day"),
            (None, True, "unknown", None, None),
        ]
        for raw, is_end, state, value, precision in cases:
            with self.subTest(raw=raw):
                ep, issue = parse_date_endpoint(raw, is_end=is_end)
                self.assertIsNone(issue)
                self.assertEqual(ep.state, state)
                self.assertEqual(ep.value, value)
                self.assertEqual(ep.precision, precision)

        for marker in ("Aujourd’hui", "Aujourd'hui", "à ce jour", "Présent", "Present", "Current", "Ongoing"):
            with self.subTest(marker=marker):
                ep, issue = parse_date_endpoint(marker, is_end=True)
                self.assertIsNone(issue)
                self.assertEqual(ep.state, "ongoing")
                self.assertIsNone(ep.value)

                bad_start, start_issue = parse_date_endpoint(marker, is_end=False)
                self.assertEqual(bad_start.state, "invalid")
                self.assertEqual(start_issue, "ongoing_start_not_allowed")

    def test_ambiguous_invalid_partial_and_reversed_dates_rejected_conservatively(self):
        invalid_cases = [
            ("03/04/2025", "ambiguous_numeric_date"),
            ("2023-02-29", "invalid_calendar_date"),
            ("2024-13", "invalid_calendar_date"),
            ("worked since juin 2025", "unsupported_date_format"),
            ("summer 2024", "unsupported_date_format"),
        ]
        for raw, expected_code in invalid_cases:
            with self.subTest(raw=raw):
                ep, issue = parse_date_endpoint(raw, is_end=False)
                self.assertEqual(ep.state, "invalid")
                self.assertEqual(issue, expected_code)

        # Reversed endpoints are never swapped.
        date_range, issues = parse_date_range("2025-09", "2025-06", record_id="exp_s0")
        self.assertEqual(date_range.status, "invalid")
        self.assertEqual(date_range.start.value, "2025-09")
        self.assertEqual(date_range.end.value, "2025-06")
        self.assertIn("reversed_date_range", date_range.issue_codes)
        self.assertEqual(issues[0].code, "reversed_date_range")

        # Missing end is incomplete/unknown, never ongoing.
        missing_end, _ = parse_date_range("2024-01", None, record_id="exp_s1")
        self.assertEqual(missing_end.status, "incomplete")
        self.assertEqual(missing_end.end.state, "unknown")

    def test_same_year_month_only_start_inherits_end_year_conservatively(self):
        bounded, issues = parse_date_range("Juil.", "sept. 2026", record_id="exp_s2")
        self.assertEqual(issues, [])
        self.assertEqual(bounded.status, "bounded")
        self.assertEqual(bounded.start.value, "2026-07")
        self.assertEqual(bounded.start.precision, "month")
        self.assertEqual(bounded.end.value, "2026-09")

        bounded_aout, issues2 = parse_date_range("Août", "oct. 2024", record_id="exp_s5")
        self.assertEqual(issues2, [])
        self.assertEqual(bounded_aout.status, "bounded")
        self.assertEqual(bounded_aout.start.value, "2024-08")
        self.assertEqual(bounded_aout.end.value, "2024-10")

        # Cross-year month-only start ("Nov." -> "Févr. 2026") remains conservatively invalid.
        ambiguous, amb_issues = parse_date_range("Nov.", "Févr. 2026", record_id="exp_s9")
        self.assertEqual(ambiguous.status, "invalid")
        self.assertEqual(amb_issues[0].code, "unsupported_date_format")


class AliasAndEntityRuleTests(unittest.TestCase):
    def test_skill_aliases_and_strict_distinctions(self):
        alias_pairs = [
            ("JS", "javascript"),
            ("JavaScript", "javascript"),
            ("NodeJS", "nodejs"),
            ("Node.js", "nodejs"),
            ("ReactJS", "react"),
            ("React.js", "react"),
            ("React", "react"),
            ("PostgreSQL", "postgresql"),
            ("Postgres", "postgresql"),
            ("Spring Boot", "spring_boot"),
            ("SpringBoot", "spring_boot"),
        ]
        for raw, expected_key in alias_pairs:
            key, _, known = normalize_skill_name(raw)
            self.assertEqual(key, expected_key)
            self.assertTrue(known)

        distinct_pairs = [
            ("Java", "JavaScript"),
            ("C", "C++"),
            ("C++", "C#"),
            (".NET", "ASP.NET Core"),
            ("SQL", "PostgreSQL"),
            ("React", "React Native"),
            ("Spring", "Spring Boot"),
        ]
        for left, right in distinct_pairs:
            self.assertNotEqual(normalize_skill_name(left)[0], normalize_skill_name(right)[0])

        # Unknown skill survives under a stable literal key.
        unknown_key, display, known = normalize_skill_name("ProprietaryTool-X")
        self.assertEqual(unknown_key, "raw:proprietarytool-x")
        self.assertEqual(display, "ProprietaryTool-X")
        self.assertFalse(known)

    def test_employment_relationship_word_boundaries_contracts_and_conflicts(self):
        # "international" must NOT match "intern".
        rel, contract, schedule, issues = normalize_employment_signals(None, "International Sales Manager")
        self.assertEqual(rel, "unknown")
        self.assertIsNone(contract)
        self.assertIsNone(schedule)
        self.assertEqual(issues, [])

        # Plain developer title alone does not prove salaried employment.
        rel2, _, _, _ = normalize_employment_signals(None, "Développeur Java")
        self.assertEqual(rel2, "unknown")

        # CDI + temps plein
        rel3, contract3, sched3, issues3 = normalize_employment_signals("CDI temps plein", "Développeur Java")
        self.assertEqual(rel3, "employment")
        self.assertEqual(contract3, "cdi")
        self.assertEqual(sched3, "full_time")
        self.assertEqual(issues3, [])

        # Alternance & freelance stay distinct from salaried employment.
        self.assertEqual(normalize_employment_signals("Alternance", None)[0], "apprenticeship")
        self.assertEqual(normalize_employment_signals("Freelance", None)[0], "freelance")
        self.assertEqual(normalize_employment_signals("Stage", None)[0], "internship")

        # Conflicting signals handled conservatively.
        rel_conf, _, _, conf_issues = normalize_employment_signals("Stage CDI", None)
        self.assertEqual(rel_conf, "unknown")
        self.assertIn("conflicting_employment_relationship", conf_issues)

        # Project categories
        self.assertEqual(normalize_project_category("Projet académique")[0], "academic")
        self.assertEqual(normalize_project_category("Open-source")[0], "open_source")
        self.assertEqual(normalize_project_category("Projet professionnel")[0], "professional")
        self.assertEqual(normalize_project_category("Projet personnel")[0], "personal")

    def test_languages_titles_and_derived_signals(self):
        self.assertEqual(normalize_language_name("Français")[:2], ("fr", "Français"))
        self.assertEqual(normalize_language_name("French")[:2], ("fr", "Français"))
        self.assertEqual(normalize_language_name("Anglais")[:2], ("en", "Anglais"))
        self.assertEqual(normalize_language_name("Arabe")[:2], ("ar", "Arabe"))
        self.assertEqual(normalize_language_name("Darija")[:2], ("ary", "Darija"))
        self.assertNotEqual(normalize_language_name("Arabe")[0], normalize_language_name("Darija")[0])
        self.assertEqual(normalize_language_name("Klingon"), ("raw:klingon", "Klingon", False))

        # Courant has NO invented CEFR score; B2 stays B2.
        self.assertEqual(normalize_language_proficiency("Courant"), (None, "Courant"))
        self.assertEqual(normalize_language_proficiency("B2"), ("B2", None))
        self.assertEqual(normalize_language_proficiency("Courant (C1)"), ("C1", "Courant"))

        # Full Stack title emits compatible backend/frontend retrieval signals only.
        ref = EvidenceRef(json_pointer="/declared_titles/0", block_id=2)
        _, family, signals = normalize_title_and_signals("Développeuse Full Stack", ref)
        self.assertEqual(family, "full_stack")
        signal_names = {s.signal for s in signals}
        self.assertIn("backend_compatible", signal_names)
        self.assertIn("frontend_compatible", signal_names)
        self.assertTrue(all(s.assertion_level == "retrieval_signal_only" for s in signals))

        # Non-technical title stays intact without fabricated signals.
        text, nt_family, nt_signals = normalize_title_and_signals("Comptable Senior", ref)
        self.assertEqual(text, "Comptable Senior")
        self.assertIsNone(nt_family)
        self.assertEqual(nt_signals, [])


class ProfileNormalizationTests(unittest.TestCase):
    def test_fixture_normalization_pointers_determinism_and_immutability(self):
        blocks, raw_draft = _load_fixture()
        blocks_before = copy.deepcopy(blocks)
        draft_before = copy.deepcopy(raw_draft)
        draft = ProfileDraftV2.model_validate(raw_draft)

        approved_city = resolve_current_residence_city(draft, blocks)
        norm1 = normalize_profile_v2(draft, blocks=blocks, approved_location=approved_city)
        norm2 = normalize_profile_v2(draft, blocks=blocks, approved_location=approved_city)
        norm_re = re_normalize_stored_draft(raw_draft, blocks=blocks)

        self.assertEqual(norm1.model_dump(mode="json"), norm2.model_dump(mode="json"))
        self.assertEqual(norm1.model_dump(mode="json"), norm_re.model_dump(mode="json"))
        self.assertEqual(blocks, blocks_before)
        self.assertEqual(draft.model_dump(), draft_before)

        self.assertEqual(norm1.version, NORMALIZATION_VERSION)
        self.assertEqual(norm1.rules_version, NORMALIZATION_RULES_VERSION)
        self.assertIsNotNone(norm1.residence)
        self.assertEqual(norm1.residence.city_key, "marrakech")
        self.assertEqual(norm1.residence.country_key, "MA")

        # Experience keeps Casablanca as workplace, Stage as internship, and June-Sept 2025.
        self.assertEqual(len(norm1.experiences), 1)
        exp = norm1.experiences[0]
        self.assertEqual(exp.id, "exp_s0")
        self.assertEqual(exp.relationship, "internship")
        self.assertEqual(exp.work_city_key, "casablanca")
        self.assertEqual(exp.date_range.start.value, "2025-06")
        self.assertEqual(exp.date_range.end.value, "2025-09")

        # Docker is declared only; Java has declared + internship + project evidence.
        skills_by_key = {s.canonical_key: s for s in norm1.skills}
        self.assertEqual(skills_by_key["docker"].contexts, ["declared_skill"])
        self.assertEqual(skills_by_key["docker"].activity_ids, [])
        self.assertEqual(
            skills_by_key["java"].contexts,
            ["declared_skill", "internship", "project"],
        )
        self.assertEqual(skills_by_key["java"].activity_ids, ["exp_s0", "proj_s1"])

        # Languages: French has descriptive "Courant" with NO CEFR; English has B2.
        langs = {lang.code: lang for lang in norm1.languages}
        self.assertEqual(langs["fr"].cefr_levels, [])
        self.assertEqual(langs["fr"].descriptive_levels, ["Courant"])
        self.assertEqual(langs["en"].cefr_levels, ["B2"])

        # Education keeps Rabat inside education only (not residence).
        self.assertEqual(len(norm1.education), 1)
        self.assertEqual(norm1.education[0].id, "edu_s4_0")

        # Every JSON pointer emitted in normalized resolves cleanly into the untouched draft!
        dumped_draft = draft.model_dump()
        refs_checked = 0
        for skill in norm1.skills:
            for occ in skill.occurrences:
                target = resolve_draft_pointer(dumped_draft, occ.evidence_ref.json_pointer)
                self.assertEqual(target["block_id"], occ.evidence_ref.block_id)
                refs_checked += 1
        for title in norm1.titles:
            target = resolve_draft_pointer(dumped_draft, title.evidence_ref.json_pointer)
            self.assertEqual(target["block_id"], title.evidence_ref.block_id)
            refs_checked += 1
        self.assertGreater(refs_checked, 5)

    def test_unapproved_residence_stays_none_and_conflicting_language_and_negated_skill_flagged(self):
        blocks = [
            {"id": 1, "text": "Profil — Marrakesh", "pages": [1]},
            {"id": 2, "text": "Compétences : Kubernetes (formation), sans expérience en Rust", "pages": [1]},
            {"id": 3, "text": "Anglais : B1", "pages": [1]},
            {"id": 4, "text": "Anglais : C1", "pages": [1]},
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": None,
                "email": None,
                "phone": None,
                "residence_city": _fact("Marrakesh", 1),
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [1],
                "sections": [
                    _section(
                        "skills",
                        [2],
                        declared_skills=[
                            _fact("Kubernetes (formation)", 2),
                            _fact("Rust", 2),
                        ],
                    ),
                    _section(
                        "languages",
                        [3],
                        languages=[{"name": _fact("Anglais", 3), "level_raw": _fact("B1", 3)}],
                    ),
                    _section(
                        "languages",
                        [4],
                        languages=[{"name": _fact("Anglais", 4), "level_raw": _fact("C1", 4)}],
                    ),
                ],
            }
        )
        # approved_location is None -> residence must stay None even though draft.residence_city exists.
        norm = normalize_profile_v2(draft, blocks=blocks, approved_location=None)
        self.assertIsNone(norm.residence)

        # If adapter approves Marrakesh -> normalizes to marrakech / Marrakech.
        norm_approved = normalize_profile_v2(draft, blocks=blocks, approved_location="Marrakesh")
        self.assertIsNotNone(norm_approved.residence)
        self.assertEqual(norm_approved.residence.city_key, "marrakech")
        self.assertEqual(norm_approved.residence.city_display, "Marrakech")

        # Negated & aspirational skills flagged without crashing; qualifier stripped for canonical lookup.
        by_key = {s.canonical_key: s for s in norm.skills}
        self.assertTrue(by_key["kubernetes"].needs_review)
        self.assertEqual(by_key["kubernetes"].occurrences[0].claim_flag, "aspirational_or_learning")
        self.assertTrue(by_key["raw:rust"].needs_review)
        self.assertEqual(by_key["raw:rust"].occurrences[0].claim_flag, "negated")

        # Conflicting language proficiency preserved (both B1 and C1 kept, conflict flagged).
        en = norm.languages[0]
        self.assertTrue(en.has_conflict)
        self.assertEqual(en.cefr_levels, ["B1", "C1"])
        issue_codes = {issue.code for issue in norm.issues}
        self.assertIn("conflicting_language_proficiency", issue_codes)
        self.assertIn("negated_skill_claim", issue_codes)
        self.assertIn("aspirational_skill_claim", issue_codes)

    def test_aspirational_marker_does_not_bleed_across_commas(self):
        blocks = [
            {
                "id": 1,
                "text": "DevOps : Git, GitHub Actions, Docker, CI/CD (formation), tests fonctionnels, Agile/Scrum",
                "pages": [1],
            }
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": None,
                "email": None,
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [],
                "sections": [
                    _section(
                        "skills",
                        [1],
                        declared_skills=[
                            _fact("Git", 1),
                            _fact("GitHub Actions", 1),
                            _fact("Docker", 1),
                            _fact("CI/CD (formation)", 1),
                            _fact("tests fonctionnels", 1),
                        ],
                    )
                ],
            }
        )
        norm = normalize_profile_v2(draft, blocks=blocks, approved_location=None)
        by_key = {s.canonical_key: s for s in norm.skills}
        self.assertFalse(by_key["git"].needs_review)
        self.assertFalse(by_key["github_actions"].needs_review)
        self.assertFalse(by_key["docker"].needs_review)
        self.assertFalse(by_key["raw:tests fonctionnels"].needs_review)
        self.assertTrue(by_key["ci_cd"].needs_review)
        self.assertEqual(by_key["ci_cd"].occurrences[0].claim_flag, "aspirational_or_learning")
        self.assertEqual(len(norm.issues), 1)
        self.assertEqual(norm.issues[0].code, "aspirational_skill_claim")

    def test_grouped_skill_lines_category_prefixes_and_slash_pairs_expand_deterministically(self):
        blocks = [
            {
                "id": 1,
                "text": "Développement : Python, Java, PL/SQL.",
                "pages": [1],
            },
            {
                "id": 2,
                "text": "Frontend : React.js, Vue.js / Nuxt.js, HTML5 / CSS3, Tailwind CSS.",
                "pages": [1],
            },
            {
                "id": 3,
                "text": "DevOps : Docker, CI/CD (formation), OpenAPI/YAML, Agile/Scrum",
                "pages": [1],
            },
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": None,
                "email": None,
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [],
                "sections": [
                    _section(
                        "skills",
                        [1, 2, 3],
                        declared_skills=[
                            _fact("Développement : Python, Java, PL/SQL.", 1),
                            _fact("Frontend : React.js, Vue.js / Nuxt.js, HTML5 / CSS3, Tailwind CSS.", 2),
                            _fact("DevOps : Docker, CI/CD (formation), OpenAPI/YAML, Agile/Scrum", 3),
                        ],
                    )
                ],
            }
        )
        norm = normalize_profile_v2(draft, blocks=blocks, approved_location=None)
        by_key = {s.canonical_key: s for s in norm.skills}

        for expected in (
            "python",
            "java",
            "pl_sql",
            "react",
            "vuejs",
            "nuxtjs",
            "html5",
            "css3",
            "tailwind_css",
            "docker",
            "ci_cd",
            "openapi",
            "yaml",
            "agile_scrum",
        ):
            self.assertIn(expected, by_key)
            self.assertTrue(by_key[expected].declared)

        # Only CI/CD (formation) is flagged; Docker, OpenAPI, YAML, Agile/Scrum remain unflagged.
        self.assertTrue(by_key["ci_cd"].needs_review)
        self.assertFalse(by_key["docker"].needs_review)
        self.assertFalse(by_key["openapi"].needs_review)
        self.assertFalse(by_key["agile_scrum"].needs_review)
        self.assertEqual(len(norm.issues), 1)
        self.assertEqual(norm.issues[0].code, "aspirational_skill_claim")


if __name__ == "__main__":
    unittest.main()
