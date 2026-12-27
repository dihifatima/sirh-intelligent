"""Docling PDF reader returning ordered text/table blocks with page provenance."""

from __future__ import annotations

from pathlib import Path

from .errors import PipelineError
from .llm_client import write_json

MAX_PDF_PAGES = 10
MAX_EXTRACTED_CHARACTERS = 24_000


class PdfInputError(PipelineError):
    def __init__(self, code: str, status: int, message: str):
        super().__init__(message)
        self.code = code
        self.status = status


def validate_pdf(pdf: Path, *, ocr: bool) -> None:
    from pypdfium2 import PdfDocument, PdfiumError
    from pypdfium2.raw import FPDF_ERR_PASSWORD

    try:
        document = PdfDocument(pdf)
    except PdfiumError as error:
        if error.err_code == FPDF_ERR_PASSWORD:
            raise PdfInputError("PDF_ENCRYPTED", 422, "The PDF requires a password.") from None
        raise PdfInputError("PDF_INVALID", 422, "The PDF cannot be opened.") from None
    try:
        pages = len(document)
        if pages > MAX_PDF_PAGES:
            raise PdfInputError("PDF_TOO_MANY_PAGES", 413, "The PDF exceeds 10 pages.")
        if pages == 0:
            raise PdfInputError("PDF_INVALID", 422, "The PDF has no pages.")
        if not ocr and not any(_has_text(document, index) for index in range(pages)):
            raise PdfInputError("PDF_NO_TEXT", 422, "The PDF contains no extractable text.")
    except PdfiumError:
        raise PdfInputError("PDF_INVALID", 422, "The PDF cannot be read.") from None
    finally:
        document.close()


def _has_text(document, index: int) -> bool:
    page = document[index]
    try:
        text = page.get_textpage()
        try:
            return text.count_chars() > 0
        finally:
            text.close()
    finally:
        page.close()


def read_pdf(pdf: Path, folder: Path, *, ocr: bool = False) -> list[dict]:
    validate_pdf(pdf, ocr=ocr)
    # Load the heavy PDF stack only when ingesting a PDF.
    from docling.datamodel.base_models import InputFormat
    from docling.datamodel.pipeline_options import PdfPipelineOptions
    from docling.document_converter import DocumentConverter, PdfFormatOption
    from docling_core.types.doc import TableItem

    options = PdfPipelineOptions()
    options.do_ocr = ocr
    options.enable_remote_services = False
    converter = DocumentConverter(
        format_options={
            InputFormat.PDF: PdfFormatOption(pipeline_options=options),
        }
    )
    result = converter.convert(pdf, max_num_pages=MAX_PDF_PAGES, max_file_size=20 * 1024 * 1024)
    if result.status.value != "success":
        raise PipelineError(f"Docling conversion status: {result.status.value}. Inspect the PDF.")
    doc = result.document
    doc.save_as_json(folder / "docling.json")
    (folder / "docling.md").write_text(doc.export_to_markdown(), encoding="utf-8")
    blocks: list[dict] = []
    for item, _ in doc.iterate_items():
        content = (
            item.export_to_markdown(doc=doc)
            if isinstance(item, TableItem)
            else getattr(item, "text", "")
        )
        if content and content.strip():
            blocks.append(
                {
                    "id": len(blocks) + 1,
                    "text": content.strip(),
                    "pages": sorted({p.page_no for p in item.prov}),
                    "docling_ref": item.self_ref,
                }
            )
    write_json(folder / "blocks.json", blocks)
    validate_extracted_text(blocks)
    return blocks


def validate_extracted_text(blocks: list[dict]) -> None:
    if not blocks:
        raise PdfInputError("PDF_NO_TEXT", 422, "The PDF contains no extractable text.")
    if sum(len(block["text"]) for block in blocks) > MAX_EXTRACTED_CHARACTERS:
        raise PdfInputError(
            "PDF_TOO_MUCH_TEXT", 413, "The PDF exceeds 24,000 extracted characters."
        )
