"""Deterministic FR/EN recruiter duration parsing, comparator checks, and conflict detection.

Keeps software version numbers (e.g. 'Java 21', '.NET 8'), CEFR tokens (B2/C1),
and 'no experience required' phrasing strictly out of duration detection.
Never silently rounds non-integer fractional months.
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
from typing import Literal

DurationComparator = Literal["eq", "gte", "gt", "lte", "lt"]

_NUMBER_WORDS: dict[str, int] = {
    "zero": 0,
    # French
    "un": 1,
    "une": 1,
    "deux": 2,
    "trois": 3,
    "quatre": 4,
    "cinq": 5,
    "six": 6,
    "sept": 7,
    "huit": 8,
    "neuf": 9,
    "dix": 10,
    "onze": 11,
    "douze": 12,
    "treize": 13,
    "quatorze": 14,
    "quinze": 15,
    "seize": 16,
    "dix-sept": 17,
    "dix sept": 17,
    "dix-huit": 18,
    "dix huit": 18,
    "vingt": 20,
    "vingt-quatre": 24,
    "vingt quatre": 24,
    "trente": 30,
    "trente-six": 36,
    "trente six": 36,
    # English
    "one": 1,
    "two": 2,
    "three": 3,
    "four": 4,
    "five": 5,
    "six": 6,
    "seven": 7,
    "eight": 8,
    "nine": 9,
    "ten": 10,
    "eleven": 11,
    "twelve": 12,
    "fifteen": 15,
    "eighteen": 18,
    "twenty": 20,
    "twenty-four": 24,
    "twenty four": 24,
    "thirty": 30,
    "thirty-six": 36,
    "thirty six": 36,
}

_WORD_ALTERNATION = "|".join(
    re.escape(word) for word in sorted(_NUMBER_WORDS, key=len, reverse=True)
)
_NUM_TOKEN = rf"(?:\d+(?:[.,]\d+)?|(?:{_WORD_ALTERNATION}))"
_YEAR_UNIT = r"(?:ans?|annees?|years?|yrs?)"
_MONTH_UNIT = r"(?:mois|months?|mos?)"

_COMPOUND_YEAR_MONTH_RE = re.compile(
    rf"\b(?P<years>{_NUM_TOKEN})\s*{_YEAR_UNIT}\s*(?:et|and|\+)?\s*(?P<months>{_NUM_TOKEN})\s*{_MONTH_UNIT}\b",
    re.I,
)
_YEAR_AND_HALF_RE = re.compile(
    rf"\b(?P<years>{_NUM_TOKEN})\s*{_YEAR_UNIT}\s*(?:et\s+demi|and\s+a\s+half)\b",
    re.I,
)
_SINGLE_YEAR_RE = re.compile(rf"\b(?P<years>{_NUM_TOKEN})\s*{_YEAR_UNIT}\b", re.I)
_SINGLE_MONTH_RE = re.compile(rf"\b(?P<months>{_NUM_TOKEN})\s*{_MONTH_UNIT}\b", re.I)
_DURATION_RANGE_RE = re.compile(
    rf"\b(?:entre|between|de|from)\s+(?P<lower>{_NUM_TOKEN})(?:\s*(?P<lower_unit>{_YEAR_UNIT}|{_MONTH_UNIT}))?"
    rf"\s+(?:et|and|a|to)\s+(?P<upper>{_NUM_TOKEN})\s*(?P<upper_unit>{_YEAR_UNIT}|{_MONTH_UNIT})\b",
    re.I,
)
_EQUALITY_RE = re.compile(r"\b(?:exactement|exactly|equal to|egal a)\b|(?<![<>=!])=(?!=)")

_STRICT_GT_RE = re.compile(
    r"(?:\b(?:plus\s+de|plus\s+d'|strictement\s+superieur(?:\s+a)?|superieur\s+a|"
    r"au[- ]dela\s+de|more\s+than|greater\s+than|over|strictly\s+more\s+than)\b|(?<!\S)>(?!=))",
    re.I,
)
_INCLUSIVE_GTE_RE = re.compile(
    r"(?:\b(?:au\s+moins|minimum|min\.?|a\s+partir\s+de|at\s+least)\b|>=|≥)",
    re.I,
)
_INCLUSIVE_LTE_RE = re.compile(
    r"(?:\b(?:au\s+plus|maximum|max\.?|at\s+most|up\s+to)\b|<=|≤)",
    re.I,
)
_STRICT_LT_RE = re.compile(
    r"(?:\b(?:moins\s+de|moins\s+d'|inferieur\s+a|less\s+than|under|fewer\s+than)\b|(?<!\S)<(?!=))",
    re.I,
)

_NO_EXPERIENCE_REQUIRED_RE = re.compile(
    r"\b(?:sans\s+experience\s+(?:obligatoire|requise|exigee)|"
    r"(?:pas\s+d'|aucune\s+)experience\s+(?:obligatoire|requise|exigee)|"
    r"no\s+experience\s+(?:required|mandatory|necessary)|"
    r"experience\s+not\s+required)\b",
    re.I,
)


@dataclass(frozen=True)
class ParsedDuration:
    """Result of deterministic duration parsing."""

    months: int | None
    comparison: DurationComparator
    exact: bool
    issue_code: str | None = None


def _fold_ascii(text: str) -> str:
    normalized = unicodedata.normalize("NFKD", text)
    stripped = "".join(ch for ch in normalized if not unicodedata.combining(ch))
    stripped = stripped.replace("\u2019", "'").replace("\u2018", "'")
    return re.sub(r"\s+", " ", stripped).strip().casefold()


def _parse_number(token: str) -> Decimal | None:
    folded = _fold_ascii(token)
    if folded in _NUMBER_WORDS:
        return Decimal(_NUMBER_WORDS[folded])
    normalized = folded.replace(",", ".")
    try:
        value = Decimal(normalized)
    except InvalidOperation:
        return None
    if not value.is_finite() or value < 0:
        return None
    return value


def _to_exact_int_months(value: Decimal) -> int | None:
    if value < 0:
        return None
    if value != value.to_integral_value():
        return None
    return int(value)


def detect_comparator(
    text: str, *, default: DurationComparator | None = "gte",
) -> DurationComparator | None:
    """Detect strict vs inclusive comparison from source phrasing."""
    folded = _fold_ascii(text)
    if _INCLUSIVE_LTE_RE.search(folded):
        return "lte"
    if _STRICT_LT_RE.search(folded):
        return "lt"
    if _STRICT_GT_RE.search(folded):
        return "gt"
    if _INCLUSIVE_GTE_RE.search(folded):
        return "gte"
    if _EQUALITY_RE.search(folded):
        return "eq"
    return default


def has_strict_gt_wording(text: str) -> bool:
    return _STRICT_GT_RE.search(_fold_ascii(text)) is not None


def has_strict_lt_wording(text: str) -> bool:
    folded = _fold_ascii(text)
    return _STRICT_LT_RE.search(folded) is not None and _INCLUSIVE_LTE_RE.search(folded) is None


def has_no_experience_required_phrase(text: str) -> bool:
    return _NO_EXPERIENCE_REQUIRED_RE.search(_fold_ascii(text)) is not None


def parse_duration_phrase(
    text: str,
    *,
    default_comparison: DurationComparator = "gte",
) -> ParsedDuration | None:
    """Deterministically parse one explicit FR/EN duration phrase into integer months.

    Returns ``None`` if ``text`` contains no duration expression.
    If a fractional duration does not convert to an exact integer number of months,
    returns ``ParsedDuration(months=None, ..., exact=False, issue_code='fractional_months_unsupported')``.
    """
    folded = _fold_ascii(text)
    if not folded:
        return None
    comparison = detect_comparator(folded, default=default_comparison)
    assert comparison is not None

    if match := _COMPOUND_YEAR_MONTH_RE.search(folded):
        years = _parse_number(match.group("years"))
        months = _parse_number(match.group("months"))
        if years is None or months is None:
            return ParsedDuration(None, comparison, False, "invalid_duration_number")
        total = years * Decimal(12) + months
        exact_months = _to_exact_int_months(total)
        if exact_months is None:
            return ParsedDuration(None, comparison, False, "fractional_months_unsupported")
        return ParsedDuration(exact_months, comparison, True)

    if match := _YEAR_AND_HALF_RE.search(folded):
        years = _parse_number(match.group("years"))
        if years is None:
            return ParsedDuration(None, comparison, False, "invalid_duration_number")
        total = years * Decimal(12) + Decimal(6)
        exact_months = _to_exact_int_months(total)
        if exact_months is None:
            return ParsedDuration(None, comparison, False, "fractional_months_unsupported")
        return ParsedDuration(exact_months, comparison, True)

    if match := _SINGLE_YEAR_RE.search(folded):
        years = _parse_number(match.group("years"))
        if years is None:
            return ParsedDuration(None, comparison, False, "invalid_duration_number")
        total = years * Decimal(12)
        exact_months = _to_exact_int_months(total)
        if exact_months is None:
            return ParsedDuration(None, comparison, False, "fractional_months_unsupported")
        return ParsedDuration(exact_months, comparison, True)

    if match := _SINGLE_MONTH_RE.search(folded):
        months = _parse_number(match.group("months"))
        if months is None:
            return ParsedDuration(None, comparison, False, "invalid_duration_number")
        exact_months = _to_exact_int_months(months)
        if exact_months is None:
            return ParsedDuration(None, comparison, False, "fractional_months_unsupported")
        return ParsedDuration(exact_months, comparison, True)

    return None


def find_duration_range(query: str) -> tuple[int, int] | None:
    matches = list(_DURATION_RANGE_RE.finditer(_fold_ascii(query)))
    if len(matches) != 1:
        return None
    match = matches[0]
    lower = parse_duration_phrase(f"{match['lower']} {match['lower_unit'] or match['upper_unit']}")
    upper = parse_duration_phrase(f"{match['upper']} {match['upper_unit']}")
    if lower is None or upper is None or lower.months is None or upper.months is None:
        return None
    return lower.months, upper.months


def find_query_duration_mentions(query: str) -> list[str]:
    """Return explicit duration phrases in a query, ignoring version numbers and CEFR levels."""
    folded = _fold_ascii(query)
    if not folded:
        return []
    mentions: list[str] = []
    consumed: list[tuple[int, int]] = []

    def _overlaps(start: int, end: int) -> bool:
        return any(not (end <= s or start >= e) for s, e in consumed)

    for pattern in (_COMPOUND_YEAR_MONTH_RE, _YEAR_AND_HALF_RE, _SINGLE_YEAR_RE, _SINGLE_MONTH_RE):
        for match in pattern.finditer(folded):
            if _overlaps(match.start(), match.end()):
                continue
            consumed.append((match.start(), match.end()))
            mentions.append(match.group(0))
    return mentions


def has_conflicting_duration_bounds(
    bounds: list[tuple[DurationComparator, int]],
) -> bool:
    """Return True if a set of duration bounds on the same subject/scope is unsatisfiable."""
    min_inclusive: int | None = None
    max_inclusive: int | None = None
    for comp, months in bounds:
        if comp in ("gte", "eq"):
            min_inclusive = months if min_inclusive is None else max(min_inclusive, months)
        elif comp == "gt":
            candidate = months + 1
            min_inclusive = candidate if min_inclusive is None else max(min_inclusive, candidate)
        if comp in ("lte", "eq"):
            max_inclusive = months if max_inclusive is None else min(max_inclusive, months)
        elif comp == "lt":
            candidate = months - 1
            max_inclusive = candidate if max_inclusive is None else min(max_inclusive, candidate)
    if min_inclusive is not None and max_inclusive is not None and min_inclusive > max_inclusive:
        return True
    if max_inclusive is not None and max_inclusive < 0:
        return True
    return False
