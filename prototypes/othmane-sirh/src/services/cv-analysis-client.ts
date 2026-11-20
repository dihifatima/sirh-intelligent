import type { CVExtractionResult } from "./cv-extraction";
/** Same-origin application server only; no external provider or API key. */
export async function analyzeCV(
  file: File,
  signal?: AbortSignal,
): Promise<CVExtractionResult> {
  const response = await fetch("/api/cv/analyze", {
    method: "POST",
    headers: { "Content-Type": "application/pdf" },
    body: file,
    signal,
    cache: "no-store",
  });
  const result = await response.json();
  if (!response.ok)
    throw new Error(result.error || "L’analyse du PDF a échoué.");
  return result as CVExtractionResult;
}
