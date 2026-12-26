"""Deterministic Apify LinkedIn profile mapper into the V2 CV contract.

Converts structured JSON returned by Apify's ``harvestapi~linkedin-profile-search``
actor into synthetic grounded source blocks + a strictly validated
``ProfileDraftV2``, then runs the exact same Step 03 deterministic normalization
and Qwen passage embedding pipeline used for PDF CVs — with zero LLM calls.
"""

from __future__ import annotations

import re
from collections.abc import Callable
from typing import Any

from app.core.config import OPENROUTER_EMBED_DIMENSION, OPENROUTER_EMBED_MODEL
from app.core.embedding_client import embed_texts
from app.core.errors import PipelineError

from .adapter import adapt_v2_to_legacy_profile
from .extractor import V2ExtractionResult
from .passages import build_passages
from .prompts import CV_V2_SCHEMA_VERSION
from .schemas import (
    CertificationDraftV2,
    EducationDraftV2,
    EvidenceFact,
    ExperienceDraftV2,
    LanguageDraftV2,
    ProfileDraftV2,
    ProjectDraftV2,
    SectionDraftV2,
)
from .validator import validate_extraction_references

LINKEDIN_V2_MODEL = "apify:linkedin-v2"
LINKEDIN_V2_PROMPT_VERSION = "deterministic-linkedin-v2.1"

_EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
_DISQUALIFYING_LOCATION_RE = re.compile(
    r"\b(?:region|r[ée]gion|area|metropolitan|greater|province|state)\b",
    re.I,
)
_MONTH_MAP: dict[str, int] = {
    "jan": 1, "janv": 1, "january": 1, "janvier": 1,
    "feb": 2, "fev": 2, "fevr": 2, "february": 2, "fevrier": 2, "février": 2,
    "mar": 3, "mars": 3, "march": 3,
    "apr": 4, "avr": 4, "april": 4, "avril": 4,
    "may": 5, "mai": 5,
    "jun": 6, "juin": 6, "june": 6,
    "jul": 7, "juil": 7, "juill": 7, "july": 7, "juillet": 7,
    "aug": 8, "aou": 8, "aout": 8, "août": 8, "august": 8,
    "sep": 9, "sept": 9, "september": 9, "septembre": 9,
    "oct": 10, "october": 10, "octobre": 10,
    "nov": 11, "november": 11, "novembre": 11,
    "dec": 12, "december": 12, "decembre": 12, "décembre": 12,
}
_LINKEDIN_PROFICIENCY_LABELS: dict[str, str] = {
    "NATIVE_OR_BILINGUAL": "Native or bilingual proficiency",
    "FULL_PROFESSIONAL": "Full professional proficiency",
    "PROFESSIONAL_WORKING": "Professional working proficiency",
    "LIMITED_WORKING": "Limited working proficiency",
    "ELEMENTARY": "Elementary proficiency",
}
_PRESENT_MARKERS = frozenset(
    {
        "present",
        "aujourd'hui",
        "aujourdhui",
        "actuel",
        "actuellement",
        "en cours",
        "current",
        "currently",
        "now",
        "ongoing",
    }
)


class LinkedInMappingError(ValueError):
    """Raised when a raw LinkedIn profile lacks exploitable structure."""


def _clean_text(value: Any) -> str:
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, (int, float)):
        return str(value)
    if not isinstance(value, str):
        return ""
    return re.sub(r"[ \t]+", " ", value).strip()


def _as_list(value: Any) -> list[Any]:
    return value if isinstance(value, list) else []


def _as_dict(value: Any) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def _extract_email(raw: dict[str, Any]) -> str:
    emails = raw.get("emails")
    candidates: list[str] = []
    if isinstance(emails, list):
        for entry in emails:
            if isinstance(entry, dict):
                candidates.append(_clean_text(entry.get("email")))
            elif isinstance(entry, str):
                candidates.append(_clean_text(entry))
    elif isinstance(emails, dict):
        candidates.append(_clean_text(emails.get("email")))
    elif isinstance(emails, str):
        candidates.append(_clean_text(emails))

    for key in ("email", "contactEmail"):
        candidates.append(_clean_text(raw.get(key)))

    for candidate in candidates:
        if candidate and _EMAIL_RE.match(candidate):
            return candidate
    return ""


def _extract_phone(raw: dict[str, Any]) -> str:
    phones = raw.get("phones")
    if isinstance(phones, list):
        for entry in phones:
            if isinstance(entry, dict):
                text = _clean_text(entry.get("number") or entry.get("phone"))
            else:
                text = _clean_text(entry)
            if text:
                return text
    return _clean_text(raw.get("phone"))


def _extract_residence(raw: dict[str, Any]) -> tuple[str, str]:
    location = _as_dict(raw.get("location"))
    parsed = _as_dict(location.get("parsed"))
    city = _clean_text(parsed.get("city"))
    country = _clean_text(parsed.get("country"))

    if not city:
        linkedin_text = _clean_text(location.get("linkedinText") or raw.get("locationName"))
        if linkedin_text:
            parts = [part.strip() for part in linkedin_text.split(",") if part.strip()]
            if parts and not _DISQUALIFYING_LOCATION_RE.search(parts[0]):
                city = parts[0]
            if not country and len(parts) >= 2:
                country = parts[-1]
    return city, country


def _parse_month_num(value: Any) -> int | None:
    if isinstance(value, bool) or value is None:
        return None
    if isinstance(value, int):
        return value if 1 <= value <= 12 else None
    text = _clean_text(value).rstrip(".").lower()
    if text.isdigit():
        num = int(text)
        return num if 1 <= num <= 12 else None
    return _MONTH_MAP.get(text)


def _format_apify_date(node: Any) -> str:
    """Format an Apify date object or string into a clean verbatim date token."""
    if node is None or isinstance(node, bool):
        return ""
    if isinstance(node, int):
        return str(node) if 1900 <= node <= 2100 else ""
    if isinstance(node, str):
        cleaned = _clean_text(node)
        return cleaned
    if isinstance(node, dict):
        text_val = _clean_text(node.get("text"))
        if text_val and text_val.casefold() in _PRESENT_MARKERS:
            return text_val
        year_raw = node.get("year")
        year: int | None = None
        if isinstance(year_raw, int) and not isinstance(year_raw, bool):
            year = year_raw
        elif isinstance(year_raw, str) and year_raw.strip().isdigit():
            year = int(year_raw.strip())
        if year is not None and 1900 <= year <= 2100:
            month = _parse_month_num(node.get("month"))
            day_raw = node.get("day")
            day: int | None = (
                day_raw
                if isinstance(day_raw, int) and not isinstance(day_raw, bool) and 1 <= day_raw <= 31
                else None
            )
            if month is not None and day is not None:
                return f"{year:04d}-{month:02d}-{day:02d}"
            if month is not None:
                return f"{year:04d}-{month:02d}"
            return f"{year:04d}"
        if text_val:
            return text_val
    return ""


def _fact(text: str, block_id: int) -> EvidenceFact | None:
    cleaned = text.strip()
    if not cleaned:
        return None
    return EvidenceFact(text=cleaned, block_id=block_id)


def _extract_skill_names(nodes: Any) -> list[str]:
    result: list[str] = []
    seen: set[str] = set()
    for item in _as_list(nodes):
        if isinstance(item, dict):
            name = _clean_text(item.get("name") or item.get("title"))
        else:
            name = _clean_text(item)
        if not name:
            continue
        key = name.casefold()
        if key not in seen:
            seen.add(key)
            result.append(name)
    return result


def _split_bullet_lines(description: str, max_items: int = 12) -> list[str]:
    if not description:
        return []
    lines: list[str] = []
    seen: set[str] = set()
    for raw_line in description.splitlines():
        cleaned = re.sub(r"^[\s•\-–—*]+", "", raw_line).strip()
        if not cleaned:
            continue
        key = cleaned.casefold()
        if key in seen:
            continue
        seen.add(key)
        lines.append(cleaned)
        if len(lines) >= max_items:
            break
    return lines


def build_linkedin_draft_and_blocks(
    raw_profile: dict[str, Any],
) -> tuple[ProfileDraftV2, list[dict[str, Any]]]:
    """Deterministically build grounded blocks and a validated ``ProfileDraftV2``."""
    if not isinstance(raw_profile, dict):
        raise LinkedInMappingError("LinkedIn profile payload must be a JSON object.")

    blocks: list[dict[str, Any]] = []

    def add_block(text: str) -> int:
        block_id = len(blocks) + 1
        blocks.append(
            {
                "id": block_id,
                "text": text,
                "pages": [1],
                "docling_ref": f"provider:{block_id}",
            }
        )
        return block_id

    first_name = _clean_text(raw_profile.get("firstName"))
    last_name = _clean_text(raw_profile.get("lastName"))
    full_name = f"{first_name} {last_name}".strip() or _clean_text(raw_profile.get("fullName"))
    headline = _clean_text(raw_profile.get("headline"))
    city, country = _extract_residence(raw_profile)
    email = _extract_email(raw_profile)
    phone = _extract_phone(raw_profile)

    # 1. Identity block (always block 1 so name/email/phone/residence/titles are literally grounded)
    identity_lines: list[str] = []
    identity_lines.append(full_name or "Profil professionnel")
    if headline:
        identity_lines.append(headline)
    if city or country:
        loc_parts = [part for part in (city, country) if part]
        identity_lines.append(f"Localisation : {', '.join(loc_parts)}")
    if email:
        identity_lines.append(f"Email : {email}")
    if phone:
        identity_lines.append(f"Téléphone : {phone}")
    identity_block_id = add_block("\n".join(identity_lines))

    sections: list[SectionDraftV2] = []

    # 2. Summary ("about")
    about = _clean_text(raw_profile.get("about") or raw_profile.get("summary"))
    if about:
        about_block_id = add_block(about)
        sections.append(
            SectionDraftV2(
                kind="summary",
                block_ids=[about_block_id],
                experience=None,
                project=None,
                declared_skills=[],
                languages=[],
                education=[],
                certifications=[],
            )
        )

    # 3. Experiences (one section per experience entry)
    for job in _as_list(raw_profile.get("experience")):
        if not isinstance(job, dict):
            continue
        position = _clean_text(job.get("position") or job.get("title"))
        company = _clean_text(job.get("companyName") or job.get("company"))
        employment_type = _clean_text(job.get("employmentType"))
        work_location = _clean_text(job.get("location"))
        work_city = work_location.split(",")[0].strip() if work_location else ""
        start_raw = _format_apify_date(job.get("startDate"))
        end_raw = _format_apify_date(job.get("endDate"))
        description = (job.get("description") or "").strip() if isinstance(job.get("description"), str) else ""
        responsibilities = _split_bullet_lines(description)
        techs = _extract_skill_names(job.get("skills"))

        lines: list[str] = []
        header_parts = [p for p in (position, company) if p]
        if header_parts:
            lines.append(" — ".join(header_parts))
        meta_parts = [p for p in (employment_type, work_city) if p]
        if meta_parts:
            lines.append(" | ".join(meta_parts))
        if start_raw or end_raw:
            lines.append(f"{start_raw} - {end_raw}".strip(" -"))
        lines.extend(responsibilities)
        if techs:
            lines.append("Technologies : " + ", ".join(techs))

        if not lines:
            continue
        block_id = add_block("\n".join(lines))
        sections.append(
            SectionDraftV2(
                kind="experience",
                block_ids=[block_id],
                experience=ExperienceDraftV2(
                    company=_fact(company, block_id),
                    position=_fact(position, block_id),
                    employment_type_raw=_fact(employment_type, block_id),
                    work_city=_fact(work_city, block_id),
                    start_raw=_fact(start_raw, block_id),
                    end_raw=_fact(end_raw, block_id),
                    technologies=[EvidenceFact(text=t, block_id=block_id) for t in techs],
                    responsibilities=[EvidenceFact(text=r, block_id=block_id) for r in responsibilities],
                ),
                project=None,
                declared_skills=[],
                languages=[],
                education=[],
                certifications=[],
            )
        )

    # 4. Projects (one section per project entry)
    for project in _as_list(raw_profile.get("projects")):
        if not isinstance(project, dict):
            continue
        title = _clean_text(project.get("title") or project.get("name"))
        start_raw = _format_apify_date(project.get("startDate"))
        end_raw = _format_apify_date(project.get("endDate"))
        duration = _clean_text(project.get("duration"))
        description = (
            (project.get("description") or "").strip()
            if isinstance(project.get("description"), str)
            else ""
        )
        activities = _split_bullet_lines(description)
        techs = _extract_skill_names(project.get("skills"))

        lines = []
        if title:
            lines.append(title)
        if start_raw or end_raw:
            lines.append(f"{start_raw} - {end_raw}".strip(" -"))
        elif duration:
            lines.append(duration)
        lines.extend(activities)
        if techs:
            lines.append("Technologies : " + ", ".join(techs))

        if not lines:
            continue
        block_id = add_block("\n".join(lines))
        sections.append(
            SectionDraftV2(
                kind="project",
                block_ids=[block_id],
                experience=None,
                project=ProjectDraftV2(
                    name=_fact(title, block_id),
                    project_type_raw=None,
                    start_raw=_fact(start_raw, block_id),
                    end_raw=_fact(end_raw, block_id),
                    technologies=[EvidenceFact(text=t, block_id=block_id) for t in techs],
                    activities=[EvidenceFact(text=a, block_id=block_id) for a in activities],
                ),
                declared_skills=[],
                languages=[],
                education=[],
                certifications=[],
            )
        )

    # 5. Declared skills
    declared_skills_names = _extract_skill_names(raw_profile.get("skills"))
    if declared_skills_names:
        skills_block_id = add_block("Compétences : " + ", ".join(declared_skills_names))
        sections.append(
            SectionDraftV2(
                kind="skills",
                block_ids=[skills_block_id],
                experience=None,
                project=None,
                declared_skills=[
                    EvidenceFact(text=name, block_id=skills_block_id)
                    for name in declared_skills_names
                ],
                languages=[],
                education=[],
                certifications=[],
            )
        )

    # 6. Education
    edu_block_ids: list[int] = []
    edu_entries: list[EducationDraftV2] = []
    for edu in _as_list(raw_profile.get("education")):
        if not isinstance(edu, dict):
            continue
        degree = _clean_text(edu.get("degree"))
        field = _clean_text(edu.get("fieldOfStudy"))
        school = _clean_text(edu.get("schoolName") or edu.get("school"))
        qualification = (
            f"{degree} — {field}" if degree and field else (degree or field)
        )
        start_raw = _format_apify_date(edu.get("startDate"))
        end_raw = _format_apify_date(edu.get("endDate"))
        period = _clean_text(edu.get("period"))
        dates_raw = (
            f"{start_raw} - {end_raw}".strip(" -")
            if (start_raw or end_raw)
            else period
        )
        if not (qualification or school or dates_raw):
            continue
        lines = [part for part in (qualification, school, dates_raw) if part]
        block_id = add_block(" | ".join(lines))
        edu_block_ids.append(block_id)
        edu_entries.append(
            EducationDraftV2(
                qualification=_fact(qualification, block_id),
                institution=_fact(school, block_id),
                dates_raw=_fact(dates_raw, block_id),
            )
        )
    if edu_entries:
        sections.append(
            SectionDraftV2(
                kind="education",
                block_ids=edu_block_ids,
                experience=None,
                project=None,
                declared_skills=[],
                languages=[],
                education=edu_entries,
                certifications=[],
            )
        )

    # 7. Certifications
    cert_block_ids: list[int] = []
    cert_entries: list[CertificationDraftV2] = []
    for cert in _as_list(raw_profile.get("certifications")):
        if not isinstance(cert, dict):
            continue
        name = _clean_text(cert.get("title") or cert.get("name"))
        if not name:
            continue
        issuer = _clean_text(cert.get("issuedBy") or cert.get("authority"))
        date_raw = _format_apify_date(cert.get("issuedAt"))
        lines = [part for part in (name, issuer, date_raw) if part]
        block_id = add_block(" | ".join(lines))
        cert_block_ids.append(block_id)
        cert_entries.append(
            CertificationDraftV2(
                name=EvidenceFact(text=name, block_id=block_id),
                issuer=_fact(issuer, block_id),
                date_raw=_fact(date_raw, block_id),
            )
        )
    if cert_entries:
        sections.append(
            SectionDraftV2(
                kind="other",
                block_ids=cert_block_ids,
                experience=None,
                project=None,
                declared_skills=[],
                languages=[],
                education=[],
                certifications=cert_entries,
            )
        )

    # 8. Languages
    lang_entries_raw: list[tuple[str, str]] = []
    for lang in _as_list(raw_profile.get("languages")):
        if isinstance(lang, dict):
            name = _clean_text(lang.get("name"))
            prof = _clean_text(lang.get("proficiency"))
        else:
            name = _clean_text(lang)
            prof = ""
        if not name:
            continue
        prof_label = _LINKEDIN_PROFICIENCY_LABELS.get(prof.upper(), prof) if prof else ""
        lang_entries_raw.append((name, prof_label))
    if lang_entries_raw:
        lang_lines = [
            f"{name} ({level})" if level else name
            for name, level in lang_entries_raw
        ]
        lang_block_id = add_block("Langues : " + ", ".join(lang_lines))
        sections.append(
            SectionDraftV2(
                kind="languages",
                block_ids=[lang_block_id],
                experience=None,
                project=None,
                declared_skills=[],
                languages=[
                    LanguageDraftV2(
                        name=EvidenceFact(text=name, block_id=lang_block_id),
                        level_raw=_fact(level, lang_block_id),
                    )
                    for name, level in lang_entries_raw
                ],
                education=[],
                certifications=[],
            )
        )

    draft = ProfileDraftV2(
        name=_fact(full_name, identity_block_id),
        email=_fact(email, identity_block_id),
        phone=_fact(phone, identity_block_id),
        residence_city=_fact(city, identity_block_id),
        residence_country=_fact(country, identity_block_id),
        declared_titles=[EvidenceFact(text=headline, block_id=identity_block_id)] if headline else [],
        identity_block_ids=[identity_block_id],
        sections=sections,
    )
    validate_extraction_references(draft, blocks)
    return draft, blocks


def ingest_linkedin_profile_v2(
    raw_profile: dict[str, Any],
    *,
    embedder: Callable[[list[str]], list[list[float]]] | None = None,
) -> dict[str, Any]:
    """Build a complete V2 analysis + embedded passages payload from an Apify profile."""
    draft, blocks = build_linkedin_draft_and_blocks(raw_profile)
    extraction = V2ExtractionResult(
        draft=draft,
        unassigned_block_ids=[],
        model=LINKEDIN_V2_MODEL,
        schema_version=CV_V2_SCHEMA_VERSION,
        prompt_version=LINKEDIN_V2_PROMPT_VERSION,
        attempts=0,
        usage={},
        elapsed_ms=0,
    )
    profile = adapt_v2_to_legacy_profile(extraction, blocks, include_extraction_v2=True)
    try:
        passages = build_passages(profile, blocks)
    except PipelineError as error:
        raise LinkedInMappingError(
            "LinkedIn profile has no exploitable experience, project, or skills passages."
        ) from error

    embed_fn = embedder or embed_texts
    vectors = embed_fn([passage["text"] for passage in passages])
    for passage, vector in zip(passages, vectors, strict=True):
        passage["embedding"] = vector

    return {
        "profile": profile,
        "blocks": blocks,
        "passages": passages,
        "embedding_model": OPENROUTER_EMBED_MODEL,
        "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
    }
