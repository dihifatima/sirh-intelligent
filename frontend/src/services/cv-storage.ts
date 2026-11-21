const DB_NAME = "sirh-cv-demo";
function openDatabase(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1);
    request.onupgradeneeded = () => request.result.createObjectStore("files");
    request.onsuccess = () => resolve(request.result);
    request.onerror = () =>
      reject(
        new Error(
          "Le stockage des fichiers est indisponible dans ce navigateur.",
        ),
      );
  });
}
async function transaction<T>(
  mode: IDBTransactionMode,
  action: (store: IDBObjectStore) => IDBRequest<T>,
): Promise<T> {
  const db = await openDatabase();
  return new Promise((resolve, reject) => {
    const tx = db.transaction("files", mode);
    const request = action(tx.objectStore("files"));
    tx.oncomplete = () => {
      const result = request.result;
      db.close();
      resolve(result);
    };
    tx.onerror = () => {
      db.close();
      reject(
        new Error(
          "Impossible d’enregistrer le CV. Vérifiez l’espace disponible et les permissions du navigateur.",
        ),
      );
    };
    tx.onabort = tx.onerror;
  });
}
export const readCV = (id: string) =>
  transaction<File | undefined>("readonly", (store) => store.get(id));
export const saveCV = (id: string, file: File) =>
  transaction<IDBValidKey>("readwrite", (store) => store.put(file, id));
export const clearCVs = () =>
  transaction<undefined>("readwrite", (store) => store.clear());
export async function validatePDF(file: File): Promise<string | null> {
  if (
    !file.name.toLowerCase().endsWith(".pdf") ||
    (file.type && file.type !== "application/pdf")
  )
    return "Choisissez un fichier au format PDF.";
  if (file.size > 5 * 1024 * 1024)
    return "Le fichier dépasse la limite de 5 Mo.";
  const signature = new TextDecoder().decode(
    await file.slice(0, 5).arrayBuffer(),
  );
  if (signature !== "%PDF-")
    return "Ce fichier ne semble pas être un PDF valide.";
  return null;
}
