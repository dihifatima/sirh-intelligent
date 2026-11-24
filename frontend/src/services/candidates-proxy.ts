import { proxyBackend } from "./backend-proxy";

export function proxyCandidates(request: Request, path: string): Promise<Response> {
  return proxyBackend(request, path);
}
export async function proxyCandidateMatch(request: Request): Promise<Response> {
  return proxyBackend(request, "/api/candidates/match", {
    method: "POST", headers: { "Content-Type": request.headers.get("content-type") || "application/json" },
    body: await request.text(),
  }, true);
}
