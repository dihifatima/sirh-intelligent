import { AuthPage } from "@/features/public";
import { ApiAuthPage } from "@/features/auth-api";
export const metadata = { title: "Connexion Conseiller" };
export default function Page() {
  return process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api" ? <ApiAuthPage /> : <AuthPage />;
}
