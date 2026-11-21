"use client";
import Link from "next/link";
import {
  Children,
  cloneElement,
  isValidElement,
  useEffect,
  useId,
  useRef,
  type ButtonHTMLAttributes,
  type ReactNode,
  type ReactElement,
} from "react";
import {
  ArrowUpRight,
  Inbox,
  LoaderCircle,
  Sparkles,
  X,
  type LucideIcon,
} from "lucide-react";
import { initials } from "@/lib/utils";

export function Button({
  children,
  variant = "primary",
  className = "",
  busy,
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "primary" | "secondary" | "ghost" | "danger";
  busy?: boolean;
}) {
  return (
    <button
      type="button"
      {...props}
      aria-busy={busy || undefined}
      className={`btn btn-${variant} ${className}`}
      disabled={busy || props.disabled}
    >
      {busy && <LoaderCircle size={17} className="spin" />}
      {children}
    </button>
  );
}
export function ActionLink({
  href,
  children,
  variant = "primary",
  className = "",
}: {
  href: string;
  children: ReactNode;
  variant?: "primary" | "secondary" | "ghost";
  className?: string;
}) {
  return (
    <Link className={`btn btn-${variant} ${className}`} href={href}>
      {children}
    </Link>
  );
}
export function PageHeader({
  eyebrow,
  title,
  description,
  action,
}: {
  eyebrow?: string;
  title: string;
  description: string;
  action?: ReactNode;
}) {
  return (
    <div className="page-heading">
      <div>
        {eyebrow && <p className="eyebrow">{eyebrow}</p>}
        <h1>{title}</h1>
        <p className="muted page-description">{description}</p>
      </div>
      {action && <div className="heading-actions">{action}</div>}
    </div>
  );
}
export function Card({
  title,
  subtitle,
  action,
  children,
  className = "",
}: {
  title?: string;
  subtitle?: string;
  action?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`card ${className}`}>
      {title && (
        <div className="card-heading">
          <div>
            <h2>{title}</h2>
            {subtitle && <p className="muted small">{subtitle}</p>}
          </div>
          {action}
        </div>
      )}
      {children}
    </section>
  );
}
export function Badge({
  children,
  tone = "gray",
}: {
  children: ReactNode;
  tone?: string;
}) {
  return <span className={`badge badge-${tone}`}>{children}</span>;
}
export function StatusBadge({ status }: { status: string }) {
  const tone = [
    "Publiée",
    "Normalisé",
    "Retenue",
    "Finalisé",
    "Immédiate",
  ].includes(status)
    ? "green"
    : ["Erreur", "Non retenue"].includes(status)
      ? "red"
      : ["Entretien", "En cours", "Présélectionnée"].includes(status)
        ? "blue"
        : ["Brut", "À examiner", "Doublon potentiel", "Proposé"].includes(
              status,
            )
          ? "amber"
          : "gray";
  return (
    <Badge tone={tone}>
      <span className="status-dot" />
      {status}
    </Badge>
  );
}
export function Avatar({
  name,
  color = "blue",
  size = "md",
}: {
  name: string;
  color?: string;
  size?: "sm" | "md" | "lg";
}) {
  return (
    <span
      aria-hidden="true"
      className={`avatar avatar-${color} avatar-${size}`}
    >
      {initials(name)}
    </span>
  );
}
export function Score({
  value,
  small = false,
}: {
  value: number;
  small?: boolean;
}) {
  return (
    <div
      className={`score ${value >= 80 ? "score-high" : value >= 60 ? "score-mid" : "score-low"} ${small ? "score-small" : ""}`}
      aria-label={`Score de correspondance simulé : ${value} %`}
      title="Indicateur d’adéquation simulé, incluant les points neutres des critères non précisés. Consultez le détail du matching."
    >
      <strong>
        {value}
        <span>%</span>
      </strong>
      <span>{small ? "Simulé" : "Score simulé"}</span>
    </div>
  );
}
export function StatCard({
  label,
  value,
  detail,
  icon: Icon,
  color = "blue",
}: {
  label: string;
  value: string | number;
  detail: string;
  icon: LucideIcon;
  color?: string;
}) {
  return (
    <div className="card stat-card">
      <div className="stat-top">
        <span>{label}</span>
        <span className={`icon-tile ${color}`}>
          <Icon size={20} />
        </span>
      </div>
      <strong className="stat-value">{value}</strong>
      <div className="stat-footer">
        <span>{detail}</span>
        <ArrowUpRight size={15} />
      </div>
    </div>
  );
}
export function Empty({
  title = "Aucun résultat",
  description,
  action,
  icon: Icon = Inbox,
}: {
  title?: string;
  description: string;
  action?: ReactNode;
  icon?: LucideIcon;
}) {
  return (
    <div className="empty">
      <span className="empty-icon">
        <Icon size={28} />
      </span>
      <h3>{title}</h3>
      <p>{description}</p>
      {action}
    </div>
  );
}
export function DemoNote({ children }: { children?: ReactNode }) {
  if (process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api") return null;
  return (
    <div className="demo-note">
      <Sparkles size={14} />
      <span>
        {children ??
          "Résultats simulés · Le matching est une aide au tri, pas une décision de recrutement."}
      </span>
    </div>
  );
}
export function Modal({
  title,
  children,
  onClose,
  wide = false,
}: {
  title: string;
  children: ReactNode;
  onClose: () => void;
  wide?: boolean;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  useEffect(() => {
    const dialog = ref.current;
    const opener = document.activeElement as HTMLElement | null;
    dialog?.showModal();
    return () => {
      dialog?.close();
      if (opener?.isConnected) opener.focus();
    };
  }, []);
  return (
    <dialog
      ref={ref}
      className={`modal ${wide ? "modal-wide" : ""}`}
      aria-labelledby={titleId}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div className="modal-inner">
        <div className="modal-heading">
          <h2 id={titleId}>{title}</h2>
          <button
            type="button"
            className="icon-button"
            aria-label="Fermer la fenêtre"
            onClick={onClose}
          >
            <X size={20} />
          </button>
        </div>
        {children}
      </div>
    </dialog>
  );
}
export function Field({
  label,
  children,
  hint,
  className = "",
}: {
  label: string;
  children: ReactNode;
  hint?: string;
  className?: string;
}) {
  const hintId = useId();
  // Native controls may be nested in a password or icon wrapper.
  const associateHint = (nodes: ReactNode): ReactNode =>
    Children.map(nodes, (node) => {
      if (!isValidElement(node) || typeof node.type !== "string") return node;
      const element = node as ReactElement<{
        children?: ReactNode;
        "aria-describedby"?: string;
      }>;
      if (["input", "select", "textarea"].includes(node.type)) {
        return cloneElement(element, {
          "aria-describedby": [element.props["aria-describedby"], hintId]
            .filter(Boolean)
            .join(" "),
        });
      }
      return element.props.children
        ? cloneElement(element, {}, associateHint(element.props.children))
        : element;
    });
  return (
    <div className={`field ${className}`}>
      <label className="field-control">
        <span>{label}</span>
        {hint ? associateHint(children) : children}
      </label>
      {hint && (
        <small id={hintId} className="muted">
          {hint}
        </small>
      )}
    </div>
  );
}
