import { notFound } from "next/navigation";
import { BusinessWorkspace } from "@/components/business-workspace";
import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { sessionById } from "@/services/backend-session";
export default async function WorkspaceLayout({
  children,
  params,
}: {
  children: React.ReactNode;
  params: Promise<{ role: string }>;
}) {
  const { role } = await params;
  if (
    !["app", "recruteur", "candidat", "conseiller", "administrateur"].includes(
      role,
    )
  )
    notFound();
  if (role === "app" && process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api" &&
      !sessionById((await cookies()).get("sirh_session")?.value)) redirect("/connexion");
  return role === "app" ? (
    <BusinessWorkspace>{children}</BusinessWorkspace>
  ) : (
    children
  );
}
