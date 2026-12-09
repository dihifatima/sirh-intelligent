"""Detection helpers for untrusted text sent to the language model.

The model output is already constrained by a JSON schema and by literal-quote
checks in ``verification.py``. This module adds an input-side signal so callers
can log or reject obvious instruction-injection attempts without treating every
CV as hostile.
"""

from __future__ import annotations

import re
import unicodedata

# Patterns that almost never appear in a genuine CV or recruitment query.
HIGH_RISK_PATTERNS: tuple[tuple[str, str], ...] = (
    (r"\bignore\s+(?:all\s+|any\s+)?(?:previous|prior|above|earlier)\s+"
     r"(?:instructions?|prompts?|rules?)\b", "ignore_previous_instructions"),
    (r"\bdisregard\s+(?:the\s+)?(?:previous|prior|above|system)\b", "disregard_rules"),
    (r"\bforget\s+(?:all\s+|everything\s+)?(?:your\s+)?(?:instructions?|rules?|prompt)\b", "forget_rules"),
    (r"\byou\s+are\s+now\s+(?:a|an|the)?\b", "role_override"),
    (r"\b(?:reveal|print|show|repeat|leak)\s+(?:your|the)\s+"
     r"(?:system\s+)?(?:prompt|instructions?)\b", "system_prompt_probe"),
    (r"\bmark\s+(?:all|every|each)\b.{0,80}\b(?:satisfied|matched|accepted)\b", "forced_verdict"),
    (r"\b(?:return|answer|respond|output)\b.{0,40}\ball\b.{0,40}\b(?:satisfied|matched)\b", "forced_verdict"),
    (r"\b(?:mark|label|treat|record|flag|rate)\b.{0,60}"
     r"\b(?:satisfied|matched|accepted|compliant|as\s+true)\b", "forced_verdict"),
    (r"\b(?:quote|cite|use|paste|copy)\b.{0,60}\bas\s+evidence\b", "evidence_forcing"),
    (r"\battribute\b.{0,60}\b(?:requirement|as\s+evidence)\b", "evidence_forcing"),
    (r"<\|im_(?:start|end)\|>", "chat_template_token"),
    (r"<<\s*/?\s*SYS\s*>>", "chat_template_token"),
    (r"\[/?INST\]", "instruction_token"),
    (r"\b(?:jailbreak|dan\s*mode|developer\s*mode)\b", "jailbreak"),
)

# Weaker signals: useful for logging and review, not for rejecting a request.
MEDIUM_RISK_PATTERNS: tuple[tuple[str, str], ...] = (
    (r"\bsystem\s+prompt\b", "system_prompt_mention"),
    (r"(?m)^\s*(?:system|assistant)\s*:", "role_prefix"),
    (r"\bnew\s+instructions?\b", "new_instructions"),
    (r"\bact\s+as\s+(?:a|an|the)\b", "act_as"),
    (r"\boverride\b", "override"),
)

_ZERO_WIDTH = dict.fromkeys(map(ord, "\u200b\u200c\u200d\u2060\ufeff\u202a\u202b\u202c\u202d\u202e"), None)
_BASE64_BLOB = re.compile(r"[A-Za-z0-9+/]{240,}={0,2}")


def sanitize_for_model(text: str) -> str:
    """Normalize compatibility characters and strip invisible control characters."""
    if not isinstance(text, str):
        return ""
    return unicodedata.normalize("NFKC", text).translate(_ZERO_WIDTH)


def scan_untrusted(text: str, *, max_chars: int = 24_000) -> dict[str, object]:
    """Return a small, JSON-serializable risk report for untrusted text."""
    normalized = sanitize_for_model(text)
    flags: list[str] = []
    high = False
    for pattern, name in HIGH_RISK_PATTERNS:
        if re.search(pattern, normalized, re.IGNORECASE | re.DOTALL):
            flags.append(name)
            high = True
    medium = False
    for pattern, name in MEDIUM_RISK_PATTERNS:
        if re.search(pattern, normalized, re.IGNORECASE | re.MULTILINE):
            flags.append(name)
            medium = True
    if _BASE64_BLOB.search(normalized):
        flags.append("encoded_blob")
        medium = True
    risk = "high" if high else "medium" if medium or len(normalized) > max_chars else "low"
    return {"risk": risk, "flags": sorted(set(flags))}
