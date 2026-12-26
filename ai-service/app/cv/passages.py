"""Searchable CV passage chunking for semantic embedding indexing."""

from __future__ import annotations

from app.core.errors import PipelineError

SEARCH_SECTIONS = {"experience", "project", "skills"}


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
            for piece in split_text(b["text"], limit):
                if parts and len("\n".join(parts)) + 1 + len(piece) > limit:
                    flush()
                    parts, refs = [], []
                parts.append(piece)
                refs.append(ref)
        flush()
    if not passages:
        raise PipelineError(
            "No experience, project or skills passages identified. Inspect profile.json and blocks.json."
        )
    return passages
