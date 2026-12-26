import { proxyBackend } from "@/services/backend-proxy";

export const runtime = "nodejs";

export async function GET(request: Request, context: { params: Promise<{ id: string }> }) {
  const { id } = await context.params;
  if (!/^[1-9]\d*$/.test(id)) {
    return Response.json({ error: "Identifiant de run invalide." }, { status: 400 });
  }
  return proxyBackend(request, `/api/enrichment/runs/${id}`);
}
