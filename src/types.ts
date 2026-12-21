export interface PublicCalendarEvent {
  id: string;
  dateIso: string; // YYYY-MM-DD
  title: string;
  time: string; // HH:mm
  location?: string;
  notes?: string;
}

export type VaultMediaType = 'image' | 'video' | 'document';

export type ImportMode = 'COPY' | 'MOVE';

export interface PrivateFolderRecord {
  id: string;
  name: string;
  createdAt: number;
}

export interface PrivateFileRecord {
  id: string;
  folderId: string | null;
  name: string;
  mimeType: string;
  mediaType: VaultMediaType;
  sizeBytes: number;
  sha256Hex: string;
  ivBase64: string;
  ciphertext: ArrayBuffer;
  aadBound?: boolean;
  importedAt: number;
  importMode: ImportMode;
}

export interface VaultSecurityConfig {
  id: 'singleton';
  pinSaltBase64: string;
  pinHashBase64: string;
  pinIterations: number;
  pinLength?: number;
  kekSaltBase64: string;
  wrappedDekBase64: string;
  wrappedDekIvBase64: string;
  biometricEnabled: boolean;
  webAuthnCredentialIdBase64: string | null;
  requirePinAfterBiometric: boolean;
  autoLockOnBackground: boolean;
  failedAttempts: number;
  lockoutUntilMs: number;
}

export interface AndroidProjectFile {
  path: string; // relative path inside KALENDAR_P_Android/
  name: string;
  category: 'Gradle & Config' | 'Keselamatan (Security)' | 'Storan & Pangkalan Data' | 'Antara Muka (Compose UI)' | 'Ujian & Dokumentasi';
  content: string;
}
