import { proxyBackend } from "@/services/backend-proxy";

export const runtime = "nodejs";

export async function POST(request: Request, context: { params: Promise<{ searchId: string }> }) {
  const { searchId } = await context.params;
  return proxyBackend(request, `/api/candidates/search/verified/${encodeURIComponent(searchId)}/actions`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: await request.text(),
  }, true);
}
