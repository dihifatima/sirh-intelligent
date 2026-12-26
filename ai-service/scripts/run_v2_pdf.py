"""Run the V2 CV extraction pipeline directly on a local PDF file path (no Docker).

Usage:
    python ai-service/scripts/run_v2_pdf.py "C:\\path\\to\\cv.pdf"
    python ai-service/scripts/run_v2_pdf.py "C:\\path\\to\\cv.pdf" --out result.json
    python ai-service/scripts/run_v2_pdf.py "C:\\path\\to\\cv.pdf" --with-embeddings
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dotenv import dotenv_values  # noqa: E402

from app.core.config import (  # noqa: E402
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    CvConfigurationError,
    load_cv_extraction_settings,
)
from app.core.embedding_client import embed_texts  # noqa: E402
from app.core.errors import PipelineError  # noqa: E402
from app.core.pdf_reader import read_pdf  # noqa: E402
from app.cv.adapter import extract_profile_v2  # noqa: E402
from app.cv.passages import build_passages  # noqa: E402

ROOT_DOTENV = ROOT.parent / ".env"
DEFAULT_OUTPUT_DIR = Path(__file__).resolve().parent / "output"


def _ensure_api_key() -> bool:
    if os.getenv("OPENROUTER_API_KEY", "").strip():
        return True
    if ROOT_DOTENV.exists():
        values = dotenv_values(ROOT_DOTENV, interpolate=False, encoding="utf-8-sig")
        key = (values.get("OPENROUTER_API_KEY") or "").strip()
        if key:
            os.environ["OPENROUTER_API_KEY"] = key
            return True
    return False


def _read_pdf_pymupdf(pdf_path: Path) -> list[dict]:
    """Local fallback PDF block extractor using PyMuPDF when Docling is not installed."""
    import fitz  # type: ignore[import-not-found]

    blocks: list[dict] = []
    with fitz.open(pdf_path) as document:
        if len(document) > 10:
            raise PipelineError("PDF exceeds the 10-page MVP limit.")
        for page_index, page in enumerate(document, start=1):
            raw_blocks = sorted(page.get_text("blocks"), key=lambda item: (round(item[1], 1), round(item[0], 1)))
            for block_index, item in enumerate(raw_blocks):
                text = (item[4] or "").strip()
                if text:
                    blocks.append(
                        {
                            "id": len(blocks) + 1,
                            "text": text,
                            "pages": [page_index],
                            "docling_ref": f"#/pymupdf/p{page_index}/b{block_index}",
                        }
                    )
    if not blocks:
        raise PipelineError("No text found in PDF (it may be scanned/image-only).")
    if sum(len(b["text"]) for b in blocks) > 24000:
        raise PipelineError("CV exceeds the MVP limit of 24,000 extracted characters.")
    return blocks


def _extract_blocks(pdf_path: Path, folder: Path, *, parser: str, ocr: bool) -> tuple[list[dict], str]:
    if parser == "pymupdf":
        return _read_pdf_pymupdf(pdf_path), "pymupdf"
    try:
        return read_pdf(pdf_path, folder, ocr=ocr), "docling"
    except ModuleNotFoundError as error:
        if parser == "docling" or not (error.name and error.name.startswith("docling")):
            raise
        return _read_pdf_pymupdf(pdf_path), "pymupdf (fallback; docling not installed)"


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(
        description="Parse a local CV PDF and run V2 extraction (DeepSeek V4.1 Flash 1214)."
    )
    parser.add_argument("pdf_path", help="Path to the CV PDF file.")
    parser.add_argument(
        "--parser",
        choices=("auto", "docling", "pymupdf"),
        default="auto",
        help="PDF parser: auto uses Docling if installed, otherwise falls back to PyMuPDF.",
    )
    parser.add_argument("--ocr", action="store_true", help="Enable Docling OCR for scanned PDFs.")
    parser.add_argument(
        "--with-embeddings",
        action="store_true",
        help="Also generate Qwen3-Embedding-8B vectors (spends embedding credits).",
    )
    parser.add_argument(
        "--show-blocks",
        action="store_true",
        help="Include raw Docling blocks in the JSON output.",
    )
    parser.add_argument(
        "--show-raw-on-error",
        action="store_true",
        help="Print the raw AI JSON response(s) locally if validation fails (local debugging only).",
    )
    parser.add_argument(
        "--out",
        type=Path,
        default=None,
        help="Optional custom output directory (defaults to scripts/output/<pdf_name>/).",
    )
    parser.add_argument(
        "--print",
        dest="print_stdout",
        action="store_true",
        help="Also print telemetry summary JSON to stdout.",
    )
    args = parser.parse_args()

    pdf_path = Path(args.pdf_path).expanduser().resolve()
    if not pdf_path.is_file():
        print(f"Error: PDF file not found: {pdf_path}", file=sys.stderr)
        return 2
    header = pdf_path.read_bytes()[:1024]
    if b"%PDF-" not in header:
        print("Error: file does not have a valid %PDF- header.", file=sys.stderr)
        return 2

    if not _ensure_api_key():
        print("Error: OPENROUTER_API_KEY is not set in environment or root .env.", file=sys.stderr)
        return 2

    env = dict(os.environ)
    env["CV_EXTRACTION_VERSION"] = "v2"
    try:
        settings = load_cv_extraction_settings(env)
    except CvConfigurationError as error:
        print(f"Configuration error: {error}", file=sys.stderr)
        return 2

    raw_responses: list[tuple[int, str]] = []
    blocks: list[dict] = []
    try:
        with tempfile.TemporaryDirectory(prefix="sirh-cv-v2-") as work:
            folder = Path(work)
            blocks, parser_used = _extract_blocks(pdf_path, folder, parser=args.parser, ocr=args.ocr)
            try:
                analysis = extract_profile_v2(blocks, folder, settings=settings)
            except PipelineError:
                for attempt_idx in (1, 2):
                    resp_file = folder / f"openrouter-v2-response-{attempt_idx}.json"
                    if resp_file.exists():
                        raw_responses.append((attempt_idx, resp_file.read_text(encoding="utf-8")))
                raise
            passages = build_passages(analysis.profile, blocks)

            embedding_summary = None
            if args.with_embeddings:
                vectors = embed_texts([passage["text"] for passage in passages])
                embedding_summary = {
                    "model": OPENROUTER_EMBED_MODEL,
                    "dimensions": OPENROUTER_EMBED_DIMENSION,
                    "vector_count": len(vectors),
                }
    except ModuleNotFoundError as error:
        if error.name and error.name.startswith("docling"):
            print(
                "Error: 'docling' is not installed in this Python environment.\n"
                "Use --parser auto (PyMuPDF fallback) or install Docling with:\n"
                "  cd ai-service\n"
                "  python -m pip install -r requirements.txt",
                file=sys.stderr,
            )
            return 2
        raise
    except PipelineError as error:
        print(f"Pipeline error: {error}", file=sys.stderr)
        if args.show_raw_on_error:
            if args.show_blocks and blocks:
                print("\n--- EXTRACTED BLOCKS ---")
                print(json.dumps(blocks, ensure_ascii=False, indent=2))
            for attempt_idx, raw_text in raw_responses:
                print(f"\n--- RAW AI RESPONSE (ATTEMPT {attempt_idx}) ---")
                try:
                    print(json.dumps(json.loads(raw_text), ensure_ascii=False, indent=2))
                except ValueError:
                    print(raw_text)
        return 1

    extraction = analysis.extraction
    telemetry = {
        "pdf_parser": parser_used,
        "model": extraction.model,
        "schema_version": extraction.schema_version,
        "prompt_version": extraction.prompt_version,
        "attempts": extraction.attempts,
        "latency_ms": extraction.elapsed_ms,
        "usage": extraction.usage,
        "block_count": len(blocks),
        "section_count": len(extraction.draft.sections),
        "unassigned_block_ids": extraction.unassigned_block_ids,
        "passage_count": len(passages),
        "embeddings": embedding_summary,
    }
    ext_v2 = analysis.profile.get("extraction_v2", {})
    profile_legacy = {k: v for k, v in analysis.profile.items() if k != "extraction_v2"}

    out_dir = args.out if args.out is not None else (DEFAULT_OUTPUT_DIR / pdf_path.stem)
    out_dir.mkdir(parents=True, exist_ok=True)

    files_to_write: dict[str, object] = {
        "telemetry.json": telemetry,
        "profile_legacy.json": profile_legacy,
        "draft_v2.json": ext_v2.get("draft"),
        "normalized_v2.json": ext_v2.get("normalized"),
        "passages.json": passages,
        "blocks.json": blocks,
    }
    for filename, payload in files_to_write.items():
        (out_dir / filename).write_text(
            json.dumps(payload, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )

    print(f"Saved separated results in {out_dir}:")
    for filename in files_to_write:
        print(f"  - {out_dir / filename}")
    if args.print_stdout:
        print(json.dumps(telemetry, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
