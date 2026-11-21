export function csrfHeaders(): Record<string, string> {
  if (typeof document === "undefined") return {};
  const value = document.cookie.split(";").map((part) => part.trim())
    .find((part) => part.startsWith("sirh_csrf="))?.slice("sirh_csrf=".length);
  return value ? { "X-CSRF-Token": value } : {};
}
export function notifySessionExpired(): void {
  if (typeof window !== "undefined") window.dispatchEvent(new Event("sirh:session-expired"));
}
export async function loginConseiller(username: string, password: string): Promise<{ authenticated: boolean; expiresIn: number }> {
  const response = await fetch("/api/auth/login", { method: "POST", credentials: "same-origin", cache: "no-store",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify({ username, password }) });
  const body = await response.json() as { authenticated?: boolean; expiresIn?: number; error?: string };
  if (!response.ok) throw new Error(body.error || `Authentification refusée (HTTP ${response.status}).`);
  return { authenticated: body.authenticated === true, expiresIn: body.expiresIn ?? 0 };
}
export async function logoutConseiller(): Promise<void> {
  const response = await fetch("/api/auth/logout", { method: "POST", credentials: "same-origin", cache: "no-store", headers: csrfHeaders() });
  if (!response.ok) throw new Error(`Déconnexion impossible (HTTP ${response.status}).`);
}
