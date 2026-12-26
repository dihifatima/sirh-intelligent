import sys
from unittest.mock import MagicMock

from app.cv_mvp.pipeline import embedded_text_blocks, read_pdf


def native_reader(monkeypatch, pages):
    pdfium = MagicMock()
    document = pdfium.PdfDocument.return_value
    document.__len__.return_value = len(pages)
    document.__iter__.return_value = pages
    monkeypatch.setitem(sys.modules, "pypdfium2", pdfium)
    return document


def page_with(text):
    page = MagicMock()
    page.get_textpage.return_value.get_text_bounded.return_value = text
    return page


def test_text_pdf_uses_native_reader_with_page_evidence(monkeypatch, tmp_path):
    content = "Développement de services applicatifs et de tests automatisés.\r\n" * 4
    pages = [page_with(content), page_with(content)]
    document = native_reader(monkeypatch, pages)
    blocks = read_pdf(tmp_path / "cv.pdf", tmp_path)
    assert len(blocks) == 8
    assert blocks[4] == {"id": 5, "text": content.splitlines()[0], "pages": [2],
                         "docling_ref": "pdfium:/pages/2/lines/1"}
    document.close.assert_called_once()
    for page in pages:
        page.get_textpage.return_value.close.assert_called_once()
        page.close.assert_called_once()


def test_mixed_scan_never_silently_loses_page(monkeypatch, tmp_path):
    document = native_reader(monkeypatch, [page_with("Professional experience in data engineering.\n" * 4),
                                           page_with("")])
    assert embedded_text_blocks(tmp_path / "cv.pdf") == []
    document.close.assert_called_once()
