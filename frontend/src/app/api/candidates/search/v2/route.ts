import { proxyBackend } from "@/services/backend-proxy";

export const runtime = "nodejs";

export async function POST(request: Request) {
  return proxyBackend(
    request,
    "/api/candidates/search/v2",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: await request.text(),
    },
    true,
    190000,
  );
}
