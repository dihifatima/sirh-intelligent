"""Pure deterministic STEP 08 verifier reusing Step 02/03 rules and interval math.

Evaluates every criterion atom against the candidate's isolated local evidence
catalog BEFORE any AI call is considered. Clean deterministic verdicts are
authoritative and may never be overridden by DeepSeek.
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from datetime import date
from typing import Any

from app.cv.adapter import _extract_residence_targets, _split_target_candidates
from app.cv.normalizer import calculate_experience
from app.normalization.aliases import (
    SKILL_ALIASES,
    normalize_city_name,
    normalize_country_name,
    normalize_education_label,
    normalize_skill_name,
)
from app.normalization.models import (
    ActivityKind,
    NormalizedProfileV1,
    NormalizedProject,
    NormalizedSkill,
)
from app.search.planning.schemas import (
    CertificationConditionV2,
    EducationConditionV2,
    ExperienceDurationConditionV2,
    LanguageConditionV2,
    PlanAtomV2,
    ResidenceConditionV2,
    RoleConditionV2,
    SearchPlanV2,
    SemanticCapabilityConditionV2,
    SkillConditionV2,
)

from .evidence_catalog import CandidateEvidenceCatalog
from .schemas import (
    AtomVerdict,
    AtomVerificationResultV2,
    DurationAuditV2,
    EvidenceReferenceV2,
)

_NEGATED_CONTEXT_RE = re.compile(
    r"\b(?:no\s+experience|not\s+experienced|never\s+used|without\s+experience|"
    r"sans\s+exp[ée]rience|pas\s+d['’]exp[ée]rience|aucune\s+exp[ée]rience|"
    r"aucune\s+ma[îi]trise|non\s+ma[îi]tris[ée]e?)\b",
    re.I,
)
_CERT_HINT_RE = re.compile(r"\b(?:certif\w*|credential|accredit\w*|badge|aws|azure|gcp|oracle|ckad|cka)\b", re.I)
_EXPLICIT_DURATION_WORD_RE = re.compile(
    r"\b(?:\d+\s*(?:ans?|ann[ée]es?|mois|years?|yrs?|months?)|"
    r"(?:un|deux|trois|quatre|cinq|six|one|two|three|four|five|six)\s+(?:ans?|ann[ée]es?|years?))\b",
    re.I,
)


def _fold(text: str) -> str:
    normalized = unicodedata.normalize("NFKD", text.strip())
    stripped = "".join(ch for ch in normalized if not unicodedata.combining(ch))
    stripped = stripped.replace("\u2019", "'").replace("\u2018", "'")
    return re.sub(r"\s+", " ", stripped).casefold()


def _token_boundary_match(text: str, phrase: str) -> bool:
    """Match phrase with strict technology-safe boundaries (Java != JavaScript, C != C++)."""
    cleaned = phrase.strip()
    if not cleaned:
        return False
    escaped = re.escape(cleaned)
    return re.search(rf"(?<![A-Za-z0-9_+#.]){escaped}(?![A-Za-z0-9_+#.])", text, re.I) is not None


def _aliases_for_skill_key(canonical_key: str, display_name: str) -> list[str]:
    aliases = [display_name]
    if canonical_key.startswith("raw:"):
        raw_val = canonical_key[4:].strip()
        if raw_val and raw_val.casefold() != display_name.casefold():
            aliases.append(raw_val)
    else:
        for raw_alias, (key, _) in SKILL_ALIASES.items():
            if key == canonical_key and raw_alias.casefold() not in {a.casefold() for a in aliases}:
                aliases.append(raw_alias)
    return aliases


def _text_mentions_canonical_skill(text: str, canonical_key: str, display_name: str) -> bool:
    for alias in _aliases_for_skill_key(canonical_key, display_name):
        if _token_boundary_match(text, alias):
            return True
    return False


def _msg(lang: str, fr: str, en: str) -> str:
    return fr if lang == "fr" else en


@dataclass
class DeterministicPassOutput:
    """Outputs of pure deterministic verification across all plan atoms."""

    atom_results: dict[str, AtomVerificationResultV2] = field(default_factory=dict)
    pending_ai_atoms: set[str] = field(default_factory=set)
    per_activity_atom_verdicts: dict[str, dict[str, AtomVerdict]] = field(default_factory=dict)
    activity_kinds_by_id: dict[str, str] = field(default_factory=dict)


def run_deterministic_verification(
    plan: SearchPlanV2,
    catalog: CandidateEvidenceCatalog,
    *,
    as_of: date,
) -> DeterministicPassOutput:
    """Run all deterministic rules for every atom in ``plan`` without any AI calls."""
    out = DeterministicPassOutput()
    lang = plan.query_language

    # Populate candidate's known activities (from normalized profile or fallback sections)
    if catalog.normalized is not None:
        for exp in catalog.normalized.experiences:
            out.activity_kinds_by_id[exp.id] = "experience"
        for proj in catalog.normalized.projects:
            out.activity_kinds_by_id[proj.id] = "project"
    else:
        for seg in catalog.segments.values():
            if seg.activity_id and seg.activity_kind in ("experience", "project"):
                out.activity_kinds_by_id[seg.activity_id] = seg.activity_kind

    for atom in plan.atoms:
        if not catalog.has_any_evidence():
            out.atom_results[atom.id] = AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="unresolved_no_evidence",
                reason_code="no_candidate_evidence",
                explanation=_msg(
                    lang,
                    "Aucune preuve exploitable n'est enregistrée dans le CV de ce candidat.",
                    "No usable CV evidence is stored for this candidate.",
                ),
            )
            continue

        cond = atom.condition
        if isinstance(cond, ResidenceConditionV2):
            result, needs_ai = _eval_residence(atom, cond, catalog, lang)
        elif isinstance(cond, LanguageConditionV2):
            result, needs_ai = _eval_language(atom, cond, catalog, lang)
        elif isinstance(cond, SkillConditionV2):
            result, needs_ai = _eval_skill(atom, cond, catalog, lang, out.per_activity_atom_verdicts)
        elif isinstance(cond, RoleConditionV2):
            result, needs_ai = _eval_role(atom, cond, catalog, lang)
        elif isinstance(cond, ExperienceDurationConditionV2):
            result, needs_ai = _eval_duration(
                atom, cond, catalog, as_of, lang, out.per_activity_atom_verdicts,
                shared=any(atom.id in constraint.atom_ids for constraint in plan.shared_activity_constraints),
            )
        elif isinstance(cond, EducationConditionV2):
            result, needs_ai = _eval_education(atom, cond, catalog, lang)
        elif isinstance(cond, CertificationConditionV2):
            result, needs_ai = _eval_certification(atom, cond, catalog, lang)
        elif isinstance(cond, SemanticCapabilityConditionV2):
            result, needs_ai = _eval_semantic_capability(atom, cond, catalog, lang)
        else:  # pragma: no cover
            result = AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="context_ambiguous",
                explanation=_msg(lang, "Critère non évaluable déterministiquement.", "Criterion cannot be evaluated deterministically."),
            )
            needs_ai = False

        if needs_ai:
            out.pending_ai_atoms.add(atom.id)
        out.atom_results[atom.id] = result

    return out


# ---------------------------------------------------------------------------
# Per-criterion deterministic evaluators
# ---------------------------------------------------------------------------


def _has_residence_conflict(catalog: CandidateEvidenceCatalog) -> bool:
    identity_and_summary_texts: list[str] = []
    for seg in catalog.segments.values():
        if seg.section in ("identity", "summary"):
            identity_and_summary_texts.append(seg.raw_text)
    targets: list[str] = []
    for text in identity_and_summary_texts:
        targets.extend(_extract_residence_targets(text))
    normalized_cities: set[str] = set()
    for target in targets:
        for part in _split_target_candidates(target):
            city_key, _ = normalize_city_name(part)
            normalized_cities.add(city_key)
    return len(normalized_cities) > 1


def _eval_residence(
    atom: PlanAtomV2,
    cond: ResidenceConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    # Always rely strictly on Step 02 approved current residence (never school/employer/birthplace).
    approved_city_key: str | None = None
    approved_city_display: str | None = None
    approved_country_key: str | None = None
    approved_country_display: str | None = None
    refs: list[EvidenceReferenceV2] = []

    if catalog.normalized is not None and catalog.normalized.residence is not None and catalog.approved_location is not None:
        res = catalog.normalized.residence
        approved_city_key = res.city_key
        approved_city_display = res.city_display
        approved_country_key = res.country_key
        approved_country_display = res.country_display
        city_ref = catalog.build_evidence_ref(
            block_id=res.city_ref.block_id,
            json_pointer=res.city_ref.json_pointer,
            fallback_section="identity",
            quote=catalog.resolve_draft_fact_text(res.city_ref.json_pointer) or res.city_display,
        )
        if city_ref:
            refs.append(city_ref)
        if res.country_ref is not None:
            country_ref = catalog.build_evidence_ref(
                block_id=res.country_ref.block_id,
                json_pointer=res.country_ref.json_pointer,
                fallback_section="identity",
                quote=catalog.resolve_draft_fact_text(res.country_ref.json_pointer) or res.country_display,
            )
            if country_ref:
                refs.append(country_ref)
    elif catalog.approved_location is not None:
        approved_city_key, approved_city_display = normalize_city_name(catalog.approved_location)
        block_id = (
            catalog.draft.residence_city.block_id
            if catalog.draft is not None and catalog.draft.residence_city is not None
            else None
        )
        if catalog.draft is not None and catalog.draft.residence_country is not None:
            approved_country_key, approved_country_display = normalize_country_name(
                catalog.draft.residence_country.text
            )
        ref = catalog.build_evidence_ref(
            block_id=block_id,
            json_pointer="/residence_city" if block_id else None,
            fallback_section="identity",
            quote=catalog.approved_location,
        )
        if ref:
            refs.append(ref)

    if approved_city_key is not None:
        city_ok = cond.city_key is None or approved_city_key == cond.city_key
        country_ok = cond.country_key is None or (
            approved_country_key is not None and approved_country_key == cond.country_key
        )
        if city_ok and country_ok:
            verdict: AtomVerdict = "satisfied" if atom.polarity == "positive" else "not_established"
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict=verdict,
                    decision_method="deterministic",
                    reason_code="approved_residence_match" if verdict == "satisfied" else "exclusion_violated",
                    explanation=_msg(
                        lang,
                        f"Résidence actuelle approuvée correspondant au critère ({approved_city_display}).",
                        f"Approved current residence matches the criterion ({approved_city_display}).",
                    ),
                    evidence=refs,
                ),
                False,
            )
        if cond.city_key is not None and approved_city_key != cond.city_key:
            verdict = "not_established" if atom.polarity == "positive" else "satisfied"
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict=verdict,
                    decision_method="deterministic",
                    reason_code="residence_contradicted" if verdict == "not_established" else "exclusion_supported",
                    explanation=_msg(
                        lang,
                        f"La résidence actuelle approuvée est {approved_city_display}, différente de {cond.city_display or cond.city_key}.",
                        f"Approved current residence is {approved_city_display}, which differs from {cond.city_display or cond.city_key}.",
                    ),
                    evidence=refs,
                ),
                False,
            )
        if cond.country_key is not None and approved_country_key is not None and approved_country_key != cond.country_key:
            verdict = "not_established" if atom.polarity == "positive" else "satisfied"
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict=verdict,
                    decision_method="deterministic",
                    reason_code="residence_contradicted" if verdict == "not_established" else "exclusion_supported",
                    explanation=_msg(
                        lang,
                        f"Le pays de résidence approuvé ({approved_country_display}) diffère du critère demandé.",
                        f"Approved residence country ({approved_country_display}) differs from the requested criterion.",
                    ),
                    evidence=refs,
                ),
                False,
            )
        # Approved city exists but requested country not stated
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="residence_conflict_or_ambiguous",
                explanation=_msg(
                    lang,
                    "La ville est indiquée mais le pays de résidence actuel n'est pas confirmé explicitement.",
                    "City is stated, but current residence country is not explicitly confirmed.",
                ),
                evidence=refs,
            ),
            False,
        )

    # No approved current residence: check for conflict first.
    if _has_residence_conflict(catalog):
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="residence_conflict_or_ambiguous",
                explanation=_msg(
                    lang,
                    "Plusieurs villes de résidence potentiellement conflictuelles apparaissent dans l'en-tête ou le résumé.",
                    "Conflicting current residence statements appear in the header or summary.",
                ),
            ),
            False,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="not_established",
            decision_method="deterministic",
            reason_code="residence_unapproved_or_missing",
            explanation=_msg(
                lang,
                "Aucune résidence actuelle approuvée ne correspond (les lieux d'école, d'employeur ou de naissance ne prouvent pas la résidence).",
                "No approved current residence establishes this location (school, employer, or birthplace cities do not prove residence).",
            ),
        ),
        False,
    )


def _eval_language(
    atom: PlanAtomV2,
    cond: LanguageConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    if catalog.normalized is None:
        has_lang_text = any(
            seg.section in ("languages", "summary") and seg.llm_safe_text.strip()
            for seg in catalog.segments.values()
        )
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="missing_normalized_projection",
                explanation=_msg(
                    lang,
                    "Faits normalisés absents ; vérification linguistique manuelle ou contextuelle requise.",
                    "Normalized language facts are missing; manual or contextual review required.",
                ),
            ),
            has_lang_text and cond.cefr_level is None,
        )

    matched_lang = next((item for item in catalog.normalized.languages if item.code == cond.language_code), None)
    if matched_lang is None:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established" if atom.polarity == "positive" else "satisfied",
                decision_method="deterministic",
                reason_code="language_missing" if atom.polarity == "positive" else "exclusion_supported",
                explanation=_msg(
                    lang,
                    f"La langue demandée ({cond.display_name}) n'est pas documentée dans le CV.",
                    f"The requested language ({cond.display_name}) is not documented in the CV.",
                ),
            ),
            False,
        )

    refs: list[EvidenceReferenceV2] = []
    for occ in matched_lang.occurrences:
        name_txt = catalog.resolve_draft_fact_text(occ.name_ref.json_pointer) or matched_lang.display_name
        level_txt = (
            catalog.resolve_draft_fact_text(occ.level_ref.json_pointer)
            if occ.level_ref is not None
            else None
        )
        quote = f"{name_txt} ({level_txt})" if level_txt else name_txt
        # Prefer exact literal quote from level_ref or name_ref block so citations stay literal.
        block_text = catalog.blocks_by_id.get(occ.name_ref.block_id, {}).get("text", "")
        literal_quote = level_txt if (level_txt and level_txt in block_text and name_txt not in block_text) else name_txt
        if level_txt and name_txt in block_text:
            # Check if a literal span covering both exists on one line
            for line in str(block_text).splitlines():
                if name_txt in line and level_txt in line:
                    literal_quote = line.strip()
                    break
        ref = catalog.build_evidence_ref(
            block_id=occ.name_ref.block_id,
            json_pointer=occ.level_ref.json_pointer if occ.level_ref else occ.name_ref.json_pointer,
            fallback_section="languages",
            quote=literal_quote,
        )
        if ref:
            refs.append(ref)

    if matched_lang.has_conflict:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="language_conflict",
                explanation=_msg(
                    lang,
                    f"Niveaux conflictuels déclarés pour {matched_lang.display_name} ; le niveau le plus élevé n'est pas sélectionné automatiquement.",
                    f"Conflicting proficiency levels declared for {matched_lang.display_name}; the highest level is not selected automatically.",
                ),
                evidence=refs,
            ),
            False,
        )

    if cond.cefr_level is not None:
        if len(matched_lang.cefr_levels) == 1:
            actual_cefr = matched_lang.cefr_levels[0]
            if actual_cefr in cond.ordered_allowed_cefr:
                verdict: AtomVerdict = "satisfied" if atom.polarity == "positive" else "not_established"
                return (
                    AtomVerificationResultV2(
                        atom_id=atom.id,
                        kind=atom.kind,
                        verdict=verdict,
                        decision_method="deterministic",
                        reason_code="cefr_level_satisfied" if verdict == "satisfied" else "exclusion_violated",
                        explanation=_msg(
                            lang,
                            f"{matched_lang.display_name} niveau explicite {actual_cefr}, conforme au critère ({cond.cefr_comparison} {cond.cefr_level}).",
                            f"{matched_lang.display_name} explicit level {actual_cefr} satisfies the requirement ({cond.cefr_comparison} {cond.cefr_level}).",
                        ),
                        evidence=refs,
                    ),
                    False,
                )
            verdict = "not_established" if atom.polarity == "positive" else "satisfied"
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict=verdict,
                    decision_method="deterministic",
                    reason_code="cefr_level_below_threshold" if verdict == "not_established" else "exclusion_supported",
                    explanation=_msg(
                        lang,
                        f"{matched_lang.display_name} est déclaré au niveau explicite {actual_cefr}, ce qui ne satisfait pas {cond.cefr_comparison} {cond.cefr_level}.",
                        f"{matched_lang.display_name} is explicitly declared at {actual_cefr}, which does not satisfy {cond.cefr_comparison} {cond.cefr_level}.",
                    ),
                    evidence=refs,
                ),
                False,
            )
        # Descriptive level (e.g. "Courant") or unstated level cannot be converted to CEFR!
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="language_descriptive_not_cefr",
                explanation=_msg(
                    lang,
                    f"{matched_lang.display_name} est mentionné sans niveau CECRL explicite ; un libellé descriptif ne peut pas être converti automatiquement en {cond.cefr_level}.",
                    f"{matched_lang.display_name} lacks an explicit CEFR level; descriptive wording cannot be automatically converted to {cond.cefr_level}.",
                ),
                evidence=refs,
            ),
            False,
        )

    # No CEFR level requested
    if cond.descriptive_level is None:
        verdict = "satisfied" if atom.polarity == "positive" else "not_established"
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict=verdict,
                decision_method="deterministic",
                reason_code="cefr_level_satisfied" if verdict == "satisfied" else "exclusion_violated",
                explanation=_msg(
                    lang,
                    f"La langue {matched_lang.display_name} est explicitement documentée dans le CV.",
                    f"{matched_lang.display_name} is explicitly documented in the CV.",
                ),
                evidence=refs,
            ),
            False,
        )

    req_desc = _fold(cond.descriptive_level)
    if any(_fold(d) == req_desc for d in matched_lang.descriptive_levels):
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="satisfied" if atom.polarity == "positive" else "not_established",
                decision_method="deterministic",
                reason_code="cefr_level_satisfied",
                explanation=_msg(
                    lang,
                    f"Le niveau descriptif demandé ({cond.descriptive_level}) pour {matched_lang.display_name} est établi.",
                    f"Requested descriptive proficiency ({cond.descriptive_level}) for {matched_lang.display_name} is established.",
                ),
                evidence=refs,
            ),
            False,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="uncertain",
            decision_method="deterministic",
            reason_code="language_descriptive_not_cefr",
            explanation=_msg(
                lang,
                f"Le libellé de niveau pour {matched_lang.display_name} ne correspond pas exactement à « {cond.descriptive_level} ».",
                f"Proficiency wording for {matched_lang.display_name} does not directly confirm '{cond.descriptive_level}'.",
            ),
            evidence=refs,
        ),
        False,
    )


def _eval_skill(
    atom: PlanAtomV2,
    cond: SkillConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
    per_activity_verdicts: dict[str, dict[str, AtomVerdict]],
) -> tuple[AtomVerificationResultV2, bool]:
    allowed_contexts = set(cond.allowed_contexts)
    needs_qual_review = bool(cond.version_constraint or cond.seniority_text)

    if catalog.normalized is None:
        # Missing normalized facts (V06): never conclude absence from missing projection!
        allowed_sections = _sections_for_skill_contexts(allowed_contexts)
        has_relevant_sections = any(
            seg.section in allowed_sections and seg.llm_safe_text.strip()
            for seg in catalog.segments.values()
        )
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="missing_normalized_projection",
                explanation=_msg(
                    lang,
                    f"Faits normalisés absents pour {cond.display_name} ; revue sur les preuves originales requise.",
                    f"Normalized facts are unavailable for {cond.display_name}; review against original CV evidence is required.",
                ),
            ),
            has_relevant_sections,
        )

    matched_skill: NormalizedSkill | None = next(
        (s for s in catalog.normalized.skills if s.canonical_key == cond.canonical_key),
        None,
    )

    clean_refs: list[EvidenceReferenceV2] = []
    clean_activity_ids: list[str] = []
    negated_refs: list[EvidenceReferenceV2] = []
    review_refs: list[EvidenceReferenceV2] = []
    wrong_scope_refs: list[EvidenceReferenceV2] = []

    if matched_skill is not None:
        for occ in matched_skill.occurrences:
            raw_quote = catalog.resolve_draft_fact_text(occ.evidence_ref.json_pointer)
            ref = catalog.build_evidence_ref(
                block_id=occ.evidence_ref.block_id,
                json_pointer=occ.evidence_ref.json_pointer,
                activity_id=occ.activity_id,
                fallback_section="skills" if occ.context == "declared_skill" else "experience",
                quote=raw_quote,
            )
            if occ.context not in allowed_contexts:
                if ref:
                    wrong_scope_refs.append(ref)
                continue
            if occ.claim_flag == "negated":
                if ref:
                    negated_refs.append(ref)
                if occ.activity_id:
                    per_activity_verdicts.setdefault(occ.activity_id, {})[atom.id] = "not_established"
                continue
            if occ.needs_review or occ.claim_flag == "aspirational_or_learning":
                if ref:
                    review_refs.append(ref)
                if occ.activity_id:
                    per_activity_verdicts.setdefault(occ.activity_id, {}).setdefault(atom.id, "uncertain")
                continue
            if not ref:
                continue
            clean_refs.append(ref)
            if occ.activity_id:
                if occ.activity_id not in clean_activity_ids:
                    clean_activity_ids.append(occ.activity_id)
                per_activity_verdicts.setdefault(occ.activity_id, {})[atom.id] = (
                    "uncertain" if needs_qual_review else "satisfied"
                )

    if clean_refs:
        if needs_qual_review:
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="uncertain",
                    decision_method="deterministic",
                    reason_code="skill_version_or_seniority_review",
                    explanation=_msg(
                        lang,
                        f"{cond.display_name} est présent, mais la version ou séniorité demandée nécessite une revue contextuelle.",
                        f"{cond.display_name} is present, but the requested version or seniority requires contextual review.",
                    ),
                    evidence=clean_refs,
                    witness_activity_ids=clean_activity_ids,
                ),
                True,
            )

        if atom.polarity == "exclude":
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="not_established",
                    decision_method="deterministic",
                    reason_code="exclusion_violated",
                    explanation=_msg(
                        lang,
                        f"La compétence exclue ({cond.display_name}) est documentée dans le CV.",
                        f"Excluded skill ({cond.display_name}) is documented in the CV.",
                    ),
                    evidence=clean_refs,
                    witness_activity_ids=clean_activity_ids,
                ),
                False,
            )

        reason = (
            "employment_skill_match"
            if atom.evidence_policy == "professional_employment"
            else "practical_skill_match"
            if not cond.allow_declared
            else "declared_skill_match"
        )
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="satisfied",
                decision_method="deterministic",
                reason_code=reason,
                explanation=_msg(
                    lang,
                    f"{cond.display_name} est établi par des preuves conformes au périmètre demandé.",
                    f"{cond.display_name} is established by evidence matching the required scope.",
                ),
                evidence=clean_refs,
                witness_activity_ids=clean_activity_ids,
            ),
            False,
        )

    if review_refs:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="skill_needs_review_or_aspirational",
                explanation=_msg(
                    lang,
                    f"La mention de {cond.display_name} est marquée en cours d'apprentissage ou à vérifier.",
                    f"The mention of {cond.display_name} is flagged as aspirational/learning or needs review.",
                ),
                evidence=review_refs,
            ),
            False,
        )

    if negated_refs and not wrong_scope_refs:
        verdict = "not_established" if atom.polarity == "positive" else "satisfied"
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict=verdict,
                decision_method="deterministic",
                reason_code="skill_negated" if verdict == "not_established" else "exclusion_supported",
                explanation=_msg(
                    lang,
                    f"Le CV indique explicitement une absence de maîtrise ou d'expérience pour {cond.display_name}.",
                    f"The CV explicitly negates experience or proficiency with {cond.display_name}.",
                ),
                evidence=negated_refs,
            ),
            False,
        )

    # Check if allowed-scope narrative sections literally mention the canonical skill (not substring!)
    # in case extraction omitted a skill from structured technologies.
    allowed_sections = _sections_for_skill_contexts(allowed_contexts)
    for seg in catalog.segments.values():
        if seg.section not in allowed_sections:
            continue
        if seg.section == "experience" and seg.relationship is not None:
            ctx = "unknown_experience" if seg.relationship == "unknown" else seg.relationship
            if ctx not in allowed_contexts:
                continue
        if _text_mentions_canonical_skill(seg.llm_safe_text, cond.canonical_key, cond.display_name):
            if not _NEGATED_CONTEXT_RE.search(seg.llm_safe_text):
                return (
                    AtomVerificationResultV2(
                        atom_id=atom.id,
                        kind=atom.kind,
                        verdict="uncertain",
                        decision_method="deterministic",
                        reason_code="context_ambiguous",
                        explanation=_msg(
                            lang,
                            f"{cond.display_name} apparaît dans une section narrative éligible ; revue contextuelle requise.",
                            f"{cond.display_name} appears in an eligible narrative section; contextual review required.",
                        ),
                    ),
                    True,
                )

    if atom.polarity == "exclude":
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="satisfied",
                decision_method="deterministic",
                reason_code="exclusion_supported",
                explanation=_msg(
                    lang,
                    f"Aucune mention de la compétence exclue ({cond.display_name}) dans le périmètre vérifié.",
                    f"No mention of the excluded skill ({cond.display_name}) found in the verified CV.",
                ),
            ),
            False,
        )

    if wrong_scope_refs:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="deterministic",
                reason_code="skill_wrong_scope",
                explanation=_msg(
                    lang,
                    f"{cond.display_name} apparaît uniquement hors du périmètre exigé (ex. compétence déclarée ou autre type d'activité).",
                    f"{cond.display_name} appears only outside the required scope (e.g., declared skills list or non-qualifying activity).",
                ),
                evidence=wrong_scope_refs,
            ),
            False,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="not_established",
            decision_method="deterministic",
            reason_code="skill_missing",
            explanation=_msg(
                lang,
                f"Aucune preuve de {cond.display_name} n'est établie dans le CV.",
                f"No evidence of {cond.display_name} is established in the CV.",
            ),
        ),
        False,
    )


def _sections_for_skill_contexts(allowed_contexts: set[str]) -> set[str]:
    sections: set[str] = set()
    if "declared_skill" in allowed_contexts:
        sections.update({"skills", "summary"})
    if "project" in allowed_contexts:
        sections.add("project")
    if allowed_contexts.intersection({"employment", "internship", "apprenticeship", "freelance", "unknown_experience"}):
        sections.add("experience")
    return sections


def _eval_role(
    atom: PlanAtomV2,
    cond: RoleConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    if cond.match_mode == "exact_declared_title":
        if catalog.normalized is None:
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="uncertain",
                    decision_method="deterministic",
                    reason_code="missing_normalized_projection",
                    explanation=_msg(
                        lang,
                        "Titres normalisés absents ; impossible de confirmer l'intitulé exact sans revue.",
                        "Normalized titles are unavailable; exact title check cannot be completed deterministically.",
                    ),
                ),
                any(seg.section in ("identity", "summary") for seg in catalog.segments.values()),
            )

        target_folded = _fold(cond.normalized_text)
        has_signal_only = False
        for title in catalog.normalized.titles:
            literal_text = catalog.resolve_draft_fact_text(title.evidence_ref.json_pointer) or title.normalized_text
            if _fold(title.normalized_text) == target_folded or _fold(literal_text) == target_folded:
                ref = catalog.build_evidence_ref(
                    block_id=title.evidence_ref.block_id,
                    json_pointer=title.evidence_ref.json_pointer,
                    fallback_section="identity",
                    quote=literal_text,
                )
                return (
                    AtomVerificationResultV2(
                        atom_id=atom.id,
                        kind=atom.kind,
                        verdict="satisfied",
                        decision_method="deterministic",
                        reason_code="exact_title_match",
                        explanation=_msg(
                            lang,
                            f"L'intitulé déclaré « {literal_text} » correspond exactement au titre demandé.",
                            f"Declared title '{literal_text}' matches the requested exact title.",
                        ),
                        evidence=[ref] if ref else [],
                    ),
                    False,
                )
            for sig in title.derived_signals:
                if cond.role_family and sig.signal == f"{cond.role_family}_compatible":
                    has_signal_only = True

        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="deterministic",
                reason_code="role_signal_only_insufficient" if has_signal_only else "exact_title_missing",
                explanation=_msg(
                    lang,
                    "Seul un signal dérivé (retrieval_signal_only) existe, insuffisant pour un intitulé exact."
                    if has_signal_only
                    else f"L'intitulé exact « {cond.normalized_text} » n'est pas déclaré dans le CV.",
                    "Only a derived retrieval signal exists, which is insufficient for an exact title request."
                    if has_signal_only
                    else f"The exact title '{cond.normalized_text}' is not declared in the CV.",
                ),
            ),
            False,
        )

    # Practical capability role: NEVER satisfied by a title or retrieval_signal_only alone (V04, V12).
    if not catalog.has_narrative_activity_sections():
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="deterministic",
                reason_code="role_signal_only_insufficient",
                explanation=_msg(
                    lang,
                    "Un titre seul ou un score de recherche ne prouve pas une activité pratique ; aucune expérience ni projet documenté.",
                    "A title or retrieval score alone cannot establish practical role capability; no experience or project activity is documented.",
                ),
            ),
            False,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="uncertain",
            decision_method="deterministic",
            reason_code="role_requires_practical_review",
            explanation=_msg(
                lang,
                f"La capacité pratique « {cond.normalized_text} » nécessite une revue des activités (expériences ou projets).",
                f"Practical capability '{cond.normalized_text}' requires contextual review of documented experiences or projects.",
            ),
        ),
        True,
    )


def _has_dedicated_subject_role_binding(
    activity_id: str,
    catalog: CandidateEvidenceCatalog,
    canonical_key: str,
    display_name: str,
) -> bool:
    """Return True ONLY when an activity explicitly dedicates its role or explicit duration to the subject.

    Distinguishes 'Développeur Java (2021-2024)' or '3 ans de développement Java' from
    'Software Engineer (2021-2024) mentioning Java once in a tech stack' (V21).
    """
    if catalog.normalized is None:
        return False
    for exp in catalog.normalized.experiences:
        if exp.id != activity_id:
            continue
        if exp.position_ref is not None:
            pos_text = catalog.resolve_draft_fact_text(exp.position_ref.json_pointer) or ""
            if pos_text and _text_mentions_canonical_skill(pos_text, canonical_key, display_name):
                return True
        for resp_ref in exp.responsibility_refs:
            resp_text = catalog.resolve_draft_fact_text(resp_ref.json_pointer) or ""
            if (
                resp_text
                and _text_mentions_canonical_skill(resp_text, canonical_key, display_name)
                and _EXPLICIT_DURATION_WORD_RE.search(resp_text)
            ):
                return True
    for proj in catalog.normalized.projects:
        if proj.id != activity_id:
            continue
        if proj.name_ref is not None:
            name_text = catalog.resolve_draft_fact_text(proj.name_ref.json_pointer) or ""
            if name_text and _text_mentions_canonical_skill(name_text, canonical_key, display_name):
                return True
    return False


def _compare_duration_bounds(
    *,
    comparison: str,
    threshold: int,
    guaranteed: int,
    possible: int | None,
    completeness: str,
) -> tuple[AtomVerdict, str]:
    """Apply exact Step 03 calendar-month bound comparison without weakening strict operators."""
    if comparison == "eq":
        if guaranteed > threshold or (possible is not None and possible < threshold):
            return "not_established", "duration_exact_threshold_outside_bounds"
        if guaranteed == threshold == possible and completeness == "complete":
            return "satisfied", "duration_guaranteed_satisfied"
        return (
            "uncertain",
            "duration_incomplete_dates" if completeness == "incomplete" else "duration_boundary_ambiguous",
        )
    if comparison == "gte":
        if guaranteed >= threshold:
            return "satisfied", "duration_guaranteed_satisfied"
        if completeness in ("complete", "no_qualifying_evidence") and (possible or 0) < threshold:
            return (
                "not_established",
                "duration_no_qualifying_activities"
                if completeness == "no_qualifying_evidence"
                else "duration_upper_bound_below_threshold",
            )
        return (
            "uncertain",
            "duration_incomplete_dates" if completeness == "incomplete" else "duration_boundary_ambiguous",
        )

    if comparison == "gt":
        if guaranteed > threshold:
            return "satisfied", "duration_guaranteed_satisfied"
        if completeness in ("complete", "no_qualifying_evidence") and (possible or 0) <= threshold:
            return (
                "not_established",
                "duration_no_qualifying_activities"
                if completeness == "no_qualifying_evidence"
                else "duration_upper_bound_below_threshold",
            )
        return (
            "uncertain",
            "duration_incomplete_dates" if completeness == "incomplete" else "duration_boundary_ambiguous",
        )

    if comparison == "lte":
        if completeness in ("complete", "no_qualifying_evidence") and (possible or 0) <= threshold:
            return "satisfied", "duration_guaranteed_satisfied"
        if guaranteed > threshold:
            return "not_established", "duration_upper_bound_below_threshold"
        return (
            "uncertain",
            "duration_incomplete_dates" if completeness == "incomplete" else "duration_boundary_ambiguous",
        )

    # comparison == "lt"
    if completeness in ("complete", "no_qualifying_evidence") and (possible or 0) < threshold:
        return "satisfied", "duration_guaranteed_satisfied"
    if guaranteed >= threshold:
        return "not_established", "duration_upper_bound_below_threshold"
    return (
        "uncertain",
        "duration_incomplete_dates" if completeness == "incomplete" else "duration_boundary_ambiguous",
    )


def _eval_duration(
    atom: PlanAtomV2,
    cond: ExperienceDurationConditionV2,
    catalog: CandidateEvidenceCatalog,
    as_of: date,
    lang: str,
    per_activity_verdicts: dict[str, dict[str, AtomVerdict]],
    *,
    shared: bool,
) -> tuple[AtomVerificationResultV2, bool]:
    if catalog.normalized is None:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="missing_normalized_projection",
                explanation=_msg(
                    lang,
                    "Faits temporels normalisés absents ; impossible de calculer la durée de manière déterministe.",
                    "Normalized timeline facts are missing; duration cannot be computed deterministically.",
                ),
            ),
            False,
        )

    # Filter normalized profile strictly to the requested project categories while reusing
    # Step 03's authoritative calculate_experience() arithmetic.
    scope: list[ActivityKind] = list(cond.allowed_relationships)
    filtered_projects: list[NormalizedProject] = []
    if cond.allowed_project_categories:
        allowed_cats = set(cond.allowed_project_categories)
        filtered_projects = [p for p in catalog.normalized.projects if p.category in allowed_cats]
        scope.append("project")
    if not cond.exclude_ambiguous_unknown and cond.allowed_relationships:
        scope.append("unknown")

    scoped_profile = catalog.normalized.model_copy(update={"projects": filtered_projects})
    subject_arg: str | None = None
    if cond.subject_skill_key is not None:
        subject_arg = cond.subject_display or (
            cond.subject_skill_key[4:] if cond.subject_skill_key.startswith("raw:") else cond.subject_skill_key
        )

    bounds = calculate_experience(
        scoped_profile,
        as_of=as_of,
        scope=scope,
        subject=subject_arg,
    )

    audit = DurationAuditV2(
        as_of=bounds.as_of,
        guaranteed_months=bounds.guaranteed_activity_months,
        known_possible_months=bounds.known_possible_activity_months,
        possible_months=bounds.possible_activity_months,
        completeness=bounds.completeness,
        comparison=cond.comparison,
        threshold_months=cond.months,
        included_activity_ids=list(bounds.included_activity_ids),
        unresolved_activity_ids=list(bounds.unresolved_activity_ids),
        excluded_activity_ids=list(bounds.excluded_activity_ids),
        subject_limitation=bounds.subject_evidence_limitation,
    )

    # Build grounded activity citations for included/unresolved qualifying activities
    refs: list[EvidenceReferenceV2] = []
    for act_id in bounds.included_activity_ids + bounds.unresolved_activity_ids:
        seg_id = catalog.activity_id_to_evidence_id.get(act_id)
        if seg_id and seg_id in catalog.segments:
            seg = catalog.segments[seg_id]
            first_line = seg.llm_safe_text.splitlines()[0].strip() if seg.llm_safe_text else act_id
            ref = catalog.build_evidence_ref(
                activity_id=act_id,
                fallback_section=seg.section,
                quote=first_line[:240],
            )
            if ref:
                refs.append(ref)

    verdict, reason_code = _compare_duration_bounds(
        comparison=cond.comparison,
        threshold=cond.months,
        guaranteed=bounds.guaranteed_activity_months,
        possible=bounds.possible_activity_months,
        completeness=bounds.completeness,
    )

    def subset(activity_ids: set[str]):
        return scoped_profile.model_copy(update={
            "experiences": [e for e in scoped_profile.experiences if e.id in activity_ids],
            "projects": [p for p in scoped_profile.projects if p.id in activity_ids],
        })

    if shared:
        for act_id in bounds.included_activity_ids:
            activity_bounds = calculate_experience(subset({act_id}), as_of=as_of, scope=scope, subject=subject_arg)
            activity_verdict, _ = _compare_duration_bounds(
                comparison=cond.comparison, threshold=cond.months,
                guaranteed=activity_bounds.guaranteed_activity_months,
                possible=activity_bounds.possible_activity_months, completeness=activity_bounds.completeness,
            )
            if (
                activity_verdict == "satisfied" and cond.subject_skill_key
                and cond.comparison in ("eq", "gte", "gt")
                and not _has_dedicated_subject_role_binding(
                    act_id, catalog, cond.subject_skill_key, cond.subject_display or cond.subject_skill_key,
                )
            ):
                activity_verdict = "uncertain"
            per_activity_verdicts.setdefault(act_id, {})[atom.id] = activity_verdict
        for act_id in bounds.unresolved_activity_ids:
            per_activity_verdicts.setdefault(act_id, {})[atom.id] = "uncertain"

    # Subject-specific duration safeguard (V21):
    # General job windows alone cannot prove continuous skill usage across the full job duration!
    if cond.subject_skill_key is not None and verdict == "satisfied" and cond.comparison in ("eq", "gte", "gt"):
        dedicated_ids = {
            act_id
            for act_id in bounds.included_activity_ids
            if _has_dedicated_subject_role_binding(
                act_id, catalog, cond.subject_skill_key, cond.subject_display or cond.subject_skill_key
            )
        }
        dedicated_meets = False
        if dedicated_ids:
            ded_profile = subset(dedicated_ids)
            ded_bounds = calculate_experience(
                ded_profile,
                as_of=as_of,
                scope=scope,
                subject=subject_arg,
            )
            ded_verdict, _ = _compare_duration_bounds(
                comparison=cond.comparison,
                threshold=cond.months,
                guaranteed=ded_bounds.guaranteed_activity_months,
                possible=ded_bounds.possible_activity_months,
                completeness=ded_bounds.completeness,
            )
            dedicated_meets = ded_verdict == "satisfied"

        if not dedicated_meets:
            subj_label = cond.subject_display or cond.subject_skill_key
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="uncertain",
                    decision_method="deterministic",
                    reason_code="duration_subject_window_limitation",
                    explanation=_msg(
                        lang,
                        f"Les activités associées à {subj_label} couvrent {bounds.guaranteed_activity_months} mois garantis (fenêtre d'activité), mais aucune preuve dédiée ne confirme une utilisation continue de {subj_label} sur toute cette durée.",
                        f"Activities mentioning {subj_label} span {bounds.guaranteed_activity_months} guaranteed months (activity window), but no technology-specific duration evidence confirms continuous {subj_label} usage across that full period.",
                    ),
                    evidence=refs,
                    duration_audit=audit,
                    witness_activity_ids=list(bounds.included_activity_ids),
                ),
                False,
            )

    if verdict == "satisfied" and not refs:
        verdict, reason_code = "uncertain", "duration_no_qualifying_activities"
    operator = {"eq": "=", "gte": "≥", "gt": ">", "lte": "≤", "lt": "<"}[cond.comparison]
    if verdict == "satisfied":
        explanation = _msg(
            lang,
            f"Durée déterministe validée ({bounds.guaranteed_activity_months} mois garantis, borne possible {bounds.possible_activity_months}, critère {operator} {cond.months} mois).",
            f"Deterministic duration satisfied ({bounds.guaranteed_activity_months} guaranteed months, possible bound {bounds.possible_activity_months}, required {operator} {cond.months} months).",
        )
    elif verdict == "not_established":
        explanation = _msg(
            lang,
            f"La durée dans le périmètre demandé ne satisfait pas le critère {operator} {cond.months} mois (borne garantie : {bounds.guaranteed_activity_months}).",
            f"Duration in scope does not meet the requirement of {operator} {cond.months} months (guaranteed bound: {bounds.guaranteed_activity_months}).",
        )
    else:
        explanation = _msg(
            lang,
            f"Durée incertaine : {bounds.guaranteed_activity_months} mois garantis et {bounds.possible_activity_months if bounds.possible_activity_months is not None else 'borne ouverte'} mois possibles pour un seuil {operator} {cond.months} mois.",
            f"Duration uncertain: {bounds.guaranteed_activity_months} guaranteed months and {bounds.possible_activity_months if bounds.possible_activity_months is not None else 'unbounded'} possible months against threshold {operator} {cond.months} months.",
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict=verdict,
            decision_method="deterministic",
            reason_code=reason_code,
            explanation=explanation,
            evidence=refs,
            duration_audit=audit,
            witness_activity_ids=list(bounds.included_activity_ids),
        ),
        False,
    )


def _eval_education(
    atom: PlanAtomV2,
    cond: EducationConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    req_label = _fold(normalize_education_label(cond.qualification_label) or cond.qualification_label)
    req_field = _fold(cond.field_text) if cond.field_text else None

    if catalog.normalized is not None:
        for edu in catalog.normalized.education:
            entry_label = _fold(edu.qualification_label or "")
            raw_qual = (
                catalog.resolve_draft_fact_text(edu.qualification_ref.json_pointer)
                if edu.qualification_ref
                else None
            )
            raw_inst = (
                catalog.resolve_draft_fact_text(edu.institution_ref.json_pointer)
                if edu.institution_ref
                else None
            )
            seg_id = catalog.section_index_to_evidence_id.get(edu.section_index)
            seg_text = catalog.segments[seg_id].llm_safe_text if seg_id and seg_id in catalog.segments else ""

            label_match = bool(
                (entry_label and entry_label == req_label)
                or (raw_qual and _token_boundary_match(_fold(raw_qual), req_label))
            )
            if not label_match:
                continue

            entry_combined = _fold(" ".join(filter(None, [raw_qual, raw_inst, seg_text])))
            if req_field and req_field not in entry_combined:
                continue

            ref = catalog.build_evidence_ref(
                block_id=edu.qualification_ref.block_id if edu.qualification_ref else None,
                json_pointer=edu.qualification_ref.json_pointer if edu.qualification_ref else None,
                section_index=edu.section_index,
                fallback_section="education",
                quote=raw_qual or edu.qualification_label or cond.qualification_label,
            )
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="satisfied",
                    decision_method="deterministic",
                    reason_code="education_entry_match",
                    explanation=_msg(
                        lang,
                        f"Formation documentée correspondant à « {cond.qualification_label} ».",
                        f"Documented education entry matches '{cond.qualification_label}'.",
                    ),
                    evidence=[ref] if ref else [],
                ),
                False,
            )

    has_edu_section = any(
        seg.section == "education" and seg.llm_safe_text.strip()
        for seg in catalog.segments.values()
    )
    if not has_edu_section and catalog.facts_reliable:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="deterministic",
                reason_code="education_missing",
                explanation=_msg(
                    lang,
                    f"Aucune formation correspondant à « {cond.qualification_label} » n'est documentée.",
                    f"No education entry matching '{cond.qualification_label}' is documented.",
                ),
            ),
            False,
        )

    # Do not invent degree equivalence: only route to review if education text mentions a non-empty overlap
    edu_texts = [seg.llm_safe_text for seg in catalog.segments.values() if seg.section == "education"]
    if has_edu_section and (
        catalog.facts_missing
        or any(req_label in _fold(t) or (req_field and req_field in _fold(t)) for t in edu_texts)
    ):
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="uncertain",
                decision_method="deterministic",
                reason_code="education_requires_review",
                explanation=_msg(
                    lang,
                    f"La section formation nécessite une revue contextuelle pour « {cond.qualification_label} » sans équivalence automatique.",
                    f"Education section requires contextual review for '{cond.qualification_label}' without assuming degree equivalence.",
                ),
            ),
            True,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="not_established",
            decision_method="deterministic",
            reason_code="education_missing",
            explanation=_msg(
                lang,
                f"Les formations documentées ne correspondent pas à « {cond.qualification_label} » (aucune équivalence automatique).",
                f"Documented education does not match '{cond.qualification_label}' (no automatic degree equivalence).",
            ),
        ),
        False,
    )


def _eval_certification(
    atom: PlanAtomV2,
    cond: CertificationConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    req_tokens = [tok for tok in re.findall(r"[a-z0-9+#.-]{2,}", _fold(cond.certification_label)) if tok not in {"certification", "certificate", "certificat", "certified"}]
    if not req_tokens:
        req_tokens = [_fold(cond.certification_label)]

    if catalog.normalized is not None:
        for cert in catalog.normalized.certifications:
            raw_name = catalog.resolve_draft_fact_text(cert.name_ref.json_pointer) or cert.label
            raw_issuer = (
                catalog.resolve_draft_fact_text(cert.issuer_ref.json_pointer)
                if cert.issuer_ref
                else None
            )
            # Validate certificate + issuer strictly on the SAME certification entry (V11)!
            same_entry_text = _fold(" ".join(filter(None, [raw_name, cert.label, raw_issuer])))
            if all(_token_boundary_match(same_entry_text, tok) for tok in req_tokens):
                ref = catalog.build_evidence_ref(
                    block_id=cert.name_ref.block_id,
                    json_pointer=cert.name_ref.json_pointer,
                    section_index=cert.section_index,
                    fallback_section="other",
                    quote=raw_name,
                )
                return (
                    AtomVerificationResultV2(
                        atom_id=atom.id,
                        kind=atom.kind,
                        verdict="satisfied",
                        decision_method="deterministic",
                        reason_code="certification_entry_match",
                        explanation=_msg(
                            lang,
                            f"Certification explicite documentée correspondant à « {cond.certification_label} ».",
                            f"Explicit certification entry matches '{cond.certification_label}'.",
                        ),
                        evidence=[ref] if ref else [],
                    ),
                    False,
                )

    # Check if an unprojected education/other section mentions a certification token (NEVER skills! V11).
    if catalog.facts_missing:
        has_cert_prose = any(
            seg.section in ("education", "other", "summary")
            and _CERT_HINT_RE.search(seg.llm_safe_text)
            for seg in catalog.segments.values()
        )
        if has_cert_prose:
            return (
                AtomVerificationResultV2(
                    atom_id=atom.id,
                    kind=atom.kind,
                    verdict="uncertain",
                    decision_method="deterministic",
                    reason_code="certification_requires_review",
                    explanation=_msg(
                        lang,
                        f"Faits normalisés absents ; revue des mentions de certification requise pour « {cond.certification_label} ».",
                        f"Normalized facts unavailable; certification review required for '{cond.certification_label}'.",
                    ),
                ),
                True,
            )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="not_established",
            decision_method="deterministic",
            reason_code="certification_missing",
            explanation=_msg(
                lang,
                f"Aucune certification explicite correspondant à « {cond.certification_label} » (une compétence listée ne prouve pas une certification).",
                f"No explicit certification matches '{cond.certification_label}' (a listed skill or unrelated credential does not establish it).",
            ),
        ),
        False,
    )


def _eval_semantic_capability(
    atom: PlanAtomV2,
    cond: SemanticCapabilityConditionV2,
    catalog: CandidateEvidenceCatalog,
    lang: str,
) -> tuple[AtomVerificationResultV2, bool]:
    has_evidence = any(
        seg.section in ("experience", "project", "summary", "other") and seg.llm_safe_text.strip()
        for seg in catalog.segments.values()
    )
    if not has_evidence:
        return (
            AtomVerificationResultV2(
                atom_id=atom.id,
                kind=atom.kind,
                verdict="not_established",
                decision_method="deterministic",
                reason_code="no_candidate_evidence",
                explanation=_msg(
                    lang,
                    f"Aucune section d'activité disponible pour établir « {cond.capability_text} ».",
                    f"No activity evidence available to establish '{cond.capability_text}'.",
                ),
            ),
            False,
        )

    return (
        AtomVerificationResultV2(
            atom_id=atom.id,
            kind=atom.kind,
            verdict="uncertain",
            decision_method="deterministic",
            reason_code="semantic_capability_review",
            explanation=_msg(
                lang,
                f"La capacité contextuelle « {cond.capability_text} » nécessite une revue des preuves.",
                f"Contextual capability '{cond.capability_text}' requires selective evidence review.",
            ),
        ),
        True,
    )
