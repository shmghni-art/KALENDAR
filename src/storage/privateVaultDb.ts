import type {
  PrivateFileRecord,
  PrivateFolderRecord,
  VaultSecurityConfig,
} from '../types';

const DB_NAME = 'kalendar_p_private_vault_v1';
const DB_VERSION = 1;

const STORE_CONFIG = 'security_config';
const STORE_FOLDERS = 'private_folders';
const STORE_FILES = 'private_files';

function openVaultDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, DB_VERSION);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORE_CONFIG)) {
        db.createObjectStore(STORE_CONFIG, { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains(STORE_FOLDERS)) {
        db.createObjectStore(STORE_FOLDERS, { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains(STORE_FILES)) {
        const filesStore = db.createObjectStore(STORE_FILES, { keyPath: 'id' });
        filesStore.createIndex('mediaType', 'mediaType', { unique: false });
        filesStore.createIndex('folderId', 'folderId', { unique: false });
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

function runTx<T>(
  storeName: string,
  mode: IDBTransactionMode,
  executor: (store: IDBObjectStore) => IDBRequest<T>
): Promise<T> {
  return openVaultDb().then(
    (db) =>
      new Promise<T>((resolve, reject) => {
        const tx = db.transaction(storeName, mode);
        const store = tx.objectStore(storeName);
        const req = executor(store);
        req.onsuccess = () => resolve(req.result);
        req.onerror = () => reject(req.error);
        tx.oncomplete = () => db.close();
        tx.onerror = () => db.close();
      })
  );
}

export async function getSecurityConfig(): Promise<VaultSecurityConfig | null> {
  const result = await runTx<VaultSecurityConfig | undefined>(
    STORE_CONFIG,
    'readonly',
    (store) => store.get('singleton')
  );
  return result ?? null;
}

export async function putSecurityConfig(config: VaultSecurityConfig): Promise<void> {
  await runTx(STORE_CONFIG, 'readwrite', (store) => store.put(config));
}

export async function listPrivateFolders(): Promise<PrivateFolderRecord[]> {
  const folders = await runTx<PrivateFolderRecord[]>(STORE_FOLDERS, 'readonly', (store) =>
    store.getAll()
  );
  return folders.sort((a, b) => b.createdAt - a.createdAt);
}

export async function putPrivateFolder(folder: PrivateFolderRecord): Promise<void> {
  await runTx(STORE_FOLDERS, 'readwrite', (store) => store.put(folder));
}

export async function deletePrivateFolder(folderId: string): Promise<void> {
  const db = await openVaultDb();
  return new Promise<void>((resolve, reject) => {
    const tx = db.transaction([STORE_FILES, STORE_FOLDERS], 'readwrite');
    const filesStore = tx.objectStore(STORE_FILES);
    const foldersStore = tx.objectStore(STORE_FOLDERS);

    const getAllReq = filesStore.getAll();
    getAllReq.onsuccess = () => {
      const files = (getAllReq.result as PrivateFileRecord[]) ?? [];
      for (const file of files) {
        if (file.folderId === folderId) {
          filesStore.put({ ...file, folderId: null });
        }
      }
      foldersStore.delete(folderId);
    };
    getAllReq.onerror = () => reject(getAllReq.error);

    tx.oncomplete = () => {
      db.close();
      resolve();
    };
    tx.onerror = () => {
      db.close();
      reject(tx.error);
    };
    tx.onabort = () => {
      db.close();
      reject(tx.error);
    };
  });
}

export async function listPrivateFiles(): Promise<PrivateFileRecord[]> {
  const files = await runTx<PrivateFileRecord[]>(STORE_FILES, 'readonly', (store) =>
    store.getAll()
  );
  return files.sort((a, b) => b.importedAt - a.importedAt);
}

export async function putPrivateFile(file: PrivateFileRecord): Promise<void> {
  await runTx(STORE_FILES, 'readwrite', (store) => store.put(file));
}

export async function deletePrivateFile(fileId: string): Promise<void> {
  await runTx(STORE_FILES, 'readwrite', (store) => store.delete(fileId));
}
