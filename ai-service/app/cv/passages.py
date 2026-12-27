"""Searchable CV passage chunking for semantic embedding indexing."""

from __future__ import annotations

from app.core.errors import PipelineError

SEARCH_SECTIONS = {"experience", "project", "skills"}


class NoIndexablePassagesError(PipelineError):
    """The extracted CV contains no supported passages."""


def split_text(text: str, limit: int) -> list[str]:
    pieces: list[str] = []
    remaining = text.strip()
    while len(remaining) > limit:
        cut = remaining.rfind(" ", 0, limit + 1)
        if cut < limit // 2:
            cut = limit
        pieces.append(remaining[:cut].strip())
        remaining = remaining[cut:].strip()
    if remaining:
        pieces.append(remaining)
    return pieces


def build_passages(profile: dict, blocks: list[dict], limit: int = 1600) -> list[dict]:
    lookup = {b["id"]: b for b in blocks}
    passages: list[dict] = []
    for section in profile["sections"]:
        if section["kind"] not in SEARCH_SECTIONS:
            continue
        parts: list[str] = []
        refs: list[dict] = []
        shared_spans = section.get("shared_block_spans", {})

        def flush() -> None:
            if parts:
                unique = {r["block_id"]: r for r in refs}
                passages.append(
                    {
                        "section": section["kind"],
                        "text": "\n".join(parts),
                        "page_refs": list(unique.values()),
                    }
                )

        for block_id in section["block_ids"]:
            b = lookup[block_id]
            ref = {
                "block_id": block_id,
                "pages": b["pages"],
                "docling_ref": b["docling_ref"],
            }
            text = "\n".join(shared_spans[str(block_id)]) if str(block_id) in shared_spans else b["text"]
            for piece in split_text(text, limit):
                if parts and len("\n".join(parts)) + 1 + len(piece) > limit:
                    flush()
                    parts, refs = [], []
                parts.append(piece)
                refs.append(ref)
        flush()
    if not passages:
        raise NoIndexablePassagesError(
            "No experience, project or skills passages identified. Inspect profile.json and blocks.json."
        )
    return passages
