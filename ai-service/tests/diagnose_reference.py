"""Run a real local Ollama diagnostic without changing the API timeout."""
import asyncio
import json
import pathlib
import time

import httpx

from app.main import Extraction, MODEL, OLLAMA_URL, pdf_text


async def main():
    pdf = pathlib.Path("../tests/fixtures/cv-reference-ten-events.pdf")
    text, _, pages, truncated = pdf_text(pdf.read_bytes())
    schema = Extraction.model_json_schema()
    prompt = (
        "Extract only facts explicitly present in this CV. Every event needs evidence: "
        "an exact contiguous quote from the CV containing its title and organization. "
        "Copy titles and organizations exactly. Do not classify academic projects as employment "
        "or degrees as certifications. Dates must be YYYY or YYYY-MM only when that precision "
        "is explicit; never invent a day. Use null for unknown dates and identity fields. "
        "Use empty arrays when absent. Return only JSON matching the provided schema.\n\nCV:\n" + text
    )
    started = time.perf_counter()
    try:
        async with httpx.AsyncClient(timeout=120.0) as client:
            response = await client.post(f"{OLLAMA_URL}/api/chat", json={
                "model": MODEL, "messages": [{"role": "user", "content": prompt}],
                "format": schema, "options": {"temperature": 0}, "stream": False})
        data = response.json()
        report = {"status": response.status_code, "elapsed_seconds": round(time.perf_counter() - started, 3),
                  "pages": pages, "truncated": truncated, "text_chars": len(text),
                  "prompt_chars": len(prompt), "schema_chars": len(json.dumps(schema)),
                  "load_seconds": data.get("load_duration", 0) / 1e9,
                  "prompt_tokens": data.get("prompt_eval_count"),
                  "prompt_seconds": data.get("prompt_eval_duration", 0) / 1e9,
                  "output_tokens": data.get("eval_count"),
                  "generation_seconds": data.get("eval_duration", 0) / 1e9}
    except httpx.HTTPError:
        report = {"elapsed_seconds": round(time.perf_counter() - started, 3), "error": "Ollama unavailable"}
    print(json.dumps(report))


if __name__ == "__main__":
    asyncio.run(main())
