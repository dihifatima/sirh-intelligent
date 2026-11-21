import json
import os
import re
import unicodedata
import asyncio
import time

import httpx
from fastapi import FastAPI, HTTPException, UploadFile, File
from starlette.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError

MODEL = "qwen2.5:1.5b-instruct"
OLLAMA_URL = os.getenv("OLLAMA_URL", "http://127.0.0.1:11434").rstrip("/")


def ollama_timeout_seconds() -> float:
    timeout = float(os.getenv("OLLAMA_TIMEOUT_SECONDS", "120"))
    if timeout <= 0:
        raise ValueError("OLLAMA_TIMEOUT_SECONDS must be positive")
    return timeout


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Identity(StrictModel):
    name: str | None
    email: str | None
    phone: str | None
    location: str | None


class Entry(StrictModel):
    title: str
    organization: str | None
    start_date: str | None
    end_date: str | None
    description: str | None = None
    evidence: str


class Extraction(StrictModel):
    identity: Identity
    education: list[Entry]
    internships: list[Entry]
    experience: list[Entry]
    projects: list[Entry]
    certifications: list[Entry]
    skills: list[str]
    warnings: list[str] = Field(default_factory=list)


def fold(value: str) -> str:
    return "".join(c for c in unicodedata.normalize("NFKD", value.casefold()) if not unicodedata.combining(c))


def match_key(value: str) -> str:
    return " ".join(re.findall(r"[a-z0-9]+", fold(value)))


def title_in_block(title: str, block: str) -> bool:
    target, text = match_key(title), match_key(block)
    return bool(target and re.search(r"(?:^| )" + re.escape(target) + r"(?: |$)", text))


def source_evidence(title: str, source: str) -> str | None:
    lines = source.splitlines()
    matches = [i for i, line in enumerate(lines) if title_in_block(title, line)]
    index = next((i for i in matches if re.search(r"\b(?:19|20)\d{2}\b", lines[i])), matches[0] if matches else None)
    return "\n".join(lines[max(0, index - 1):min(len(lines), index + 3)]) if index is not None else None


def supported_date(date: str, evidence: str) -> bool:
    if re.fullmatch(r"\d{4}", date):
        return date in evidence
    match = re.fullmatch(r"(\d{4})-(\d{2})", date)
    numeric = re.fullmatch(r"(\d{2})/(\d{4})", date)
    if numeric:
        return date in evidence and 1 <= int(numeric[1]) <= 12
    months = ("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")
    return bool(match and 1 <= int(match[2]) <= 12 and match[1] in evidence and fold(months[int(match[2]) - 1]) in fold(evidence))


def normalized_date(date: str, evidence: str) -> str | None:
    if supported_date(date, evidence):
        return f"{date[3:]}-{date[:2]}" if re.fullmatch(r"\d{2}/\d{4}", date) else date
    names = ("janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout", "septembre", "octobre", "novembre", "decembre")
    english = ("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    match = re.fullmatch(r"([^\s]+)\s+(\d{4})", fold(date).replace("�", ""))
    if match and match[2] in evidence:
        month = match[1]
        index = next((i for i, name in enumerate(names) if name == month or english[i] == month), None)
        if index is not None and (names[index] in fold(evidence) or english[index] in fold(evidence) or f"{index + 1:02d}/{match[2]}" in evidence):
            return f"{match[2]}-{index + 1:02d}"
    return None


MONTH_WORDS = "janvier|fevrier|mars|avril|mai|juin|juillet|aout|septembre|octobre|novembre|decembre"
MONTH_NUMBER = {name: number for number, name in enumerate(MONTH_WORDS.split("|"), start=1)}
DATE_TOKEN = rf"(?:{MONTH_WORDS})(?:\s+\d{{4}})?|\d{{2}}/\d{{4}}|\d{{4}}-\d{{2}}|\d{{4}}"


def period_from_source(line: str) -> tuple[str | None, str | None]:
    """Read only the date line itself; never infer a missing month or day."""
    plain = fold(line)
    tokens = list(re.finditer(rf"\b({DATE_TOKEN})\b", plain))
    if not tokens:
        return None, None
    year = next((match.group() for match in tokens if re.fullmatch(r"\d{4}", match.group())), None)
    def convert(token: str, shared_year: str | None) -> str | None:
        parts = token.split()
        if parts[0] in MONTH_NUMBER:
            stated_year = parts[1] if len(parts) == 2 else shared_year
            return f"{stated_year}-{MONTH_NUMBER[parts[0]]:02d}" if stated_year else None
        if re.fullmatch(r"\d{2}/\d{4}", token):
            return f"{token[3:]}-{token[:2]}"
        return token if re.fullmatch(r"\d{4}(?:-\d{2})?", token) else None
    explicit_years = re.findall(r"\b(?:19|20)\d{2}\b", plain)
    shared_year = explicit_years[-1] if len(set(explicit_years)) == 1 and explicit_years else None
    dates = [convert(match.group(), shared_year) for match in tokens]
    dates = [date for date in dates if date]
    if not dates:
        return None, None
    return dates[0], dates[1] if len(dates) > 1 else None


def source_title(line: str) -> str:
    parts = [part.strip() for part in line.split("|")]
    if len(parts) > 1:
        def date_part(part: str) -> bool:
            if not period_from_source(part)[0]:
                return False
            remainder = re.sub(rf"\b(?:{DATE_TOKEN})\b", "", fold(part))
            return not re.sub(r"[\s\-–—→()./]|\bpresent\b|\ben cours\b", "", remainder)
        titles = [part for part in parts if part and not date_part(part)]
        if titles and any(date_part(part) for part in parts):
            return titles[0]
    plain = fold(line)
    match = re.search(rf"\b(?:{MONTH_WORDS})\s+\d{{4}}\b|\b\d{{2}}/\d{{4}}\b", plain)
    return line[:match.start()].strip(" -–—") if match else line.strip()


def validate_grounding(raw: dict, source: str) -> Extraction:
    if not isinstance(raw, dict):
        raise ValueError("JSON object required")
    warnings = []
    identity = {}
    identity_raw = raw.get("identity", {})
    for key in ("name", "email", "phone", "location"):
        value = identity_raw.get(key) if isinstance(identity_raw, dict) else None
        if isinstance(value, str) and value and fold(value) in fold(source) and value.casefold() != "cv":
            identity[key] = value
        else:
            identity[key] = None
            if value:
                warnings.append(f"identity.{key}: valeur sans preuve écartée")
    accepted = {}
    for field in ("education", "internships", "experience", "projects", "certifications"):
        accepted[field] = []
        values = raw.get(field, [])
        if not isinstance(values, list):
            warnings.append(f"{field}: liste invalide écartée")
            continue
        for index, value in enumerate(values):
            try:
                item = Entry.model_validate(value)
                for key in ("start_date", "end_date"):
                    if getattr(item, key) and getattr(item, key).strip().casefold() in ("null", "none", "unknown"):
                        item = item.model_copy(update={key: None})
                        warnings.append(f"{field}[{index}]: date inconnue normalisée à null")
                if not item.evidence or match_key(item.evidence) not in match_key(source):
                    span = source_evidence(item.title, source)
                    if not span and field == "projects":
                        candidates = [part.strip() for part in source.split(".") if fold(part.strip()).startswith("projet ")]
                        if len(candidates) == 1 and len(values) == 1:
                            span = candidates[0]
                    if not span:
                        raise ValueError("extrait source absent")
                    if field == "projects" and fold(item.title) not in fold(span):
                        item = item.model_copy(update={"title": span})
                        warnings.append(f"{field}[{index}]: intitulé corrigé depuis le CV")
                    item = item.model_copy(update={"evidence": span})
                    warnings.append(f"{field}[{index}]: extrait source corrigé depuis le CV")
                if not title_in_block(item.title, item.evidence):
                    span = source_evidence(item.title, source)
                    if span is None:
                        raise ValueError("intitulé sans preuve")
                    item = item.model_copy(update={"evidence": span})
                    warnings.append(f"{field}[{index}]: preuve rattachée aux blocs source")
                if item.organization and match_key(item.organization) not in match_key(item.evidence):
                    item = item.model_copy(update={"organization": None})
                    warnings.append(f"{field}[{index}]: organisme sans preuve écarté")
                if item.description and fold(item.description) not in fold(item.evidence):
                    item = item.model_copy(update={"description": None})
                    warnings.append(f"{field}[{index}]: description sans preuve écartée")
                for date in (item.start_date, item.end_date):
                    if date and (normalized := normalized_date(date, item.evidence)):
                        key = "start_date" if date == item.start_date else "end_date"
                        item = item.model_copy(update={key: normalized})
                    elif date:
                        year = date[:4]
                        if re.fullmatch(r"\d{4}-\d{2}(-\d{2})?", date) and year in item.evidence:
                            key = "start_date" if date == item.start_date else "end_date"
                            item = item.model_copy(update={key: year})
                            warnings.append(f"{field}[{index}]: date ramenée à l'année attestée: {date}")
                        else:
                            raise ValueError(f"date sans précision source: {date}")
                accepted[field].append(item)
            except (ValidationError, ValueError, TypeError) as exc:
                warnings.append(f"{field}[{index}]: {exc}")
    for field, other in (("experience", "projects"), ("certifications", "education")):
        kept = []
        for item in accepted[field]:
            if any(fold(item.title) == fold(peer.title) and fold(item.evidence) == fold(peer.evidence) for peer in accepted[other]):
                warnings.append(f"{field}: doublon de {other} écarté: {item.title}")
            else:
                kept.append(item)
        accepted[field] = kept
    remaining = []
    for item in accepted["experience"]:
        if match_key(item.title).startswith(("stagiaire ", "stage ")):
            if not any(fold(item.title) == fold(peer.title) for peer in accepted["internships"]):
                accepted["internships"].append(item)
            warnings.append(f"experience: stage reclassé: {item.title}")
        else:
            remaining.append(item)
    accepted["experience"] = remaining
    skills = []
    for skill in raw.get("skills", []) if isinstance(raw.get("skills", []), list) else []:
        if isinstance(skill, str) and skill and fold(skill) in fold(source):
            skills.append(skill)
        else:
            warnings.append(f"skills: compétence sans preuve écartée: {skill}")
    result = Extraction(identity=Identity(**identity), **accepted, skills=skills, warnings=warnings)
    if not any(accepted.values()) and not skills and not any(identity.values()):
        raise ValueError("réponse entièrement inexploitable")
    return result


class ExtractRequest(StrictModel):
    text: str = Field(min_length=1)


app = FastAPI(title="SIRH CV extraction")


class PdfUploadLimitMiddleware:
    """Bound the raw multipart stream before UploadFile can spool it to disk."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["path"] != "/extract-pdf" or scope["method"] != "POST":
            await self.app(scope, receive, send)
            return
        limit = 11 * 1024 * 1024
        headers = dict(scope.get("headers", []))
        try:
            declared = int(headers.get(b"content-length", b"0"))
        except ValueError:
            declared = 0
        if declared > limit:
            await JSONResponse({"detail": "Requête PDF supérieure à 11 Mo"}, status_code=413)(scope, receive, send)
            return
        chunks = []
        size = 0
        while True:
            message = await receive()
            if message["type"] != "http.request":
                return
            chunk = message.get("body", b"")
            size += len(chunk)
            if size > limit:
                await JSONResponse({"detail": "Requête PDF supérieure à 11 Mo"}, status_code=413)(scope, receive, send)
                return
            chunks.append(chunk)
            if not message.get("more_body", False):
                break
        body = b"".join(chunks)
        delivered = False

        async def replay():
            nonlocal delivered
            if not delivered:
                delivered = True
                return {"type": "http.request", "body": body, "more_body": False}
            return {"type": "http.disconnect"}

        await self.app(scope, replay, send)


app.add_middleware(PdfUploadLimitMiddleware)


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "UP"}

MAX_PDF_BYTES = 10 * 1024 * 1024
MAX_OLLAMA_TEXT_CHARS = 20_000


def pdf_limit(name: str, default: int) -> int:
    value = int(os.getenv(name, str(default)))
    if value < 1:
        raise ValueError(f"{name} must be positive")
    return value


def check_pdf_deadline(deadline: float) -> None:
    if time.monotonic() > deadline:
        raise HTTPException(413, "Limite de temps d'analyse PDF dépassée")


class TextBlock(StrictModel):
    page: int
    block: int
    text: str


class EventSource(StrictModel):
    page: int
    block: int
    evidence: str


class PdfExtraction(StrictModel):
    extraction: Extraction
    page_count: int
    text_blocks: list[TextBlock]
    identity_sources: dict[str, EventSource]
    event_sources: dict[str, list[EventSource]]
    truncated: bool
    warnings: list[str]


def pdf_text(data: bytes) -> tuple[str, list[TextBlock], int, bool]:
    import fitz

    max_pages = pdf_limit("PDF_MAX_PAGES", 20)
    max_blocks = pdf_limit("PDF_MAX_BLOCKS", 2000)
    max_chars = pdf_limit("PDF_MAX_EXTRACTED_CHARS", 100_000)
    deadline = time.monotonic() + pdf_limit("PDF_PARSE_TIMEOUT_SECONDS", 15)
    document = None
    try:
        document = fitz.open(stream=data, filetype="pdf")
        if document.is_encrypted:
            raise HTTPException(422, "PDF protégé par mot de passe")
        page_count = len(document)
        if page_count > max_pages:
            raise HTTPException(413, "Nombre de pages PDF dépassé")
        blocks = []
        total_chars = 0
        for page_number, page in enumerate(document, start=1):
            check_pdf_deadline(deadline)
            page_blocks = page.get_text("blocks", sort=True)
            check_pdf_deadline(deadline)
            for block_number, block in enumerate(page_blocks, start=1):
                if block[6] != 0:
                    continue
                value = " ".join(str(block[4]).split())
                if value:
                    total_chars += len(value)
                    if len(blocks) >= max_blocks or total_chars > max_chars:
                        raise HTTPException(413, "Texte ou blocs PDF trop volumineux")
                    blocks.append(TextBlock(page=page_number, block=block_number, text=value))
    except (ValueError, RuntimeError):
        raise HTTPException(422, "PDF invalide ou illisible") from None
    finally:
        if document is not None:
            document.close()
    if not blocks:
        raise HTTPException(422, "PDF sans texte extractible ; OCR nécessaire")
    selected = []
    remaining = MAX_OLLAMA_TEXT_CHARS
    for block in blocks:
        separator = "\n" if selected else ""
        if remaining <= len(separator):
            break
        piece = block.text[:remaining - len(separator)]
        selected.append(TextBlock(page=block.page, block=block.block, text=piece))
        remaining -= len(separator) + len(piece)
        if len(piece) < len(block.text):
            break
    text = "\n".join(block.text for block in selected)
    return text, selected, page_count, len(selected) < len(blocks) or len(selected[-1].text) < len(blocks[len(selected) - 1].text)


def column_segments(data: bytes, blocks: list[TextBlock]) -> list[str]:
    """Split genuine two-column pages while retaining all block text and headings."""
    import fitz

    document = fitz.open(stream=data, filetype="pdf")
    deadline = time.monotonic() + pdf_limit("PDF_PARSE_TIMEOUT_SECONDS", 15)
    columns = [[], []]
    counts = [0, 0]
    indexed = {(item.page, item.block): item for item in blocks}
    try:
        for number, page in enumerate(document, start=1):
            check_pdf_deadline(deadline)
            raw = page.get_text("blocks", sort=True)
            check_pdf_deadline(deadline)
            for index, block in enumerate(raw, start=1):
                selected = indexed.get((number, index))
                if selected is None:
                    continue
                side = 1 if block[0] >= page.rect.width * 0.40 else 0
                columns[side].append(selected.text)
                counts[side] += 1
    finally:
        document.close()
    if min(counts) < 5:
        return ["\n".join(item.text for item in blocks)]
    return ["\n".join(column) for column in columns]


def stage_section(segments: list[str], max_chars: int = 6000) -> tuple[str, bool]:
    """Select only source lines under an explicit internship heading."""
    stage_headings = {"stage", "stages", "stages professionnels", "stage professionnel",
                      "internship", "internships"}
    other_headings = {"formation", "formations", "formation et diplomes", "education",
                      "experiences", "experiences professionnelles", "experience professionnelle",
                      "projets", "projets academiques", "projects", "certifications",
                      "competences", "competences techniques", "skills", "profil", "profile"}
    selected = []
    for segment in segments:
        inside = False
        for line in segment.splitlines():
            heading = match_key(line.strip().rstrip(":"))
            if heading in stage_headings:
                inside = True
                selected.append(line)
            elif heading in other_headings:
                inside = False
            elif inside and line.strip():
                selected.append(line)
    if not selected:
        return "", False
    full = "\n".join(selected)
    return full[:max_chars], len(full) > max_chars


def identity_from_blocks(extraction: Extraction, blocks: list[TextBlock]) -> dict[str, EventSource]:
    values = extraction.identity.model_dump()
    proofs = {}
    first_page = [block for block in blocks if block.page == 1]
    email_block = next((index for index, block in enumerate(first_page[:6])
                        if re.search(r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}", block.text)), None)
    email_local = (first_page[email_block].text.split("@", 1)[0].split()[-1].lower()
                   if email_block is not None else "")
    for index, block in enumerate(first_page[:6]):
        candidate = re.sub(r"^(?:nom(?: complet)?|name)\s*:\s*", "", block.text.strip(), flags=re.I)
        labeled = candidate != block.text.strip()
        words = candidate.split()
        uppercase = bool(re.fullmatch(r"[A-ZÀ-Ý][A-ZÀ-Ý'’ -]+", candidate))
        titlecase = bool(re.fullmatch(r"[A-ZÀ-Ý][A-Za-zÀ-ÿ'’-]*(?:\s+[A-ZÀ-Ý][A-Za-zÀ-ÿ'’-]*){1,4}", candidate))
        local_parts = [part for part in re.split(r"[._+-]+", fold(email_local)) if part]
        corroborated = (email_block is not None and index < email_block and words
                        and fold(words[0]) in local_parts
                        and (fold(words[-1]) in local_parts or len(words) >= 3))
        if ("name" not in proofs and 2 <= len(words) <= 5 and len(candidate) <= 60
                and not candidate.upper().startswith("CV ")
                and (uppercase or (titlecase and (labeled or corroborated)))):
            values["name"] = candidate
            proofs["name"] = EventSource(page=block.page, block=block.block, evidence=block.text)
    for block in first_page:
        email = re.search(r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}", block.text)
        if not email:
            continue
        values["email"] = email.group()
        proofs["email"] = EventSource(page=block.page, block=block.block, evidence=block.text)
        phone = re.search(r"\+\d[\d\s().-]{6,}\d", block.text)
        if phone:
            values["phone"] = phone.group().strip()
            proofs["phone"] = EventSource(page=block.page, block=block.block, evidence=block.text)
        city = block.text.split("|", 1)[0].split(",", 1)[0].strip()
        if city and city != block.text and len(city) < 60:
            values["location"] = city
            proofs["location"] = EventSource(page=block.page, block=block.block, evidence=block.text)
        break
    extraction.identity = Identity(**values)
    return proofs


def event_sources_from_blocks(extraction: Extraction, blocks: list[TextBlock]) -> dict[str, list[EventSource]]:
    sources = {}
    for field in ("education", "internships", "experience", "projects", "certifications"):
        sources[field] = []
        for event in getattr(extraction, field):
            matches = [block for block in blocks if title_in_block(event.title, block.text)]
            def source_score(block: TextBlock) -> tuple[int, int]:
                years = [date[:4] for date in (event.start_date, event.end_date) if date]
                return (sum(year in block.text for year in set(years)),
                        bool(re.search(r"\b(?:19|20)\d{2}\b", block.text)))
            source = max(matches, key=source_score) if matches else None
            if source is None:
                extraction.warnings.append(f"{field}: provenance de bloc ambiguë pour {event.title}")
                continue
            sources[field].append(EventSource(page=source.page, block=source.block, evidence=source.text))
    return sources


def remove_resolved_date_warnings(extraction: Extraction) -> None:
    retained = []
    for warning in extraction.warnings:
        match = re.match(r"^(education|internships|experience|projects|certifications)\[(\d+)\]: (.+)$", warning)
        if match and ("date ramenée" in warning or "date inconnue normalisée" in warning):
            events = getattr(extraction, match[1])
            index = int(match[2])
            if index < len(events):
                event = events[index]
                if "date ramenée" in warning and any(date and re.fullmatch(r"\d{4}-\d{2}", date) for date in (event.start_date, event.end_date)):
                    continue
                if "date inconnue normalisée" in warning and event.start_date and event.end_date:
                    continue
        retained.append(warning)
    extraction.warnings = retained


def reconcile_source_blocks(extraction: Extraction, segments: list[str]) -> None:
    """Use adjacent source blocks to restore organizations and unambiguous education rows."""
    for segment in segments:
        lines = [line.strip() for line in segment.splitlines() if line.strip()]
        for field in ("education", "internships", "experience", "projects", "certifications"):
            for index, event in enumerate(getattr(extraction, field)):
                position = next((i for i, line in enumerate(lines) if title_in_block(event.title, line) and re.search(r"\b(?:19|20)\d{2}\b", line)), None)
                if position is None:
                    position = next((i for i, line in enumerate(lines) if match_key(line) == match_key(event.title)), None)
                if position is None:
                    continue
                candidate = lines[position + 1] if position + 1 < len(lines) else ""
                if field == "projects":
                    candidate = re.sub(r"^Projet (?:académique|de licence)\s*-\s*", "", candidate, flags=re.I)
                changes = {}
                if field == "projects":
                    complete = source_title(lines[position])
                    if title_in_block(event.title, complete) or title_in_block(complete, event.title):
                        changes["title"] = complete
                descriptive_project_line = field == "projects" and candidate.endswith(".") and not period_from_source(candidate)[0]
                if descriptive_project_line:
                    changes["description"] = candidate
                    changes["evidence"] = "\n".join(lines[position:position + 2])
                    if event.organization and match_key(event.organization) == match_key(candidate):
                        changes["organization"] = None
                elif candidate and fold(candidate) in fold(event.evidence) and not re.fullmatch(r"[A-ZÀ-Ý\s]+", candidate):
                    changes["organization"] = candidate
                description_lines = []
                other_titles = [item.title for category in ("education", "internships", "experience", "projects", "certifications")
                                for item in getattr(extraction, category) if item is not event]
                for line in lines[position + 2:position + 5]:
                    if (period_from_source(line)[0] or re.fullmatch(r"[A-ZÀ-Ý\s]+", line)
                            or any(title_in_block(title, line) for title in other_titles)
                            or "cv fictif" in fold(line)):
                        break
                    description_lines.append(line)
                    if line.endswith("."):
                        break
                if description_lines:
                    changes["description"] = " ".join(description_lines)
                    changes["evidence"] = "\n".join(lines[max(0, position - 1):position + 2 + len(description_lines)])
                date_line = lines[position] if period_from_source(lines[position])[0] else lines[position - 1] if position > 0 else ""
                start, end = period_from_source(date_line)
                if start:
                    changes.update(start_date=start, end_date=end)
                if changes:
                    getattr(extraction, field)[index] = event.model_copy(update=changes)
        in_education = False
        for position, line in enumerate(lines):
            heading = match_key(line)
            if heading in ("formation", "formation et diplomes"):
                in_education = True
                continue
            if heading in ("certifications", "stages", "experiences professionnelles", "projets", "projets academiques", "competences", "competences techniques"):
                in_education = False
            if not in_education or position + 1 >= len(lines):
                continue
            title = source_title(line)
            if not re.match(r"^(?:baccalaureat|bac|dut|licence|master|cycle ingenieur|ingenieur)\b", match_key(title)):
                continue
            date_line = line if period_from_source(line)[0] else lines[position - 1] if position else ""
            start, end = period_from_source(date_line)
            organization = lines[position + 1]
            if not start or not organization or any(match_key(item.title) == match_key(title) for item in extraction.education):
                continue
            evidence = "\n".join(lines[max(0, position - 1):position + 2])
            if title_in_block(title, line) and match_key(organization) in match_key(evidence):
                extraction.education.append(Entry(title=title, organization=organization,
                                                  start_date=start, end_date=end, evidence=evidence))
                extraction.warnings.append(f"education: diplôme explicite récupéré depuis les blocs source: {title}")


@app.post("/extract-pdf", response_model=PdfExtraction)
async def extract_pdf(file: UploadFile = File(...)) -> PdfExtraction:
    if file.content_type != "application/pdf" or not file.filename or not file.filename.lower().endswith(".pdf"):
        raise HTTPException(415, "Fichier PDF requis")
    data = await file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise HTTPException(413, "PDF supérieur à 10 Mo")
    if not data.startswith(b"%PDF-"):
        raise HTTPException(422, "Signature PDF invalide")
    text, blocks, page_count, truncated = pdf_text(data)
    segments = column_segments(data, blocks)
    if len(segments) == 1:
        extraction = await extract(ExtractRequest(text=text), source_windows=True)
    else:
        partial = await asyncio.gather(*(extract(ExtractRequest(text=segment), compact=True) for segment in segments), return_exceptions=True)
        usable = [item for item in partial if isinstance(item, Extraction)]
        if not usable:
            raise next(item for item in partial if isinstance(item, Exception))
        extraction = Extraction(
            identity=next((item.identity for item in usable if item.identity.name), usable[0].identity),
            **{field: list({(fold(event.title), fold(event.evidence)): event for item in usable for event in getattr(item, field)}.values())
               for field in ("education", "internships", "experience", "projects", "certifications")},
            skills=list(dict.fromkeys(skill for item in usable for skill in item.skills)),
            warnings=[warning for item in usable for warning in item.warnings]
            + [f"Segment {index + 1}: extraction indisponible" for index, error in enumerate(partial) if isinstance(error, Exception)],
        )
    if not extraction.internships:
        section, section_truncated = stage_section(segments)
        if section:
            try:
                targeted = await extract(ExtractRequest(text=section), compact=True, stage_only=True)
                extraction.internships = targeted.internships
                extraction.warnings.extend(targeted.warnings)
            except (HTTPException, ValueError):
                extraction.warnings.append("Section des stages présente, extraction ciblée indisponible")
            if section_truncated:
                extraction.warnings.append("Section des stages tronquée avant extraction ciblée")
    reconcile_source_blocks(extraction, segments)
    identity_sources = identity_from_blocks(extraction, blocks)
    remove_resolved_date_warnings(extraction)
    sources = event_sources_from_blocks(extraction, blocks)
    warnings = list(extraction.warnings)
    if truncated:
        warnings.append(f"Texte tronqué à {MAX_OLLAMA_TEXT_CHARS} caractères avant Ollama")
    return PdfExtraction(extraction=extraction, page_count=page_count, text_blocks=blocks,
                         identity_sources=identity_sources, event_sources=sources,
                         truncated=truncated, warnings=warnings)


@app.post("/extract", response_model=Extraction)
async def extract(request: ExtractRequest, compact: bool = False, source_windows: bool = False,
                  stage_only: bool = False) -> Extraction:
    event_schema = {"type": "object", "additionalProperties": False,
                    "properties": {"title": {"type": "string"}, "organization": {"type": ["string", "null"]},
                                   "start_date": {"type": ["string", "null"]}, "end_date": {"type": ["string", "null"]},
                                   "evidence": {"type": "string"}},
                    "required": ["title", "organization", "start_date", "end_date", "evidence"]}
    if compact:
        event_schema["properties"].pop("evidence")
        event_schema["required"].remove("evidence")
    fields = ("education", "internships", "experience", "projects", "certifications")
    if stage_only:
        fields = ("internships",)
    elif compact:
        fields = ("education", "internships", "certifications") if "FORMATION" in request.text and "CERTIFICATIONS" in request.text else ("internships", "experience", "projects")
    schema = {"type": "object", "additionalProperties": False,
              "properties": {**{field: {"type": "array", "items": event_schema} for field in fields},
                             "skills": {"type": "array", "items": {"type": "string"}}},
              "required": [*fields, "skills"]}
    prompt = (
        ("Extract every distinct internship from this internship section. Copy complete title, organization and stated dates. "
         "Do not create an event without a matching source title. " if stage_only else
         "Extract CV facts. Each event needs an exact source quote containing its title. "
         "Copy facts exactly. Academic projects are not jobs; degrees are not certificates. ")
        + "Dates: YYYY or YYYY-MM only if stated, otherwise null. No invented day. "
        "Use exact title lines, not section headings. Extract only these categories: "
        + ", ".join(fields) + ". Missing lists empty. JSON schema only.\nCV:\n" + request.text
    )
    timeout = ollama_timeout_seconds()
    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(
                f"{OLLAMA_URL}/api/chat",
                json={"model": MODEL, "messages": [{"role": "user", "content": prompt}],
                      "format": schema, "options": {"temperature": 0}, "stream": False},
            )
            response.raise_for_status()
    except httpx.TimeoutException:
        raise HTTPException(504, f"Ollama timed out after {timeout:g} seconds") from None
    except httpx.HTTPError:
        raise HTTPException(503, "Ollama unavailable") from None

    try:
        content = json.loads(response.json()["message"]["content"])
        if (compact or source_windows) and isinstance(content, dict):
            for field in ("education", "internships", "experience", "projects", "certifications"):
                for item in content.get(field, []) if isinstance(content.get(field, []), list) else []:
                    if not isinstance(item, dict):
                        continue
                    item["evidence"] = source_evidence(str(item.get("title", "")), request.text) or ""
        return validate_grounding(content, request.text)
    except (ValueError, KeyError, TypeError, ValidationError):
        raise HTTPException(502, "Invalid Ollama extraction response") from None
