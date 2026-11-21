import asyncio
import json
from io import BytesIO
from pathlib import Path

import fitz
import httpx
import pytest
from fastapi.testclient import TestClient
from fastapi import UploadFile
from starlette.datastructures import Headers

from app.main import (MAX_OLLAMA_TEXT_CHARS, app, column_segments, pdf_text, normalized_date,
                      reconcile_source_blocks, identity_from_blocks, event_sources_from_blocks,
                      remove_resolved_date_warnings, Extraction, Entry, Identity, title_in_block,
                      stage_section, validate_grounding, TextBlock, source_title)
from app.main import extract_pdf


def make_pdf(pages: list[str]) -> bytes:
    document = fitz.open()
    for text in pages:
        page = document.new_page()
        if text:
            page.insert_text((72, 72), text)
    data = document.tobytes()
    document.close()
    return data


def test_extract_pdf_pages_and_provenance(monkeypatch):
    async def fake_post(self, url, **kwargs):
        prompt = kwargs["json"]["messages"][0]["content"]
        assert "Licence Informatique" in prompt and "Projet Java" in prompt
        result = {"identity": {}, "education": [{"title": "Licence Informatique",
                  "organization": None, "start_date": "2021", "end_date": None,
                  "description": None, "evidence": "Licence Informatique 2021"}],
                  "internships": [], "experience": [], "projects": [],
                  "certifications": [], "skills": ["Java"]}
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    pdf = make_pdf(["Licence Informatique 2021", "Projet Java"])
    response = TestClient(app).post("/extract-pdf", files={"file": ("cv.pdf", pdf, "application/pdf")})
    assert response.status_code == 200
    body = response.json()
    assert body["page_count"] == 2
    assert body["event_sources"]["education"][0]["page"] == 1
    assert body["text_blocks"][1]["page"] == 2
    assert not body["truncated"]


def test_scanned_pdf_and_size_rejected():
    client = TestClient(app)
    scanned = client.post("/extract-pdf", files={"file": ("scan.pdf", make_pdf([""]), "application/pdf")})
    assert scanned.status_code == 422
    assert "OCR" in scanned.json()["detail"]
    oversized = client.post("/extract-pdf", files={"file": ("large.pdf", b"%PDF-" + b"x" * (10 * 1024 * 1024), "application/pdf")})
    assert oversized.status_code == 413


def test_pdf_resource_limits_and_corruption(monkeypatch):
    client = TestClient(app)
    monkeypatch.setenv("PDF_MAX_PAGES", "1")
    response = client.post("/extract-pdf", files={"file": ("cv.pdf", make_pdf(["First", "Second"]), "application/pdf")})
    assert response.status_code == 413
    monkeypatch.setenv("PDF_MAX_PAGES", "20")
    monkeypatch.setenv("PDF_MAX_EXTRACTED_CHARS", "5")
    response = client.post("/extract-pdf", files={"file": ("cv.pdf", make_pdf(["Text exceeds limit"]), "application/pdf")})
    assert response.status_code == 413
    monkeypatch.setenv("PDF_MAX_EXTRACTED_CHARS", "100000")
    monkeypatch.setenv("PDF_MAX_BLOCKS", "1")
    response = client.post("/extract-pdf", files={"file": ("cv.pdf", make_pdf(["One", "Two"]), "application/pdf")})
    assert response.status_code == 413
    response = client.post("/extract-pdf", files={"file": ("cv.pdf", b"%PDF-corrupt", "application/pdf")})
    assert response.status_code == 422
    assert "corrupt" not in response.text


def test_multipart_total_limit_before_parsing():
    response = TestClient(app).post("/extract-pdf", files={
        "file": ("cv.pdf", make_pdf(["Valid"]), "application/pdf"),
        "padding": ("padding.bin", b"x" * (11 * 1024 * 1024), "application/octet-stream"),
    })
    assert response.status_code == 413


def test_ollama_error_does_not_expose_cv(monkeypatch):
    async def failed_post(self, url, **kwargs):
        raise httpx.ConnectError("private CV data", request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", failed_post)
    response = TestClient(app).post("/extract-pdf", files={"file": ("cv.pdf", make_pdf(["Private"]), "application/pdf")})
    assert response.status_code == 503
    assert "private CV data" not in response.text


def test_text_limit_is_reported(monkeypatch):
    from app import main
    monkeypatch.setattr(main, "MAX_OLLAMA_TEXT_CHARS", 30)
    async def fake_post(self, url, **kwargs):
        assert len(kwargs["json"]["messages"][0]["content"].split("CV:\n", 1)[1]) <= 30
        result = {"identity": {}, "education": [], "internships": [],
                  "experience": [], "projects": [], "certifications": [], "skills": ["Java"]}
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    pdf = make_pdf(["Java " * 20])
    response = TestClient(app).post("/extract-pdf", files={"file": ("cv.pdf", pdf, "application/pdf")})
    assert response.status_code == 200
    assert response.json()["truncated"]
    assert "tronqué" in response.json()["warnings"][-1]


def test_column_split_and_date_precision():
    pdf = make_pdf(["Formation Licence 2021"])
    _, blocks, _, _ = pdf_text(pdf)
    assert len(column_segments(pdf, blocks)) == 1
    assert normalized_date("April 2024", "04/2024") == "2024-04"
    assert normalized_date("2024-04-15", "04/2024") is None


@pytest.mark.parametrize("initial_stages", ["complete", "empty", "unjustified"])
def test_two_column_pdf_keeps_three_stages_and_all_thirteen_events(monkeypatch, initial_stages):
    """Complete first pass makes two calls; empty internships triggers one focused call."""
    entries = {
        "education": [("Baccalauréat scientifique", "Lycée", "09/2017", "06/2018"),
                      ("DUT Informatique", "Institut", "09/2018", "06/2020"),
                      ("Licence informatique", "Université", "09/2020", "06/2022")],
        "internships": [("Stage d'initiation", "Entreprise A", "04/2019", "06/2019"),
                        ("Stage de développement web", "Entreprise B", "03/2020", "06/2020"),
                        ("Stage de fin d'études Backend Java", "Entreprise C", "02/2022", "06/2022")],
        "experience": [("Développeur Java", "Entreprise D", "07/2022", "12/2022"),
                       ("Ingénieur logiciel", "Entreprise E", "01/2023", "12/2023"),
                       ("Lead développeur", "Entreprise F", "01/2024", "12/2024")],
        "projects": [("Projet API", "Université", "01/2021", "03/2021"),
                     ("Projet portail", "Université", "09/2021", "12/2021")],
        "certifications": [("Certification cloud", "Organisme A", "03/2023", "03/2023"),
                           ("Certification Java", "Organisme B", "05/2024", "05/2024")],
    }
    document = fitz.open()
    first = document.new_page()
    def write(page, x, rows):
        y = 60
        for heading, field in rows:
            page.insert_text((x, y), heading)
            y += 30
            for title, organization, start, end in entries[field]:
                page.insert_text((x, y), f"{title} {start} - {end}\n{organization}")
                y += 52
    write(first, 55, [("FORMATION", "education")])
    second = document.new_page()
    write(second, 55, [("STAGES PROFESSIONNELS", "internships"), ("CERTIFICATIONS", "certifications")])
    write(second, 330, [("EXPERIENCES PROFESSIONNELLES", "experience"), ("PROJETS", "projects")])
    data = document.tobytes()
    document.close()
    _, blocks, _, _ = pdf_text(data)
    assert len(column_segments(data, blocks)) == 2

    calls = []
    async def fake_post(self, url, **kwargs):
        request = kwargs["json"]
        source = request["messages"][0]["content"].split("CV:\n", 1)[1]
        fields = request["format"]["properties"]
        calls.append(set(fields) - {"skills"})
        if "FORMATION" in source and "CERTIFICATIONS" in source:
            assert "internships" in fields
        result = {field: [{"title": title, "organization": organization,
                           "start_date": f"{start[3:]}-{start[:2]}", "end_date": f"{end[3:]}-{end[:2]}"}
                          for title, organization, start, end in rows if title in source]
                  for field, rows in entries.items() if field in fields}
        if initial_stages == "empty" and set(fields) != {"internships", "skills"}:
            result["internships"] = []
        if initial_stages == "unjustified" and set(fields) != {"internships", "skills"}:
            result["internships"] = [{**item, "title": "Stage sans preuve"} for item in result.get("internships", [])]
        result["skills"] = []
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract-pdf", files={"file": ("cv.pdf", data, "application/pdf")})
    assert response.status_code == 200, response.status_code
    body = response.json()
    extraction = body["extraction"]
    assert {field: len(extraction[field]) for field in entries} == {
        "education": 3, "internships": 3, "experience": 3, "projects": 2, "certifications": 2}
    assert sum(len(extraction[field]) for field in entries) == 13
    assert [event["start_date"] for event in extraction["internships"]] == ["2019-04", "2020-03", "2022-02"]
    assert len(calls) == (2 if initial_stages == "complete" else 3)
    if initial_stages != "complete":
        assert calls[-1] == {"internships"}
    assert all(len(body["event_sources"][field]) == len(extraction[field]) for field in entries)
    for event, source in zip(extraction["internships"], body["event_sources"]["internships"]):
        assert source["page"] == 2
        assert next(block for block in blocks if (block.page, block.block) == (source["page"], source["block"])).text == source["evidence"]
        assert event["title"] in source["evidence"]
    ordered = sorted((event["start_date"], event["title"]) for field in entries for event in extraction[field])
    assert len({title for _, title in ordered}) == 13
    assert ordered.index(("2018-09", "DUT Informatique")) < ordered.index(("2019-04", "Stage d'initiation"))
    assert next(event for event in extraction["education"] if event["title"] == "DUT Informatique")["end_date"] == "2020-06"


@pytest.mark.parametrize("heading", ["STAGES", "Stages professionnels", "Internships"])
def test_stage_section_aliases_and_source_grounding(heading):
    section, truncated = stage_section([f"FORMATION\nLicence 2019\n{heading}\nStage web 03/2020 - 06/2020\nEntreprise\nPROJETS\nProjet distinct"])
    assert not truncated
    assert "Stage web" in section and "Projet distinct" not in section
    raw = {"education": [], "internships": [], "experience": [{"title": "Stage web", "organization": "Entreprise",
           "start_date": "2020-03", "end_date": "2020-06", "evidence": "Stage web 03/2020 - 06/2020\nEntreprise"}],
           "projects": [], "certifications": [], "skills": []}
    result = validate_grounding(raw, section)
    assert len(result.internships) == 1 and result.experience == []
    raw["experience"][0]["title"] = "Stage inventé"
    with pytest.raises(ValueError, match="entièrement inexploitable"):
        validate_grounding(raw, section)


def test_source_blocks_restore_missing_education_and_organization():
    segment = "FORMATION\nJuin 2021\nBaccalaureat sciences mathématiques\nLycée Ibn Tofail - Agadir\nCERTIFICATIONS\nNovembre 2025\nAWS Certified Cloud Practitioner\nAWS Training"
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[], projects=[],
                            certifications=[Entry(title="AWS Certified Cloud Practitioner", organization=None,
                                                  start_date="2025-11", end_date=None,
                                                  evidence="Novembre 2025\nAWS Certified Cloud Practitioner\nAWS Training")],
                            skills=[])
    reconcile_source_blocks(extraction, [segment])
    assert [(e.title, e.organization, e.start_date) for e in extraction.education] == [
        ("Baccalaureat sciences mathématiques", "Lycée Ibn Tofail - Agadir", "2021-06")]
    assert extraction.certifications[0].organization == "AWS Training"


def test_existing_pdfs_validate_title_dates_and_block_provenance(monkeypatch):
    fixtures = [
        (Path("../tests/fixtures/cv-reference-ten-events.pdf"), "Licence en informatique", "Université Cadi Ayyad - Marrakech", "2021-09", 1),
        (Path("tests/fixtures/CV_Test_Chronologie_Salma_El_Fassi.pdf"), "SmartStock - Application de gestion de stock", "Projet personnel", "Mai 2023", 2),
    ]
    for path, title, organization, date, page in fixtures:
        async def fake_post(self, url, **kwargs):
            entry = {"title": title, "organization": organization, "start_date": date,
                     "end_date": None, "evidence": title}
            result = {"education": [entry] if page == 1 else [], "internships": [],
                      "experience": [], "projects": [entry] if page == 2 else [],
                      "certifications": [], "skills": []}
            return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                                  request=httpx.Request("POST", url))
        monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
        response = TestClient(app).post("/extract-pdf", files={"file": (path.name, path.read_bytes(), "application/pdf")})
        assert response.status_code == 200
        field = "education" if page == 1 else "projects"
        event = response.json()["extraction"][field][0]
        assert event["organization"] == organization
        assert event["start_date"] == ("2021-09" if page == 1 else "2023-05")
        assert title.replace(" - ", " ").split()[0] in event["evidence"]
        assert response.json()["event_sources"][field][0]["page"] == page


def test_july_is_not_june():
    assert normalized_date("Juillet 2020", "Juillet 2020") == "2020-07"
    assert normalized_date("juillet 2023", "Mai 2023 - juillet 2023") == "2023-07"
    from app.main import period_from_source, source_title
    assert period_from_source("Stagiaire DevOps Mars 2024 - août 2024") == ("2024-03", "2024-08")
    assert period_from_source("Développeuse Java Junior Septembre 2022 - décembre 2023") == ("2022-09", "2023-12")
    assert source_title("Bibliothèque numérique — Gestion des emprunts Février 2021 - mai 2021") == "Bibliothèque numérique — Gestion des emprunts"


def test_salma_source_recovers_diploma_and_complete_project_title():
    from app.main import reconcile_source_blocks
    path = Path("tests/fixtures/CV_Test_Chronologie_Salma_El_Fassi.pdf")
    data = path.read_bytes()
    _, blocks, _, _ = pdf_text(data)
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[],
                            projects=[Entry(title="SmartStock", organization="Projet personnel",
                                            start_date="2023-05", end_date="2023-06",
                                            evidence="SmartStock — Application de gestion de stock Mai 2023 - juillet 2023\nProjet personnel"),
                                      Entry(title="Bibliothèque numérique — Gestion des emprunts Février 2021",
                                            organization="EST Fès", start_date="2021-02", end_date="2021-05",
                                            evidence="Bibliothèque numérique — Gestion des emprunts Février 2021 - mai 2021\nEST Fès")],
                            certifications=[], skills=[])
    reconcile_source_blocks(extraction, column_segments(data, blocks))
    assert any("Baccalauréat Sciences Physiques" == item.title for item in extraction.education)
    project = extraction.projects[0]
    assert project.title == "SmartStock — Application de gestion de stock"
    assert (project.start_date, project.end_date) == ("2023-05", "2023-07")
    assert extraction.projects[1].title == "Bibliothèque numérique — Gestion des emprunts"
    assert any(item.title == "Baccalauréat Sciences Physiques" and item.start_date == "2019-06"
               for item in extraction.education)


def test_reference_diploma_recovery_keeps_source_precision():
    path = Path("../tests/fixtures/cv-reference-ten-events.pdf")
    data = path.read_bytes()
    _, blocks, _, _ = pdf_text(data)
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[], projects=[], certifications=[], skills=[])
    reconcile_source_blocks(extraction, column_segments(data, blocks))
    assert any(item.title == "Baccalaureat sciences mathématiques" and item.start_date == "2021-06"
               for item in extraction.education)


def test_saved_results_gain_identity_descriptions_and_exact_provenance():
    cases = [
        (Path("../tests/fixtures/cv-reference-ten-events.pdf"),
         Path("tests/extract_pdf_reference_optimized.json"), "YASMINE EL AMRANI", "Marrakech"),
        (Path("tests/fixtures/CV_Test_Chronologie_Salma_El_Fassi.pdf"),
         Path("tests/extract_pdf_salma_hybrid_real.json"), "SALMA EL FASSI", "Rabat"),
    ]
    for pdf_path, json_path, name, city in cases:
        data = pdf_path.read_bytes()
        _, blocks, _, _ = pdf_text(data)
        extraction = Extraction.model_validate(json.loads(json_path.read_text(encoding="utf-8"))["response"]["extraction"])
        reconcile_source_blocks(extraction, column_segments(data, blocks))
        identity_sources = identity_from_blocks(extraction, blocks)
        remove_resolved_date_warnings(extraction)
        sources = event_sources_from_blocks(extraction, blocks)
        assert extraction.identity.name == name
        assert extraction.identity.location == city
        assert extraction.identity.email and extraction.identity.phone
        for field in ("name", "email", "phone", "location"):
            proof = identity_sources[field]
            block = next(block for block in blocks if (block.page, block.block) == (proof.page, proof.block))
            assert proof.evidence == block.text
            assert getattr(extraction.identity, field) in proof.evidence
        for field in ("education", "internships", "experience", "projects", "certifications"):
            events = getattr(extraction, field)
            assert len(sources[field]) == len(events)
            for event, proof in zip(events, sources[field]):
                block = next(block for block in blocks if (block.page, block.block) == (proof.page, proof.block))
                assert proof.evidence == block.text
                assert title_in_block(event.title, block.text)
                assert event.description and event.description in event.evidence.replace("\n", " ")


def test_salma_event_sources_prefer_dated_title_blocks():
    path = Path("tests/fixtures/CV_Test_Chronologie_Salma_El_Fassi.pdf")
    _, blocks, _, _ = pdf_text(path.read_bytes())
    saved = json.loads(Path("tests/extract_pdf_salma_hybrid_real.json").read_text(encoding="utf-8"))["response"]
    extraction = Extraction.model_validate(saved["extraction"])
    sources = event_sources_from_blocks(extraction, blocks)
    full_stack = next((event, source) for event, source in zip(extraction.experience, sources["experience"])
                      if event.title == "Développeuse Full Stack")
    assert (full_stack[1].page, full_stack[1].block) == (1, 7)
    for field in ("education", "internships", "experience", "projects", "certifications"):
        for event, source in zip(getattr(extraction, field), sources[field]):
            candidates = [block for block in blocks if title_in_block(event.title, block.text)]
            dated = [block for block in candidates if any(date and date[:4] in block.text
                     for date in (event.start_date, event.end_date))]
            if dated:
                assert source.evidence in [block.text for block in dated]


def test_resolved_date_warning_is_removed():
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[Entry(title="Licence", organization=None, start_date="2021-09",
                                             end_date="2024-06", evidence="Licence Septembre 2021 - juin 2024")],
                            internships=[], experience=[], projects=[], certifications=[], skills=[],
                            warnings=["education[0]: date ramenée à l'année attestée: 2021-01",
                                      "education[0]: date inconnue normalisée à null"])
    remove_resolved_date_warnings(extraction)
    assert extraction.warnings == []


@pytest.mark.parametrize("filename,expected", [
    ("cv-alice-fictif.pdf", "Alice Martin"),
    ("cv-bilal-fictif.pdf", "Bilal Mansouri"),
    ("cv-nora-deux-colonnes.pdf", "Nora El Amrani"),
    ("cv-reference-ten-events.pdf", "YASMINE EL AMRANI"),
])
def test_pdf_header_name_has_exact_block_proof(filename, expected):
    _, blocks, _, _ = pdf_text((Path("../tests/fixtures") / filename).read_bytes())
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[], projects=[], certifications=[], skills=[])
    proofs = identity_from_blocks(extraction, blocks)
    assert extraction.identity.name == expected
    source = proofs["name"]
    assert source.evidence == next(block.text for block in blocks if (block.page, block.block) == (source.page, source.block))
    assert expected in source.evidence


def test_uncertain_header_is_not_a_name():
    blocks = [TextBlock(page=1, block=1, text="Data Engineer"),
              TextBlock(page=1, block=2, text="contact@example.test")]
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[], projects=[], certifications=[], skills=[])
    proofs = identity_from_blocks(extraction, blocks)
    assert extraction.identity.name is None
    assert "name" not in proofs
    labeled = [TextBlock(page=1, block=1, text="Nom : Jeanne Dupont")]
    assert identity_from_blocks(extraction, labeled)["name"].block == 1
    assert extraction.identity.name == "Jeanne Dupont"


@pytest.mark.parametrize("filename", ["cv-alice-fictif.pdf", "cv-bilal-fictif.pdf"])
def test_pdf_project_date_title_description_and_provenance(filename):
    data = (Path("../tests/fixtures") / filename).read_bytes()
    text, blocks, _, _ = pdf_text(data)
    heading = next(block for block in blocks if ("Portail RH" in block.text if filename.startswith("cv-alice")
                                                 else block.text.startswith("2023 |")))
    description = next(block.text for block in blocks if block.block == heading.block + 1)
    raw = {"identity": {}, "education": [], "internships": [], "experience": [],
           "projects": [{"title": heading.text, "organization": description,
                         "start_date": None, "end_date": None,
                         "evidence": heading.text + "\n" + description}],
           "certifications": [], "skills": []}
    extraction = validate_grounding(raw, text)
    reconcile_source_blocks(extraction, column_segments(data, blocks))
    identity_sources = identity_from_blocks(extraction, blocks)
    sources = event_sources_from_blocks(extraction, blocks)
    project = extraction.projects[0]
    assert project.title == heading.text.split("|", 1)[1].strip()
    assert (project.start_date, project.end_date) == (("2024-02", "2024-06") if filename.startswith("cv-alice") else ("2023", None))
    assert project.description == description
    assert project.organization is None
    assert extraction.identity.name == ("Alice Martin" if filename.startswith("cv-alice") else "Bilal Mansouri")
    assert identity_sources["name"].evidence == blocks[0].text
    assert sources["projects"][0].model_dump() == {"page": heading.page, "block": heading.block, "evidence": heading.text}
    assert source_title("Portail RH | 2024-02 - 2024-06") == "Portail RH"
    assert source_title("Projet 2024 | Université") == "Projet 2024 | Université"


def test_project_title_and_period_on_final_source_line():
    line = "2024-02 - 2024-06 | Portail RH"
    extraction = Extraction(identity=Identity(name=None, email=None, phone=None, location=None),
                            education=[], internships=[], experience=[], certifications=[], skills=[],
                            projects=[Entry(title=line, organization=None, start_date=None,
                                            end_date=None, evidence=line)])
    reconcile_source_blocks(extraction, [line])
    assert (extraction.projects[0].title, extraction.projects[0].start_date,
            extraction.projects[0].end_date) == ("Portail RH", "2024-02", "2024-06")


@pytest.mark.parametrize("filename", ["cv-alice-fictif.pdf", "cv-bilal-fictif.pdf"])
def test_extract_pdf_pipeline_with_simulated_ollama_keeps_name_and_project(monkeypatch, filename):
    data = (Path("../tests/fixtures") / filename).read_bytes()
    _, blocks, _, _ = pdf_text(data)
    heading = next(block for block in blocks if ("Portail RH" in block.text if filename.startswith("cv-alice")
                                                 else block.text.startswith("2023 |")))

    async def fake_post(self, url, **kwargs):
        result = {"education": [], "internships": [], "experience": [],
                  "projects": [{"title": heading.text, "organization": None,
                                "start_date": None, "end_date": None}],
                  "certifications": [], "skills": []}
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    upload = UploadFile(file=BytesIO(data), filename=filename,
                        headers=Headers({"content-type": "application/pdf"}))
    body = asyncio.run(extract_pdf(upload))
    project = body.extraction.projects[0]
    assert body.extraction.identity.name == ("Alice Martin" if filename.startswith("cv-alice") else "Bilal Mansouri")
    assert project.title == heading.text.split("|", 1)[1].strip()
    assert project.description == next(block.text for block in blocks if block.block == heading.block + 1)
    assert (body.event_sources["projects"][0].page, body.event_sources["projects"][0].block) == (heading.page, heading.block)
