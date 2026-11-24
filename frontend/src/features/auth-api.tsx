"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { ArrowLeft, ArrowRight, BriefcaseBusiness, CheckCircle2, Eye, EyeOff, ShieldCheck } from "lucide-react";
import { Brand } from "@/components/app-shell";
import { Badge, Button, Field } from "@/components/ui";
import { loginConseiller } from "@/services/conseiller-auth-api";

export function ApiAuthPage() {
  const router = useRouter();
  const [showPassword, setShowPassword] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const username = String(form.get("username") ?? "").trim();
    const password = String(form.get("password") ?? "");
    if (!username || !password) { setError("Renseignez votre identifiant et votre mot de passe."); return; }
    setBusy(true); setError("");
    try { await loginConseiller(username, password); router.replace("/app"); router.refresh(); }
    catch (reason) { setError(reason instanceof Error ? reason.message : "Connexion indisponible."); }
    finally { setBusy(false); }
  }
  return <main className="auth-page">
    <section className="auth-story"><Brand light /><div><Badge tone="nav">TALENT SEARCH · CONSEILLER</Badge>
      <h1>Les bons talents.<br />Une recherche claire.</h1>
      <p>Un seul espace Conseiller pour explorer une base commune de profils et comprendre les correspondances.</p>
      <div className="auth-story-features"><span><CheckCircle2 size={19} />Recherche en langage naturel</span>
        <span><CheckCircle2 size={19} />Compétences et provenance visibles</span>
        <span><CheckCircle2 size={19} />Scores explicables</span></div></div>
      <small>Projet collaboratif · EMSI 2026</small><div className="auth-orbit" /></section>
    <section className="auth-form-area"><Link href="/" className="back-link"><ArrowLeft size={16} />Retour à l’accueil</Link>
      <div className="auth-form"><span className="icon-tile blue"><BriefcaseBusiness size={23} /></span>
        <h2>Votre espace Conseiller.</h2><p className="muted">Connectez-vous avec votre compte Conseiller.</p>
        <form onSubmit={submit} className="stack"><Field label="Identifiant Conseiller"><input name="username" required autoComplete="username" /></Field>
          <Field label="Mot de passe"><span className="password-field"><input name="password" type={showPassword ? "text" : "password"}
            required autoComplete="current-password" /><button type="button" aria-label={showPassword ? "Masquer le mot de passe" : "Afficher le mot de passe"}
            onClick={() => setShowPassword(!showPassword)}>{showPassword ? <EyeOff size={18} /> : <Eye size={18} />}</button></span></Field>
          {error && <p role="alert" className="form-error">{error}</p>}
          <Button type="submit" busy={busy}>Se connecter <ArrowRight size={17} /></Button></form>
        <div className="auth-disclaimer"><ShieldCheck size={17} /><p>Votre session sécurisée protège l’accès aux profils.</p></div>
      </div></section>
  </main>;
}
