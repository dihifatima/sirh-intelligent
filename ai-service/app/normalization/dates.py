"""Conservative FR/EN date parsing and calendar-month interval arithmetic."""

from __future__ import annotations

import calendar
import re
import unicodedata
from datetime import date, timedelta

from .models import (
    EvidenceRef,
    NormalizationIssue,
    NormalizedDateEndpoint,
    NormalizedDateRange,
)

MIN_YEAR = 1950
MAX_YEAR = 2100

_MONTH_NAMES: dict[str, int] = {
    # French full & common abbreviations (diacritics stripped before lookup)
    "janvier": 1,
    "janv": 1,
    "fevrier": 2,
    "fevr": 2,
    "fev": 2,
    "mars": 3,
    "avril": 4,
    "avr": 4,
    "mai": 5,
    "juin": 6,
    "juillet": 7,
    "juil": 7,
    "aout": 8,
    "septembre": 9,
    "sept": 9,
    "octobre": 10,
    "novembre": 11,
    "decembre": 12,
    # English full & common abbreviations
    "january": 1,
    "jan": 1,
    "february": 2,
    "feb": 2,
    "march": 3,
    "mar": 3,
    "april": 4,
    "apr": 4,
    "may": 5,
    "june": 6,
    "jun": 6,
    "july": 7,
    "jul": 7,
    "august": 8,
    "aug": 8,
    "september": 9,
    "sep": 9,
    "october": 10,
    "oct": 10,
    "november": 11,
    "nov": 11,
    "december": 12,
    "dec": 12,
}

_ONGOING_MARKERS: frozenset[str] = frozenset(
    {
        "aujourd'hui",
        "aujourdhui",
        "a ce jour",
        "present",
        "en cours",
        "actuel",
        "actuelle",
        "actuellement",
        "current",
        "currently",
        "ongoing",
        "now",
        "today",
        "to date",
        "to present",
    }
)

_YEAR_ONLY_RE = re.compile(r"^(\d{4})$")
_ISO_MONTH_RE = re.compile(r"^(\d{4})[-/](\d{1,2})$")
_MONTH_YEAR_NUMERIC_RE = re.compile(r"^(\d{1,2})[-/](\d{4})$")
_ISO_DAY_RE = re.compile(r"^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$")
_AMBIGUOUS_NUMERIC_DAY_RE = re.compile(r"^(\d{1,2})[-/](\d{1,2})[-/](\d{4})$")
_WORD_MONTH_YEAR_RE = re.compile(r"^([a-z]+)\.?\s+(\d{4})$")
_WORD_MONTH_ONLY_RE = re.compile(r"^([a-z]+)\.?$")
_DAY_WORD_MONTH_YEAR_RE = re.compile(r"^(\d{1,2})(?:er|st|nd|rd|th)?\s+([a-z]+)\.?\s+(\d{4})$")
_WORD_MONTH_DAY_YEAR_RE = re.compile(r"^([a-z]+)\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})$")


def _fold_ascii(text: str) -> str:
    normalized = unicodedata.normalize("NFKD", text.strip())
    stripped = "".join(ch for ch in normalized if not unicodedata.combining(ch))
    stripped = stripped.replace("\u2019", "'").replace("\u2018", "'")
    return re.sub(r"\s+", " ", stripped).casefold()


def _valid_year(year: int) -> bool:
    return MIN_YEAR <= year <= MAX_YEAR


def _build_exact_date(year: int, month: int, day: int) -> date | None:
    if not _valid_year(year):
        return None
    try:
        return date(year, month, day)
    except ValueError:
        return None


def parse_date_endpoint(
    raw: str | None,
    *,
    is_end: bool = False,
    evidence_ref: EvidenceRef | None = None,
) -> tuple[NormalizedDateEndpoint, str | None]:
    """Parse one complete date token conservatively.

    Returns ``(endpoint, issue_code_or_none)``.
    """
    if raw is None or not raw.strip():
        return NormalizedDateEndpoint(state="unknown", evidence_ref=evidence_ref), None

    folded = _fold_ascii(raw)

    if folded in _ONGOING_MARKERS:
        if not is_end:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "ongoing_start_not_allowed",
            )
        return NormalizedDateEndpoint(state="ongoing", evidence_ref=evidence_ref), None

    if match := _YEAR_ONLY_RE.match(folded):
        year = int(match.group(1))
        if not _valid_year(year):
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "date_year_out_of_range",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=f"{year:04d}",
                precision="year",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if match := _ISO_MONTH_RE.match(folded):
        year, month = int(match.group(1)), int(match.group(2))
        if not _valid_year(year) or not 1 <= month <= 12:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "invalid_calendar_date",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=f"{year:04d}-{month:02d}",
                precision="month",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if match := _MONTH_YEAR_NUMERIC_RE.match(folded):
        month, year = int(match.group(1)), int(match.group(2))
        if not _valid_year(year) or not 1 <= month <= 12:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "invalid_calendar_date",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=f"{year:04d}-{month:02d}",
                precision="month",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if match := _ISO_DAY_RE.match(folded):
        year, month, day = int(match.group(1)), int(match.group(2)), int(match.group(3))
        parsed = _build_exact_date(year, month, day)
        if parsed is None:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "invalid_calendar_date",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=parsed.isoformat(),
                precision="day",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if _AMBIGUOUS_NUMERIC_DAY_RE.match(folded):
        return (
            NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
            "ambiguous_numeric_date",
        )

    if match := _WORD_MONTH_YEAR_RE.match(folded):
        month = _MONTH_NAMES.get(match.group(1))
        year = int(match.group(2))
        if month is None or not _valid_year(year):
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "unsupported_date_format",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=f"{year:04d}-{month:02d}",
                precision="month",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if match := _DAY_WORD_MONTH_YEAR_RE.match(folded):
        day = int(match.group(1))
        month = _MONTH_NAMES.get(match.group(2))
        year = int(match.group(3))
        if month is None:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "unsupported_date_format",
            )
        parsed = _build_exact_date(year, month, day)
        if parsed is None:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "invalid_calendar_date",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=parsed.isoformat(),
                precision="day",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    if match := _WORD_MONTH_DAY_YEAR_RE.match(folded):
        month = _MONTH_NAMES.get(match.group(1))
        day = int(match.group(2))
        year = int(match.group(3))
        if month is None:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "unsupported_date_format",
            )
        parsed = _build_exact_date(year, month, day)
        if parsed is None:
            return (
                NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
                "invalid_calendar_date",
            )
        return (
            NormalizedDateEndpoint(
                state="exact",
                value=parsed.isoformat(),
                precision="day",
                evidence_ref=evidence_ref,
            ),
            None,
        )

    return (
        NormalizedDateEndpoint(state="invalid", evidence_ref=evidence_ref),
        "unsupported_date_format",
    )


def endpoint_day_bounds(
    endpoint: NormalizedDateEndpoint,
    *,
    as_of: date | None = None,
) -> tuple[date, date] | None:
    """Convert a valid endpoint to ``(earliest_plausible_day, latest_plausible_day)``."""
    if endpoint.state == "ongoing":
        if as_of is None:
            return None
        return as_of, as_of
    if endpoint.state != "exact" or endpoint.value is None or endpoint.precision is None:
        return None
    if endpoint.precision == "year":
        year = int(endpoint.value)
        return date(year, 1, 1), date(year, 12, 31)
    if endpoint.precision == "month":
        year_str, month_str = endpoint.value.split("-")
        year, month = int(year_str), int(month_str)
        last_day = calendar.monthrange(year, month)[1]
        return date(year, month, 1), date(year, month, last_day)
    if endpoint.precision == "day":
        exact = date.fromisoformat(endpoint.value)
        return exact, exact
    return None


def _parse_month_only(raw: str | None) -> int | None:
    if raw is None or not raw.strip():
        return None
    match = _WORD_MONTH_ONLY_RE.match(_fold_ascii(raw))
    if not match:
        return None
    return _MONTH_NAMES.get(match.group(1))


def parse_date_range(
    start_raw: str | None,
    end_raw: str | None,
    *,
    record_id: str,
    start_ref: EvidenceRef | None = None,
    end_ref: EvidenceRef | None = None,
) -> tuple[NormalizedDateRange, list[NormalizationIssue]]:
    """Parse start/end dates conservatively without ever swapping reversed endpoints."""
    start, start_issue = parse_date_endpoint(start_raw, is_end=False, evidence_ref=start_ref)
    end, end_issue = parse_date_endpoint(end_raw, is_end=True, evidence_ref=end_ref)

    # Conservative same-year range resolution (e.g., "Juil." -> "sept. 2026"):
    # only when start_raw is a standalone FR/EN month name, end has an exact year+month,
    # and start_month <= end_month (unambiguously the same calendar year).
    if (
        start.state == "invalid"
        and start_issue == "unsupported_date_format"
        and end.state == "exact"
        and end.precision in ("month", "day")
        and end.value is not None
    ):
        start_month = _parse_month_only(start_raw)
        if start_month is not None:
            end_parts = end.value.split("-")
            end_year, end_month = int(end_parts[0]), int(end_parts[1])
            if start_month <= end_month:
                start = NormalizedDateEndpoint(
                    state="exact",
                    value=f"{end_year:04d}-{start_month:02d}",
                    precision="month",
                    evidence_ref=start_ref,
                )
                start_issue = None

    issue_codes: list[str] = []
    issues: list[NormalizationIssue] = []

    if start_issue is not None:
        issue_codes.append(start_issue)
        issues.append(NormalizationIssue(code=start_issue, record_id=record_id, evidence_ref=start_ref))
    if end_issue is not None:
        issue_codes.append(end_issue)
        issues.append(NormalizationIssue(code=end_issue, record_id=record_id, evidence_ref=end_ref))

    if start.state == "invalid" or end.state == "invalid":
        return (
            NormalizedDateRange(status="invalid", start=start, end=end, issue_codes=issue_codes),
            issues,
        )

    if start.state == "unknown" or end.state == "unknown":
        if start.state == "unknown":
            issue_codes.append("missing_start_date")
        if end.state == "unknown":
            issue_codes.append("missing_end_date")
        return (
            NormalizedDateRange(status="incomplete", start=start, end=end, issue_codes=issue_codes),
            issues,
        )

    if end.state == "ongoing":
        return (
            NormalizedDateRange(status="ongoing", start=start, end=end, issue_codes=issue_codes),
            issues,
        )

    # Both endpoints are exact: check for impossible reversal without swapping.
    start_bounds = endpoint_day_bounds(start)
    end_bounds = endpoint_day_bounds(end)
    if start_bounds is None or end_bounds is None:
        issue_codes.append("unresolvable_date_range")
        issues.append(NormalizationIssue(code="unresolvable_date_range", record_id=record_id))
        return (
            NormalizedDateRange(status="invalid", start=start, end=end, issue_codes=issue_codes),
            issues,
        )

    if start_bounds[0] > end_bounds[1]:
        issue_codes.append("reversed_date_range")
        issues.append(
            NormalizationIssue(
                code="reversed_date_range",
                record_id=record_id,
                evidence_ref=start_ref or end_ref,
            )
        )
        return (
            NormalizedDateRange(status="invalid", start=start, end=end, issue_codes=issue_codes),
            issues,
        )

    return (
        NormalizedDateRange(status="bounded", start=start, end=end, issue_codes=issue_codes),
        issues,
    )


def merge_day_intervals(intervals: list[tuple[date, date]]) -> list[tuple[date, date]]:
    """Union inclusive day intervals, connecting only overlapping or contiguous days."""
    valid = sorted((start, end) for start, end in intervals if start <= end)
    if not valid:
        return []
    merged: list[tuple[date, date]] = [valid[0]]
    for start, end in valid[1:]:
        prev_start, prev_end = merged[-1]
        if start <= prev_end + timedelta(days=1):
            merged[-1] = (prev_start, max(prev_end, end))
        else:
            merged.append((start, end))
    return merged


def _month_index(value: date) -> int:
    return value.year * 12 + (value.month - 1)


def _index_to_year_month(index: int) -> tuple[int, int]:
    return index // 12, (index % 12) + 1


def count_full_calendar_months(merged_inner: list[tuple[date, date]]) -> int:
    """Count distinct calendar months wholly contained inside merged inclusive inner spans."""
    covered: set[int] = set()
    for start, end in merged_inner:
        if start > end:
            continue
        first_idx = _month_index(start)
        last_idx = _month_index(end)
        for idx in range(first_idx, last_idx + 1):
            year, month = _index_to_year_month(idx)
            month_start = date(year, month, 1)
            month_end = date(year, month, calendar.monthrange(year, month)[1])
            if start <= month_start and month_end <= end:
                covered.add(idx)
    return len(covered)


def count_touched_calendar_months(merged_outer: list[tuple[date, date]]) -> int:
    """Count distinct calendar months touched by merged inclusive outer spans."""
    touched: set[int] = set()
    for start, end in merged_outer:
        if start > end:
            continue
        first_idx = _month_index(start)
        last_idx = _month_index(end)
        for idx in range(first_idx, last_idx + 1):
            touched.add(idx)
    return len(touched)
