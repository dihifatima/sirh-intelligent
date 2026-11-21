import { proxyCandidates } from "@/services/candidates-proxy";

export const runtime = "nodejs";
export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const page = params.get("page") ?? "0", size = params.get("size") ?? "20";
  if (!/^\d+$/.test(page) || !/^\d+$/.test(size) || Number(size) < 1 || Number(size) > 100)
    return Response.json({ error: "Pagination invalide." }, { status: 400 });
  return proxyCandidates(request, `/api/candidates?page=${page}&size=${size}`);
}
