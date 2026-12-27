"""Deterministic V2 profile normalization and calendar-month experience calculation."""

from __future__ import annotations

from collections.abc import Iterable
from datetime import date
from typing import Any

from app.normalization.aliases import (
    detect_skill_claim_flag,
    expand_skill_tokens,
    normalize_certification_label,
    normalize_city_name,
    normalize_country_name,
    normalize_education_label,
    normalize_employment_signals,
    normalize_language_name,
    normalize_language_proficiency,
    normalize_project_category,
    normalize_skill_name,
    normalize_title_and_signals,
    strip_aspirational_qualifier,
    strip_direct_skill_negation,
)
from app.normalization.dates import (
    count_full_calendar_months,
    count_touched_calendar_months,
    endpoint_day_bounds,
    merge_day_intervals,
    parse_date_range,
)
from app.normalization.models import (
    ActivityEvaluation,
    ActivityKind,
    CefrLevel,
    EvidenceRef,
    ExperienceBounds,
    ExperienceCompleteness,
    LanguageOccurrence,
    NormalizationIssue,
    NormalizedCertification,
    NormalizedEducation,
    NormalizedExperience,
    NormalizedLanguage,
    NormalizedProfileV1,
    NormalizedProject,
    NormalizedResidence,
    NormalizedSkill,
    NormalizedTitle,
    SkillContextKind,
    SkillOccurrence,
)

from .schemas import EvidenceFact, ProfileDraftV2

VALID_ACTIVITY_KINDS: frozenset[ActivityKind] = frozenset(
    {"employment", "internship", "apprenticeship", "freelance", "project", "unknown"}
)

_EXPERIENCE_CONTEXT_MAP: dict[str, SkillContextKind] = {
    "employment": "employment",
    "internship": "internship",
    "apprenticeship": "apprenticeship",
    "freelance": "freelance",
    "unknown": "unknown_experience",
}

_SUBJECT_LIMITATION_TEXT = (
    "Bounds measure calendar-month coverage of activities associated with this subject, "
    "not confirmed continuous usage or a verified skill-duration verdict."
)


def _ref(pointer: str, fact: EvidenceFact | None) -> EvidenceRef | None:
    if fact is None:
        return None
    return EvidenceRef(json_pointer=pointer, block_id=fact.block_id)


def resolve_draft_pointer(draft_dict: dict[str, Any], json_pointer: str) -> Any:
    """Resolve an RFC 6901 JSON pointer against a serialized ``ProfileDraftV2`` dict."""
    if not json_pointer.startswith("/"):
        raise ValueError(f"Invalid JSON pointer: {json_pointer}")
    current: Any = draft_dict
    for token in json_pointer.split("/")[1:]:
        unescaped = token.replace("~1", "/").replace("~0", "~")
        if isinstance(current, list):
            current = current[int(unescaped)]
        elif isinstance(current, dict):
            current = current[unescaped]
        else:
            raise KeyError(f"Cannot traverse token '{unescaped}' in {json_pointer}")
    return current


def normalize_profile_v2(
    draft: ProfileDraftV2,
    *,
    blocks: list[dict[str, Any]],
    approved_location: str | None,
) -> NormalizedProfileV1:
    """Deterministically normalize a validated ``ProfileDraftV2`` without mutating inputs."""
    block_lookup = {block["id"]: block["text"] for block in blocks}
    issues: list[NormalizationIssue] = []

    # 1. Residence (strictly gated on Step 02 adapter's approved_location)
    residence: NormalizedResidence | None = None
    if approved_location is not None and draft.residence_city is not None:
        city_key, city_display = normalize_city_name(approved_location)
        city_ref = EvidenceRef(json_pointer="/residence_city", block_id=draft.residence_city.block_id)
        country_key: str | None = None
        country_display: str | None = None
        country_ref: EvidenceRef | None = None
        if draft.residence_country is not None:
            country_key, country_display = normalize_country_name(draft.residence_country.text)
            country_ref = EvidenceRef(
                json_pointer="/residence_country",
                block_id=draft.residence_country.block_id,
            )
        residence = NormalizedResidence(
            city_key=city_key,
            city_display=city_display,
            city_ref=city_ref,
            country_key=country_key,
            country_display=country_display,
            country_ref=country_ref,
        )

    # 2. Declared titles & derived retrieval signals
    titles: list[NormalizedTitle] = []
    for idx, title_fact in enumerate(draft.declared_titles):
        ev_ref = EvidenceRef(json_pointer=f"/declared_titles/{idx}", block_id=title_fact.block_id)
        norm_text, role_family, signals = normalize_title_and_signals(title_fact.text, ev_ref)
        titles.append(
            NormalizedTitle(
                id=f"title_{idx}",
                normalized_text=norm_text,
                role_family=role_family,
                evidence_ref=ev_ref,
                derived_signals=signals,
            )
        )

    # 3. Experiences, projects, skills, languages, education, certifications
    experiences: list[NormalizedExperience] = []
    projects: list[NormalizedProject] = []
    education_entries: list[NormalizedEducation] = []
    certification_entries: list[NormalizedCertification] = []

    skill_meta: dict[str, tuple[str, bool]] = {}
    skill_occurrences: dict[str, list[SkillOccurrence]] = {}

    lang_meta: dict[str, tuple[str, bool]] = {}
    lang_occurrences: dict[str, list[LanguageOccurrence]] = {}

    def _record_skill(
        fact: EvidenceFact,
        *,
        pointer: str,
        context: SkillContextKind,
        activity_id: str | None,
    ) -> list[str]:
        tokens = expand_skill_tokens(
            fact.text,
            strip_category_prefix=(context == "declared_skill"),
        )
        ev_ref = EvidenceRef(json_pointer=pointer, block_id=fact.block_id)
        recorded_keys: list[str] = []
        for token in tokens:
            claim_flag = detect_skill_claim_flag(token, block_lookup.get(fact.block_id))
            lookup_text = (
                strip_aspirational_qualifier(token)
                if claim_flag == "aspirational_or_learning"
                else token
            )
            if claim_flag == "negated":
                lookup_text = strip_direct_skill_negation(lookup_text)
            key, display, known_alias = normalize_skill_name(lookup_text)
            skill_meta.setdefault(key, (display, known_alias))
            needs_review = claim_flag is not None
            if claim_flag == "negated":
                issues.append(
                    NormalizationIssue(
                        code="negated_skill_claim",
                        record_id=activity_id,
                        evidence_ref=ev_ref,
                    )
                )
            elif claim_flag == "aspirational_or_learning":
                issues.append(
                    NormalizationIssue(
                        code="aspirational_skill_claim",
                        record_id=activity_id,
                        evidence_ref=ev_ref,
                    )
                )
            skill_occurrences.setdefault(key, []).append(
                SkillOccurrence(
                    context=context,
                    activity_id=activity_id,
                    evidence_ref=ev_ref,
                    needs_review=needs_review,
                    claim_flag=claim_flag,
                )
            )
            if key not in recorded_keys:
                recorded_keys.append(key)
        return recorded_keys

    for sec_idx, section in enumerate(draft.sections):
        sec_ptr = f"/sections/{sec_idx}"

        # Experience
        if section.kind == "experience" and section.experience is not None:
            exp = section.experience
            exp_id = f"exp_s{sec_idx}"
            exp_ptr = f"{sec_ptr}/experience"

            relationship, contract_type, work_schedule, rel_issues = normalize_employment_signals(
                exp.employment_type_raw.text if exp.employment_type_raw else None,
                exp.position.text if exp.position else None,
            )
            for code in rel_issues:
                issues.append(
                    NormalizationIssue(
                        code=code,
                        record_id=exp_id,
                        evidence_ref=_ref(f"{exp_ptr}/employment_type_raw", exp.employment_type_raw)
                        or _ref(f"{exp_ptr}/position", exp.position),
                    )
                )

            date_range, date_issues = parse_date_range(
                exp.start_raw.text if exp.start_raw else None,
                exp.end_raw.text if exp.end_raw else None,
                record_id=exp_id,
                start_ref=_ref(f"{exp_ptr}/start_raw", exp.start_raw),
                end_ref=_ref(f"{exp_ptr}/end_raw", exp.end_raw),
            )
            issues.extend(date_issues)

            work_city_key: str | None = None
            work_city_display: str | None = None
            work_city_ref: EvidenceRef | None = None
            if exp.work_city is not None:
                work_city_key, work_city_display = normalize_city_name(exp.work_city.text)
                work_city_ref = EvidenceRef(
                    json_pointer=f"{exp_ptr}/work_city",
                    block_id=exp.work_city.block_id,
                )

            skill_context = _EXPERIENCE_CONTEXT_MAP[relationship]
            exp_skill_keys: list[str] = []
            exp_skill_refs: list[EvidenceRef] = []
            for tech_idx, tech in enumerate(exp.technologies):
                tech_ptr = f"{exp_ptr}/technologies/{tech_idx}"
                keys = _record_skill(
                    tech,
                    pointer=tech_ptr,
                    context=skill_context,
                    activity_id=exp_id,
                )
                for key in keys:
                    if key not in exp_skill_keys:
                        exp_skill_keys.append(key)
                if keys:
                    exp_skill_refs.append(EvidenceRef(json_pointer=tech_ptr, block_id=tech.block_id))

            resp_refs = [
                EvidenceRef(json_pointer=f"{exp_ptr}/responsibilities/{r_idx}", block_id=resp.block_id)
                for r_idx, resp in enumerate(exp.responsibilities)
            ]

            experiences.append(
                NormalizedExperience(
                    id=exp_id,
                    section_index=sec_idx,
                    relationship=relationship,
                    contract_type=contract_type,
                    work_schedule=work_schedule,
                    company_ref=_ref(f"{exp_ptr}/company", exp.company),
                    position_ref=_ref(f"{exp_ptr}/position", exp.position),
                    employment_type_ref=_ref(f"{exp_ptr}/employment_type_raw", exp.employment_type_raw),
                    work_city_key=work_city_key,
                    work_city_display=work_city_display,
                    work_city_ref=work_city_ref,
                    date_range=date_range,
                    skill_keys=sorted(exp_skill_keys),
                    skill_refs=exp_skill_refs,
                    responsibility_refs=resp_refs,
                )
            )

        # Project
        if section.kind == "project" and section.project is not None:
            proj = section.project
            proj_id = f"proj_s{sec_idx}"
            proj_ptr = f"{sec_ptr}/project"

            category, proj_issues = normalize_project_category(
                proj.project_type_raw.text if proj.project_type_raw else None
            )
            for code in proj_issues:
                issues.append(
                    NormalizationIssue(
                        code=code,
                        record_id=proj_id,
                        evidence_ref=_ref(f"{proj_ptr}/project_type_raw", proj.project_type_raw),
                    )
                )

            date_range, date_issues = parse_date_range(
                proj.start_raw.text if proj.start_raw else None,
                proj.end_raw.text if proj.end_raw else None,
                record_id=proj_id,
                start_ref=_ref(f"{proj_ptr}/start_raw", proj.start_raw),
                end_ref=_ref(f"{proj_ptr}/end_raw", proj.end_raw),
            )
            issues.extend(date_issues)

            proj_skill_keys: list[str] = []
            proj_skill_refs: list[EvidenceRef] = []
            for tech_idx, tech in enumerate(proj.technologies):
                tech_ptr = f"{proj_ptr}/technologies/{tech_idx}"
                keys = _record_skill(
                    tech,
                    pointer=tech_ptr,
                    context="project",
                    activity_id=proj_id,
                )
                for key in keys:
                    if key not in proj_skill_keys:
                        proj_skill_keys.append(key)
                if keys:
                    proj_skill_refs.append(EvidenceRef(json_pointer=tech_ptr, block_id=tech.block_id))

            act_refs = [
                EvidenceRef(json_pointer=f"{proj_ptr}/activities/{a_idx}", block_id=act.block_id)
                for a_idx, act in enumerate(proj.activities)
            ]

            projects.append(
                NormalizedProject(
                    id=proj_id,
                    section_index=sec_idx,
                    category=category,
                    name_ref=_ref(f"{proj_ptr}/name", proj.name),
                    project_type_ref=_ref(f"{proj_ptr}/project_type_raw", proj.project_type_raw),
                    date_range=date_range,
                    skill_keys=sorted(proj_skill_keys),
                    skill_refs=proj_skill_refs,
                    activity_refs=act_refs,
                )
            )

        # Declared skills
        for sk_idx, skill_fact in enumerate(section.declared_skills):
            _record_skill(
                skill_fact,
                pointer=f"{sec_ptr}/declared_skills/{sk_idx}",
                context="declared_skill",
                activity_id=None,
            )

        # Languages
        for lang_idx, lang in enumerate(section.languages):
            lang_id = f"lang_s{sec_idx}_{lang_idx}"
            code, display, known_code = normalize_language_name(lang.name.text)
            lang_meta.setdefault(code, (display, known_code))
            cefr, descriptive = normalize_language_proficiency(
                lang.level_raw.text if lang.level_raw else None
            )
            lang_occurrences.setdefault(code, []).append(
                LanguageOccurrence(
                    id=lang_id,
                    cefr_level=cefr,
                    descriptive_level=descriptive,
                    name_ref=EvidenceRef(
                        json_pointer=f"{sec_ptr}/languages/{lang_idx}/name",
                        block_id=lang.name.block_id,
                    ),
                    level_ref=_ref(f"{sec_ptr}/languages/{lang_idx}/level_raw", lang.level_raw),
                )
            )

        # Education
        for edu_idx, edu in enumerate(section.education):
            edu_ptr = f"{sec_ptr}/education/{edu_idx}"
            education_entries.append(
                NormalizedEducation(
                    id=f"edu_s{sec_idx}_{edu_idx}",
                    section_index=sec_idx,
                    qualification_label=normalize_education_label(
                        edu.qualification.text if edu.qualification else None
                    ),
                    qualification_ref=_ref(f"{edu_ptr}/qualification", edu.qualification),
                    institution_ref=_ref(f"{edu_ptr}/institution", edu.institution),
                    dates_ref=_ref(f"{edu_ptr}/dates_raw", edu.dates_raw),
                )
            )

        # Certifications
        for cert_idx, cert in enumerate(section.certifications):
            cert_ptr = f"{sec_ptr}/certifications/{cert_idx}"
            certification_entries.append(
                NormalizedCertification(
                    id=f"cert_s{sec_idx}_{cert_idx}",
                    section_index=sec_idx,
                    label=normalize_certification_label(cert.name.text),
                    name_ref=EvidenceRef(json_pointer=f"{cert_ptr}/name", block_id=cert.name.block_id),
                    issuer_ref=_ref(f"{cert_ptr}/issuer", cert.issuer),
                    date_ref=_ref(f"{cert_ptr}/date_raw", cert.date_raw),
                )
            )

    # 4. Build deterministic skill aggregates
    skills: list[NormalizedSkill] = []
    for key in sorted(skill_occurrences.keys()):
        display, known_alias = skill_meta[key]
        dedup_map: dict[tuple[str, str | None, str, int], SkillOccurrence] = {}
        for occ in skill_occurrences[key]:
            dedup_key = (
                occ.context,
                occ.activity_id,
                occ.evidence_ref.json_pointer,
                occ.evidence_ref.block_id,
            )
            dedup_map[dedup_key] = occ
        ordered_occs = [dedup_map[k] for k in sorted(dedup_map.keys(), key=lambda x: (x[0], x[1] or "", x[2], x[3]))]
        contexts = sorted({occ.context for occ in ordered_occs})
        activity_ids = sorted({occ.activity_id for occ in ordered_occs if occ.activity_id is not None})
        skills.append(
            NormalizedSkill(
                canonical_key=key,
                display_name=display,
                known_alias=known_alias,
                declared="declared_skill" in contexts,
                contexts=contexts,
                activity_ids=activity_ids,
                needs_review=any(occ.needs_review for occ in ordered_occs),
                occurrences=ordered_occs,
            )
        )

    # 5. Build deterministic language aggregates (preserving conflicting proficiency claims)
    languages: list[NormalizedLanguage] = []
    for code in sorted(lang_occurrences.keys()):
        display, known_code = lang_meta[code]
        occs = sorted(lang_occurrences[code], key=lambda item: item.id)
        cefr_levels: list[CefrLevel] = sorted({occ.cefr_level for occ in occs if occ.cefr_level is not None})
        descriptive_levels = sorted(
            {occ.descriptive_level for occ in occs if occ.descriptive_level is not None},
            key=lambda text: text.casefold(),
        )
        distinct_desc_folded = {text.casefold() for text in descriptive_levels}
        has_conflict = len(cefr_levels) > 1 or len(distinct_desc_folded) > 1
        if has_conflict:
            for occ in occs:
                if occ.level_ref is not None:
                    issues.append(
                        NormalizationIssue(
                            code="conflicting_language_proficiency",
                            record_id=occ.id,
                            evidence_ref=occ.level_ref,
                        )
                    )
        languages.append(
            NormalizedLanguage(
                code=code,
                display_name=display,
                known_code=known_code,
                cefr_levels=cefr_levels,
                descriptive_levels=descriptive_levels,
                has_conflict=has_conflict,
                occurrences=occs,
            )
        )

    # 6. Deduplicate & stably sort issues
    issue_map: dict[tuple[str, str, str, int], NormalizationIssue] = {}
    for issue in issues:
        issue_key = (
            issue.code,
            issue.record_id or "",
            issue.evidence_ref.json_pointer if issue.evidence_ref else "",
            issue.evidence_ref.block_id if issue.evidence_ref else 0,
        )
        issue_map[issue_key] = issue
    sorted_issues = [issue_map[k] for k in sorted(issue_map.keys())]

    return NormalizedProfileV1(
        residence=residence,
        titles=titles,
        experiences=experiences,
        projects=projects,
        skills=skills,
        languages=languages,
        education=education_entries,
        certifications=certification_entries,
        issues=sorted_issues,
    )


def calculate_experience(
    normalized: NormalizedProfileV1,
    *,
    as_of: date,
    scope: Iterable[ActivityKind],
    subject: str | None = None,
) -> ExperienceBounds:
    """Compute conservative calendar-month activity coverage bounds for an explicit as_of date.

    Never calls ``date.today()``. Requires an explicit non-empty ``scope`` set of
    allowed activity kinds (``employment``, ``internship``, ``apprenticeship``,
    ``freelance``, ``project``, ``unknown``).
    """
    if type(as_of) is not date:
        raise ValueError("as_of must be an explicit datetime.date instance (not datetime or None).")

    scope_set: set[ActivityKind] = set()
    for kind in scope:
        if kind not in VALID_ACTIVITY_KINDS:
            raise ValueError(f"Unsupported experience scope kind: {kind!r}")
        scope_set.add(kind)
    if not scope_set:
        raise ValueError("scope must explicitly specify at least one activity kind.")
    ordered_scope: list[ActivityKind] = sorted(scope_set)

    canonical_subject: str | None = None
    subject_occ_by_activity: dict[str, list[SkillOccurrence]] = {}
    if subject is not None:
        if not subject.strip():
            raise ValueError("subject must be non-empty when provided.")
        canonical_subject, _, _ = normalize_skill_name(subject)
        for skill in normalized.skills:
            if skill.canonical_key == canonical_subject:
                for occ in skill.occurrences:
                    if occ.activity_id is not None:
                        subject_occ_by_activity.setdefault(occ.activity_id, []).append(occ)
                break

    # Collect all activities deterministically by ID (order-independent).
    activities: list[tuple[str, ActivityKind, Any]] = []
    for exp in normalized.experiences:
        activities.append((exp.id, exp.relationship, exp.date_range))
    for proj in normalized.projects:
        activities.append((proj.id, "project", proj.date_range))
    activities.sort(key=lambda item: item[0])

    inner_intervals: list[tuple[date, date]] = []
    outer_intervals: list[tuple[date, date]] = []
    included_ids: list[str] = []
    unresolved_ids: list[str] = []
    excluded_ids: list[str] = []
    evaluations: list[ActivityEvaluation] = []

    for activity_id, activity_kind, date_range in activities:
        if activity_kind not in scope_set:
            excluded_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="excluded",
                    reason_code="out_of_scope",
                )
            )
            continue

        if canonical_subject is not None:
            occs = subject_occ_by_activity.get(activity_id, [])
            if not occs:
                excluded_ids.append(activity_id)
                evaluations.append(
                    ActivityEvaluation(
                        activity_id=activity_id,
                        activity_kind=activity_kind,
                        status="excluded",
                        reason_code="subject_not_in_activity",
                    )
                )
                continue
            if all(occ.claim_flag == "negated" for occ in occs):
                excluded_ids.append(activity_id)
                evaluations.append(
                    ActivityEvaluation(
                        activity_id=activity_id,
                        activity_kind=activity_kind,
                        status="excluded",
                        reason_code="negated_subject_claim",
                    )
                )
                continue
            if all(occ.claim_flag is not None or occ.needs_review for occ in occs):
                unresolved_ids.append(activity_id)
                evaluations.append(
                    ActivityEvaluation(
                        activity_id=activity_id,
                        activity_kind=activity_kind,
                        status="unresolved",
                        reason_code="aspirational_subject_claim",
                    )
                )
                continue

        if date_range.status == "invalid":
            reason = date_range.issue_codes[0] if date_range.issue_codes else "invalid_date_range"
            unresolved_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="unresolved",
                    reason_code=reason,
                )
            )
            continue

        if date_range.status == "incomplete":
            reason = date_range.issue_codes[0] if date_range.issue_codes else "incomplete_date_range"
            unresolved_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="unresolved",
                    reason_code=reason,
                )
            )
            continue

        start_bounds = endpoint_day_bounds(date_range.start, as_of=as_of)
        end_bounds = endpoint_day_bounds(date_range.end, as_of=as_of)
        if start_bounds is None or end_bounds is None:
            unresolved_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="unresolved",
                    reason_code="unresolvable_date_range",
                )
            )
            continue

        s_early, s_late = start_bounds
        e_early, e_late = end_bounds

        if s_early > as_of:
            # Wholly future activity contributes zero elapsed months without marking incomplete.
            included_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="included",
                    reason_code="future_activity_zero_elapsed",
                )
            )
            continue

        if s_early > e_late:
            unresolved_ids.append(activity_id)
            evaluations.append(
                ActivityEvaluation(
                    activity_id=activity_id,
                    activity_kind=activity_kind,
                    status="unresolved",
                    reason_code="reversed_date_range",
                )
            )
            continue

        outer_end = min(e_late, as_of)
        inner_end = min(e_early, as_of)
        outer_intervals.append((s_early, outer_end))
        if s_late <= inner_end:
            inner_intervals.append((s_late, inner_end))

        included_ids.append(activity_id)
        evaluations.append(
            ActivityEvaluation(
                activity_id=activity_id,
                activity_kind=activity_kind,
                status="included",
                reason_code="counted_ongoing" if date_range.end.state == "ongoing" else "counted_bounded",
            )
        )

    merged_inner = merge_day_intervals(inner_intervals)
    merged_outer = merge_day_intervals(outer_intervals)
    guaranteed = count_full_calendar_months(merged_inner)
    known_possible = count_touched_calendar_months(merged_outer)

    has_qualifying = bool(included_ids or unresolved_ids)
    if not has_qualifying:
        completeness: ExperienceCompleteness = "no_qualifying_evidence"
        possible: int | None = 0
    elif unresolved_ids:
        completeness = "incomplete"
        possible = None
    else:
        completeness = "complete"
        possible = known_possible

    return ExperienceBounds(
        as_of=as_of,
        scope=ordered_scope,
        canonical_subject=canonical_subject,
        guaranteed_activity_months=guaranteed,
        known_possible_activity_months=known_possible,
        possible_activity_months=possible,
        has_qualifying_evidence=has_qualifying,
        completeness=completeness,
        subject_evidence_limitation=_SUBJECT_LIMITATION_TEXT if canonical_subject is not None else None,
        included_activity_ids=included_ids,
        unresolved_activity_ids=unresolved_ids,
        excluded_activity_ids=excluded_ids,
        evaluations=evaluations,
    )
