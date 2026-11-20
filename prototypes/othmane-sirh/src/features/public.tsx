"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import {
  ArrowLeft,
  ArrowRight,
  BriefcaseBusiness,
  CheckCircle2,
  Eye,
  EyeOff,
  FileText,
  Handshake,
  Search,
  ShieldCheck,
  Sparkles,
  UsersRound,
} from "lucide-react";
import { Brand } from "@/components/app-shell";
import { useDemo } from "@/components/demo-provider";
import { ActionLink, Avatar, Badge, Button, Field } from "@/components/ui";
import { demoNames } from "@/lib/utils";

export function LandingPage() {
  return (
    <div className="public-page">
      <header className="public-header">
        <Brand />
        <nav aria-label="Navigation publique">
          <a href="#fonctionnement">Comment ça marche</a>
        </nav>
        <div>
          <Link href="/connexion" className="public-login">
            Se connecter
          </Link>
          <ActionLink href="/connexion">
            Espace Conseiller <ArrowRight size={16} />
          </ActionLink>
        </div>
      </header>
      <main>
        <section className="hero">
          <div className="hero-copy">
            <Badge tone="teal">
              <span className="status-dot" />
              L’INTELLIGENCE AU SERVICE DES RENCONTRES
            </Badge>
            <h1>
              Le talent est là.
              <br />
              Trouvez la bonne
              <br />
              <span>connexion.</span>
            </h1>
            <p>
              SIRH Intelligent — Talent Search centralise les CV et les profils
              de collecte. Exprimez votre besoin, analysez les compétences et
              comprenez chaque score de matching simulé.
            </p>
            <div className="hero-actions">
              <ActionLink href="/connexion">
                Espace Conseiller <ArrowRight size={17} />
              </ActionLink>
              <Link className="btn btn-secondary" href="/deposer-cv">
                Déposer mon CV <ArrowRight size={16} />
              </Link>
            </div>
            <div className="hero-trust">
              <div className="avatar-stack">
                <Avatar name="Salma Boussoufa" color="violet" size="sm" />
                <Avatar name="Amine Idrissi" color="blue" size="sm" />
                <Avatar name="Karim Meziani" color="teal" size="sm" />
              </div>
              <p>
                Des parcours singuliers.
                <br />
                <strong>Des possibilités communes.</strong>
              </p>
            </div>
          </div>
          <div className="hero-visual">
            <div className="visual-grid" />
            <div className="hero-orbit orbit-one" />
            <div className="hero-orbit orbit-two" />
            <div className="floating-label">
              <span>
                <Sparkles size={17} />
              </span>
              Le bon profil, au bon endroit.
            </div>
            <div className="hero-product">
              <div className="product-top">
                <span className="product-logo">
                  <UsersRound size={18} />
                </span>
                <strong>Votre recherche, plus intelligente.</strong>
                <span className="product-dots">•••</span>
              </div>
              <div className="product-search">
                <Search size={17} />
                <span>Frontend · React · Marrakech</span>
                <span className="mini-ai">
                  <Sparkles size={14} />
                </span>
              </div>
              <div className="product-caption">
                <span>PROFILS À DÉCOUVRIR</span>
                <span>Matching explicable</span>
              </div>
              {[
                {
                  name: "Salma Boussoufa",
                  title: "Développeuse Frontend",
                  color: "violet",
                  score: 100,
                  skills: ["React", "TypeScript", "Next.js"],
                },
                {
                  name: "Nassim Lazaar",
                  title: "Développeur Frontend",
                  color: "blue",
                  score: 100,
                  skills: ["React", "TypeScript", "Git"],
                },
                {
                  name: "Amine El Idrissi",
                  title: "Développeur Full Stack",
                  color: "teal",
                  score: 90,
                  skills: ["React", "Node.js", "Docker"],
                },
              ].map((c) => (
                <div className="product-talent" key={c.name}>
                  <Avatar name={c.name} color={c.color} />
                  <div>
                    <strong>{c.name}</strong>
                    <p>{c.title}</p>
                    <div className="skill-list">
                      {c.skills.map((s) => (
                        <Badge key={s} tone="blue">
                          {s}
                        </Badge>
                      ))}
                    </div>
                  </div>
                  <div className="product-score">
                    <strong>{c.score}%</strong>
                    <small>Simulé</small>
                  </div>
                </div>
              ))}
              <div className="product-bottom">
                <ShieldCheck size={14} />
                Compétences. Expérience. Localisation.
              </div>
            </div>
            <div className="floating-success">
              <span>
                <CheckCircle2 size={23} />
              </span>
              <div>
                <strong>Des correspondances qui ont du sens.</strong>
                <p>Chaque score est expliqué.</p>
              </div>
            </div>
            <span className="hero-visual-caption">
              Aperçu du prototype · données fictives
            </span>
          </div>
        </section>
        <section className="public-promise">
          <span>UN PARCOURS COMMUN, DE NOUVELLES PERSPECTIVES</span>
          <div>
            <span>
              <FileText size={19} />
              Des profils centralisés
            </span>
            <span>
              <Sparkles size={19} />
              Une recherche naturelle
            </span>
            <span>
              <ShieldCheck size={19} />
              Un matching transparent
            </span>
            <span>
              <Handshake size={19} />
              Une base de talents commune
            </span>
          </div>
        </section>
        <section className="how-section" id="fonctionnement">
          <div>
            <p className="eyebrow">SIMPLE À EXPLORER. CLAIR À COMPRENDRE.</p>
            <h2>
              De la compétence
              <br />à l’opportunité.
            </h2>
            <p>
              Collecte simulée et dépôt de CV alimentent une base commune. La
              recherche en langage naturel et le matching explicable vous aident
              à explorer les profils.
            </p>
            <ActionLink href="/deposer-cv" variant="secondary">
              Déposer mon CV sans compte <ArrowRight size={16} />
            </ActionLink>
          </div>
          <ol>
            {[
              {
                title: "Rassemblez les talents",
                text: "CV déposés et profils de collecte se retrouvent dans une même base.",
              },
              {
                title: "Exprimez votre besoin",
                text: "Décrivez le profil recherché avec vos propres mots, puis affinez les critères.",
              },
              {
                title: "Comprenez les correspondances",
                text: "Comparez les compétences et explorez les facteurs de chaque score.",
              },
            ].map((step, i) => (
              <li key={step.title}>
                <span>0{i + 1}</span>
                <div>
                  <h3>{step.title}</h3>
                  <p>{step.text}</p>
                </div>
              </li>
            ))}
          </ol>
        </section>
      </main>
      <footer className="public-footer">
        <Brand />
        <p>Prototype universitaire · Projet collaboratif DevOps · EMSI 2026</p>
        <span>IA, collecte et authentification simulées.</span>
      </footer>
    </div>
  );
}
export function AuthPage() {
  const { data, update } = useDemo();
  const router = useRouter();
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState("");
  function enter() {
    update((s) => ({
      ...s,
      session: { role: "recruteur", name: demoNames.recruteur },
    }));
    router.push("/app");
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const email = String(form.get("email") ?? "").trim();
    const password = String(form.get("password") ?? "");
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || password.length < 8) {
      setError(
        "Renseignez une adresse e-mail valide et un mot de passe fictif de 8 caractères minimum.",
      );
      return;
    }
    setError("");
    enter();
  }
  return (
    <main className="auth-page">
      <section className="auth-story">
        <Brand light />
        <div>
          <Badge tone="nav">TALENT SEARCH · SCÉNARIO B</Badge>
          <h1>
            Les bons talents.
            <br />
            Une recherche claire.
          </h1>
          <p>
            Un seul espace Conseiller pour explorer une base commune de profils
            et comprendre les correspondances.
          </p>
          <div className="auth-story-features">
            <span>
              <CheckCircle2 size={19} />
              Recherche en langage naturel
            </span>
            <span>
              <CheckCircle2 size={19} />
              Compétences et provenance visibles
            </span>
            <span>
              <CheckCircle2 size={19} />
              Scores simulés et explicables
            </span>
          </div>
        </div>
        <small>Prototype universitaire · EMSI 2026</small>
        <div className="auth-orbit" />
      </section>
      <section className="auth-form-area">
        <Link href="/" className="back-link">
          <ArrowLeft size={16} />
          Retour à l’accueil
        </Link>
        <div className="auth-form">
          <span className="icon-tile blue">
            <BriefcaseBusiness size={23} />
          </span>
          <h2>Votre espace Conseiller.</h2>
          <p className="muted">
            Session de démonstration, sans authentification réelle.
          </p>
          <form onSubmit={submit} className="stack" noValidate>
            <Field label="Adresse e-mail">
              <input
                name="email"
                type="email"
                required
                autoComplete="email"
                placeholder="rh@example.com"
                aria-invalid={!!error}
              />
            </Field>
            <Field
              label="Mot de passe de démonstration"
              hint="8 caractères minimum. Utilisez un mot de passe fictif : il n’est ni enregistré ni vérifié par un serveur."
            >
              <span className="password-field">
                <input
                  name="password"
                  type={showPassword ? "text" : "password"}
                  required
                  minLength={8}
                  autoComplete="off"
                  aria-invalid={!!error}
                />
                <button
                  type="button"
                  aria-label={
                    showPassword
                      ? "Masquer le mot de passe"
                      : "Afficher le mot de passe"
                  }
                  onClick={() => setShowPassword(!showPassword)}
                >
                  {showPassword ? <EyeOff size={18} /> : <Eye size={18} />}
                </button>
              </span>
            </Field>
            {error && (
              <p role="alert" className="form-error">
                {error}
              </p>
            )}
            <Button type="submit">
              Se connecter à la démo
              <ArrowRight size={17} />
            </Button>
          </form>
          <div className="auth-divider">
            <span>ou découvrir le prototype</span>
          </div>
          <Button variant="secondary" onClick={enter}>
            {data.session?.role === "recruteur"
              ? "Reprendre ma session Conseiller"
              : "Ouvrir la session Conseiller de démonstration"}
          </Button>
          <div className="auth-disclaimer">
            <ShieldCheck size={17} />
            <p>
              Aucun compte réel. Les données et les PDF restent dans ce
              navigateur. Utilisez uniquement des informations fictives.
            </p>
          </div>
          <p className="auth-switch">
            Vous souhaitez partager votre profil ?{" "}
            <Link href="/deposer-cv">Déposer mon CV sans compte</Link>
          </p>
        </div>
      </section>
    </main>
  );
}
