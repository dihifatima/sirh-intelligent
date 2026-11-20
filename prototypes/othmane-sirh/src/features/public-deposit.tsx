"use client";
import { useRouter } from "next/navigation";
import { CheckCircle2 } from "lucide-react";
import { PublicFrame } from "@/components/public-frame";
import { useDemo } from "@/components/demo-provider";
import { ActionLink, Badge, Card, Empty, PageHeader } from "@/components/ui";
import { formatDateTime } from "@/lib/utils";
import { CVPage } from "./candidate";
export function PublicDepositPage() {
  const router = useRouter();
  return (
    <PublicFrame>
      <CVPage
        publicDeposit
        onValidated={(id) =>
          router.push(`/depot-confirme?id=${encodeURIComponent(id)}`)
        }
      />
    </PublicFrame>
  );
}
export function DepositConfirmation({ id }: { id?: string }) {
  const { data, ready, storageError } = useDemo();
  const profile = data.candidates.find((c) => c.id === id && c.cvValidated);
  return (
    <PublicFrame>
      {!ready ? (
        <p role="status">Chargement de votre dépôt…</p>
      ) : !profile ? (
        <Card>
          <Empty
            title="Aucun dépôt confirmé à afficher"
            description="Validez d’abord un PDF depuis le formulaire public dans ce navigateur."
            action={<ActionLink href="/deposer-cv">Déposer mon CV</ActionLink>}
          />
        </Card>
      ) : (
        <>
          <PageHeader
            title="Votre CV a bien été reçu."
            description="Vos informations validées ont rejoint la base de talents de démonstration."
          />
          <Card>
            <div className="success-banner">
              <CheckCircle2 size={28} />
              <div>
                <h2>Merci {profile.name}.</h2>
                <p>Traitement simulé terminé · Profil normalisé</p>
              </div>
            </div>
            <dl className="source-facts">
              <div>
                <dt>Référence locale</dt>
                <dd className="break-all">CV-{profile.id}</dd>
              </div>
              <div>
                <dt>Profil</dt>
                <dd>{profile.title}</dd>
              </div>
              <div>
                <dt>Localisation et expérience</dt>
                <dd>
                  {profile.city} · {profile.years} ans
                </dd>
              </div>
              <div>
                <dt>Contact</dt>
                <dd>{profile.email}</dd>
              </div>
              <div>
                <dt>Document</dt>
                <dd>{profile.cvName}</dd>
              </div>
              <div>
                <dt>Date du dépôt</dt>
                <dd>
                  {formatDateTime(profile.ingestedAt ?? profile.updatedAt)}
                </dd>
              </div>
            </dl>
            <div className="skill-list">
              {profile.skills.map((s) => (
                <Badge key={s} tone="blue">
                  {s}
                </Badge>
              ))}
            </div>
            <p className="muted mt-4">
              Aucune extraction automatique du PDF n’a été réalisée. Ce dépôt ne
              constitue pas une candidature et ne garantit pas une réponse de
              recruteur. Le PDF et les informations restent dans ce navigateur.
            </p>
            {storageError && <p role="alert">{storageError}</p>}
            <div className="mt-5">
              <ActionLink href="/">Retour à l’accueil</ActionLink>
            </div>
          </Card>
        </>
      )}
    </PublicFrame>
  );
}
