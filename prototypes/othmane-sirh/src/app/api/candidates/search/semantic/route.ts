import { proxyBackend } from "@/services/backend-proxy";
export const runtime = "nodejs";
export async function POST(request: Request) {
  return proxyBackend(request, "/api/candidates/search/semantic", {
    method: "POST", headers: { "Content-Type": request.headers.get("content-type") || "application/json" }, body: await request.text(),
  }, true);
}
