import type { SearchFilters } from "@/lib/types";
import { emptyFilters } from "./matching";
export function readSearchFilters(
  query: Record<string, string | string[] | undefined>,
): SearchFilters {
  const get = (key: string) =>
    typeof query[key] === "string" ? (query[key] as string) : "";
  const years = Number(get("minYears"));
  return {
    city: get("city"),
    skill: get("skill"),
    availability: get("availability"),
    minYears: Number.isFinite(years) && years >= 0 && years <= 50 ? years : 0,
  };
}
export function searchContext(
  query: string,
  filters: SearchFilters = emptyFilters,
): string {
  const params = new URLSearchParams({ q: query });
  if (filters.city) params.set("city", filters.city);
  if (filters.skill) params.set("skill", filters.skill);
  if (filters.minYears) params.set("minYears", String(filters.minYears));
  if (filters.availability) params.set("availability", filters.availability);
  return params.toString();
}
