import { proxyBackend } from "@/services/backend-proxy";

export const runtime = "nodejs";

export async function POST(request: Request) {
  return proxyBackend(
    request,
    "/api/enrichment/runs/replay",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: await request.text(),
    },
    true,
  );
}
