import { notFound, redirect } from "next/navigation";
import type { Metadata } from "next";
import { BusinessDashboard } from "@/features/business-dashboard";
import { EnrichmentPage } from "@/features/enrichment";
import { ImportCVPage } from "@/features/import-cv";
import { SearchPage, SearchesPage } from "@/features/search";
import { TalentPage, TalentsPage } from "@/features/talents";
import { CollectionsPage, SourcesPage } from "@/features/admin";
import { readSearchFilters } from "@/services/search-context";
import { SettingsPage } from "@/features/settings";
type Props = {
  params: Promise<{ role: string; path?: string[] }>;
  searchParams: Promise<Record<string, string | string[] | undefined>>;
};
export const metadata: Metadata = {
  title: "Espace Conseiller · Talent Search",
};
export default async function Page({ params, searchParams }: Props) {
  const { role, path = [] } = await params;
  const query = await searchParams;
  const get = (key: string) =>
    typeof query[key] === "string" ? (query[key] as string) : undefined;
  const section = path[0] ?? "";
  const id = path[1];
  if (role !== "app") {
    if (role === "candidat")
      redirect(section === "cv" || section === "profil" ? "/deposer-cv" : "/");
    if (["recruteur", "conseiller", "administrateur"].includes(role)) {
      const kept = [
        "recherche",
        "recherches",
        "talents",
        "enrichir",
        "parametres",
        "collectes",
        "sources",
      ];
      const target = kept.includes(section)
        ? section === "sources"
          ? "collectes"
          : path.map(encodeURIComponent).join("/")
        : "";
      const search = new URLSearchParams();
      for (const [k, v] of Object.entries(query))
        if (typeof v === "string") search.set(k, v);
      redirect(
        `/app${target ? `/${target}` : ""}${search.size ? `?${search}` : ""}`,
      );
    }
    notFound();
  }
  if (path.length > 2 || (path.length === 2 && section !== "talents"))
    notFound();
  const apiMode = process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api";
  if (apiMode && (section === "recherches" || section === "collectes")) {
    redirect(section === "recherches" ? "/app/recherche" : "/app/enrichir");
  }
  if (apiMode && section === "recherche" && query.saved !== undefined) {
    const clean = new URLSearchParams();
    for (const [key, value] of Object.entries(query)) {
      if (key !== "saved" && typeof value === "string") clean.set(key, value);
    }
    redirect(`/app/recherche${clean.size ? `?${clean}` : ""}`);
  }
  if (!section) return <BusinessDashboard />;
  if (section === "importer-cv")
    return (
      <ImportCVPage
        key={get("reanalyze") ?? "new"}
        candidateId={get("reanalyze")}
      />
    );
  if (section === "enrichir") return <EnrichmentPage />;
  if (section === "recherche")
    return (
      <SearchPage
        key={`${get("q") ?? ""}-${get("saved") ?? ""}`}
        role="recruteur"
        initialQuery={get("q")}
        initialFilters={readSearchFilters(query)}
        savedId={get("saved")}
      />
    );
  if (section === "recherches") return <SearchesPage role="recruteur" />;
  if (section === "talents")
    return id ? (
      <TalentPage
        key={`${id}-${get("q") ?? ""}`}
        role="recruteur"
        id={id}
        initialQuery={get("q")}
        searchFilters={readSearchFilters(query)}
      />
    ) : (
      <TalentsPage role="recruteur" initialQuery={get("q")} />
    );
  if (section === "collectes")
    return (
      <>
        <SourcesPage />
        <div className="mt-5">
          <CollectionsPage />
        </div>
      </>
    );
  if (section === "parametres") return <SettingsPage role="recruteur" />;
  notFound();
}
