import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Code2,
  Download,
  FileText,
  Folder,
  FolderPlus,
  Image as ImageIcon,
  Lock,
  Pencil,
  Search,
  Settings,
  ShieldAlert,
  Trash2,
  Upload,
  Video,
  X,
} from 'lucide-react';
import type {
  ImportMode,
  PrivateFileRecord,
  PrivateFolderRecord,
  VaultMediaType,
  VaultSecurityConfig,
} from '../types';
import {
  MAX_PIN_LENGTH,
  MIN_LEGACY_PIN_LENGTH,
  MIN_NEW_PIN_LENGTH,
  decryptFileBuffer,
  encryptAndVerifyFile,
  isPlatformBiometricSupported,
  registerWebAuthnBiometric,
  rewrapDekWithNewPin,
} from '../crypto/webVaultCrypto';
import {
  deletePrivateFile,
  deletePrivateFolder,
  listPrivateFiles,
  listPrivateFolders,
  putPrivateFile,
  putPrivateFolder,
  putSecurityConfig,
} from '../storage/privateVaultDb';
import { AndroidProjectExplorer } from './AndroidProjectExplorer';

type VaultSection = 'photos' | 'videos' | 'documents' | 'folders' | 'android' | 'settings';

interface PrivateSpaceDashboardProps {
  dek: CryptoKey;
  securityConfig: VaultSecurityConfig;
  onSecurityConfigUpdated: (next: VaultSecurityConfig) => void;
  onLockNow: () => void;
}

const SAFE_RASTER_IMAGE_MIMES = new Set([
  'image/png',
  'image/jpeg',
  'image/jpg',
  'image/webp',
  'image/gif',
  'image/bmp',
  'image/avif',
]);

function hasPdfMagicHeader(buffer: ArrayBuffer): boolean {
  if (buffer.byteLength < 5) return false;
  const header = new Uint8Array(buffer, 0, 5);
  // "%PDF-"
  return (
    header[0] === 0x25 &&
    header[1] === 0x50 &&
    header[2] === 0x44 &&
    header[3] === 0x46 &&
    header[4] === 0x2d
  );
}

function classifyFileType(file: File): VaultMediaType {
  const mime = file.type.toLowerCase();
  const name = file.name.toLowerCase();
  // Explicitly restrict images to safe raster formats (exclude SVG active XML markup)
  if (
    SAFE_RASTER_IMAGE_MIMES.has(mime) ||
    (!mime && /\.(png|jpe?g|webp|gif|bmp|avif)$/.test(name))
  ) {
    return 'image';
  }
  if (
    mime.startsWith('video/') ||
    /\.(mp4|webm|mov|mkv|ogg)$/.test(name)
  ) {
    return 'video';
  }
  return 'document';
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb.toFixed(1)} KB`;
  return `${(kb / 1024).toFixed(2)} MB`;
}

function formatTimestamp(ms: number): string {
  return new Date(ms).toLocaleDateString('ms-MY', {
    day: '2-digit',
    month: 'short',
    year: 'numeric',
  });
}

export const PrivateSpaceDashboard: React.FC<PrivateSpaceDashboardProps> = ({
  dek,
  securityConfig,
  onSecurityConfigUpdated,
  onLockNow,
}) => {
  const [activeSection, setActiveSection] = useState<VaultSection>('photos');
  const [files, setFiles] = useState<PrivateFileRecord[]>([]);
  const [folders, setFolders] = useState<PrivateFolderRecord[]>([]);
  const [selectedFolderId, setSelectedFolderId] = useState<string | null>(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [loading, setLoading] = useState(true);
  const [importing, setImporting] = useState(false);
  const [banner, setBanner] = useState<{ tone: 'ok' | 'warn' | 'err'; text: string } | null>(null);

  // In-memory decrypted object URLs (revoked automatically on unmount / lock)
  const [thumbUrls, setThumbUrls] = useState<Record<string, string>>({});
  const thumbUrlsRef = useRef<Record<string, string>>({});

  // Preview viewer state
  const [previewItem, setPreviewItem] = useState<{
    record: PrivateFileRecord;
    url: string;
    isVerifiedPdf: boolean;
    textPreview?: string;
  } | null>(null);

  // Hidden file input for COPY / MOVE
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const pendingImportModeRef = useRef<ImportMode>('COPY');
  const [fileAccept, setFileAccept] = useState<string>('*/*');

  // Folder dialogs
  const [newFolderName, setNewFolderName] = useState('');
  const [renamingFolderId, setRenamingFolderId] = useState<string | null>(null);
  const [renameValue, setRenameValue] = useState('');

  // Security settings state
  const [biometricSupported, setBiometricSupported] = useState(false);
  const [currentPin, setCurrentPin] = useState('');
  const [newPin, setNewPin] = useState('');
  const [confirmNewPin, setConfirmNewPin] = useState('');
  const [settingsMsg, setSettingsMsg] = useState<string | null>(null);
  const [dismissedPinUpgrade, setDismissedPinUpgrade] = useState(false);

  const isLegacyShortPin =
    typeof securityConfig.pinLength === 'number' &&
    securityConfig.pinLength < MIN_NEW_PIN_LENGTH;

  // Load isolated IndexedDB contents
  useEffect(() => {
    let active = true;
    Promise.all([listPrivateFiles(), listPrivateFolders(), isPlatformBiometricSupported()])
      .then(([loadedFiles, loadedFolders, bioOk]) => {
        if (!active) return;
        setFiles(loadedFiles);
        setFolders(loadedFolders);
        setBiometricSupported(bioOk);
        setLoading(false);
      })
      .catch(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, []);

  // Decrypt image thumbnails into in-memory blob URLs
  useEffect(() => {
    let cancelled = false;
    const imageFiles = files.filter((f) => f.mediaType === 'image');

    (async () => {
      for (const item of imageFiles) {
        if (thumbUrlsRef.current[item.id] || cancelled) continue;
        try {
          const plain = await decryptFileBuffer(
            item.ciphertext,
            item.ivBase64,
            dek,
            item.aadBound ? item.id : undefined
          );
          if (cancelled) return;
          const safeThumbType = SAFE_RASTER_IMAGE_MIMES.has(item.mimeType.toLowerCase())
            ? item.mimeType
            : 'image/jpeg';
          const blob = new Blob([plain], { type: safeThumbType });
          const url = URL.createObjectURL(blob);
          thumbUrlsRef.current[item.id] = url;
          setThumbUrls((prev) => ({ ...prev, [item.id]: url }));
        } catch {
          // Ignore individual decryption failure
        }
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [files, dek]);

  // Revoke ALL in-memory decrypted blob URLs on unmount (when locking Private Space)
  useEffect(() => {
    return () => {
      Object.values(thumbUrlsRef.current).forEach((url) => URL.revokeObjectURL(url));
      thumbUrlsRef.current = {};
    };
  }, []);

  useEffect(() => {
    return () => {
      if (previewItem?.url) {
        URL.revokeObjectURL(previewItem.url);
      }
    };
  }, [previewItem]);

  const triggerImportPicker = (mode: ImportMode) => {
    pendingImportModeRef.current = mode;
    if (activeSection === 'photos') setFileAccept('image/*');
    else if (activeSection === 'videos') setFileAccept('video/*');
    else if (activeSection === 'documents') setFileAccept('.pdf,.txt,.csv,.json,.doc,.docx,.xls,.xlsx,.md,application/pdf,text/*');
    else setFileAccept('*/*');

    window.setTimeout(() => {
      fileInputRef.current?.click();
    }, 0);
  };

  const handleFilesSelected = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const selected = Array.from(e.target.files ?? []);
    e.target.value = '';
    if (selected.length === 0) return;

    const mode = pendingImportModeRef.current;
    setImporting(true);
    setBanner(null);

    try {
      const newlyAdded: PrivateFileRecord[] = [];
      for (const file of selected) {
        const recordId = crypto.randomUUID();
        const plainBuffer = await file.arrayBuffer();
        const encrypted = await encryptAndVerifyFile(plainBuffer, dek, recordId);

        const record: PrivateFileRecord = {
          id: recordId,
          folderId: activeSection === 'folders' ? selectedFolderId : null,
          name: file.name,
          mimeType: file.type || 'application/octet-stream',
          mediaType: classifyFileType(file),
          sizeBytes: file.size,
          sha256Hex: encrypted.sha256Hex,
          ivBase64: encrypted.ivBase64,
          ciphertext: encrypted.ciphertext,
          aadBound: encrypted.aadBound,
          importedAt: Date.now(),
          importMode: mode,
        };

        await putPrivateFile(record);
        newlyAdded.push(record);
      }

      setFiles((prev) => [...newlyAdded, ...prev]);

      if (mode === 'MOVE') {
        setBanner({
          tone: 'warn',
          text: `${newlyAdded.length} fail berjaya disulitkan (AES-256-GCM) & disahkan integriti SHA-256. Dalam pelayar web, keselamatan pelayar menghalang pemadaman fail asal OS secara automatik — sila padam fail asal secara manual. Dalam APK Native Android Kotlin (PrivateStorageManager.kt), dialog kebenaran pemadaman Android MediaStore dipaparkan selepas pengesahan ini.`,
        });
      } else {
        setBanner({
          tone: 'ok',
          text: `${newlyAdded.length} fail berjaya disalin, disulitkan (AES-256-GCM), dan disahkan ke storan terasing Private Space. Fail asal kekal dalam storan biasa.`,
        });
      }
    } catch (err) {
      setBanner({
        tone: 'err',
        text: err instanceof Error ? err.message : 'Gagal menyulitkan fail.',
      });
    } finally {
      setImporting(false);
    }
  };

  const handleOpenFile = async (record: PrivateFileRecord) => {
    try {
      const plain = await decryptFileBuffer(
        record.ciphertext,
        record.ivBase64,
        dek,
        record.aadBound ? record.id : undefined
      );
      const isVerifiedPdf =
        record.mimeType === 'application/pdf' && hasPdfMagicHeader(plain);
      const safeBlobType =
        record.mediaType === 'image' && SAFE_RASTER_IMAGE_MIMES.has(record.mimeType.toLowerCase())
          ? record.mimeType
          : record.mediaType === 'video'
            ? record.mimeType || 'video/mp4'
            : isVerifiedPdf
              ? 'application/pdf'
              : 'application/octet-stream';
      const blob = new Blob([plain], { type: safeBlobType });
      const url = URL.createObjectURL(blob);

      let textPreview: string | undefined;
      if (
        !isVerifiedPdf &&
        (record.mimeType.startsWith('text/') ||
          record.mimeType === 'image/svg+xml' ||
          /\.(txt|md|json|csv|xml|svg|kt|kts)$/i.test(record.name))
      ) {
        textPreview = new TextDecoder().decode(plain.slice(0, 120_000));
      }

      setPreviewItem({ record, url, isVerifiedPdf, textPreview });
    } catch {
      setBanner({
        tone: 'err',
        text: 'Gagal menyahsulit fail. Tag pengesahan AES-256-GCM tidak sah.',
      });
    }
  };

  const handleExportDecrypted = async (record: PrivateFileRecord) => {
    try {
      const plain = await decryptFileBuffer(
        record.ciphertext,
        record.ivBase64,
        dek,
        record.aadBound ? record.id : undefined
      );
      const blob = new Blob([plain], { type: 'application/octet-stream' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = record.name;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      window.setTimeout(() => URL.revokeObjectURL(url), 5_000);
    } catch {
      setBanner({ tone: 'err', text: 'Gagal mengeksport salinan fail.' });
    }
  };

  const handleDeleteFile = async (record: PrivateFileRecord) => {
    await deletePrivateFile(record.id);
    if (thumbUrlsRef.current[record.id]) {
      URL.revokeObjectURL(thumbUrlsRef.current[record.id]);
      delete thumbUrlsRef.current[record.id];
    }
    setFiles((prev) => prev.filter((f) => f.id !== record.id));
    if (previewItem?.record.id === record.id) {
      setPreviewItem(null);
    }
  };

  const handleAssignFolder = async (record: PrivateFileRecord, folderId: string | null) => {
    const updated: PrivateFileRecord = { ...record, folderId };
    await putPrivateFile(updated);
    setFiles((prev) => prev.map((f) => (f.id === record.id ? updated : f)));
  };

  const handleCreateFolder = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = newFolderName.trim();
    if (!trimmed) return;
    const folder: PrivateFolderRecord = {
      id: crypto.randomUUID(),
      name: trimmed,
      createdAt: Date.now(),
    };
    await putPrivateFolder(folder);
    setFolders((prev) => [folder, ...prev]);
    setNewFolderName('');
  };

  const handleSaveRenameFolder = async (folder: PrivateFolderRecord) => {
    const trimmed = renameValue.trim();
    if (!trimmed) {
      setRenamingFolderId(null);
      return;
    }
    const updated: PrivateFolderRecord = { ...folder, name: trimmed };
    await putPrivateFolder(updated);
    setFolders((prev) => prev.map((f) => (f.id === folder.id ? updated : f)));
    setRenamingFolderId(null);
  };

  const handleDeleteFolder = async (folderId: string) => {
    await deletePrivateFolder(folderId);
    setFolders((prev) => prev.filter((f) => f.id !== folderId));
    setFiles((prev) => prev.map((f) => (f.folderId === folderId ? { ...f, folderId: null } : f)));
    if (selectedFolderId === folderId) {
      setSelectedFolderId(null);
    }
  };

  const handleToggleBiometric = async () => {
    setSettingsMsg(null);
    if (!securityConfig.biometricEnabled) {
      try {
        const credId = await registerWebAuthnBiometric();
        const next: VaultSecurityConfig = {
          ...securityConfig,
          biometricEnabled: true,
          webAuthnCredentialIdBase64: credId,
        };
        await putSecurityConfig(next);
        onSecurityConfigUpdated(next);
        setSettingsMsg('Biometrik platform (WebAuthn) berjaya didaftarkan.');
      } catch (err) {
        setSettingsMsg(
          err instanceof Error
            ? `Pendaftaran biometrik pelayar tidak dibenarkan dalam konteks ini (${err.message}).`
            : 'Pendaftaran biometrik gagal.'
        );
      }
    } else {
      const next: VaultSecurityConfig = {
        ...securityConfig,
        biometricEnabled: false,
        webAuthnCredentialIdBase64: null,
      };
      await putSecurityConfig(next);
      onSecurityConfigUpdated(next);
      setSettingsMsg('Pengesahan biometrik dinyahaktifkan.');
    }
  };

  const handleToggleAutoLock = async () => {
    const next: VaultSecurityConfig = {
      ...securityConfig,
      autoLockOnBackground: !securityConfig.autoLockOnBackground,
    };
    await putSecurityConfig(next);
    onSecurityConfigUpdated(next);
  };

  const handleToggleRequirePinAfterBio = async () => {
    const next: VaultSecurityConfig = {
      ...securityConfig,
      requirePinAfterBiometric: !securityConfig.requirePinAfterBiometric,
    };
    await putSecurityConfig(next);
    onSecurityConfigUpdated(next);
  };

  const handleChangePin = async (e: React.FormEvent) => {
    e.preventDefault();
    setSettingsMsg(null);
    if (currentPin.length < MIN_LEGACY_PIN_LENGTH) {
      setSettingsMsg('Sila masukkan PIN semasa anda untuk pengesahan.');
      return;
    }
    if (newPin.length < MIN_NEW_PIN_LENGTH || newPin.length > MAX_PIN_LENGTH) {
      setSettingsMsg(`PIN baharu mesti antara ${MIN_NEW_PIN_LENGTH} hingga ${MAX_PIN_LENGTH} digit.`);
      return;
    }
    if (newPin !== confirmNewPin) {
      setSettingsMsg('PIN pengesahan tidak sepadan.');
      return;
    }
    const updated = await rewrapDekWithNewPin(currentPin, newPin, securityConfig);
    if (!updated) {
      setCurrentPin('');
      setSettingsMsg('PIN semasa tidak sah. Penukaran PIN dibatalkan.');
      return;
    }
    await putSecurityConfig(updated);
    onSecurityConfigUpdated(updated);
    setCurrentPin('');
    setNewPin('');
    setConfirmNewPin('');
    setSettingsMsg('PIN 6-8 digit berjaya dikemas kini. Kunci AES-256-GCM dibungkus semula tanpa menjejaskan fail sedia ada.');
  };

  const visibleFiles = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return files.filter((file) => {
      if (q && !file.name.toLowerCase().includes(q)) return false;
      if (activeSection === 'photos') return file.mediaType === 'image';
      if (activeSection === 'videos') return file.mediaType === 'video';
      if (activeSection === 'documents') return file.mediaType === 'document';
      if (activeSection === 'folders') {
        return selectedFolderId ? file.folderId === selectedFolderId : false;
      }
      return false;
    });
  }, [files, activeSection, selectedFolderId, searchQuery]);

  const totalStorageBytes = useMemo(
    () => files.reduce((acc, f) => acc + f.sizeBytes, 0),
    [files]
  );

  const navItems: { id: VaultSection; label: string; icon: React.ReactNode; count?: number }[] = [
    {
      id: 'photos',
      label: 'Galeri Gambar',
      icon: <ImageIcon className="w-4 h-4" />,
      count: files.filter((f) => f.mediaType === 'image').length,
    },
    {
      id: 'videos',
      label: 'Galeri Video',
      icon: <Video className="w-4 h-4" />,
      count: files.filter((f) => f.mediaType === 'video').length,
    },
    {
      id: 'documents',
      label: 'Dokumen',
      icon: <FileText className="w-4 h-4" />,
      count: files.filter((f) => f.mediaType === 'document').length,
    },
    {
      id: 'folders',
      label: 'Folder Peribadi',
      icon: <Folder className="w-4 h-4" />,
      count: folders.length,
    },
    {
      id: 'android',
      label: 'Projek Android (APK)',
      icon: <Code2 className="w-4 h-4" />,
    },
    {
      id: 'settings',
      label: 'Tetapan & Had Teknikal',
      icon: <Settings className="w-4 h-4" />,
    },
  ];

  const isMediaSection =
    activeSection === 'photos' ||
    activeSection === 'videos' ||
    activeSection === 'documents' ||
    (activeSection === 'folders' && selectedFolderId !== null);

  return (
    <div className="min-h-screen bg-[#0B111B] text-[#F8FAFC] flex flex-col lg:flex-row">
      {/* Hidden File Input */}
      <input
        ref={fileInputRef}
        type="file"
        multiple
        accept={fileAccept}
        onChange={handleFilesSelected}
        className="hidden"
      />

      {/* Desktop Left Sidebar */}
      <aside className="hidden lg:flex lg:w-64 lg:flex-col lg:fixed lg:inset-y-0 bg-[#111927] border-r border-slate-800">
        <div className="h-16 px-5 flex items-center justify-between border-b border-slate-800">
          <span className="font-display text-base font-bold tracking-tight text-white whitespace-nowrap">
            KALENDAR P
          </span>
          <span className="text-xs text-slate-400 whitespace-nowrap">Private Space</span>
        </div>

        <nav className="flex-1 px-3 py-4 space-y-1 overflow-y-auto">
          {navItems.map((item) => {
            const active = activeSection === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => {
                  setActiveSection(item.id);
                  if (item.id !== 'folders') setSelectedFolderId(null);
                }}
                className={`w-full flex items-center justify-between gap-2 px-3 py-2.5 rounded-lg text-sm font-medium transition-colors cursor-pointer ${
                  active
                    ? 'bg-sky-500/15 text-sky-300'
                    : 'text-slate-300 hover:bg-slate-800/70 hover:text-white'
                }`}
              >
                <span className="flex items-center gap-2.5 min-w-0">
                  {item.icon}
                  <span className="truncate">{item.label}</span>
                </span>
                {typeof item.count === 'number' && (
                  <span className="text-xs text-slate-400 tabular-nums shrink-0">{item.count}</span>
                )}
              </button>
            );
          })}
        </nav>

        <div className="p-4 border-t border-slate-800 space-y-3">
          <div className="text-xs text-slate-400 space-y-1 tabular-nums">
            <p className="text-slate-300 font-medium">Storan Terasing AES-256-GCM</p>
            <p>
              {files.length} fail · {formatBytes(totalStorageBytes)}
            </p>
          </div>
          <button
            type="button"
            onClick={onLockNow}
            className="w-full min-h-[42px] px-3 py-2 rounded-lg border border-slate-700 bg-slate-800/60 hover:bg-slate-800 text-slate-100 text-sm font-medium inline-flex items-center justify-center gap-2 transition-colors cursor-pointer"
          >
            <Lock className="w-4 h-4" />
            <span>Kunci & Kembali</span>
          </button>
        </div>
      </aside>

      {/* Main Content Area */}
      <div className="flex-1 lg:pl-64 flex flex-col min-h-screen pb-20 lg:pb-0">
        {/* Top Bar */}
        <header className="sticky top-0 z-20 h-16 bg-[#0B111B]/95 backdrop-blur-sm border-b border-slate-800 px-4 sm:px-6 lg:px-8 flex items-center justify-between gap-4">
          <div className="flex items-center gap-2 text-sm text-slate-400 min-w-0">
            <span className="font-semibold text-white whitespace-nowrap shrink-0">
              Private Space
            </span>
            <span aria-hidden="true">/</span>
            <span className="truncate text-slate-300">
              {navItems.find((n) => n.id === activeSection)?.label}
            </span>
          </div>

          <div className="flex items-center gap-3 shrink-0">
            {isMediaSection && (
              <div className="hidden sm:block relative w-56">
                <Search className="w-4 h-4 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
                <input
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder="Cari fail tersulit..."
                  className="w-full pl-9 pr-3 py-1.5 text-xs bg-[#111927] border border-slate-800 rounded-lg text-slate-100 placeholder:text-slate-500 focus:outline-none focus:border-sky-500"
                />
              </div>
            )}

            <button
              type="button"
              onClick={onLockNow}
              className="lg:hidden inline-flex items-center gap-1.5 px-3 py-2 min-h-[40px] rounded-lg border border-slate-700 bg-slate-800/70 text-xs font-medium text-white whitespace-nowrap cursor-pointer"
            >
              <Lock className="w-3.5 h-3.5" />
              <span>Kunci</span>
            </button>
          </div>
        </header>

        <main className="flex-1 max-w-6xl w-full mx-auto px-4 sm:px-6 lg:px-8 py-6 space-y-6">
          {/* Soft Migration Prompt for Legacy 4-5 Digit PINs */}
          {isLegacyShortPin && !dismissedPinUpgrade && (
            <div className="rounded-xl border border-sky-800/70 bg-sky-950/40 px-4 py-3 text-xs sm:text-sm text-sky-100 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
              <p className="leading-relaxed">
                <strong>Saranan Naik Taraf PIN:</strong> Anda sedang menggunakan PIN {securityConfig.pinLength}-digit lama. Naik taraf kepada <strong>6–8 digit</strong> dalam Tetapan untuk ketahanan tekaan kasar yang jauh lebih kukuh.
              </p>
              <div className="flex items-center gap-2 shrink-0">
                <button
                  type="button"
                  onClick={() => setActiveSection('settings')}
                  className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold cursor-pointer whitespace-nowrap"
                >
                  Naik Taraf PIN
                </button>
                <button
                  type="button"
                  onClick={() => setDismissedPinUpgrade(true)}
                  className="px-2.5 py-1.5 rounded-lg text-sky-200 hover:bg-sky-900/50 text-xs cursor-pointer whitespace-nowrap"
                >
                  Nanti
                </button>
              </div>
            </div>
          )}

          {/* Status Banner */}
          {banner && (
            <div
              className={`rounded-xl border px-4 py-3 text-xs sm:text-sm flex items-start justify-between gap-3 ${
                banner.tone === 'ok'
                  ? 'bg-emerald-950/40 border-emerald-800/70 text-emerald-200'
                  : banner.tone === 'warn'
                    ? 'bg-amber-950/40 border-amber-800/70 text-amber-200'
                    : 'bg-red-950/40 border-red-800/70 text-red-200'
              }`}
            >
              <p className="leading-relaxed">{banner.text}</p>
              <button
                type="button"
                onClick={() => setBanner(null)}
                aria-label="Tutup mesej"
                className="p-1 opacity-75 hover:opacity-100 cursor-pointer shrink-0"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
          )}

          {/* Copy / Move Import Toolbar for Media Views */}
          {isMediaSection && (
            <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4 pb-5 border-b border-slate-800">
              <div>
                <h1 className="text-xl font-bold text-white">
                  {activeSection === 'photos'
                    ? 'Galeri Gambar Peribadi'
                    : activeSection === 'videos'
                      ? 'Galeri Video Peribadi'
                      : activeSection === 'documents'
                        ? 'Pengurusan Dokumen Peribadi'
                        : folders.find((f) => f.id === selectedFolderId)?.name ?? 'Folder'}
                </h1>
                <p className="text-xs text-slate-400 mt-1 tabular-nums">
                  {visibleFiles.length} fail tersulit · Disimpan dalam IndexedDB terasing (AES-256-GCM)
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-2.5">
                {activeSection === 'folders' && selectedFolderId && (
                  <button
                    type="button"
                    onClick={() => setSelectedFolderId(null)}
                    className="px-3 py-2 min-h-[42px] rounded-lg border border-slate-700 text-xs font-medium text-slate-300 hover:bg-slate-800 cursor-pointer whitespace-nowrap"
                  >
                    Semua Folder
                  </button>
                )}
                <button
                  type="button"
                  disabled={importing}
                  onClick={() => triggerImportPicker('COPY')}
                  className="inline-flex items-center gap-2 px-4 py-2 min-h-[42px] rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold transition-colors whitespace-nowrap cursor-pointer disabled:opacity-60"
                >
                  <Upload className="w-3.5 h-3.5" />
                  <span>{importing ? 'Menyulitkan...' : 'COPY TO PRIVATE SPACE'}</span>
                </button>
                <button
                  type="button"
                  disabled={importing}
                  onClick={() => triggerImportPicker('MOVE')}
                  className="inline-flex items-center gap-2 px-4 py-2 min-h-[42px] rounded-lg border border-slate-700 bg-[#111927] hover:bg-slate-800 text-slate-200 text-xs font-semibold transition-colors whitespace-nowrap cursor-pointer disabled:opacity-60"
                >
                  <Upload className="w-3.5 h-3.5" />
                  <span>MOVE TO PRIVATE SPACE</span>
                </button>
              </div>
            </div>
          )}

          {/* PHOTOS / VIDEOS / DOCUMENTS / OPEN FOLDER CONTENT */}
          {isMediaSection && (
            <>
              {loading ? (
                <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
                  {[1, 2, 3].map((k) => (
                    <div
                      key={k}
                      className="h-44 rounded-xl bg-[#111927] border border-slate-800 animate-pulse"
                    />
                  ))}
                </div>
              ) : visibleFiles.length === 0 ? (
                <div className="bg-[#111927] border border-slate-800 rounded-2xl p-10 text-center space-y-3">
                  <p className="text-base font-semibold text-white">
                    Tiada fail tersulit dalam bahagian ini
                  </p>
                  <p className="text-sm text-slate-400 max-w-md mx-auto leading-relaxed">
                    Pilih <span className="text-slate-200 font-medium">COPY TO PRIVATE SPACE</span> atau{' '}
                    <span className="text-slate-200 font-medium">MOVE TO PRIVATE SPACE</span> untuk menyulitkan fail anda dengan AES-256-GCM ke dalam ruang terasing.
                  </p>
                </div>
              ) : activeSection === 'photos' ? (
                <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
                  {visibleFiles.map((file) => (
                    <article
                      key={file.id}
                      className="bg-[#111927] border border-slate-800 rounded-xl overflow-hidden flex flex-col"
                    >
                      <button
                        type="button"
                        onClick={() => handleOpenFile(file)}
                        className="relative aspect-[4/3] w-full bg-slate-900 overflow-hidden cursor-pointer group"
                      >
                        {thumbUrls[file.id] ? (
                          <img
                            src={thumbUrls[file.id]}
                            alt={file.name}
                            referrerPolicy="no-referrer"
                            className="w-full h-full object-cover group-hover:scale-[1.02] transition-transform duration-200"
                          />
                        ) : (
                          <div className="w-full h-full flex items-center justify-center text-slate-500 text-xs">
                            Menyahsulit pratinjau...
                          </div>
                        )}
                      </button>

                      <div className="p-3.5 flex-1 flex flex-col justify-between gap-3">
                        <div className="min-w-0">
                          <h3 className="text-sm font-semibold text-white truncate">{file.name}</h3>
                          <p className="text-xs text-slate-400 mt-1 tabular-nums">
                            {formatBytes(file.sizeBytes)} · {formatTimestamp(file.importedAt)} · AES-256-GCM
                          </p>
                        </div>

                        <div className="flex items-center justify-between gap-2 pt-2 border-t border-slate-800/80">
                          <select
                            aria-label="Pilih folder"
                            value={file.folderId ?? ''}
                            onChange={(e) =>
                              handleAssignFolder(file, e.target.value ? e.target.value : null)
                            }
                            className="bg-[#0B111B] border border-slate-700 rounded-md px-2 py-1 text-xs text-slate-300 max-w-[140px]"
                          >
                            <option value="">Tiada folder</option>
                            {folders.map((folder) => (
                              <option key={folder.id} value={folder.id}>
                                {folder.name}
                              </option>
                            ))}
                          </select>

                          <div className="flex items-center gap-1">
                            <button
                              type="button"
                              onClick={() => handleExportDecrypted(file)}
                              aria-label={`Muat turun ${file.name}`}
                              className="p-2 text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 cursor-pointer"
                            >
                              <Download className="w-4 h-4" />
                            </button>
                            <button
                              type="button"
                              onClick={() => handleDeleteFile(file)}
                              aria-label={`Padam ${file.name}`}
                              className="p-2 text-slate-400 hover:text-red-400 rounded-lg hover:bg-red-950/50 cursor-pointer"
                            >
                              <Trash2 className="w-4 h-4" />
                            </button>
                          </div>
                        </div>
                      </div>
                    </article>
                  ))}
                </div>
              ) : (
                <div className="bg-[#111927] border border-slate-800 rounded-xl divide-y divide-slate-800">
                  {visibleFiles.map((file) => (
                    <div
                      key={file.id}
                      className="p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3 hover:bg-slate-800/30 transition-colors"
                    >
                      <button
                        type="button"
                        onClick={() => handleOpenFile(file)}
                        className="flex items-center gap-3.5 text-left min-w-0 flex-1 cursor-pointer"
                      >
                        <div className="w-10 h-10 rounded-lg bg-slate-800 border border-slate-700 flex items-center justify-center text-sky-400 shrink-0">
                          {file.mediaType === 'video' ? (
                            <Video className="w-4 h-4" />
                          ) : file.mediaType === 'image' ? (
                            <ImageIcon className="w-4 h-4" />
                          ) : (
                            <FileText className="w-4 h-4" />
                          )}
                        </div>
                        <div className="min-w-0">
                          <p className="text-sm font-semibold text-white truncate">{file.name}</p>
                          <p className="text-xs text-slate-400 mt-0.5 tabular-nums">
                            {formatBytes(file.sizeBytes)} · {formatTimestamp(file.importedAt)} · SHA-256{' '}
                            <span className="font-mono">{file.sha256Hex.slice(0, 10)}</span>
                          </p>
                        </div>
                      </button>

                      <div className="flex items-center gap-2 shrink-0">
                        <select
                          aria-label="Pilih folder"
                          value={file.folderId ?? ''}
                          onChange={(e) =>
                            handleAssignFolder(file, e.target.value ? e.target.value : null)
                          }
                          className="bg-[#0B111B] border border-slate-700 rounded-md px-2 py-1.5 text-xs text-slate-300"
                        >
                          <option value="">Tiada folder</option>
                          {folders.map((folder) => (
                            <option key={folder.id} value={folder.id}>
                              {folder.name}
                            </option>
                          ))}
                        </select>
                        <button
                          type="button"
                          onClick={() => handleExportDecrypted(file)}
                          aria-label="Muat turun salinan"
                          className="p-2 text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 cursor-pointer"
                        >
                          <Download className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={() => handleDeleteFile(file)}
                          aria-label="Padam fail"
                          className="p-2 text-slate-400 hover:text-red-400 rounded-lg hover:bg-red-950/50 cursor-pointer"
                        >
                          <Trash2 className="w-4 h-4" />
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </>
          )}

          {/* FOLDERS ROOT VIEW */}
          {activeSection === 'folders' && selectedFolderId === null && (
            <div className="space-y-6">
              <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4 pb-5 border-b border-slate-800">
                <div>
                  <h1 className="text-xl font-bold text-white">Folder Peribadi</h1>
                  <p className="text-xs text-slate-400 mt-1">
                    Susun gambar, video dan dokumen tersulit dalam struktur folder terasing.
                  </p>
                </div>

                <form onSubmit={handleCreateFolder} className="flex items-center gap-2">
                  <input
                    type="text"
                    value={newFolderName}
                    onChange={(e) => setNewFolderName(e.target.value)}
                    placeholder="Nama folder baharu..."
                    className="px-3 py-2 text-sm bg-[#111927] border border-slate-700 rounded-lg text-white placeholder:text-slate-500 focus:outline-none focus:border-sky-500"
                  />
                  <button
                    type="submit"
                    className="inline-flex items-center gap-1.5 px-4 py-2 min-h-[40px] rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold whitespace-nowrap cursor-pointer"
                  >
                    <FolderPlus className="w-4 h-4" />
                    <span>Cipta Folder</span>
                  </button>
                </form>
              </div>

              {folders.length === 0 ? (
                <div className="bg-[#111927] border border-slate-800 rounded-2xl p-10 text-center">
                  <p className="text-sm text-slate-300">Belum ada folder peribadi dicipta.</p>
                </div>
              ) : (
                <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
                  {folders.map((folder) => {
                    const count = files.filter((f) => f.folderId === folder.id).length;
                    const isRenaming = renamingFolderId === folder.id;
                    return (
                      <div
                        key={folder.id}
                        className="bg-[#111927] border border-slate-800 rounded-xl p-4 flex flex-col justify-between gap-4"
                      >
                        <div className="flex items-start justify-between gap-2">
                          <button
                            type="button"
                            onClick={() => setSelectedFolderId(folder.id)}
                            className="flex items-center gap-3 text-left flex-1 min-w-0 cursor-pointer"
                          >
                            <div className="w-10 h-10 rounded-lg bg-slate-800 flex items-center justify-center text-sky-400 shrink-0">
                              <Folder className="w-5 h-5" />
                            </div>
                            <div className="min-w-0">
                              {isRenaming ? (
                                <input
                                  type="text"
                                  autoFocus
                                  value={renameValue}
                                  onClick={(e) => e.stopPropagation()}
                                  onChange={(e) => setRenameValue(e.target.value)}
                                  onBlur={() => handleSaveRenameFolder(folder)}
                                  onKeyDown={(e) => {
                                    if (e.key === 'Enter') handleSaveRenameFolder(folder);
                                  }}
                                  className="w-full px-2 py-1 text-sm bg-[#0B111B] border border-sky-500 rounded text-white"
                                />
                              ) : (
                                <h3 className="text-sm font-semibold text-white truncate">
                                  {folder.name}
                                </h3>
                              )}
                              <p className="text-xs text-slate-400 mt-0.5 tabular-nums">
                                {count} fail · {formatTimestamp(folder.createdAt)}
                              </p>
                            </div>
                          </button>

                          <div className="flex items-center gap-1">
                            <button
                              type="button"
                              onClick={() => {
                                setRenamingFolderId(folder.id);
                                setRenameValue(folder.name);
                              }}
                              aria-label="Tukar nama folder"
                              className="p-2 text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 cursor-pointer"
                            >
                              <Pencil className="w-3.5 h-3.5" />
                            </button>
                            <button
                              type="button"
                              onClick={() => handleDeleteFolder(folder.id)}
                              aria-label="Padam folder"
                              className="p-2 text-slate-400 hover:text-red-400 rounded-lg hover:bg-red-950/50 cursor-pointer"
                            >
                              <Trash2 className="w-3.5 h-3.5" />
                            </button>
                          </div>
                        </div>

                        <button
                          type="button"
                          onClick={() => setSelectedFolderId(folder.id)}
                          className="w-full py-2 rounded-lg bg-slate-800/70 hover:bg-slate-800 text-xs font-medium text-slate-200 transition-colors cursor-pointer"
                        >
                          Buka Folder
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          )}

          {/* NATIVE ANDROID KOTLIN PROJECT EXPLORER */}
          {activeSection === 'android' && <AndroidProjectExplorer />}

          {/* SECURITY SETTINGS & HONEST ANDROID LIMITATIONS */}
          {activeSection === 'settings' && (
            <div className="space-y-8 max-w-3xl">
              <div className="pb-4 border-b border-slate-800">
                <h1 className="text-xl font-bold text-white">
                  Tetapan Keselamatan & Had Teknikal Android
                </h1>
                <p className="text-sm text-slate-400 mt-1">
                  Urus PIN, biometrik, auto-lock latar belakang serta semak seni bina pengasingan sebenar.
                </p>
              </div>

              {settingsMsg && (
                <div className="rounded-xl border border-sky-800/70 bg-sky-950/40 px-4 py-3 text-xs text-sky-200">
                  {settingsMsg}
                </div>
              )}

              {/* Toggles */}
              <section className="bg-[#111927] border border-slate-800 rounded-2xl divide-y divide-slate-800">
                <div className="p-5 flex items-center justify-between gap-4">
                  <div>
                    <h2 className="text-sm font-semibold text-white">
                      Auto-Lock (Latar Belakang & 2 Minit Tidak Aktif)
                    </h2>
                    <p className="text-xs text-slate-400 mt-1">
                      Kunci Private Space serta-merta, padam kunci DEK dari memori, tutup pratinjau aktif & kembali ke kalendar biasa apabila menukar tab/aplikasi atau tiada aktiviti selama 2 minit.
                    </p>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={securityConfig.autoLockOnBackground}
                    onClick={handleToggleAutoLock}
                    className={`w-12 h-7 rounded-full p-1 transition-colors shrink-0 cursor-pointer ${
                      securityConfig.autoLockOnBackground ? 'bg-sky-600' : 'bg-slate-700'
                    }`}
                  >
                    <span
                      className={`block w-5 h-5 rounded-full bg-white transition-transform ${
                        securityConfig.autoLockOnBackground ? 'translate-x-5' : 'translate-x-0'
                      }`}
                    />
                  </button>
                </div>

                <div className="p-5 flex items-center justify-between gap-4">
                  <div>
                    <h2 className="text-sm font-semibold text-white">
                      Pengesahan Biometrik Platform (WebAuthn / Android BiometricPrompt)
                    </h2>
                    <p className="text-xs text-slate-400 mt-1">
                      {biometricSupported
                        ? 'Pengesah biometrik platform dikesan pada peranti ini.'
                        : 'Tidak tersedia dalam konteks pelayar ini. Dalam projek Native Android Kotlin, Android BiometricPrompt (BIOMETRIC_STRONG) diaktifkan sepenuhnya.'}
                    </p>
                  </div>
                  <button
                    type="button"
                    disabled={!biometricSupported}
                    role="switch"
                    aria-checked={securityConfig.biometricEnabled}
                    onClick={handleToggleBiometric}
                    className={`w-12 h-7 rounded-full p-1 transition-colors shrink-0 cursor-pointer disabled:opacity-40 ${
                      securityConfig.biometricEnabled ? 'bg-sky-600' : 'bg-slate-700'
                    }`}
                  >
                    <span
                      className={`block w-5 h-5 rounded-full bg-white transition-transform ${
                        securityConfig.biometricEnabled ? 'translate-x-5' : 'translate-x-0'
                      }`}
                    />
                  </button>
                </div>

                <div className="p-5 flex items-center justify-between gap-4">
                  <div>
                    <h2 className="text-sm font-semibold text-white">
                      Wajibkan PIN Selepas Pengesahan Biometrik
                    </h2>
                    <p className="text-xs text-slate-400 mt-1">
                      Menguatkuasakan dua lapisan pengesahan (Cap Jari + PIN) sebelum membuka Private Space.
                    </p>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={securityConfig.requirePinAfterBiometric}
                    onClick={handleToggleRequirePinAfterBio}
                    className={`w-12 h-7 rounded-full p-1 transition-colors shrink-0 cursor-pointer ${
                      securityConfig.requirePinAfterBiometric ? 'bg-sky-600' : 'bg-slate-700'
                    }`}
                  >
                    <span
                      className={`block w-5 h-5 rounded-full bg-white transition-transform ${
                        securityConfig.requirePinAfterBiometric ? 'translate-x-5' : 'translate-x-0'
                      }`}
                    />
                  </button>
                </div>
              </section>

              {/* Change PIN */}
              <section className="bg-[#111927] border border-slate-800 rounded-2xl p-5">
                <h2 className="text-sm font-semibold text-white">Tukar PIN Keselamatan</h2>
                <p className="text-xs text-slate-400 mt-1">
                  PIN baharu akan di-hash menggunakan PBKDF2-SHA256 (150,000 lelaran) dan membungkus semula kunci AES-256-GCM anda.
                </p>
                <form onSubmit={handleChangePin} className="mt-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <input
                    type="password"
                    inputMode="numeric"
                    autoComplete="off"
                    maxLength={8}
                    value={currentPin}
                    onChange={(e) => setCurrentPin(e.target.value.replace(/\D/g, ''))}
                    placeholder="PIN semasa"
                    className="px-3 py-2.5 text-sm font-mono bg-[#0B111B] border border-slate-700 rounded-lg text-white"
                  />
                  <input
                    type="password"
                    inputMode="numeric"
                    autoComplete="off"
                    maxLength={MAX_PIN_LENGTH}
                    value={newPin}
                    onChange={(e) => setNewPin(e.target.value.replace(/\D/g, ''))}
                    placeholder="PIN baharu (6-8 digit)"
                    className="px-3 py-2.5 text-sm font-mono bg-[#0B111B] border border-slate-700 rounded-lg text-white"
                  />
                  <input
                    type="password"
                    inputMode="numeric"
                    autoComplete="off"
                    maxLength={8}
                    value={confirmNewPin}
                    onChange={(e) => setConfirmNewPin(e.target.value.replace(/\D/g, ''))}
                    placeholder="Sahkan PIN baharu"
                    className="px-3 py-2.5 text-sm font-mono bg-[#0B111B] border border-slate-700 rounded-lg text-white"
                  />
                  <button
                    type="submit"
                    className="px-4 py-2.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold transition-colors cursor-pointer"
                  >
                    Kemas Kini PIN
                  </button>
                </form>
              </section>

              {/* Honest Android Technical Limitations */}
              <section className="bg-[#111927] border border-slate-800 rounded-2xl p-5 space-y-3">
                <div className="flex items-center gap-2 text-amber-300">
                  <ShieldAlert className="w-4 h-4 shrink-0" />
                  <h2 className="text-sm font-semibold">
                    Pendedahan Had Teknikal Android (Tanpa Simulasi Palsu)
                  </h2>
                </div>
                <p className="text-xs text-slate-300 leading-relaxed">
                  KALENDAR P ialah aplikasi ruang pengguna (user-space) standard Android. Pengasingan sebenar dicapai melalui <strong>Android Application Sandbox</strong> (<span className="font-mono">context.filesDir/vault_blobs</span>), penyulitan blok <strong>AES-256-GCM</strong> dengan <strong>Android Keystore</strong>, pangkalan data Room terasing (<span className="font-mono">private_vault.db</span>), <span className="font-mono">FLAG_SECURE</span>, dan pengecualian sandaran (<span className="font-mono">allowBackup="false"</span>).
                </p>
                <div className="text-xs text-slate-400 space-y-1.5 leading-relaxed">
                  <p className="text-slate-200 font-medium">
                    Perkara yang TIDAK boleh dilakukan oleh aplikasi biasa tanpa akses sistem/OEM (seperti Samsung Knox atau Android 15 System Private Space):
                  </p>
                  <p>
                    1. Mencipta profil pengguna Android kedua secara sistem (<span className="font-mono">UserManager.createProfileForUser</span> memerlukan keistimewaan OS/Device Owner).
                  </p>
                  <p>
                    2. Mengasingkan atau memindahkan aplikasi pihak ketiga lain secara automatik ke ruang kedua.
                  </p>
                  <p>
                    3. Mengunci semua aplikasi lain atau mengawal keseluruhan sistem Android tanpa keistimewaan sistem / Device Policy Controller (MDM).
                  </p>
                </div>
              </section>
            </div>
          )}
        </main>
      </div>

      {/* Mobile Bottom Tab Bar */}
      <nav className="lg:hidden fixed bottom-0 left-0 right-0 z-30 bg-[#111927]/95 backdrop-blur-md border-t border-slate-800 grid grid-cols-6 h-16">
        {navItems.map((item) => {
          const active = activeSection === item.id;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => {
                setActiveSection(item.id);
                if (item.id !== 'folders') setSelectedFolderId(null);
              }}
              className={`flex flex-col items-center justify-center gap-1 text-[10px] font-medium cursor-pointer ${
                active ? 'text-sky-400' : 'text-slate-400'
              }`}
            >
              {item.icon}
              <span className="truncate max-w-[54px]">{item.label.split(' ')[0]}</span>
            </button>
          );
        })}
      </nav>

      {/* Decrypted In-Memory Media Viewer Modal */}
      {previewItem && (
        <div
          className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4"
          role="dialog"
          aria-modal="true"
        >
          <div className="bg-[#111927] border border-slate-800 rounded-2xl w-full max-w-4xl max-h-[90vh] flex flex-col overflow-hidden">
            <div className="px-5 py-3.5 border-b border-slate-800 flex items-center justify-between gap-4">
              <div className="min-w-0">
                <h3 className="text-sm font-semibold text-white truncate">
                  {previewItem.record.name}
                </h3>
                <p className="text-xs text-slate-400 tabular-nums">
                  {formatBytes(previewItem.record.sizeBytes)} · Dinyahsulit sementara dalam memori sesi
                </p>
              </div>
              <div className="flex items-center gap-2 shrink-0">
                <button
                  type="button"
                  onClick={() => handleExportDecrypted(previewItem.record)}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-xs font-medium text-white cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                  <span>Eksport</span>
                </button>
                <button
                  type="button"
                  onClick={() => setPreviewItem(null)}
                  aria-label="Tutup pratinjau"
                  className="p-2 text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 cursor-pointer"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>
            </div>

            <div className="flex-1 overflow-auto p-4 flex items-center justify-center bg-[#0B111B]">
              {previewItem.record.mediaType === 'image' ? (
                <img
                  src={previewItem.url}
                  alt={previewItem.record.name}
                  referrerPolicy="no-referrer"
                  className="max-h-[72vh] max-w-full object-contain rounded-lg"
                />
              ) : previewItem.record.mediaType === 'video' ? (
                <video
                  src={previewItem.url}
                  controls
                  autoPlay
                  className="max-h-[72vh] max-w-full rounded-lg bg-black"
                />
              ) : previewItem.isVerifiedPdf ? (
                <iframe
                  src={previewItem.url}
                  sandbox="allow-downloads"
                  title={previewItem.record.name}
                  className="w-full h-[72vh] rounded-lg bg-white"
                />
              ) : previewItem.textPreview !== undefined ? (
                <pre className="w-full max-h-[72vh] overflow-auto p-4 rounded-lg bg-[#111927] border border-slate-800 text-xs font-mono text-slate-200 whitespace-pre-wrap">
                  {previewItem.textPreview}
                </pre>
              ) : (
                <div className="text-center py-12 space-y-3">
                  <FileText className="w-10 h-10 text-slate-500 mx-auto" />
                  <p className="text-sm text-slate-300">
                    Pratinjau langsung tidak disokong oleh pelayar untuk jenis fail ini ({previewItem.record.mimeType}).
                  </p>
                  <button
                    type="button"
                    onClick={() => handleExportDecrypted(previewItem.record)}
                    className="px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-xs font-semibold text-white cursor-pointer"
                  >
                    Muat Turun Salinan Dinyahsulit
                  </button>
                </div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
