import { proxyBackend } from "@/services/backend-proxy";
export const runtime = "nodejs";
export async function GET(request: Request, context: { params: Promise<{ id: string }> }) {
  const { id } = await context.params;
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id))
    return Response.json({ error: "Identifiant de job invalide." }, { status: 400 });
  return proxyBackend(request, `/api/cv/jobs/${id}`);
}
