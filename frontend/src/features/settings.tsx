"use client";
import { useState, type FormEvent } from "react";
import { Download, RotateCcw, Save, ShieldCheck } from "lucide-react";
import { useDemo } from "@/components/demo-provider";
import { Badge, Button, Card, Field, Modal, PageHeader } from "@/components/ui";
import type { Role } from "@/lib/types";
import { useRouter } from "next/navigation";
import { clearCVs } from "@/services/cv-storage";
import { MATCHING_VERSION } from "@/services/matching";
import { logoutConseiller } from "@/services/conseiller-auth-api";

export function SettingsPage({ role }: { role: Role }) {
  if (process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api") return <ApiSettingsPage />;
  return <DemoSettingsPage role={role} />;
}
function ApiSettingsPage() {
  const router = useRouter();
  const [error, setError] = useState("");
  return <><PageHeader title="Paramètres de session" description="Compte Conseiller connecté au backend sécurisé." />
    <Card title="Session Conseiller"><p>Votre session protège l’accès aux profils enregistrés.</p>
      <Button variant="secondary" onClick={async () => {
        try { await logoutConseiller(); router.replace("/connexion"); router.refresh(); }
        catch { setError("Déconnexion impossible. Réessayez."); }
      }}>Se déconnecter</Button>{error && <p role="alert" className="form-error">{error}</p>}
    </Card></>;
}
function DemoSettingsPage({ role }: { role: Role }) {
  const { data, update, reset, toast } = useDemo();
  const router = useRouter();
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  function exportData() {
    const url = URL.createObjectURL(
      new Blob([JSON.stringify(data, null, 2)], { type: "application/json" }),
    );
    const link = document.createElement("a");
    link.href = url;
    link.download = `sirh-sauvegarde-${new Date().toISOString().slice(0, 10)}.json`;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const organization = String(
      form.get("organization") ?? data.settings.organization,
    ).trim();
    if (!organization) {
      setError("Le nom de l’organisation est obligatoire.");
      return;
    }
    update((s) => ({
      ...s,
      settings: {
        organization,
        notifications: form.get("notifications") === "on",
      },
    }));
    setError("");
    toast("Préférences enregistrées.");
  }
  async function resetDemo() {
    setBusy(true);
    setError("");
    try {
      await clearCVs();
      reset();
      setConfirm(false);
      toast("Le jeu de démonstration a été réinitialisé.");
    } catch {
      setError(
        "Impossible de supprimer les fichiers locaux. Vérifiez les permissions de stockage du navigateur.",
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <PageHeader
        title="Un espace adapté à votre démonstration."
        description="Retrouvez vos préférences et les limites du prototype."
      />
      <Card title="Session RH de démonstration" className="mb-5">
        <p>{data.session?.name} · Rôle métier unique</p>
        <p className="muted small">
          Thème clair · Bleu professionnel · Interface française
        </p>
        <Button
          variant="secondary"
          onClick={() => {
            update((s) => ({ ...s, session: null }));
            router.push("/connexion");
          }}
        >
          Déconnexion simulée
        </Button>
      </Card>
      <div className="two-columns">
        <Card title="Préférences générales">
          <form className="stack" onSubmit={save}>
            {["recruteur", "administrateur"].includes(role) && (
              <Field label="Nom de l’organisation">
                <input
                  name="organization"
                  required
                  maxLength={80}
                  defaultValue={data.settings.organization}
                />
              </Field>
            )}
            <label className="checkbox-field">
              <input
                name="notifications"
                type="checkbox"
                defaultChecked={data.settings.notifications}
              />
              Afficher l’indicateur d’activité dans l’en-tête
            </label>
            <Field label="Langue de l’interface">
              <input value="Français" readOnly />
            </Field>
            <div className="modal-actions">
              <Button type="submit">
                <Save size={16} />
                Enregistrer
              </Button>
            </div>
          </form>
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
        </Card>
        <Card title="À propos de ce prototype">
          <div className="stack">
            <Badge tone="teal">PROJET UNIVERSITAIRE · EMSI</Badge>
            <p className="muted leading-relaxed">
              Talent Search propose un seul espace métier Recruteur / RH /
              Conseiller. Le dépôt de CV est public et ne nécessite aucun compte
              candidat.
            </p>
            <dl className="source-facts">
              <div>
                <dt>Version du prototype</dt>
                <dd>Scénario B · prototype frontend</dd>
              </div>
              <div>
                <dt>Règles de matching</dt>
                <dd>{MATCHING_VERSION}</dd>
              </div>
              <div>
                <dt>Pondération</dt>
                <dd>60 / 20 / 10 / 10</dd>
              </div>
              <div>
                <dt>Stockage</dt>
                <dd>Ce navigateur uniquement</dd>
              </div>
            </dl>
          </div>
        </Card>
      </div>
      <Card title="Une démonstration, en toute transparence" className="mt-5">
        <div className="settings-disclosure">
          <ShieldCheck size={26} className="text-teal" />
          <div>
            <h3>Les fonctionnalités métier sont simulées.</h3>
            <p>
              La connexion n’est pas une authentification sécurisée. Les données
              sont conservées en localStorage et les PDF dans IndexedDB. Aucun
              backend, moteur IA, service d’extraction ou collecteur web réel
              n’est connecté. Chaque nouveau dépôt public crée un profil
              indépendant dans la base commune.
            </p>
          </div>
        </div>
      </Card>
      {role === "administrateur" && (
        <Card title="Recommencer une démonstration" className="mt-5 reset-card">
          <p className="muted">
            Restaurez les profils et offres initiaux. Les modifications,
            recherches, candidatures ajoutées et PDF locaux seront supprimés.
          </p>
          <p className="muted small mt-3">
            Avant toute réinitialisation, exportez les données JSON ci-dessous
            et téléchargez le PDF depuis « Mon CV » dans l’espace candidat. Le
            PDF n’est pas inclus dans le JSON. Conservez ces fichiers : la
            restauration JSON se fait manuellement, comme décrit dans le rapport
            V2.
          </p>
          <Button variant="secondary" onClick={exportData}>
            <Download size={16} /> Exporter les données JSON
          </Button>
          <Button variant="danger" onClick={() => setConfirm(true)}>
            <RotateCcw size={16} />
            Réinitialiser les données locales
          </Button>
        </Card>
      )}
      {confirm && (
        <Modal
          title="Réinitialiser cette démonstration ?"
          onClose={() => setConfirm(false)}
        >
          <div className="stack">
            <p>
              Toutes les données modifiées et les CV déposés dans ce navigateur
              seront supprimés et remplacés par le jeu initial. Cette opération
              ne peut pas être annulée.
            </p>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="modal-actions">
              <Button variant="secondary" onClick={() => setConfirm(false)}>
                Annuler
              </Button>
              <Button
                variant="danger"
                busy={busy}
                onClick={() => void resetDemo()}
              >
                Oui, réinitialiser
              </Button>
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}
