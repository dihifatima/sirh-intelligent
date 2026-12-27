"""Deterministic compiler and validator turning SearchPlanDraftV2 into SearchPlanV2.

All IDs, canonical Step 03 keys, V9 logical targets, evidence policies, retrieval
modes, duration month arithmetic, ambiguity clarifications, and semantic hints
are derived deterministically here — never trusted directly from LLM output.
"""

from __future__ import annotations

import re
import unicodedata
from collections import defaultdict
from collections.abc import Sequence

from app.normalization.aliases import is_skill_label
from app.normalization.models import NORMALIZATION_RULES_VERSION

from .durations import (
    DurationComparator,
    detect_comparator,
    find_duration_range,
    find_query_duration_mentions,
    has_conflicting_duration_bounds,
    has_no_experience_required_phrase,
    parse_duration_phrase,
)
from .schemas import (
    MAX_ATOMS,
    MAX_BRANCHES_PER_GROUP,
    MAX_PREFERENCE_GROUPS,
    MAX_REQUIRED_GROUPS,
    SEARCH_PLAN_SCHEMA_VERSION,
    AtomConditionV2,
    CertificationConditionV2,
    ClarificationAnswerV2,
    ClarificationOptionV2,
    ClarificationReasonCode,
    ClarificationV2,
    DraftCriterion,
    DraftGroup,
    EducationConditionV2,
    EvidencePolicy,
    ExperienceDurationConditionV2,
    LanguageConditionV2,
    PlanAtomV2,
    PlanBranchV2,
    PlanGroupV2,
    QueryLanguage,
    ResidenceConditionV2,
    RetrievalMode,
    RoleConditionV2,
    SearchPlanDraftV2,
    SearchPlanV2,
    SemanticCapabilityConditionV2,
    SemanticHintV2,
    SharedActivityConstraintV2,
    SkillConditionV2,
    SourceSpanV2,
)
from .prompts import SEARCH_V2_PROMPT_VERSION
from .registry import (
    ALL_DECLARED_OR_PRACTICAL_SKILL_CONTEXTS,
    ALL_PRACTICAL_SKILL_CONTEXTS,
    ALL_PROJECT_CATEGORIES,
    V9_CAPABILITY_REGISTRY,
    canonicalize_certification,
    canonicalize_education,
    canonicalize_language,
    canonicalize_location,
    canonicalize_role,
    canonicalize_skill,
)


class SearchPlanValidationError(ValueError):
    """Sanitized structural or grounding validation error for a V2 search draft."""


_FRENCH_HINT_RE = re.compile(
    r"\b(?:je|cherche|recherche|candidats?|développeur(?:se)?|exp[ée]rience|salari[ée]e?|"
    r"bas[ée]e?|r[ée]side|r[ée]sidant|comp[ée]tences?|fran[çc]ais|anglais|ans|mois|"
    r"stage|poste|dipl[ôo]me|id[ée]alement|serait\s+un\s+plus|originaires?|intitul[ée]|"
    r"obligatoire|sans|avec|ou|et|au\s+moins)\b",
    re.I,
)
_EMPLOYMENT_QUERY_RE = re.compile(
    r"\b(?:salari[ée]e?s?|salaried|emploi(?:s)?|employment|employed|cdi|cdd|"
    r"professionnel(?:le|s|les)?|professional|paid|permanent|fixed[- ]term)\b",
    re.I,
)
_INTERNSHIP_QUERY_RE = re.compile(r"\b(?:stages?|stagiaires?|interns?|internships?)\b", re.I)
_APPRENTICESHIP_QUERY_RE = re.compile(
    r"\b(?:alternances?|alternant(?:e)?s?|apprentissages?|apprentice(?:ships?)?)\b", re.I
)
_FREELANCE_QUERY_RE = re.compile(
    r"\b(?:freelances?|freelancers?|ind[ée]pendant(?:e)?s?|auto[- ]entrepreneur)\b", re.I
)
_PROJECT_QUERY_RE = re.compile(r"\b(?:projets?|projects?)\b", re.I)
_PROFESSIONAL_EXPERIENCE_RE = re.compile(
    r"\b(?:exp[ée]riences?\s+professionnell(?:e|es)|professional\s+(?:work\s+)?experience)\b",
    re.I,
)

_EXPLICIT_RESIDENCE_RE = re.compile(
    r"\b(?:bas[ée]e?\s+[àa]|r[ée]side\s+[àa]|r[ée]sidant\s+[àa]|habitant\s+[àa]|"
    r"situ[ée]e?\s+[àa]|domicili[ée]e?\s+[àa]|based\s+in|living\s+in|residing\s+in|"
    r"located\s+in|current\s+residence)\b",
    re.I,
)
_EXPLICIT_ORIGIN_RE = re.compile(
    r"\b(?:originaires?\s+d[e']|originally\s+from|born\s+in|native\s+of|n[ée]e?\s+[àa])\b",
    re.I,
)
_JOB_LOCATION_RE = re.compile(
    r"\b(?:(?:poste|offre|mission|job|position|bureau|office)\s+(?:(?:bas[ée]e?|based|located)\s+)?(?:[àa]|en|in|at)"
    r"|(?:lieu de travail|work location)\s*:|(?:travaille|works?|working)\s+(?:[àa]|en|in|at))",
    re.I,
)
_AMBIGUOUS_FROM_RE = re.compile(r"\bfrom\s+[A-Za-zÀ-ÿ]", re.I)
_EXACT_TITLE_RE = re.compile(
    r"\b(?:intitul[ée]\s+exact|titre\s+exact|exact\s+(?:job\s+)?title)\b",
    re.I,
)
_SAME_ACTIVITY_RE = re.compile(
    r"\b(?:(?:m[êe]me\s+(?:(?P<fr_project>projet)|(?P<fr_job>poste|exp[ée]rience|mission)))|"
    r"same\s+(?:(?P<en_project>project)|(?P<en_job>job|role|experience))|"
    r"utilis[ée]s?\s+ensemble\s+sur|used\s+together\s+(?:in|on))\b",
    re.I,
)
_OPTIONAL_ACTIVITY_LINK_RE = re.compile(
    r"(?:\bpas\s+(?:nécessairement|obligatoirement|forcément)(?:\s+(?:dans|sur))?(?:\s+(?:le|la|un|une))?"
    r"|\bnot\s+necessarily(?:\s+(?:in|on))?(?:\s+(?:the|a))?)\s*$",
    re.I,
)
_EXCLUSION_PHRASE_RE = re.compile(
    r"\b(?:sans|without|excluding|hors)\s+(?!(?:exp[ée]rience\s+(?:obligatoire|requise|exig[ée]e)|"
    r"experience\s+(?:required|mandatory)))\S+",
    re.I,
)
_CEFR_TOKEN_RE = re.compile(r"(?<![A-Za-z0-9])([ABC][12])(?![A-Za-z0-9])", re.I)
_SQL_LEAK_RE = re.compile(
    r"\b(?:SELECT\s+.+\s+FROM|DROP\s+TABLE|DELETE\s+FROM|INSERT\s+INTO|"
    r"cv_fact_sets|cv_skill_occurrences|cv_activities|cv_residences)\b",
    re.I,
)


def _fold_ascii(text: str) -> str:
    normalized = unicodedata.normalize("NFKD", text)
    stripped = "".join(ch for ch in normalized if not unicodedata.combining(ch))
    stripped = stripped.replace("\u2019", "'").replace("\u2018", "'")
    return re.sub(r"\s+", " ", stripped).strip().casefold()


def detect_query_language(query: str, draft_lang: QueryLanguage | None = None) -> QueryLanguage:
    if _FRENCH_HINT_RE.search(query):
        return "fr"
    if draft_lang in ("fr", "en"):
        return draft_lang
    return "en"


MAX_CLARIFICATION_ROUNDS = 2
_HARD_BLOCKING_REASONS: frozenset[ClarificationReasonCode] = frozenset(
    {
        "no_valid_recruitment_criteria",
        "conflicting_constraints",
        "complexity_limit_exceeded",
    }
)
_BROAD_EXPERIENCE_SCOPES: tuple[str, ...] = (
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "project_any",
)


def compose_effective_query(
    query: str,
    clarifications: Sequence[ClarificationAnswerV2] = (),
) -> str:
    """Deterministically compose query + confirmed clarification selections for literal span grounding."""
    if not clarifications:
        return query
    additions = [c.selected_option.strip() for c in clarifications if c.selected_option.strip()]
    if not additions:
        return query
    combined = f"{query.rstrip()} ({'; '.join(additions)})"
    if len(combined) > 1500:
        combined = combined[:1499].rstrip() + ")"
    return combined


def _infer_option_value(reason_code: ClarificationReasonCode, option_label: str) -> str | None:
    folded = _fold_ascii(option_label)
    if reason_code == "ambiguous_experience_scope":
        has_all = any(
            tok in folded
            for tok in (
                "tous",
                "toutes",
                "all",
                "any",
                "tout",
                "peu importe",
                "indifferent",
                "n'importe",
                "sans distinction",
                "sans restriction",
                "quel que soit",
                "quelle que soit",
                "regardless",
                "whatever",
            )
        )
        has_emp = any(tok in folded for tok in ("salarie", "salaried", "emploi", "employment", "professionnel"))
        has_intern = any(tok in folded for tok in ("stage", "intern"))
        has_apprentice = any(tok in folded for tok in ("alternance", "apprentissage", "apprentice"))
        has_freelance = any(tok in folded for tok in ("freelance", "independant", "independent"))
        has_proj = any(tok in folded for tok in ("projet", "project"))
        scopes: list[str] = []
        if has_all or not (has_emp or has_intern or has_apprentice or has_freelance or has_proj):
            scopes = list(_BROAD_EXPERIENCE_SCOPES)
        else:
            if has_emp:
                scopes.append("employment")
            if has_intern:
                scopes.append("internship")
            if has_apprentice:
                scopes.append("apprenticeship")
            if has_freelance:
                scopes.append("freelance")
            if has_proj:
                scopes.append("project_any")
        return f"activity_scopes={','.join(scopes)}" if scopes else None

    if reason_code in (
        "job_location_not_residence",
        "ambiguous_location_origin_vs_residence",
        "unsupported_origin_criterion",
    ):
        if any(
            tok in folded
            for tok in ("non", "ne pas", "retirer", "sans filtre", "no residence", "do not filter", "remove")
        ):
            return "residence=ignore"
        if any(
            tok in folded
            for tok in ("oui", "yes", "residence", "reside", "based in", "filtrer par residence", "require")
        ):
            return "residence=require"
        return None

    if reason_code == "ambiguous_duration_pooling":
        if any(tok in folded for tok in ("cumul", "combined", "ensemble", "total")):
            return "pooling=combined"
        if any(tok in folded for tok in ("separe", "separate", "chaque", "each")):
            return "pooling=separate"
        return None

    return None


def _resolve_experience_scopes_from_clarifications(
    clarifications: Sequence[ClarificationAnswerV2],
) -> list[str] | None:
    valid = {
        "employment",
        "internship",
        "apprenticeship",
        "freelance",
        "project_academic",
        "project_personal",
        "project_open_source",
        "project_professional",
        "project_any",
    }
    for answer in reversed(clarifications):
        if answer.reason_code != "ambiguous_experience_scope":
            continue
        raw_val = (answer.option_value or "").strip()
        if not raw_val:
            raw_val = _infer_option_value(answer.reason_code, answer.selected_option) or ""
        if raw_val.startswith("activity_scopes="):
            parts = [p.strip() for p in raw_val.split("=", 1)[1].split(",") if p.strip() in valid]
            if parts:
                return parts
        return list(_BROAD_EXPERIENCE_SCOPES)
    return None


def _resolve_residence_policy_from_clarifications(
    clarifications: Sequence[ClarificationAnswerV2],
) -> str | None:
    loc_reasons = {
        "job_location_not_residence",
        "ambiguous_location_origin_vs_residence",
        "unsupported_origin_criterion",
    }
    for answer in reversed(clarifications):
        if answer.reason_code not in loc_reasons:
            continue
        raw_val = (answer.option_value or "").strip()
        if not raw_val:
            raw_val = _infer_option_value(answer.reason_code, answer.selected_option) or ""
        if raw_val == "residence=ignore":
            return "ignore"
        if raw_val == "residence=require":
            return "require"
    return None


def _build_clarification_plan(
    *,
    original_query: str,
    query_language: QueryLanguage,
    planner_model: str,
    reason_code: ClarificationReasonCode,
    question: str,
    options: list[str] | None = None,
) -> SearchPlanV2:
    clean_options = [opt.strip() for opt in (options or []) if opt.strip()]
    structured_options = [
        ClarificationOptionV2(
            label=opt,
            value=_infer_option_value(reason_code, opt),
        )
        for opt in clean_options
    ]
    return SearchPlanV2(
        schema_version=SEARCH_PLAN_SCHEMA_VERSION,
        planner_model=planner_model,
        prompt_version=SEARCH_V2_PROMPT_VERSION,
        normalization_rules_version=NORMALIZATION_RULES_VERSION,
        query_language=query_language,
        original_query=original_query,
        status="needs_clarification",
        clarification=ClarificationV2(
            reason_code=reason_code,
            question=question.strip(),
            options=clean_options,
            structured_options=structured_options,
        ),
        required_groups=[],
        preference_groups=[],
        atoms=[],
        shared_activity_constraints=[],
        semantic_hints=[],
    )


def _default_clarification(
    reason_code: ClarificationReasonCode,
    lang: QueryLanguage,
    detail: str = "",
) -> tuple[str, list[str]]:
    if lang == "fr":
        mapping: dict[ClarificationReasonCode, tuple[str, list[str]]] = {
            "ambiguous_experience_scope": (
                f"Pour « {detail} », souhaitez-vous uniquement une expérience salariée, ou les stages et projets comptent-ils aussi ?"
                if detail
                else "Souhaitez-vous uniquement une expérience salariée, ou les stages et projets comptent-ils aussi ?",
                [
                    "Expérience salariée uniquement",
                    "Expérience salariée et stages",
                    "Expérience salariée et projets",
                ],
            ),
            "ambiguous_location_origin_vs_residence": (
                "Souhaitez-vous des candidats résidant actuellement dans cette ville, ou s'agit-il d'une origine ?",
                ["Résidence actuelle dans cette ville"],
            ),
            "job_location_not_residence": (
                "La ville indiquée décrit le lieu du poste. Souhaitez-vous exiger que le candidat réside déjà dans cette ville ?",
                [
                    "Oui, exiger une résidence actuelle dans cette ville",
                    "Non, ne pas filtrer sur la résidence actuelle",
                ],
            ),
            "unsupported_origin_criterion": (
                "L'origine géographique d'un candidat n'est pas un critère pris en charge. Souhaitez-vous filtrer par résidence actuelle ou reformuler avec des critères professionnels ?",
                [
                    "Filtrer par résidence actuelle",
                    "Retirer le critère d'origine",
                ],
            ),
            "preferences_only": (
                "Votre recherche ne contient que des préférences. Veuillez indiquer au moins un critère obligatoire.",
                [],
            ),
            "conflicting_constraints": (
                "Votre recherche contient des bornes contradictoires (minimum supérieur au maximum). Quelle plage souhaitez-vous conserver ?",
                [],
            ),
            "no_valid_recruitment_criteria": (
                "Aucun critère de recrutement exploitable n'a été identifié. Veuillez préciser le poste, les compétences, l'expérience, la langue ou la résidence souhaités.",
                [],
            ),
            "unsupported_criteria": (
                "Certains critères de votre recherche ne peuvent pas être représentés fidèlement. Pouvez-vous reformuler avec des critères professionnels pris en charge ?",
                [],
            ),
            "unsupported_fractional_duration": (
                "La durée demandée ne correspond pas à un nombre entier de mois. Pouvez-vous préciser la durée exacte en mois ou en années ?",
                [],
            ),
            "ambiguous_duration_pooling": (
                "Souhaitez-vous que la durée demandée soit atteinte séparément pour chaque technologie ou cumulée entre elles ?",
                [
                    "Évaluée séparément pour chaque technologie",
                    "Cumulée entre les technologies",
                ],
            ),
            "ambiguous_negation": (
                "Pouvez-vous préciser ce que vous souhaitez exclure ou ne pas exiger ?",
                [],
            ),
            "complexity_limit_exceeded": (
                "Votre requête est trop complexe pour un seul plan de recherche. Pouvez-vous la simplifier en moins de groupes ou d'alternatives ?",
                [],
            ),
            "ambiguous_query": (
                "Votre demande est ambiguë. Pouvez-vous préciser vos critères obligatoires ?",
                [],
            ),
        }
        return mapping[reason_code]

    en_mapping: dict[ClarificationReasonCode, tuple[str, list[str]]] = {
        "ambiguous_experience_scope": (
            f'For "{detail}", should only salaried employment count, or should internships and projects also count?'
            if detail
            else "Should only salaried employment count, or should internships and projects also count?",
            [
                "Salaried employment only",
                "Salaried employment and internships",
                "Salaried employment and projects",
            ],
        ),
        "ambiguous_location_origin_vs_residence": (
            f"Do you mean candidates currently based in {detail}, or originally from {detail}?"
            if detail
            else "Do you mean candidates currently based in this location, or originally from there?",
            [
                f"Currently based in {detail}" if detail else "Currently based in this location",
                "No residence filter",
            ],
        ),
        "job_location_not_residence": (
            "The mentioned city describes the job location. Should candidates be required to currently reside there?",
            [
                "Yes, require current residence there",
                "No, do not filter by current residence",
            ],
        ),
        "unsupported_origin_criterion": (
            "Geographic origin is not supported by candidate residence facts. Would you like to filter by current residence or rephrase with job-related criteria?",
            ["Filter by current residence", "Remove origin criterion"],
        ),
        "preferences_only": (
            "Your search only specifies preferences. Please provide at least one required criterion.",
            [],
        ),
        "conflicting_constraints": (
            "Your search specifies conflicting limits (minimum exceeds maximum). Which duration range should be used?",
            [],
        ),
        "no_valid_recruitment_criteria": (
            "No valid job-related recruitment criteria were identified. Please specify the desired role, skills, experience, language, or residence.",
            [],
        ),
        "unsupported_criteria": (
            "Some requested criteria cannot be faithfully represented. Please rephrase using supported job-related criteria.",
            [],
        ),
        "unsupported_fractional_duration": (
            "The requested duration does not convert to an exact whole number of months. Please specify the exact number of months.",
            [],
        ),
        "ambiguous_duration_pooling": (
            "Should the required duration be met separately for each technology, or combined across them?",
            ["Assessed separately per technology", "Combined across technologies"],
        ),
        "ambiguous_negation": (
            "Could you clarify which criteria should be excluded versus simply not required?",
            [],
        ),
        "complexity_limit_exceeded": (
            "Your search exceeds the supported logic complexity limits. Please simplify it into fewer groups or alternatives.",
            [],
        ),
        "ambiguous_query": (
            "Your search is ambiguous. Please clarify your required recruitment criteria.",
            [],
        ),
    }
    return en_mapping[reason_code]


def _resolve_source_spans(original_query: str, raw_spans: list[str]) -> list[SourceSpanV2]:
    if not raw_spans:
        raise SearchPlanValidationError("Every criterion must cite at least one source span.")
    resolved: list[SourceSpanV2] = []
    seen_ranges: set[tuple[int, int]] = set()
    for raw in raw_spans:
        if not isinstance(raw, str) or not raw.strip():
            raise SearchPlanValidationError("Source span text must be non-empty.")
        idx = original_query.find(raw)
        if idx < 0:
            raise SearchPlanValidationError("A criterion source span does not appear literally in the query.")
        span_range = (idx, idx + len(raw))
        if span_range in seen_ranges:
            continue
        seen_ranges.add(span_range)
        resolved.append(SourceSpanV2(text=raw, start=idx, end=idx + len(raw)))
    if not resolved:
        raise SearchPlanValidationError("Every criterion must cite at least one unique source span.")
    return resolved


def _subject_is_grounded(original_query: str, spans: list[SourceSpanV2], subject: str, kind: str) -> bool:
    """Verify subject appears in original_query directly or via its Step 03 canonical alias."""
    folded_query = _fold_ascii(original_query)
    folded_subject = _fold_ascii(subject)
    if not folded_subject:
        return False
    if folded_subject in folded_query:
        return True

    span_text = " ".join(s.text for s in spans)
    if kind in ("skill", "experience_duration"):
        subj_key, _, _, _ = canonicalize_skill(subject)
        for token in re.findall(r"[A-Za-z0-9_+#.-]+(?:\s+[A-Za-z0-9_+#.-]+)?", span_text):
            tok_key, _, _, _ = canonicalize_skill(token)
            if tok_key == subj_key:
                return True
        for token in re.findall(r"[A-Za-z0-9_+#.-]+", span_text):
            tok_key, _, _, _ = canonicalize_skill(token)
            if tok_key == subj_key:
                return True
    elif kind == "residence":
        s_city, _, s_country, _ = canonicalize_location(subject)
        for token in re.findall(r"[A-Za-zÀ-ÿ'-]+(?:\s+[A-Za-zÀ-ÿ'-]+)?", span_text):
            t_city, _, t_country, _ = canonicalize_location(token)
            if (s_city and t_city == s_city) or (s_country and t_country == s_country):
                return True
    elif kind == "language":
        s_code, _, _, _, _, _, _ = canonicalize_language(subject, None, None)
        for token in re.findall(r"[A-Za-zÀ-ÿ'-]+(?:\s+[A-Za-zÀ-ÿ'-]+)?", span_text):
            t_code, _, _, _, _, _, _ = canonicalize_language(token, None, None)
            if t_code == s_code:
                return True
    elif kind in ("role", "education", "certification"):
        words = [w for w in re.findall(r"[a-z0-9+#]+", folded_subject) if len(w) > 2]
        if words and all(w in folded_query for w in words):
            return True
    return False


def _extract_skill_contexts_from_scopes(
    criterion: DraftCriterion,
    override_scopes: Sequence[str] | None = None,
    *,
    professional: bool = False,
) -> tuple[bool, list[str], EvidencePolicy, RetrievalMode]:
    if professional:
        return False, ["employment"], "professional_employment", "hybrid_structured_and_semantic"
    allow_declared = criterion.skill_evidence != "practical_only"
    scopes_source = (
        list(override_scopes)
        if override_scopes
        else list(criterion.activity_scopes or [])
    )
    if scopes_source and "unspecified" not in scopes_source:
        contexts: list[str] = []
        if allow_declared:
            contexts.append("declared_skill")
        for scope in scopes_source:
            if scope in ("employment", "internship", "apprenticeship", "freelance"):
                if scope not in contexts:
                    contexts.append(scope)
            elif scope.startswith("project_"):
                if "project" not in contexts:
                    contexts.append("project")
        if contexts:
            if allow_declared:
                return True, contexts, "declared_skill", "structured_only"
            policy: EvidencePolicy = (
                "professional_employment"
                if contexts == ["employment"]
                else "specific_activity_scope"
            )
            return False, contexts, policy, "hybrid_structured_and_semantic"

    if allow_declared:
        return (
            True,
            list(ALL_DECLARED_OR_PRACTICAL_SKILL_CONTEXTS),
            "declared_skill",
            "structured_only",
        )
    return (
        False,
        list(ALL_PRACTICAL_SKILL_CONTEXTS),
        "practical_activity",
        "hybrid_structured_and_semantic",
    )


def _check_explicit_scope_support(original_query: str, scopes: list[str]) -> bool:
    """Verify that every non-unspecified activity scope has explicit wording in the query."""
    for scope in scopes:
        if scope == "employment" and not _EMPLOYMENT_QUERY_RE.search(original_query):
            return False
        if scope == "internship" and not _INTERNSHIP_QUERY_RE.search(original_query):
            return False
        if scope == "apprenticeship" and not _APPRENTICESHIP_QUERY_RE.search(original_query):
            return False
        if scope == "freelance" and not _FREELANCE_QUERY_RE.search(original_query):
            return False
        if scope.startswith("project_") and not _PROJECT_QUERY_RE.search(original_query):
            return False
    return True


def _professional_skill_context(text: str) -> bool:
    return bool(_PROFESSIONAL_EXPERIENCE_RE.search(text)) and not any(
        pattern.search(text) for pattern in (
            _PROJECT_QUERY_RE, _INTERNSHIP_QUERY_RE, _APPRENTICESHIP_QUERY_RE, _FREELANCE_QUERY_RE,
        )
    )


def _has_job_location_cue(query: str, criteria: Sequence[DraftCriterion]) -> bool:
    """Disambiguate generic work-in wording when the object is a grounded technology."""
    for cue in _JOB_LOCATION_RE.finditer(query):
        if re.match(r"\b(?:travaille|works?|working)\b", cue.group(), re.I):
            tail = re.sub(r"^(?:either|soit)\s+", "", query[cue.end():].lstrip(), flags=re.I)
            technology = False
            for criterion in criteria:
                if criterion.kind not in ("skill", "experience_duration") or not criterion.subject:
                    continue
                subject = criterion.subject.strip()
                if not subject or not re.match(rf"{re.escape(subject)}(?!\w)", tail, re.I):
                    continue
                _, _, known_skill, _ = canonicalize_skill(subject)
                city, _, country, _ = canonicalize_location(subject)
                if known_skill and not country and (not city or city.startswith("raw:")):
                    technology = True
                    break
            if technology:
                continue
        return True
    return False


def _residence_markers(text: str) -> list[re.Match[str]]:
    workplaces = list(_JOB_LOCATION_RE.finditer(text))
    return [
        marker for marker in _EXPLICIT_RESIDENCE_RE.finditer(text)
        if not any(work.start() <= marker.start() < work.end() for work in workplaces)
    ]


def _location_context(query: str, subject: str) -> str | None:
    places = list(re.finditer(rf"(?<!\w){re.escape(subject)}(?!\w)", query, re.I))
    if len(places) != 1:
        return None
    prefix = re.split(r"[;,\n.]", query[:places[0].start()])[-1]
    cues = [(item.start(), "current_residence") for item in _residence_markers(prefix)]
    cues.extend((item.start(), "workplace") for item in _JOB_LOCATION_RE.finditer(prefix))
    cues.extend((item.start(), "origin") for item in _EXPLICIT_ORIGIN_RE.finditer(prefix))
    return max(cues)[1] if cues else None


def _validate_simple_coordination(
    query: str, criteria: list[DraftCriterion], required: list[PlanGroupV2],
    preferences: list[PlanGroupV2], atom_ids: dict[str, str],
) -> None:
    # Only constrain an unambiguous pair of grounded subjects. Mixed/nested clauses
    # retain the draft's branch structure rather than guessing precedence here.
    if len(criteria) != 2 or preferences:
        return
    left, right = criteria
    if left.kind != right.kind or left.kind not in ("residence", "skill") or left.negated or right.negated:
        return
    if not left.subject or not right.subject:
        return
    first, second = (rf"(?<!\w){re.escape(item.subject)}(?!\w)" for item in (left, right))
    pair = re.search(
        rf"(?:{first}\s+(?P<forward>et|and|ou|or)\s+{second}"
        rf"|{second}\s+(?P<reverse>et|and|ou|or)\s+{first})",
        query, re.I,
    )
    if not pair:
        return
    expected = (pair["forward"] or pair["reverse"]).casefold() in ("ou", "or")
    for criterion in criteria:
        singleton = {atom_ids[criterion.temp_id.strip()]}
        accepted = all(any(set(branch.all_of) <= singleton for branch in group.any_of) for group in required)
        if accepted != expected:
            raise SearchPlanValidationError("Draft group logic disagrees with the explicit AND/OR connector.")


def _build_semantic_hints(
    required_groups: list[PlanGroupV2],
    preference_groups: list[PlanGroupV2],
    atoms_by_id: dict[str, PlanAtomV2],
) -> list[SemanticHintV2]:
    """Deterministically build positive semantic hints per (group, branch) without merging ORs."""
    hints: list[SemanticHintV2] = []
    hint_idx = 1
    for group in (*required_groups, *preference_groups):
        for branch_index, branch in enumerate(group.any_of):
            parts: list[str] = []
            contributing_atoms: list[str] = []
            for atom_id in branch.all_of:
                atom = atoms_by_id[atom_id]
                if atom.polarity != "positive":
                    continue
                if atom.kind == "role" and isinstance(atom.condition, RoleConditionV2):
                    if atom.condition.match_mode == "practical_capability":
                        parts.append(atom.condition.normalized_text)
                        contributing_atoms.append(atom.id)
                elif atom.kind == "semantic_capability" and isinstance(
                    atom.condition, SemanticCapabilityConditionV2
                ):
                    parts.append(atom.condition.capability_text)
                    contributing_atoms.append(atom.id)
                elif atom.kind == "skill" and isinstance(atom.condition, SkillConditionV2):
                    label = atom.condition.display_name
                    if atom.condition.version_constraint:
                        label = f"{label} {atom.condition.version_constraint}"
                    parts.append(label)
                    contributing_atoms.append(atom.id)
                elif atom.kind == "experience_duration" and isinstance(
                    atom.condition, ExperienceDurationConditionV2
                ):
                    if atom.condition.subject_display:
                        parts.append(atom.condition.subject_display)
                        contributing_atoms.append(atom.id)
            if parts and contributing_atoms:
                hints.append(
                    SemanticHintV2(
                        id=f"h{hint_idx}",
                        text=" ".join(parts),
                        atom_ids=contributing_atoms,
                        group_id=group.id,
                        branch_index=branch_index,
                    )
                )
                hint_idx += 1
    return hints


def _infer_clarification_reason(original_query: str) -> ClarificationReasonCode:
    """Deterministically infer a safe ClarificationReasonCode when the model omits clarification."""
    if _EXPLICIT_ORIGIN_RE.search(original_query):
        return "unsupported_origin_criterion"
    if _JOB_LOCATION_RE.search(original_query):
        return "job_location_not_residence"
    if _AMBIGUOUS_FROM_RE.search(original_query):
        return "ambiguous_location_origin_vs_residence"
    if find_query_duration_mentions(original_query) and not (
        _EMPLOYMENT_QUERY_RE.search(original_query)
        or _INTERNSHIP_QUERY_RE.search(original_query)
        or _APPRENTICESHIP_QUERY_RE.search(original_query)
        or _FREELANCE_QUERY_RE.search(original_query)
        or _PROJECT_QUERY_RE.search(original_query)
    ):
        return "ambiguous_experience_scope"
    return "ambiguous_query"


def compile_search_plan(
    original_query: str,
    draft: SearchPlanDraftV2,
    *,
    planner_model: str,
    clarifications: Sequence[ClarificationAnswerV2] = (),
    force_ready: bool = False,
) -> SearchPlanV2:
    """Compile and deterministically validate an LLM SearchPlanDraftV2 into SearchPlanV2."""
    if not original_query or not original_query.strip() or len(original_query) > 1500:
        raise SearchPlanValidationError("Query must contain 1 to 1500 non-blank characters.")

    query_lang = detect_query_language(original_query, draft.query_language)
    answered_reasons: set[ClarificationReasonCode] = {c.reason_code for c in clarifications}
    allow_clarification = (not force_ready) and (len(clarifications) < MAX_CLARIFICATION_ROUNDS)
    resolved_exp_scopes = _resolve_experience_scopes_from_clarifications(clarifications)
    resolved_residence_policy = _resolve_residence_policy_from_clarifications(clarifications)

    # 1. Explicit clarification returned by the model.
    if draft.status == "needs_clarification":
        if draft.criteria or draft.required_groups or draft.preference_groups:
            raise SearchPlanValidationError("needs_clarification draft must not emit criteria or groups.")

        inferred_reason = (
            draft.clarification.reason_code
            if draft.clarification is not None
            else _infer_clarification_reason(original_query)
        )
        # Anti-loop guardrail 1: never allow re-asking an already-answered reason_code.
        if inferred_reason in answered_reasons:
            raise SearchPlanValidationError(
                f"Clarification reason '{inferred_reason}' was already answered by the recruiter; "
                "compile a ready plan using their answer."
            )
        # Anti-loop guardrail 2: enforce hard round cap / force_ready escape hatch.
        if not allow_clarification and inferred_reason not in _HARD_BLOCKING_REASONS:
            raise SearchPlanValidationError(
                "Clarification limit reached or force_ready requested; "
                "compile a ready plan using the broadest grounded interpretation."
            )

        if draft.clarification is not None and draft.clarification.question.strip():
            if _SQL_LEAK_RE.search(draft.clarification.question):
                raise SearchPlanValidationError("Clarification question must not contain SQL or schema internals.")
            _, fallback_options = _default_clarification(draft.clarification.reason_code, query_lang)
            return _build_clarification_plan(
                original_query=original_query,
                query_language=query_lang,
                planner_model=planner_model,
                reason_code=draft.clarification.reason_code,
                question=draft.clarification.question,
                options=draft.clarification.options or fallback_options,
            )

        # Model signaled needs_clarification but omitted clarification object or left question blank:
        # fall back deterministically to a safe FR/EN clarification prompt instead of failing with 502.
        provided_options = draft.clarification.options if draft.clarification is not None else []
        default_question, default_options = _default_clarification(inferred_reason, query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code=inferred_reason,
            question=default_question,
            options=provided_options or default_options,
        )

    # 2. Complexity bounds check -> graceful clarification if exceeded.
    if (
        len(draft.criteria) > MAX_ATOMS
        or len(draft.required_groups) > MAX_REQUIRED_GROUPS
        or len(draft.preference_groups) > MAX_PREFERENCE_GROUPS
        or any(len(g.any_of) > MAX_BRANCHES_PER_GROUP for g in (*draft.required_groups, *draft.preference_groups))
    ):
        q, opts = _default_clarification("complexity_limit_exceeded", query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code="complexity_limit_exceeded",
            question=q,
            options=opts,
        )

    # 3. Unsupported fragments must clarify instead of silently dropping.
    if any(frag.strip() for frag in draft.unsupported_fragments):
        q, opts = _default_clarification("unsupported_criteria", query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code="unsupported_criteria",
            question=q,
            options=opts,
        )

    # 4. Preferences-only query -> clarify for at least one mandatory criterion.
    if not draft.required_groups and draft.preference_groups:
        q, opts = _default_clarification("preferences_only", query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code="preferences_only",
            question=q,
            options=opts,
        )

    if not draft.criteria or not draft.required_groups:
        raise SearchPlanValidationError("Ready draft must contain criteria and at least one required group.")

    # 5. Deterministic global ambiguity checks on origin / job location / ambiguous 'from'.
    if (
        allow_clarification
        and "unsupported_origin_criterion" not in answered_reasons
        and _EXPLICIT_ORIGIN_RE.search(original_query)
        and not _residence_markers(original_query)
    ):
        q, opts = _default_clarification("unsupported_origin_criterion", query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code="unsupported_origin_criterion",
            question=q,
            options=opts,
        )
    if (
        allow_clarification
        and "job_location_not_residence" not in answered_reasons
        and _has_job_location_cue(original_query, draft.criteria)
        and not _residence_markers(original_query)
    ):
        q, opts = _default_clarification("job_location_not_residence", query_lang)
        return _build_clarification_plan(
            original_query=original_query,
            query_language=query_lang,
            planner_model=planner_model,
            reason_code="job_location_not_residence",
            question=q,
            options=opts,
        )

    # 6. Validate unique temp_ids and compile each criterion into a trusted PlanAtomV2.
    temp_to_atom_id: dict[str, str] = {}
    compiled_atoms: list[PlanAtomV2] = []
    shared_groups_raw: dict[str, list[tuple[str, DraftCriterion, list[SourceSpanV2]]]] = defaultdict(list)

    seen_temp_ids: set[str] = set()
    no_exp_required = has_no_experience_required_phrase(original_query)
    duration_mentions = find_query_duration_mentions(original_query)
    duration_range = find_duration_range(original_query)
    range_atom_ids: list[str] = []

    for index, criterion in enumerate(draft.criteria, start=1):
        tid = criterion.temp_id.strip()
        if not tid or tid in seen_temp_ids:
            raise SearchPlanValidationError("Draft criterion temp_ids must be unique and non-empty.")
        seen_temp_ids.add(tid)
        atom_id = f"r{index}"
        temp_to_atom_id[tid] = atom_id

        spans = _resolve_source_spans(original_query, criterion.source_spans)
        combined_span_text = " ".join(s.text for s in spans)
        spec = V9_CAPABILITY_REGISTRY[criterion.kind]
        polarity = "exclude" if criterion.negated else "positive"

        if criterion.kind == "residence":
            location_context = _location_context(original_query, criterion.subject or "")
            origin = (criterion.location_relation == "origin" or location_context == "origin"
                      or (location_context is None and _EXPLICIT_ORIGIN_RE.search(combined_span_text)))
            workplace = (criterion.location_relation in ("job_location", "workplace")
                         or location_context == "workplace"
                         or (location_context is None and _JOB_LOCATION_RE.search(combined_span_text)))
            ambiguous_from = criterion.location_relation == "ambiguous_from" or (
                location_context is None and _AMBIGUOUS_FROM_RE.search(combined_span_text)
                and not _residence_markers(combined_span_text)
            )
            if resolved_residence_policy == "ignore":
                raise SearchPlanValidationError(
                    "Recruiter explicitly chose not to filter on residence; omit the residence criterion."
                )
            if (
                allow_clarification
                and "unsupported_origin_criterion" not in answered_reasons
                and origin
            ):
                q, opts = _default_clarification("unsupported_origin_criterion", query_lang)
                return _build_clarification_plan(
                    original_query=original_query,
                    query_language=query_lang,
                    planner_model=planner_model,
                    reason_code="unsupported_origin_criterion",
                    question=q,
                    options=opts,
                )
            if (
                allow_clarification
                and "job_location_not_residence" not in answered_reasons
                and workplace
            ):
                q, opts = _default_clarification("job_location_not_residence", query_lang)
                return _build_clarification_plan(
                    original_query=original_query,
                    query_language=query_lang,
                    planner_model=planner_model,
                    reason_code="job_location_not_residence",
                    question=q,
                    options=opts,
                )
            if (
                allow_clarification
                and "ambiguous_location_origin_vs_residence" not in answered_reasons
                and ambiguous_from
            ):
                place_detail = (criterion.subject or "").strip()
                q, opts = _default_clarification(
                    "ambiguous_location_origin_vs_residence", query_lang, detail=place_detail
                )
                return _build_clarification_plan(
                    original_query=original_query,
                    query_language=query_lang,
                    planner_model=planner_model,
                    reason_code="ambiguous_location_origin_vs_residence",
                    question=q,
                    options=opts,
                )

            if (origin or workplace or ambiguous_from) and resolved_residence_policy != "require":
                raise SearchPlanValidationError("An origin, workplace or ambiguous place cannot be a residence without confirmation.")

            if not criterion.subject or not _subject_is_grounded(
                original_query, spans, criterion.subject, "residence"
            ):
                raise SearchPlanValidationError("Residence criterion requires a grounded place name.")
            city_key, city_display, country_key, country_display = canonicalize_location(
                criterion.subject
            )
            condition: AtomConditionV2 = ResidenceConditionV2(
                city_key=city_key,
                city_display=city_display,
                country_key=country_key,
                country_display=country_display,
            )
            evidence_policy: EvidencePolicy = "approved_residence"
            retrieval_mode: RetrievalMode = "structured_only"

        elif criterion.kind == "role":
            raw_role = (criterion.subject or criterion.capability_text or "").strip()
            if not raw_role or not _subject_is_grounded(original_query, spans, raw_role, "role"):
                raise SearchPlanValidationError("Role criterion requires a grounded role title or phrase.")
            if criterion.seniority_text and criterion.seniority_text not in original_query:
                if _fold_ascii(criterion.seniority_text) not in _fold_ascii(original_query):
                    raise SearchPlanValidationError("Seniority wording must be grounded in the query.")
            cleaned_role, role_family, signals = canonicalize_role(raw_role)
            if criterion.exact_title_only:
                if not _EXACT_TITLE_RE.search(original_query):
                    raise SearchPlanValidationError(
                        "exact_title_only requires explicit exact-title wording in the query."
                    )
                condition = RoleConditionV2(
                    normalized_text=cleaned_role,
                    role_family=role_family,
                    match_mode="exact_declared_title",
                    allowed_role_signals=[],
                    seniority_text=criterion.seniority_text,
                    requires_activity_evidence=False,
                )
                evidence_policy = "declared_title_exact"
                retrieval_mode = "structured_only"
            else:
                condition = RoleConditionV2(
                    normalized_text=cleaned_role,
                    role_family=role_family,
                    match_mode="practical_capability",
                    allowed_role_signals=signals,
                    seniority_text=criterion.seniority_text,
                    requires_activity_evidence=True,
                )
                evidence_policy = "practical_activity"
                retrieval_mode = "hybrid_structured_and_semantic"

        elif criterion.kind == "skill":
            if not criterion.subject or not is_skill_label(criterion.subject) or not _subject_is_grounded(
                original_query, spans, criterion.subject, "skill"
            ):
                raise SearchPlanValidationError("Skill criterion requires a grounded subject.")
            if criterion.duration_text is not None or criterion.duration_months is not None:
                raise SearchPlanValidationError(
                    "Skill criterion cannot carry duration fields; use experience_duration."
                )
            if criterion.seniority_text and _fold_ascii(criterion.seniority_text) not in _fold_ascii(
                original_query
            ):
                raise SearchPlanValidationError("Seniority wording must be grounded in the query.")
            canonical_key, display_name, known_alias, version = canonicalize_skill(
                criterion.subject, criterion.version_text
            )
            if version and version not in original_query:
                raise SearchPlanValidationError("Version constraint must appear literally in the query.")
            skill_scope_override = (
                resolved_exp_scopes
                if (
                    criterion.skill_evidence == "practical_only"
                    and resolved_exp_scopes is not None
                    and (not criterion.activity_scopes or "unspecified" in criterion.activity_scopes)
                )
                else None
            )
            allow_declared, contexts, evidence_policy, retrieval_mode = (
                _extract_skill_contexts_from_scopes(
                    criterion, override_scopes=skill_scope_override,
                    professional=_professional_skill_context(combined_span_text)
                    or _professional_skill_context(original_query),
                )
            )
            requires_verification = bool(version or criterion.seniority_text)
            if requires_verification and retrieval_mode == "structured_only":
                retrieval_mode = "structured_with_verification"
            condition = SkillConditionV2(
                canonical_key=canonical_key,
                display_name=display_name,
                known_alias=known_alias,
                allow_declared=allow_declared,
                allowed_contexts=contexts,  # type: ignore[arg-type]
                version_constraint=version,
                seniority_text=criterion.seniority_text,
                requires_verification=requires_verification,
            )

        elif criterion.kind == "experience_duration":
            if no_exp_required and has_no_experience_required_phrase(combined_span_text):
                raise SearchPlanValidationError(
                    "'No experience required' wording must not create an experience_duration criterion."
                )
            duration_source = criterion.duration_text or combined_span_text
            if criterion.duration_text and criterion.duration_text not in original_query:
                raise SearchPlanValidationError("duration_text must appear literally in the query.")
            parsed = parse_duration_phrase(
                duration_source,
                default_comparison=criterion.duration_comparison or "gte",
            )
            range_bound = None
            if duration_range and criterion.duration_comparison in ("gte", "lte"):
                bound = duration_range[0 if criterion.duration_comparison == "gte" else 1]
                if criterion.duration_months == bound and (
                    (parsed is not None and parsed.months == bound)
                    or find_duration_range(duration_source) == duration_range
                    or re.search(rf"\b{bound}\b", duration_source)
                ):
                    range_bound = bound
                    range_atom_ids.append(atom_id)
                    parsed = parse_duration_phrase(f"{bound} months", default_comparison=criterion.duration_comparison)
            if parsed is None:
                # Undated practical-experience request on a grounded skill (e.g.
                # "Next.js avec expérience pratique" after answering experience_scope):
                # deterministically downgrade to a practical skill criterion instead of failing.
                if (
                    criterion.duration_text is None
                    and criterion.duration_months is None
                    and criterion.subject
                    and _subject_is_grounded(original_query, spans, criterion.subject, "skill")
                ):
                    canonical_key, display_name, known_alias, version = canonicalize_skill(
                        criterion.subject, criterion.version_text
                    )
                    if version and version not in original_query:
                        raise SearchPlanValidationError(
                            "Version constraint must appear literally in the query."
                        )
                    effective_scopes = (
                        list(resolved_exp_scopes)
                        if resolved_exp_scopes is not None
                        else [s for s in criterion.activity_scopes if s != "unspecified"]
                    )
                    contexts: list[str] = []
                    for scope in effective_scopes:
                        if scope in ("employment", "internship", "apprenticeship", "freelance"):
                            if scope not in contexts:
                                contexts.append(scope)
                        elif scope.startswith("project_"):
                            if "project" not in contexts:
                                contexts.append("project")
                    if _professional_skill_context(combined_span_text) or _professional_skill_context(original_query):
                        contexts = ["employment"]
                    elif not contexts:
                        contexts = list(ALL_PRACTICAL_SKILL_CONTEXTS)
                    evidence_policy = (
                        "professional_employment"
                        if contexts == ["employment"]
                        else "specific_activity_scope"
                        if effective_scopes
                        else "practical_activity"
                    )
                    retrieval_mode = "hybrid_structured_and_semantic"
                    condition = SkillConditionV2(
                        canonical_key=canonical_key,
                        display_name=display_name,
                        known_alias=known_alias,
                        allow_declared=False,
                        allowed_contexts=contexts,  # type: ignore[arg-type]
                        version_constraint=version,
                        seniority_text=criterion.seniority_text,
                        requires_verification=bool(version or criterion.seniority_text),
                    )
                    effective_kind = "skill"
                    effective_v9_target = "cv_skill_occurrences"
                    atom = PlanAtomV2(
                        id=atom_id,
                        kind=effective_kind,  # type: ignore[arg-type]
                        polarity=polarity,  # type: ignore[arg-type]
                        source_spans=spans,
                        evidence_policy=evidence_policy,
                        retrieval_mode=retrieval_mode,
                        v9_target=effective_v9_target,  # type: ignore[arg-type]
                        condition=condition,
                    )
                    compiled_atoms.append(atom)
                    if criterion.shared_activity_group and criterion.shared_activity_group.strip():
                        shared_groups_raw[criterion.shared_activity_group.strip()].append(
                            (atom_id, criterion, spans)
                        )
                    continue
                raise SearchPlanValidationError(
                    "Experience duration criterion requires an explicit grounded duration phrase."
                )
            if not parsed.exact or parsed.months is None:
                q, opts = _default_clarification("unsupported_fractional_duration", query_lang)
                return _build_clarification_plan(
                    original_query=original_query,
                    query_language=query_lang,
                    planner_model=planner_model,
                    reason_code="unsupported_fractional_duration",
                    question=q,
                    options=opts,
                )
            if criterion.duration_months is not None and criterion.duration_months != parsed.months:
                raise SearchPlanValidationError(
                    "Draft duration_months disagrees with deterministic duration parsing."
                )

            explicit_comp = None if range_bound is not None else (
                detect_comparator(duration_source, default=None)
                or detect_comparator(combined_span_text, default=None)
                or (detect_comparator(original_query, default=None) if len(duration_mentions) == 1 else None)
            )
            if explicit_comp and criterion.duration_comparison not in (None, explicit_comp):
                raise SearchPlanValidationError("Draft duration comparator disagrees with the source wording.")
            resolved_comp = explicit_comp or parsed.comparison

            # Verify explicit activity scope (ambiguity like "2 ans de Java" must clarify unless answered/forced!).
            scopes = list(criterion.activity_scopes)
            if resolved_exp_scopes is not None and (
                not scopes or "unspecified" in scopes or "ambiguous_experience_scope" in answered_reasons
            ):
                scopes = list(resolved_exp_scopes)
            elif not scopes or "unspecified" in scopes or not _check_explicit_scope_support(
                original_query, scopes
            ):
                if not allow_clarification:
                    scopes = list(_BROAD_EXPERIENCE_SCOPES)
                else:
                    detail = combined_span_text.strip()
                    q, opts = _default_clarification(
                        "ambiguous_experience_scope", query_lang, detail=detail
                    )
                    return _build_clarification_plan(
                        original_query=original_query,
                        query_language=query_lang,
                        planner_model=planner_model,
                        reason_code="ambiguous_experience_scope",
                        question=q,
                        options=opts,
                    )

            allowed_rels: list[str] = []
            allowed_projs: list[str] = []
            for scope in scopes:
                if scope in ("employment", "internship", "apprenticeship", "freelance"):
                    if scope not in allowed_rels:
                        allowed_rels.append(scope)
                elif scope == "project_academic":
                    if "academic" not in allowed_projs:
                        allowed_projs.append("academic")
                elif scope == "project_personal":
                    if "personal" not in allowed_projs:
                        allowed_projs.append("personal")
                elif scope == "project_open_source":
                    if "open_source" not in allowed_projs:
                        allowed_projs.append("open_source")
                elif scope == "project_professional":
                    if "professional" not in allowed_projs:
                        allowed_projs.append("professional")
                elif scope == "project_any":
                    for cat in ALL_PROJECT_CATEGORIES:
                        if cat not in allowed_projs:
                            allowed_projs.append(cat)

            subject_key: str | None = None
            subject_display: str | None = None
            subject_known: bool | None = None
            if criterion.subject is not None and criterion.subject.strip():
                if not _subject_is_grounded(
                    original_query, spans, criterion.subject, "experience_duration"
                ):
                    raise SearchPlanValidationError(
                        "Experience duration subject must be grounded in the query."
                    )
                subject_key, subject_display, subject_known, _ = canonicalize_skill(
                    criterion.subject, criterion.version_text
                )

            condition = ExperienceDurationConditionV2(
                subject_skill_key=subject_key,
                subject_display=subject_display,
                subject_known_alias=subject_known,
                comparison=resolved_comp,
                months=parsed.months,
                allowed_relationships=allowed_rels,  # type: ignore[arg-type]
                allowed_project_categories=allowed_projs,  # type: ignore[arg-type]
                exclude_ambiguous_unknown=True,
                activity_window_note="associated_activity_window",
            )
            evidence_policy = (
                "professional_employment"
                if allowed_rels == ["employment"] and not allowed_projs
                else "specific_activity_scope"
            )
            retrieval_mode = "structured_with_verification"

        elif criterion.kind == "language":
            if not criterion.subject or not _subject_is_grounded(
                original_query, spans, criterion.subject, "language"
            ):
                raise SearchPlanValidationError("Language criterion requires a grounded language name.")
            raw_level = criterion.language_level_raw
            if raw_level is not None and raw_level.strip():
                cefr_match = _CEFR_TOKEN_RE.search(raw_level)
                if cefr_match:
                    token = cefr_match.group(1).upper()
                    if not re.search(rf"(?<![A-Za-z0-9]){re.escape(token)}(?![A-Za-z0-9])", original_query, re.I):
                        raise SearchPlanValidationError(
                            "Explicit CEFR level must appear literally in the query; do not convert descriptive fluency."
                        )
                elif _fold_ascii(raw_level) not in _fold_ascii(original_query):
                    raise SearchPlanValidationError("Language proficiency text must be grounded in the query.")
            (
                code,
                display_name,
                known_code,
                cefr_level,
                cefr_comp,
                ordered_cefr,
                descriptive,
            ) = canonicalize_language(criterion.subject, raw_level, criterion.language_comparison)
            condition = LanguageConditionV2(
                language_code=code,
                display_name=display_name,
                known_code=known_code,
                cefr_level=cefr_level,
                cefr_comparison=cefr_comp,  # type: ignore[arg-type]
                ordered_allowed_cefr=ordered_cefr,
                descriptive_level=descriptive,
            )
            evidence_policy = "explicit_language"
            retrieval_mode = (
                "structured_only" if cefr_level is not None or descriptive is None else "structured_with_verification"
            )

        elif criterion.kind == "education":
            raw_qual = (criterion.subject or "").strip()
            if not raw_qual or not _subject_is_grounded(original_query, spans, raw_qual, "education"):
                raise SearchPlanValidationError("Education criterion requires a grounded qualification.")
            qual_label = canonicalize_education(raw_qual)
            field_text = criterion.capability_text.strip() if criterion.capability_text else None
            if field_text and _fold_ascii(field_text) not in _fold_ascii(original_query):
                raise SearchPlanValidationError("Education field_text must be grounded in the query.")
            condition = EducationConditionV2(
                qualification_label=qual_label,
                field_text=field_text,
            )
            evidence_policy = "credential"
            retrieval_mode = "structured_with_verification"

        elif criterion.kind == "certification":
            raw_cert = (criterion.subject or "").strip()
            if not raw_cert or not _subject_is_grounded(original_query, spans, raw_cert, "certification"):
                raise SearchPlanValidationError("Certification criterion requires a grounded credential name.")
            condition = CertificationConditionV2(
                certification_label=canonicalize_certification(raw_cert),
            )
            evidence_policy = "credential"
            retrieval_mode = "structured_with_verification"

        elif criterion.kind == "semantic_capability":
            cap_text = (criterion.capability_text or criterion.subject or "").strip()
            if not cap_text:
                raise SearchPlanValidationError("Semantic capability requires non-empty capability_text.")
            if _fold_ascii(cap_text) not in _fold_ascii(original_query) and _fold_ascii(cap_text) not in _fold_ascii(
                combined_span_text
            ):
                # Keep capability_text strictly grounded in the cited spans.
                cap_text = combined_span_text
            condition = SemanticCapabilityConditionV2(
                capability_text=cap_text,
                seniority_text=criterion.seniority_text,
            )
            evidence_policy = "semantic_passage"
            retrieval_mode = "semantic_and_verification"

        else:  # pragma: no cover - guarded by Pydantic Literal
            raise SearchPlanValidationError(f"Unsupported criterion kind: {criterion.kind}")

        atom = PlanAtomV2(
            id=atom_id,
            kind=criterion.kind,
            polarity=polarity,  # type: ignore[arg-type]
            source_spans=spans,
            evidence_policy=evidence_policy,
            retrieval_mode=retrieval_mode,
            v9_target=spec.v9_target,  # type: ignore[arg-type]
            condition=condition,
        )
        compiled_atoms.append(atom)

        if criterion.shared_activity_group and criterion.shared_activity_group.strip():
            shared_groups_raw[criterion.shared_activity_group.strip()].append(
                (atom_id, criterion, spans)
            )

    # 7. Check that no explicit query duration was silently dropped.
    if duration_mentions and not any(atom.kind == "experience_duration" for atom in compiled_atoms):
        raise SearchPlanValidationError(
            "Query states an explicit experience duration that is missing from compiled criteria."
        )

    # 8. Check explicit exclusions were not silently dropped or inverted.
    if _EXCLUSION_PHRASE_RE.search(original_query) and not any(
        atom.polarity == "exclude" for atom in compiled_atoms
    ):
        raise SearchPlanValidationError(
            "Query states an explicit exclusion that was dropped or converted to a positive criterion."
        )

    # 9. Compile required and preference groups with full reference and deduplication checks.
    def _compile_groups(groups: list[DraftGroup], prefix: str) -> list[PlanGroupV2]:
        compiled: list[PlanGroupV2] = []
        for idx, group in enumerate(groups, start=1):
            if not group.any_of:
                raise SearchPlanValidationError("Every logical group must contain at least one branch.")
            branches: list[PlanBranchV2] = []
            for branch in group.any_of:
                if not branch.all_of:
                    raise SearchPlanValidationError("Every branch must reference at least one criterion.")
                mapped: list[str] = []
                for tid in branch.all_of:
                    if tid not in temp_to_atom_id:
                        raise SearchPlanValidationError(f"Branch references unknown criterion ID: {tid}")
                    aid = temp_to_atom_id[tid]
                    if aid in mapped:
                        raise SearchPlanValidationError("Duplicate criterion reference inside one branch.")
                    mapped.append(aid)
                branches.append(PlanBranchV2(all_of=mapped))
            compiled.append(PlanGroupV2(id=f"{prefix}{idx}", any_of=branches))
        return compiled

    req_groups = _compile_groups(draft.required_groups, "g")
    pref_groups = _compile_groups(draft.preference_groups, "p")
    _validate_simple_coordination(original_query, draft.criteria, req_groups, pref_groups, temp_to_atom_id)

    # 10. Check all compiled atoms are reachable and detect contradictory durations (e.g. Q35).
    atoms_by_id = {atom.id: atom for atom in compiled_atoms}
    referenced: set[str] = set()
    for group in (*req_groups, *pref_groups):
        for branch in group.any_of:
            referenced.update(branch.all_of)
            # Check within-branch contradictions (positive + exclude on same skill key, or conflicting durations).
            branch_atoms = [atoms_by_id[aid] for aid in branch.all_of]
            pos_skills = {
                a.condition.canonical_key
                for a in branch_atoms
                if a.polarity == "positive" and isinstance(a.condition, SkillConditionV2)
            }
            exc_skills = {
                a.condition.canonical_key
                for a in branch_atoms
                if a.polarity == "exclude" and isinstance(a.condition, SkillConditionV2)
            }
            if pos_skills & exc_skills:
                q, opts = _default_clarification("conflicting_constraints", query_lang)
                return _build_clarification_plan(
                    original_query=original_query,
                    query_language=query_lang,
                    planner_model=planner_model,
                    reason_code="conflicting_constraints",
                    question=q,
                    options=opts,
                )

    if referenced != set(atoms_by_id):
        raise SearchPlanValidationError("Draft contains unreachable criteria not referenced by any group.")

    if duration_range:
        range_ids = set(range_atom_ids)
        mandatory = {aid for group in req_groups for aid in set.intersection(
            *(set(branch.all_of) for branch in group.any_of)
        )}
        branches_with_bounds = [
            set(branch.all_of) for group in (*req_groups, *pref_groups) for branch in group.any_of
            if range_ids.intersection(branch.all_of)
        ]
        bound_together = range_ids <= mandatory or (
            branches_with_bounds and all(range_ids <= branch for branch in branches_with_bounds)
        )
        ranged = [atoms_by_id[aid].condition for aid in range_ids] if bound_together else []
        if len(ranged) != 2 or not all(isinstance(c, ExperienceDurationConditionV2) for c in ranged):
            raise SearchPlanValidationError("An explicit duration range requires both bounds together.")
        lower, upper = sorted(ranged, key=lambda item: item.comparison)
        if (lower.comparison != "gte" or upper.comparison != "lte"
                or lower.subject_skill_key != upper.subject_skill_key
                or lower.allowed_relationships != upper.allowed_relationships
                or lower.allowed_project_categories != upper.allowed_project_categories):
            raise SearchPlanValidationError("Duration range bounds must constrain the same subject and activity scope.")

    # Check conflicting duration bounds across mandatory single-branch groups (conjunction) and within each branch.
    mandatory_conjunction_durations: dict[
        tuple[str | None, tuple[str, ...], tuple[str, ...]],
        list[tuple[DurationComparator, int]],
    ] = defaultdict(list)
    for group in req_groups:
        if len(group.any_of) == 1:
            for aid in group.any_of[0].all_of:
                atom = atoms_by_id[aid]
                if isinstance(atom.condition, ExperienceDurationConditionV2):
                    key = (
                        atom.condition.subject_skill_key,
                        tuple(atom.condition.allowed_relationships),
                        tuple(atom.condition.allowed_project_categories),
                    )
                    mandatory_conjunction_durations[key].append(
                        (atom.condition.comparison, atom.condition.months)
                    )
        for branch in group.any_of:
            branch_durations: dict[
                tuple[str | None, tuple[str, ...], tuple[str, ...]],
                list[tuple[DurationComparator, int]],
            ] = defaultdict(list)
            for aid in branch.all_of:
                atom = atoms_by_id[aid]
                if isinstance(atom.condition, ExperienceDurationConditionV2):
                    key = (
                        atom.condition.subject_skill_key,
                        tuple(atom.condition.allowed_relationships),
                        tuple(atom.condition.allowed_project_categories),
                    )
                    branch_durations[key].append((atom.condition.comparison, atom.condition.months))
            for bounds in branch_durations.values():
                if has_conflicting_duration_bounds(bounds):
                    q, opts = _default_clarification("conflicting_constraints", query_lang)
                    return _build_clarification_plan(
                        original_query=original_query,
                        query_language=query_lang,
                        planner_model=planner_model,
                        reason_code="conflicting_constraints",
                        question=q,
                        options=opts,
                    )

    for bounds in mandatory_conjunction_durations.values():
        if has_conflicting_duration_bounds(bounds):
            q, opts = _default_clarification("conflicting_constraints", query_lang)
            return _build_clarification_plan(
                original_query=original_query,
                query_language=query_lang,
                planner_model=planner_model,
                reason_code="conflicting_constraints",
                question=q,
                options=opts,
            )

    # 11. Build shared activity constraints (e.g. Q38 "sur un même projet").
    shared_constraints: list[SharedActivityConstraintV2] = []
    same_activity = next(
        (match for match in _SAME_ACTIVITY_RE.finditer(original_query)
         if not _OPTIONAL_ACTIVITY_LINK_RE.search(original_query[:match.start()])),
        None,
    )
    bound_groups = shared_groups_raw.values() if same_activity else ()
    for sa_idx, entries in enumerate(bound_groups, start=1):
        if len(entries) < 2:
            raise SearchPlanValidationError(
                "shared_activity_group must bind at least two distinct criteria."
            )
        atom_ids_sa = [aid for aid, _, _ in entries]
        if not any(set(atom_ids_sa) <= set(branch.all_of)
                   for group in (*req_groups, *pref_groups) for branch in group.any_of):
            raise SearchPlanValidationError("A shared activity can only bind criteria in one conjunctive branch.")
        kinds: list[str] = []
        all_spans: list[SourceSpanV2] = []
        seen_span_pos: set[tuple[int, int]] = set()
        for aid, crit, spans in entries:
            atom = atoms_by_id[aid]
            if atom.kind not in ("skill", "experience_duration"):
                raise SearchPlanValidationError(
                    "shared_activity_group only supports skill and experience_duration criteria."
                )
            for scope in crit.activity_scopes:
                if scope.startswith("project_") and "project" not in kinds:
                    kinds.append("project")
                elif scope in ("employment", "internship", "apprenticeship", "freelance") and "experience" not in kinds:
                    kinds.append("experience")
            for span in spans:
                pos = (span.start, span.end)
                if pos not in seen_span_pos:
                    seen_span_pos.add(pos)
                    all_spans.append(span)
        if not kinds:
            kinds = ["experience", "project"]
        if same_activity and (same_activity["fr_project"] or same_activity["en_project"]):
            kinds = ["project"]
        elif same_activity and (same_activity["fr_job"] or same_activity["en_job"]):
            kinds = ["experience"]
        if same_activity:
            anchor = SourceSpanV2(text=same_activity[0], start=same_activity.start(), end=same_activity.end())
            all_spans = [anchor] + [span for span in all_spans if span != anchor]
        shared_constraints.append(
            SharedActivityConstraintV2(
                id=f"sa{sa_idx}",
                atom_ids=atom_ids_sa,
                allowed_activity_kinds=kinds,  # type: ignore[arg-type]
                source_spans=all_spans[:8],
            )
        )

    if same_activity and not shared_constraints:
        raise SearchPlanValidationError(
            "Query states an explicit same-activity constraint that was not bound across criteria."
        )

    # 12. Deterministic semantic hints (per group branch, positive atoms only, zero Qwen calls).
    semantic_hints = _build_semantic_hints(req_groups, pref_groups, atoms_by_id)

    return SearchPlanV2(
        schema_version=SEARCH_PLAN_SCHEMA_VERSION,
        planner_model=planner_model,
        prompt_version=SEARCH_V2_PROMPT_VERSION,
        normalization_rules_version=NORMALIZATION_RULES_VERSION,
        query_language=query_lang,
        original_query=original_query,
        status="ready",
        clarification=None,
        required_groups=req_groups,
        preference_groups=pref_groups,
        atoms=compiled_atoms,
        shared_activity_constraints=shared_constraints,
        semantic_hints=semantic_hints,
    )
