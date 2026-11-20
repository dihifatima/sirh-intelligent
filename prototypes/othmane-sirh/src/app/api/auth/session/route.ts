import { noStore, readSession } from "@/services/backend-session";
export const runtime = "nodejs";
export async function GET(request: Request): Promise<Response> {
  return noStore(readSession(request)
    ? Response.json({ authenticated: true })
    : Response.json({ authenticated: false }, { status: 401 }));
}
