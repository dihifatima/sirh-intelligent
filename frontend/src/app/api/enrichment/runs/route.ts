import { proxyBackend } from "@/services/backend-proxy";

export const runtime = "nodejs";

export async function GET(request: Request) {
  return proxyBackend(request, "/api/enrichment/runs");
}

export async function POST(request: Request) {
  return proxyBackend(
    request,
    "/api/enrichment/runs",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: await request.text(),
    },
    true,
  );
}
