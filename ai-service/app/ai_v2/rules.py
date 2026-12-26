"""Use conservative lower bounds for complete months and keep ambiguity visible."""

import calendar
import json
import os
import re
import unicodedata
from datetime import date, timedelta
from difflib import SequenceMatcher
from pathlib import Path

from . import RULES_VERSION
from .schemas import Experience, Profile

POLICY = json.loads(Path(os.getenv("AI_V2_POLICY_FILE", Path(__file__).with_name("policy.json"))).read_text(
    encoding="utf-8"
))
PROFESSIONAL = {"full_time", "part_time", "freelance", "contract"}
MONTHS = [
    ("jan", "january", "janvier", "janv"), ("feb", "february", "fevrier", "fev", "febr"),
    ("mar", "march", "mars"), ("apr", "april", "avril", "avr"), ("may", "mai"),
    ("jun", "june", "juin"), ("jul", "july", "juillet", "juil"), ("aug", "august", "aout"),
    ("sep", "sept", "september", "septembre"), ("oct", "october", "octobre"),
    ("nov", "november", "novembre"), ("dec", "december", "decembre"),
]
MONTH_NUMBER = {label: index for index, names in enumerate(MONTHS, 1) for label in names}
LEVEL_ORDER = {level: rank for rank, level in enumerate(("A1", "A2", "B1", "B2", "C1", "C2"), 1)}


def fold(value: str) -> str:
    return "".join(char for char in unicodedata.normalize("NFKD", value.casefold())
                   if not unicodedata.combining(char))


def key(value: str, kind: str = "") -> str:
    clean = " ".join(re.sub(r"[^\w+#]+", " ", fold(value)).split())
    if kind == "company":
        clean = re.sub(r"(?:\s+(?:s\s*a\s*r\s*l|s\s*a\s*s|s\s*a|i\s*n\s*c|"
                       r"ltd|l\s*l\s*c|limited|gmbh))+$", "", clean)
    return clean


def resolve(kind: str, raw: str) -> dict:
    needle = key(raw, kind)
    catalog = POLICY["entities"][kind]
    exact = [(name, "exact" if key(name, kind) == needle else "alias")
             for name, aliases in catalog.items() if needle in {key(item, kind) for item in [name, *aliases]}]
    ambiguous = kind in {"company", "school", "location"} and (
        len(needle.replace(" ", "")) <= 4 or (raw.isupper() and raw.isalpha() and len(raw) <= 6)
    )
    if len(exact) == 1 and not ambiguous:
        canonical, method = exact[0]
        return {"raw": raw, "canonical": canonical, "key": key(canonical, kind),
                "method": method, "confidence": 1.0, "candidates": []}
    shortlist = sorted(
        ((SequenceMatcher(None, needle, key(name, kind)).ratio(), name) for name in catalog),
        reverse=True,
    )
    auto = float(os.getenv("AI_V2_ENTITY_AUTO", "0.97"))
    review = float(os.getenv("AI_V2_ENTITY_REVIEW", "0.83"))
    shortlist = [(score, name) for score, name in shortlist if score >= review][:5]
    if (not ambiguous and not exact and len(needle) >= 8 and len(shortlist) == 1
            and shortlist[0][0] >= auto):
        confidence, canonical = shortlist[0]
        return {"raw": raw, "canonical": canonical, "key": key(canonical, kind),
                "method": "fuzzy", "confidence": confidence, "candidates": []}
    needs_review = ambiguous or len(exact) > 1 or bool(shortlist)
    return {"raw": raw, "canonical": None if needs_review else raw, "key": None if needs_review else needle,
            "method": "review" if needs_review else "new", "confidence": None,
            "candidates": [name for name, _ in exact] or [name for _, name in shortlist]}


def title_path(raw: str) -> list[str]:
    name = resolve("title", raw)["canonical"]
    if name is None:
        return []
    path = [name]
    while parent := POLICY["title_parents"].get(path[-1]):
        if parent in path:
            raise ValueError("Cycle in title taxonomy")
        path.append(parent)
    return path


def language_level(value: str | None) -> str:
    if value and value.upper() in LEVEL_ORDER:
        return value.upper()
    # Bilingual/native and ambiguous labels remain unspecified.
    table = {key(label): level for label, level in POLICY["language_labels"].items()}
    return table.get(key(value or ""), "unspecified")


def date_bound(value: str | None, *, start: bool) -> date | None:
    if not value:
        return None
    value = fold(value.strip()).rstrip(".")
    try:
        if re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
            return date.fromisoformat(value)
        if match := re.fullmatch(r"(\d{1,2})(?:er)?\s+([a-z]+)\.?\s+(\d{4})", value):
            day, month_name, year = match.groups()
            return date(int(year), MONTH_NUMBER[month_name], int(day))
        if match := re.fullmatch(r"([a-z]+)\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})", value):
            month_name, day, year = match.groups()
            return date(int(year), MONTH_NUMBER[month_name], int(day))
        if match := re.fullmatch(r"(\d{1,2})/(\d{1,2})/(\d{4})", value):
            day, month, year = map(int, match.groups())
            # Ambiguous day/month order is not guessed.
            return date(year, month, day) if day > 12 else date(year, day, month) if month > 12 else None
        if match := re.fullmatch(r"(\d{4})[-/](\d{1,2})", value):
            year, month = map(int, match.groups())
        elif match := re.fullmatch(r"(\d{1,2})/(\d{4})", value):
            month, year = map(int, match.groups())
        elif match := re.fullmatch(r"([a-z]+)\.?\s+(\d{4})", value):
            label, year = match.groups()
            month, year = MONTH_NUMBER[label], int(year)
        elif re.fullmatch(r"\d{4}", value):
            return date(int(value), 12, 31) if start else date(int(value), 1, 1)
        else:
            return None
        return date(year, month, calendar.monthrange(year, month)[1] if start else 1)
    except (ValueError, KeyError):
        return None


def employment_type(exp: Experience) -> str:
    if exp.employment_type != "unknown":
        return exp.employment_type
    title = fold(exp.title or "")
    if re.search(r"\b(?:intern|internship|stage|stagiaire)\b", title):
        return "internship"
    if re.search(r"\b(?:alternance|alternant|alternante|apprentice|apprentissage|apprenti|apprentie)\b", title):
        return "apprenticeship"
    return "unknown"


def union_months(periods: list[tuple[date, date]]) -> int:
    union: list[tuple[date, date]] = []
    for start, end in sorted(periods):
        if union and (start - union[-1][1]).days <= 1:
            union[-1] = (union[-1][0], max(end, union[-1][1]))
        else:
            union.append((start, end))
    days = sum((end - start).days + 1 for start, end in union)
    # Count completed months per merged interval on calendar anniversaries, with
    # remaining days pooled once to avoid rounding individual jobs twice.
    months = 0
    for start, end in union:
        exclusive = end + timedelta(days=1)
        count = (exclusive.year - start.year) * 12 + exclusive.month - start.month
        anniversary = date(exclusive.year, exclusive.month,
                           min(start.day, calendar.monthrange(exclusive.year, exclusive.month)[1]))
        if exclusive < anniversary:
            count -= 1
            year, month = divmod(exclusive.year * 12 + exclusive.month - 2, 12)
            anniversary = date(year, month + 1, min(start.day, calendar.monthrange(year, month + 1)[1]))
        months += count
        days -= (anniversary - start).days
    return months + days // 31


def derive(profile: Profile, as_of: date) -> dict:
    periods: dict[str, list[tuple[date, date]]] = {kind: [] for kind in ("professional", "internship", "apprenticeship")}
    incomplete = set()
    roles = []
    for exp in profile.experiences:
        kind = employment_type(exp)
        bucket = "professional" if kind in PROFESSIONAL else kind
        start = date_bound(exp.start_date, start=True)
        end = as_of if exp.is_current else date_bound(exp.end_date, start=False)
        if exp.is_current and exp.title:
            roles.append((start or date.min, exp.title))
        if bucket not in periods:
            incomplete.update(periods)
        elif not start or not end or start > end or end > as_of:
            incomplete.add(bucket)
        else:
            periods[bucket].append((start, end))
    if not profile.experiences:
        incomplete.update(periods)
    professional = periods["professional"]
    internships = periods["internship"]
    apprenticeships = periods["apprenticeship"]
    counted_internships = internships + apprenticeships if POLICY["apprenticeship_as_internship"] else internships
    professional_months = union_months(professional)
    seniority = max(
        (label for label, threshold in POLICY["seniority_months"].items() if threshold <= professional_months),
        key=POLICY["seniority_months"].__getitem__, default=None,
    ) if professional else None
    current = max(roles)[1] if roles else None
    title_level = next((word for word in ("junior", "senior", "lead") if re.search(
        rf"\b{word}\b", key(current or ""))), None)
    skills = [resolve("skill", raw) for raw in dict.fromkeys(
        [item.value for item in profile.skills] + [raw for exp in profile.experiences for raw in exp.skills]
    )]
    languages = [{**resolve("language", item.name), "raw_level": item.raw_level,
                  "normalized_level": language_level(item.raw_level), "self_declared": True}
                 for item in profile.languages]
    city = profile.location.city.value if profile.location.city else None
    return {
        "professional_experience_months": professional_months if professional or "professional" not in incomplete else None,
        "internship_experience_months": union_months(internships) if internships or "internship" not in incomplete else None,
        "apprenticeship_experience_months": union_months(apprenticeships) if apprenticeships or "apprenticeship" not in incomplete else None,
        "counted_internship_months": union_months(counted_internships),
        "professional_with_internships_months": union_months(professional + counted_internships),
        "total_experience_months": union_months(professional + internships + apprenticeships) if any(periods.values()) else None,
        "incomplete_experience": sorted(incomplete),
        "apprenticeship_as_internship": POLICY["apprenticeship_as_internship"],
        "seniority_by_years": seniority, "seniority_by_title": title_level,
        "seniority_disagreement": bool(seniority and title_level and abs(
            list(POLICY["seniority_months"]).index(seniority) - list(POLICY["seniority_months"]).index(title_level)
        ) >= 2),
        "current_title": current, "title_taxonomy": title_path(current) if current else [],
        "current_location": resolve("location", city) if city else None,
        "mobility": profile.location.mobility.value if profile.location.mobility else None,
        "remote": profile.location.remote.value if profile.location.remote else None,
        "normalized_skills": skills, "normalized_languages": languages,
        "rules_version": RULES_VERSION, "as_of": as_of.isoformat(),
    }
