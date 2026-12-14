import tempfile
from pathlib import Path

from app.cv_mvp.pipeline import read_pdf
from evaluation.generate_scanned import generate


def main():
    with tempfile.TemporaryDirectory() as work:
        folder = Path(work)
        pdf = folder / "scan.pdf"
        generate(pdf)
        no_ocr = read_pdf(pdf, folder, allow_empty=True)
        ocr = read_pdf(pdf, folder, ocr=True, allow_empty=True)
        if not ocr:
            ocr = read_pdf(pdf, folder, ocr=True, allow_empty=True, force_full_page_ocr=True)
        assert not no_ocr, "The fixture unexpectedly contains embedded text"
        assert any("python" in block["text"].casefold() and 1 in block["pages"] for block in ocr)
        print(f"OCR recovered {len(ocr)} grounded blocks from an image-only PDF.")


if __name__ == "__main__":
    main()
