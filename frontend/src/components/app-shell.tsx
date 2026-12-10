"use client";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useRef, useState, type ReactNode } from "react";
import {
  Bell,
  Bookmark,
  ChevronDown,
  ChevronRight,
  Database,
  HelpCircle,
  Globe,
  LayoutDashboard,
  LogOut,
  Menu,
  Search,
  Settings2,
  Sparkles,
  UserRound,
  Upload,
  UsersRound,
  X,
  type LucideIcon,
} from "lucide-react";
import { demoNames, formatDate } from "@/lib/utils";
import { type Role } from "@/lib/types";
import { useDemo } from "./demo-provider";
import { Avatar, Badge, Modal } from "./ui";
import { logoutConseiller } from "@/services/conseiller-auth-api";

type NavItem = {
  path: string;
  title: string;
  icon: LucideIcon;
  badge?: string;
};
const businessNavigation: NavItem[] = [
  { path: "", title: "Tableau de bord", icon: LayoutDashboard },
  {
    path: "recherche",
    title: "Recherche intelligente",
    icon: Sparkles,
    badge: "IA",
  },
  { path: "talents", title: "Base de talents", icon: UsersRound },
  { path: "enrichir", title: "Enrichir depuis LinkedIn", icon: Globe },
  { path: "importer-cv", title: "Importer un CV", icon: Upload },
  { path: "recherches", title: "Recherches sauvegardées", icon: Bookmark },
  { path: "collectes", title: "Sources et collectes", icon: Database },
];
export const navigation: Record<Role, NavItem[]> = {
  recruteur: businessNavigation,
  candidat: [],
  conseiller: [],
  administrateur: [],
};
export function Brand({ light = false }: { light?: boolean }) {
  return (
    <Link
      href="/"
      className={`brand ${light ? "brand-light" : ""}`}
      aria-label="SIRH Intelligent, accueil"
    >
      <span className="brand-icon">
        <UsersRound size={25} />
      </span>
      <span>
        <strong>
          SIRH Intelligent<span className="brand-dot">.</span>
        </strong>
        <small>TALENT SEARCH</small>
      </span>
    </Link>
  );
}
export function AppShell({
  role,
  children,
}: {
  role: Role;
  children: ReactNode;
}) {
  const apiMode = process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api";
  const { data, ready, update, storageError } = useDemo();
  const pathname = usePathname();
  const router = useRouter();
  const [mobile, setMobile] = useState(false);
  const [menu, setMenu] = useState(false);
  const [notifications, setNotifications] = useState(false);
  const [help, setHelp] = useState(false);
  const [globalQuery, setGlobalQuery] = useState("");
  const searchRef = useRef<HTMLInputElement>(null);
  const headerRef = useRef<HTMLElement>(null);
  const sidebarRef = useRef<HTMLElement>(null);
  const mobileButtonRef = useRef<HTMLButtonElement>(null);
  const accountButtonRef = useRef<HTMLButtonElement>(null);
  const notificationButtonRef = useRef<HTMLButtonElement>(null);
  const active = navigation[role].find((item) =>
    item.path ? pathname.startsWith(`/app/${item.path}`) : pathname === `/app`,
  );
  const name =
    apiMode ? "Conseiller" : data.session?.role === "recruteur"
      ? data.session.name
      : demoNames.recruteur;
  useEffect(() => {
    if (!mobile) return;
    const opener = mobileButtonRef.current;
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    sidebarRef.current
      ?.querySelector<HTMLButtonElement>(".mobile-close")
      ?.focus();
    const trap = (event: KeyboardEvent) => {
      if (event.key !== "Tab") return;
      const items = sidebarRef.current?.querySelectorAll<HTMLElement>(
        "a[href], button:not([disabled])",
      );
      if (!items?.length) return;
      const first = items[0];
      const last = items[items.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    };
    const resize = () => {
      if (window.innerWidth > 850) setMobile(false);
    };
    document.addEventListener("keydown", trap);
    window.addEventListener("resize", resize);
    return () => {
      document.body.style.overflow = previousOverflow;
      document.removeEventListener("keydown", trap);
      window.removeEventListener("resize", resize);
      opener?.focus();
    };
  }, [mobile]);
  useEffect(() => {
    const keydown = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && event.key === "k") {
        event.preventDefault();
        searchRef.current?.focus();
      }
      if (event.key === "Escape") {
        if (headerRef.current?.querySelector(".account-menu"))
          accountButtonRef.current?.focus();
        else if (headerRef.current?.querySelector(".notifications"))
          notificationButtonRef.current?.focus();
        setMenu(false);
        setNotifications(false);
        setMobile(false);
      }
    };
    const click = (event: MouseEvent) => {
      if (!headerRef.current?.contains(event.target as Node)) {
        setMenu(false);
        setNotifications(false);
      }
    };
    document.addEventListener("keydown", keydown);
    document.addEventListener("click", click);
    return () => {
      document.removeEventListener("keydown", keydown);
      document.removeEventListener("click", click);
    };
  }, []);
  return (
    <div className="app-shell">
      <a className="skip-link" href="#main-content">
        Aller au contenu
      </a>
      {mobile && (
        <button
          className="sidebar-backdrop"
          onClick={() => setMobile(false)}
          aria-label="Fermer la navigation"
        />
      )}
      <aside
        ref={sidebarRef}
        id="workspace-navigation"
        className={`sidebar ${mobile ? "sidebar-open" : ""}`}
        role={mobile ? "dialog" : undefined}
        aria-modal={mobile || undefined}
        aria-label={mobile ? "Menu de navigation" : undefined}
      >
        <div className="sidebar-brand">
          <Brand light />
          <button
            className="icon-button mobile-close"
            onClick={() => setMobile(false)}
            aria-label="Fermer le menu"
          >
            <X size={20} />
          </button>
        </div>
        <div className="workspace-label">
          <span className="workspace-dot" />
          Espace Conseiller
          {!apiMode && <Badge tone="nav">DÉMO</Badge>}
        </div>
        <div className="nav-caption">VOTRE ESPACE DE TRAVAIL</div>
        <nav aria-label="Navigation principale">
          {navigation[role].map((item) => (
            <Link
              key={item.path}
              href={`/app${item.path ? `/${item.path}` : ""}`}
              aria-current={active?.path === item.path ? "page" : undefined}
              onClick={() => setMobile(false)}
              className={`nav-item ${active?.path === item.path ? "nav-active" : ""}`}
            >
              <item.icon size={19} />
              <span>{item.title}</span>
              {item.badge && <span className="nav-badge">{item.badge}</span>}
            </Link>
          ))}
        </nav>
        <div className="sidebar-bottom">
          <Link
            className={`nav-item ${pathname.endsWith("/parametres") ? "nav-active" : ""}`}
            href={`/app/parametres`}
            onClick={() => setMobile(false)}
          >
            <Settings2 size={18} />
            Paramètres
          </Link>
          <button
            className="nav-item"
            onClick={() => {
              setMobile(false);
              setHelp(true);
            }}
          >
            <HelpCircle size={18} />
              {apiMode ? "Aide" : "Aide & démonstration"}
          </button>
          <div className="sidebar-footnote">
            Projet collaboratif · EMSI 2026
          </div>
        </div>
      </aside>
      <div className="workspace-main" inert={mobile}>
        <header className="topbar" ref={headerRef}>
          <button
            className="icon-button mobile-menu"
            ref={mobileButtonRef}
            aria-expanded={mobile}
            aria-controls="workspace-navigation"
            onClick={() => setMobile(true)}
            aria-label="Ouvrir le menu"
          >
            <Menu size={22} />
          </button>
          <form
            className="global-search"
            onSubmit={(event) => {
              event.preventDefault();
              if (!globalQuery.trim()) return;
              router.push(
                `/app/recherche?q=${encodeURIComponent(globalQuery.trim())}`,
              );
              setGlobalQuery("");
            }}
          >
            <Search size={18} />
            <input
              ref={searchRef}
              aria-label="Recherche globale"
              placeholder="Rechercher un talent, une compétence…"
              value={globalQuery}
              onChange={(e) => setGlobalQuery(e.target.value)}
            />
            <kbd>Ctrl K</kbd>
          </form>
          <div className="topbar-actions">
            {!apiMode && <span className="demo-pill">
              <span />
              Mode démonstration
            </span>}
            <div className="popover-anchor">
              <button
                className={`icon-button notification-button ${notifications ? "is-active" : ""}`}
                ref={notificationButtonRef}
                aria-label="Voir l’activité récente"
                aria-expanded={notifications}
                onClick={() => {
                  setNotifications(!notifications);
                  setMenu(false);
                }}
              >
                <Bell size={21} />
                {data.settings.notifications && <i />}
              </button>
              {notifications && (
                <div className="popover notifications">
                  <h3>Activité récente</h3>
                  {data.activities
                    .filter((a) =>
                      ["profile", "search", "collection"].includes(a.kind),
                    )
                    .slice(0, 4)
                    .map((a) => (
                      <div key={a.id}>
                        <span className="activity-dot" />
                        <p>
                          <strong>{a.title}</strong>
                          <small>{a.detail}</small>
                          <time>{formatDate(a.date)}</time>
                        </p>
                      </div>
                    ))}
                  <p className="muted small">
                    Activité de votre démonstration locale.
                  </p>
                </div>
              )}
            </div>
            <span className="topbar-divider" />
            <div className="popover-anchor">
              <button
                className="account-button"
                ref={accountButtonRef}
                aria-label="Menu de la session Conseiller"
                aria-expanded={menu}
                onClick={() => {
                  setMenu(!menu);
                  setNotifications(false);
                }}
              >
                <Avatar name={name} size="sm" />
                <span>
                  <strong>{name}</strong>
                  <small>Conseiller</small>
                </span>
                <ChevronDown size={15} />
              </button>
              {menu && (
                <div className="popover account-menu">
                  <p>{apiMode ? "SESSION CONSEILLER" : "SESSION CONSEILLER · DÉMONSTRATION"}</p>
                  <Link href="/app/parametres" onClick={() => setMenu(false)}>
                    <UserRound size={16} />
                    Paramètres de session
                  </Link>
                  {apiMode ? <Link href="/connexion" onClick={async (event) => {
                    event.preventDefault();
                    setMenu(false);
                    try { await logoutConseiller(); router.replace("/connexion"); router.refresh(); }
                    catch { window.alert("Déconnexion impossible. Réessayez."); }
                  }}><LogOut size={16} />Se déconnecter</Link> : <Link href="/" onClick={() => {
                    setMenu(false); update((s) => ({ ...s, session: null }));
                  }}><LogOut size={16} />Quitter la démonstration</Link>}
                </div>
              )}
            </div>
          </div>
        </header>
        <main id="main-content" className="main-content">
          <div className="breadcrumb">
            <span>Espace Conseiller</span>
            <ChevronRight size={13} />
            <strong>{active?.title ?? "Paramètres"}</strong>
          </div>
          {storageError && (
            <div role="alert" className="alert alert-warning">
              {storageError}
            </div>
          )}
          {ready ? (
            children
          ) : (
            <div className="page-loading" role="status">
              <span className="loading-ring" />
              Préparation de votre espace…
            </div>
          )}
          <footer className="workspace-footer">
            <span>SIRH Intelligent · Talent Search</span>
            <span>{apiMode ? "Espace Conseiller sécurisé" : "Données fictives · Prototype universitaire"}</span>
          </footer>
        </main>
      </div>
      {help && (
        <Modal
          title="Bienvenue dans Talent Search"
          onClose={() => setHelp(false)}
        >
          <div className="stack">
            <p>
              {apiMode ? "Consultez les profils, importez un CV et utilisez la recherche intelligente." : <>
              Explorez la recherche, la base de talents et les collectes. Toutes
              les données de démonstration sont partagées dans ce navigateur.
              </>}
            </p>
            <ol className="help-steps">
              {!apiMode && <>
              <li>Déposez et validez un CV depuis le formulaire public.</li>
              <li>
                Recherchez « Frontend React TypeScript, 3 ans, Marrakech » pour
                le besoin transmis par un recruteur.
              </li>
              <li>
                Consultez les scores et les explications de chaque profil.
              </li>
              <li>
                Lancez une collecte simulée dans « Sources et collectes ».
              </li>
              </>}
              {apiMode && <li>Utilisez la recherche et ouvrez les profils enregistrés pour consulter leurs preuves.</li>}
            </ol>
            {!apiMode && <div className="alert">
              L’authentification, l’extraction, la collecte et l’IA sont
              simulées. Aucun serveur métier ni service externe ne reçoit vos
              données. Les changements restent dans ce navigateur.
            </div>}
          </div>
        </Modal>
      )}
    </div>
  );
}
