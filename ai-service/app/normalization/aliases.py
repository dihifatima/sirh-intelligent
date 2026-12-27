"""Versioned, reviewable alias maps and conservative entity normalizers for STEP 03."""

from __future__ import annotations

import json
import re
import unicodedata
from pathlib import Path

from .models import (
    CefrLevel,
    ContractType,
    EmploymentRelationship,
    EvidenceRef,
    ProjectCategory,
    RoleSignal,
    SkillClaimFlag,
    WorkSchedule,
)

_SKILL_ALIASES_PATH = Path(__file__).resolve().parent / "data" / "skill_aliases_v1.json"


def _load_skill_aliases() -> dict[str, tuple[str, str]]:
    raw: dict[str, list[str]] = json.loads(_SKILL_ALIASES_PATH.read_text(encoding="utf-8"))
    return {key: (pair[0], pair[1]) for key, pair in raw.items()}


# Exact lookup keys preserve punctuation (+, #, ., /, -) so Java != JavaScript,
# C != C++ != C#, .NET != ASP.NET Core, SQL != PostgreSQL, React != React Native,
# and Spring != Spring Boot.
SKILL_ALIASES: dict[str, tuple[str, str]] = _load_skill_aliases()

_PROTECTED_SLASH_TOKENS: frozenset[str] = frozenset(
    {
        "ci/cd",
        "pl/sql",
        "tcp/ip",
        "ui/ux",
        "i/o",
        "b2b/b2c",
        "agile/scrum",
    }
)

CITY_ALIASES: dict[str, tuple[str, str]] = {
    "marrakech": ("marrakech", "Marrakech"),
    "marrakesh": ("marrakech", "Marrakech"),
    "marrackech": ("marrakech", "Marrakech"),
    "casablanca": ("casablanca", "Casablanca"),
    "rabat": ("rabat", "Rabat"),
    "tanger": ("tangier", "Tanger"),
    "tangier": ("tangier", "Tanger"),
    "fes": ("fez", "Fès"),
    "fez": ("fez", "Fès"),
    "agadir": ("agadir", "Agadir"),
    "meknes": ("meknes", "Meknès"),
    "oujda": ("oujda", "Oujda"),
    "kenitra": ("kenitra", "Kénitra"),
    "tetouan": ("tetouan", "Tétouan"),
    "paris": ("paris", "Paris"),
    "lyon": ("lyon", "Lyon"),
    "montreal": ("montreal", "Montréal"),
}

COUNTRY_ALIASES: dict[str, tuple[str, str]] = {
    "maroc": ("MA", "Maroc"),
    "morocco": ("MA", "Maroc"),
    "france": ("FR", "France"),
    "canada": ("CA", "Canada"),
    "espagne": ("ES", "Espagne"),
    "spain": ("ES", "Espagne"),
    "belgique": ("BE", "Belgique"),
    "belgium": ("BE", "Belgique"),
    "suisse": ("CH", "Suisse"),
    "switzerland": ("CH", "Suisse"),
}

LANGUAGE_ALIASES: dict[str, tuple[str, str]] = {
    "francais": ("fr", "Français"),
    "french": ("fr", "Français"),
    "anglais": ("en", "Anglais"),
    "english": ("en", "Anglais"),
    "arabe": ("ar", "Arabe"),
    "arabic": ("ar", "Arabe"),
    "darija": ("ary", "Darija"),
    "arabe marocain": ("ary", "Darija"),
    "moroccan arabic": ("ary", "Darija"),
    "espagnol": ("es", "Espagnol"),
    "spanish": ("es", "Espagnol"),
    "allemand": ("de", "Allemand"),
    "german": ("de", "Allemand"),
    "italien": ("it", "Italien"),
    "italian": ("it", "Italien"),
    "amazigh": ("zgh", "Amazigh"),
    "tamazight": ("zgh", "Amazigh"),
}

_INTERNSHIP_RE = re.compile(r"\b(?:stage|stagiaire|intern|internship)\b", re.I)
_APPRENTICESHIP_RE = re.compile(
    r"\b(?:alternance|alternante?|apprentissage|apprentie?|apprentice|apprenticeship)\b",
    re.I,
)
_FREELANCE_RE = re.compile(
    r"\b(?:freelance|freelancer|ind[ée]pendante?|auto[- ]entrepreneur)\b",
    re.I,
)
_EMPLOYMENT_RE = re.compile(
    r"\b(?:cdi|cdd|salari[ée]e?|employ[ée]e?|emploi|permanent|fixed[- ]term)\b",
    re.I,
)

_CONTRACT_CDI_RE = re.compile(r"\bcdi\b", re.I)
_CONTRACT_CDD_RE = re.compile(r"\bcdd\b", re.I)
_CONTRACT_PERMANENT_RE = re.compile(r"\bpermanent\b", re.I)
_CONTRACT_FIXED_TERM_RE = re.compile(r"\bfixed[- ]term\b", re.I)

_FULL_TIME_RE = re.compile(r"\b(?:temps\s+plein|full[- ]time)\b", re.I)
_PART_TIME_RE = re.compile(r"\b(?:temps\s+partiel|part[- ]time)\b", re.I)

_PROJ_ACADEMIC_RE = re.compile(
    r"\b(?:acad[ée]mique|academic|universitaire|university|school|[ée]cole|coursework|pfe|pfa)\b",
    re.I,
)
_PROJ_PERSONAL_RE = re.compile(r"\b(?:personnel(?:le)?|personal|side\s+project|hobby)\b", re.I)
_PROJ_OSS_RE = re.compile(r"\b(?:open[- ]source|oss)\b", re.I)
_PROJ_PROF_RE = re.compile(r"\b(?:professionnel(?:le)?|professional|client|commercial)\b", re.I)

_CEFR_RE = re.compile(r"(?<![A-Za-z0-9])([ABC][12])(?![A-Za-z0-9])", re.I)

_NEGATED_SKILL_RE = re.compile(
    r"\b(?:no\s+experience|not\s+experienced|never\s+used|without\s+experience|"
    r"sans\s+exp[ée]rience|pas\s+d['’]exp[ée]rience|aucune\s+ma[îi]trise|non\s+ma[îi]tris[ée]e?)\b",
    re.I,
)
_DIRECT_NEGATION_RE = re.compile(r"^(?:sans|without)\s+(.+)$", re.I)
_ASPIRATIONAL_SKILL_RE = re.compile(
    r"\b(?:en\s+cours\s+d['’]apprentissage|en\s+formation|formation|learning|"
    r"aspiring|want\s+to\s+learn|souhaite\s+apprendre|notions)\b",
    re.I,
)

_EDUCATION_LABELS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"\b(?:dipl[ôo]me\s+d['’]ing[ée]nieur|cycle\s+d['’]ing[ée]nieur)\b", re.I), "Diplôme d'ingénieur"),
    (re.compile(r"\bmaster\b", re.I), "Master"),
    (re.compile(r"\blicence\b", re.I), "Licence"),
    (re.compile(r"\bbachelor\b", re.I), "Bachelor"),
    (re.compile(r"\btechnicien\s+sp[ée]cialis[ée]\b", re.I), "Technicien Spécialisé"),
    (re.compile(r"\bdut\b", re.I), "DUT"),
    (re.compile(r"\bbts\b", re.I), "BTS"),
]


def _collapse_ws(text: str) -> str:
    return re.sub(r"\s+", " ", text.strip())


def _fold_ascii(text: str) -> str:
    normalized = unicodedata.normalize("NFKD", _collapse_ws(text))
    stripped = "".join(ch for ch in normalized if not unicodedata.combining(ch))
    return stripped.casefold()


_TRAILING_ASPIRATIONAL_PAREN_RE = re.compile(
    r"\s*\([^)]*(?:en\s+cours\s+d['’]apprentissage|en\s+formation|formation|learning|"
    r"aspiring|want\s+to\s+learn|souhaite\s+apprendre|notions)[^)]*\)\s*$",
    re.I,
)
_URL_PREFIX_RE = re.compile(r"^(?:https?|ftp)\s*:", re.I)


def strip_aspirational_qualifier(raw: str) -> str:
    """Strip a trailing aspirational/training parenthetical for canonical lookup only."""
    stripped = _TRAILING_ASPIRATIONAL_PAREN_RE.sub("", _collapse_ws(raw)).strip()
    return stripped or _collapse_ws(raw)


def _split_outside_parens(text: str, delimiters: str = ",;·•|") -> list[str]:
    parts: list[str] = []
    buf: list[str] = []
    depth = 0
    for ch in text:
        if ch == "(":
            depth += 1
            buf.append(ch)
        elif ch == ")":
            depth = max(0, depth - 1)
            buf.append(ch)
        elif depth == 0 and ch in delimiters:
            chunk = _collapse_ws("".join(buf))
            if chunk:
                parts.append(chunk)
            buf = []
        else:
            buf.append(ch)
    tail = _collapse_ws("".join(buf))
    if tail:
        parts.append(tail)
    return parts


def _split_paired_slash(token: str) -> list[str]:
    """Split paired technologies like 'Vue.js / Nuxt.js' or 'OpenAPI/YAML' safely."""
    base_for_check = strip_aspirational_qualifier(token).casefold()
    if "/" not in token or base_for_check in _PROTECTED_SLASH_TOKENS:
        return [token]
    # Do not split slashes inside parentheses.
    parts: list[str] = []
    buf: list[str] = []
    depth = 0
    for ch in token:
        if ch == "(":
            depth += 1
            buf.append(ch)
        elif ch == ")":
            depth = max(0, depth - 1)
            buf.append(ch)
        elif depth == 0 and ch == "/":
            piece = _collapse_ws("".join(buf))
            if piece:
                parts.append(piece)
            buf = []
        else:
            buf.append(ch)
    tail = _collapse_ws("".join(buf))
    if tail:
        parts.append(tail)
    return parts if len(parts) > 1 else [token]


def expand_skill_tokens(raw: str, *, strip_category_prefix: bool = False) -> list[str]:
    """Deterministically expand grouped skill lines or slash-paired tokens into atomic items."""
    text = _collapse_ws(raw)
    if not text:
        return []
    if strip_category_prefix and ":" in text and not _URL_PREFIX_RE.match(text):
        _, remainder = text.split(":", 1)
        if remainder.strip():
            text = _collapse_ws(remainder)

    tokens: list[str] = []
    for item in _split_outside_parens(text):
        # Strip trailing sentence period (e.g. "PL/SQL.") without breaking ".NET" or "Node.js".
        cleaned = item[:-1].rstrip() if item.endswith(".") and len(item) > 1 else item
        if not cleaned:
            continue
        for sub in _split_paired_slash(cleaned):
            sub_clean = sub[:-1].rstrip() if sub.endswith(".") and len(sub) > 1 else sub
            if is_skill_label(sub_clean):
                tokens.append(sub_clean)
    return tokens


def is_skill_label(raw: str) -> bool:
    """Reject standalone numbers, versions and punctuation, preserving named technologies."""
    text = _collapse_ws(strip_aspirational_qualifier(raw))
    return any(char.isalpha() for char in text) and not re.fullmatch(
        r"(?:v(?:ersion)?\s*)\d+(?:[.,_-]\d+)*[.+]?", text, re.I
    )


def split_skill_and_version(raw: str) -> tuple[str, str | None]:
    text = _collapse_ws(raw).rstrip(".").rstrip()
    if text.casefold() not in SKILL_ALIASES:
        match = re.fullmatch(r"(.+?)\s+(\d+(?:\.\d+)*)(?:\+)?", text)
        if match and match[1].casefold() in SKILL_ALIASES:
            return match[1], match[2]
    return text, None


def normalize_skill_name(raw: str) -> tuple[str, str, bool]:
    """Return ``(canonical_key, display_name, known_alias)`` preserving punctuation."""
    cleaned, _ = split_skill_and_version(raw)
    lookup = cleaned.casefold()
    if lookup in SKILL_ALIASES:
        key, display = SKILL_ALIASES[lookup]
        return key, display, True
    return f"raw:{lookup}", cleaned, False


def detect_skill_claim_flag(raw_fact: str, block_text: str | None = None) -> SkillClaimFlag | None:
    """Detect explicitly negated or aspirational/training skill mentions conservatively."""
    if _NEGATED_SKILL_RE.search(raw_fact) or _DIRECT_NEGATION_RE.match(raw_fact):
        return "negated"
    if _ASPIRATIONAL_SKILL_RE.search(raw_fact):
        return "aspirational_or_learning"
    if block_text:
        direct_negation = re.compile(rf"\b(?:sans|without)\s+{re.escape(raw_fact)}(?![\w+#])", re.I)
        if direct_negation.search(block_text):
            return "negated"
        for clause in re.split(r"[\n;.|—–]+", block_text):
            if raw_fact not in clause:
                continue
            if _NEGATED_SKILL_RE.search(clause):
                return "negated"
            # Bound aspirational/training checks to the specific comma-delimited item
            # so "CI/CD (formation)" never bleeds into neighboring items like "Docker".
            for item in clause.split(","):
                if raw_fact in item and _ASPIRATIONAL_SKILL_RE.search(item):
                    return "aspirational_or_learning"
    return None


def strip_direct_skill_negation(raw: str) -> str:
    match = _DIRECT_NEGATION_RE.match(raw)
    if match and not _NEGATED_SKILL_RE.search(raw):
        return match[1]
    return raw


def normalize_employment_signals(
    employment_type_raw: str | None,
    position_raw: str | None,
) -> tuple[EmploymentRelationship, ContractType | None, WorkSchedule | None, list[str]]:
    """Classify relationship, contract type, and schedule with word-boundary matching.

    A plain job title alone never proves paid or full-time employment.
    """
    issue_codes: list[str] = []
    combined = " ".join(part for part in (employment_type_raw, position_raw) if part)

    relationships: set[EmploymentRelationship] = set()
    if combined:
        if _INTERNSHIP_RE.search(combined):
            relationships.add("internship")
        if _APPRENTICESHIP_RE.search(combined):
            relationships.add("apprenticeship")
        if _FREELANCE_RE.search(combined):
            relationships.add("freelance")
        if _EMPLOYMENT_RE.search(combined):
            relationships.add("employment")

    if len(relationships) == 1:
        relationship: EmploymentRelationship = next(iter(relationships))
    elif len(relationships) > 1:
        relationship = "unknown"
        issue_codes.append("conflicting_employment_relationship")
    else:
        relationship = "unknown"

    contracts: set[ContractType] = set()
    if combined:
        if _CONTRACT_CDI_RE.search(combined):
            contracts.add("cdi")
        if _CONTRACT_CDD_RE.search(combined):
            contracts.add("cdd")
        if _CONTRACT_PERMANENT_RE.search(combined):
            contracts.add("permanent")
        if _CONTRACT_FIXED_TERM_RE.search(combined):
            contracts.add("fixed_term")

    if len(contracts) == 1:
        contract_type: ContractType | None = next(iter(contracts))
    elif len(contracts) > 1:
        contract_type = None
        issue_codes.append("conflicting_contract_type")
    else:
        contract_type = None

    schedules: set[WorkSchedule] = set()
    if combined:
        if _FULL_TIME_RE.search(combined):
            schedules.add("full_time")
        if _PART_TIME_RE.search(combined):
            schedules.add("part_time")

    if len(schedules) == 1:
        work_schedule: WorkSchedule | None = next(iter(schedules))
    elif len(schedules) > 1:
        work_schedule = None
        issue_codes.append("conflicting_work_schedule")
    else:
        work_schedule = None

    return relationship, contract_type, work_schedule, issue_codes


def normalize_project_category(project_type_raw: str | None) -> tuple[ProjectCategory, list[str]]:
    """Classify explicit project category conservatively."""
    if not project_type_raw:
        return "unknown", []
    matches: set[ProjectCategory] = set()
    if _PROJ_ACADEMIC_RE.search(project_type_raw):
        matches.add("academic")
    if _PROJ_PERSONAL_RE.search(project_type_raw):
        matches.add("personal")
    if _PROJ_OSS_RE.search(project_type_raw):
        matches.add("open_source")
    if _PROJ_PROF_RE.search(project_type_raw):
        matches.add("professional")
    if len(matches) == 1:
        return next(iter(matches)), []
    if len(matches) > 1:
        return "unknown", ["conflicting_project_category"]
    return "unknown", []


def normalize_city_name(raw: str) -> tuple[str, str]:
    """Normalize unambiguous city variants while preserving unknown cities cleanly."""
    cleaned = _collapse_ws(raw)
    folded = _fold_ascii(cleaned)
    if folded in CITY_ALIASES:
        return CITY_ALIASES[folded]
    return f"raw:{folded}", cleaned


def normalize_country_name(raw: str) -> tuple[str, str]:
    cleaned = _collapse_ws(raw)
    folded = _fold_ascii(cleaned)
    if folded in COUNTRY_ALIASES:
        return COUNTRY_ALIASES[folded]
    return f"raw:{folded}", cleaned


def normalize_language_name(raw: str) -> tuple[str, str, bool]:
    cleaned = _collapse_ws(raw)
    folded = _fold_ascii(cleaned)
    if folded in LANGUAGE_ALIASES:
        code, display = LANGUAGE_ALIASES[folded]
        return code, display, True
    return f"raw:{folded}", cleaned, False


def normalize_language_proficiency(raw: str | None) -> tuple[CefrLevel | None, str | None]:
    """Parse only explicit CEFR A1-C2 tokens; keep descriptive words as descriptive text."""
    if raw is None or not raw.strip():
        return None, None
    cleaned = _collapse_ws(raw)
    match = _CEFR_RE.search(cleaned)
    if match:
        level = match.group(1).upper()
        remainder = _collapse_ws(cleaned[: match.start()] + " " + cleaned[match.end() :]).strip(" -:/()")
        return level, (remainder or None)  # type: ignore[return-value]
    return None, cleaned


def normalize_title_and_signals(
    raw: str,
    evidence_ref: EvidenceRef,
) -> tuple[str, str | None, list[RoleSignal]]:
    """Normalize declared title text and emit explicit, rule-backed retrieval signals only."""
    cleaned = _collapse_ws(raw)
    folded = _fold_ascii(cleaned)
    signals: list[RoleSignal] = []

    is_full_stack = bool(re.search(r"\bfull[- ]?stack\b", folded))
    is_frontend = bool(re.search(r"\bfront[- ]?end\b", folded))
    is_backend = bool(re.search(r"\bback[- ]?end\b", folded))
    is_mobile = bool(re.search(r"\bmobile\b", folded))
    is_devops = bool(re.search(r"\bdevops\b", folded))
    is_qa = bool(re.search(r"\b(?:qa|quality\s+assurance|testeur|testeuse)\b", folded))

    role_family: str | None = None
    if is_full_stack:
        role_family = "full_stack"
        signals.append(
            RoleSignal(
                signal="full_stack",
                rule_id="title.explicit_full_stack",
                supporting_refs=[evidence_ref],
            )
        )
        signals.append(
            RoleSignal(
                signal="backend_compatible",
                rule_id="title.full_stack_implies_backend_signal",
                supporting_refs=[evidence_ref],
            )
        )
        signals.append(
            RoleSignal(
                signal="frontend_compatible",
                rule_id="title.full_stack_implies_frontend_signal",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_frontend and not is_backend:
        role_family = "frontend"
        signals.append(
            RoleSignal(
                signal="frontend_compatible",
                rule_id="title.explicit_frontend",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_backend and not is_frontend:
        role_family = "backend"
        signals.append(
            RoleSignal(
                signal="backend_compatible",
                rule_id="title.explicit_backend",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_frontend and is_backend:
        role_family = "full_stack"
        signals.append(
            RoleSignal(
                signal="frontend_compatible",
                rule_id="title.explicit_frontend",
                supporting_refs=[evidence_ref],
            )
        )
        signals.append(
            RoleSignal(
                signal="backend_compatible",
                rule_id="title.explicit_backend",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_mobile:
        role_family = "mobile"
        signals.append(
            RoleSignal(
                signal="mobile_compatible",
                rule_id="title.explicit_mobile",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_devops:
        role_family = "devops"
        signals.append(
            RoleSignal(
                signal="devops_compatible",
                rule_id="title.explicit_devops",
                supporting_refs=[evidence_ref],
            )
        )
    elif is_qa:
        role_family = "qa"
        signals.append(
            RoleSignal(
                signal="qa_compatible",
                rule_id="title.explicit_qa",
                supporting_refs=[evidence_ref],
            )
        )

    return cleaned, role_family, signals


def normalize_education_label(qualification_raw: str | None) -> str | None:
    """Return an unambiguous education label or cleaned verbatim text without inferring equivalence."""
    if qualification_raw is None or not qualification_raw.strip():
        return None
    cleaned = _collapse_ws(qualification_raw)
    for pattern, canonical in _EDUCATION_LABELS:
        if pattern.search(cleaned):
            return canonical
    return cleaned


def normalize_certification_label(name_raw: str) -> str:
    return _collapse_ws(name_raw)
