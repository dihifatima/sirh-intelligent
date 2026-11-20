import { proxyCandidates } from "@/services/candidates-proxy";

export const runtime = "nodejs";
export async function GET(request: Request, context: { params: Promise<{ id: string }> }) {
  const { id } = await context.params;
  if (!/^[1-9]\d*$/.test(id)) return Response.json({ error: "ID candidat invalide." }, { status: 400 });
  return proxyCandidates(request, `/api/candidates/${id}`);
}
