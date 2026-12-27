"use client";
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { CheckCircle2, X } from "lucide-react";
import { createSeed } from "@/lib/seed";
import type { Activity, DemoState } from "@/lib/types";
import { today, uid } from "@/lib/utils";
import { restoreState, STORAGE_KEY, RECOVERY_KEY } from "@/services/storage";

type Snapshot = {
  data: DemoState;
  asOf: number;
  ready: boolean;
  storageError: string | null;
};
const serverSnapshot: Snapshot = {
  data: createSeed(),
  asOf: 0,
  ready: false,
  storageError: null,
};
let snapshot = serverSnapshot;
let recoveryBlocked = false;
function loadStored(raw: string | null) {
  const loaded = restoreState(raw);
  recoveryBlocked = false;
  if (loaded.error && raw !== null) {
    try {
      // Preserve every distinct incompatible payload before replacing its key.
      const key =
        localStorage.getItem(RECOVERY_KEY) === null
          ? RECOVERY_KEY
          : `${RECOVERY_KEY}-${Date.now()}`;
      localStorage.setItem(key, raw);
    } catch {
      recoveryBlocked = true;
    }
  }
  return loaded;
}
const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
};
const emit = () => listeners.forEach((listener) => listener());
const getSnapshot = () => snapshot;
const getServerSnapshot = () => serverSnapshot;
function initialize() {
  if (snapshot.ready) return;
  try {
    const loaded = loadStored(localStorage.getItem(STORAGE_KEY));
    snapshot = {
      data: loaded.data,
      asOf: Date.now(),
      storageError: loaded.error,
      ready: true,
    };
  } catch {
    snapshot = {
      data: createSeed(),
      asOf: Date.now(),
      storageError:
        "Le stockage local est indisponible. Vos modifications resteront dans cet onglet uniquement.",
      ready: true,
    };
  }
  emit();
}
function update(recipe: (state: DemoState) => DemoState) {
  const data = recipe(snapshot.data);
  let storageError: string | null = null;
  try {
    if (recoveryBlocked) throw new Error("Recovery backup unavailable");
    localStorage.setItem(STORAGE_KEY, JSON.stringify(data));
  } catch {
    storageError = recoveryBlocked
      ? "Sauvegarde de récupération impossible : les données d’origine restent intactes. Les nouvelles modifications restent dans cet onglet uniquement."
      : "Enregistrement local impossible. Les modifications sont conservées uniquement dans cet onglet.";
  }
  snapshot = { data, asOf: Date.now(), ready: true, storageError };
  emit();
  return storageError === null;
}
interface DemoContextValue extends Snapshot {
  update: typeof update;
  toast: (message: string) => void;
  reset: () => void;
}
const DemoContext = createContext<DemoContextValue | null>(null);
export function withActivity(
  state: DemoState,
  title: string,
  detail: string,
  kind: Activity["kind"],
): DemoState {
  return {
    ...state,
    activities: [
      { id: uid(), title, detail, kind, date: today() },
      ...state.activities,
    ].slice(0, 80),
  };
}
export function DemoProvider({ children }: { children: ReactNode }) {
  const value = useSyncExternalStore(subscribe, getSnapshot, getServerSnapshot);
  const [notice, setNotice] = useState<{ message: string; key: number } | null>(
    null,
  );
  const toast = useCallback(
    (message: string) => setNotice({ message, key: Date.now() }),
    [],
  );
  useEffect(() => {
    initialize();
    const onStorage = (event: StorageEvent) => {
      if (event.key !== STORAGE_KEY) return;
      const loaded = loadStored(event.newValue);
      snapshot = {
        data: loaded.data,
        asOf: Date.now(),
        ready: true,
        storageError: loaded.error,
      };
      emit();
    };
    window.addEventListener("storage", onStorage);
    return () => window.removeEventListener("storage", onStorage);
  }, []);
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(null), 5000);
    return () => clearTimeout(timer);
  }, [notice]);
  return (
    <DemoContext.Provider
      value={{
        ...value,
        update,
        toast,
        reset: () => update(() => createSeed()),
      }}
    >
      {children}
      {notice && (
        <div className="toast" role="status">
          <CheckCircle2 size={20} />
          <span>{notice.message}</span>
          <button
            onClick={() => setNotice(null)}
            aria-label="Fermer la confirmation"
          >
            <X size={17} />
          </button>
        </div>
      )}
    </DemoContext.Provider>
  );
}
export function useDemo() {
  const context = useContext(DemoContext);
  if (!context) throw new Error("DemoProvider manquant");
  return context;
}

export function useDemoToast() {
  return useContext(DemoContext)?.toast;
}
