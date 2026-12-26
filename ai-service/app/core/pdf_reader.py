"""Docling PDF reader returning ordered text/table blocks with page provenance."""

from __future__ import annotations

from pathlib import Path

from .errors import PipelineError
from .llm_client import write_json


def read_pdf(pdf: Path, folder: Path, *, ocr: bool = False) -> list[dict]:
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
    result = converter.convert(pdf, max_num_pages=10, max_file_size=20 * 1024 * 1024)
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
    if not blocks:
        raise PipelineError("No text found. For a scanned PDF, retry with --ocr.")
    if sum(len(b["text"]) for b in blocks) > 24000:
        raise PipelineError(
            "CV exceeds the MVP limit of 24,000 extracted characters. Nothing was truncated."
        )
    return blocks
