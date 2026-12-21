import React, { useMemo, useState } from 'react';
import { Check, Copy, Download, FileCode2, FolderOpen } from 'lucide-react';
import {
  downloadAndroidProjectZip,
  getAndroidProjectFiles,
} from '../utils/androidProjectBundle';
import type { AndroidProjectFile } from '../types';

const CATEGORIES: AndroidProjectFile['category'][] = [
  'Gradle & Config',
  'Keselamatan (Security)',
  'Storan & Pangkalan Data',
  'Antara Muka (Compose UI)',
  'Ujian & Dokumentasi',
];

export const AndroidProjectExplorer: React.FC = () => {
  const files = useMemo(() => getAndroidProjectFiles(), []);
  const [selectedPath, setSelectedPath] = useState<string>(
    () =>
      files.find((f) => f.path.endsWith('CryptoManager.kt'))?.path ??
      files[0]?.path ??
      ''
  );
  const [downloading, setDownloading] = useState(false);
  const [copied, setCopied] = useState(false);

  const selectedFile = useMemo(
    () => files.find((f) => f.path === selectedPath) ?? files[0],
    [files, selectedPath]
  );

  const handleDownloadZip = async () => {
    setDownloading(true);
    try {
      await downloadAndroidProjectZip();
    } finally {
      setDownloading(false);
    }
  };

  const handleCopyCode = async () => {
    if (!selectedFile) return;
    await navigator.clipboard.writeText(selectedFile.content);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1800);
  };

  return (
    <div className="space-y-6">
      {/* Header Summary + Primary Download Action */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4 pb-5 border-b border-slate-800">
        <div>
          <h2 className="text-xl font-bold text-white">
            Projek Native Android Kotlin — KALENDAR P
          </h2>
          <p className="text-sm text-slate-400 mt-1">
            {files.length} fail sumber lengkap · Jetpack Compose · Room DB Terasing · AndroidKeyStore AES-256-GCM · BiometricPrompt · FLAG_SECURE
          </p>
        </div>

        <button
          type="button"
          disabled={downloading}
          onClick={handleDownloadZip}
          className="inline-flex items-center justify-center gap-2 px-4 py-2.5 min-h-[44px] rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-sm font-semibold transition-colors whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-60"
        >
          <Download className="w-4 h-4" />
          <span>{downloading ? 'Menjana ZIP...' : 'Muat Turun Projek Android (.zip)'}</span>
        </button>
      </div>

      {/* Build Steps Strip */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-4 text-xs text-slate-300">
        <div className="bg-[#111927] border border-slate-800 rounded-xl p-4">
          <p className="font-semibold text-white">01. Buka dalam Android Studio</p>
          <p className="text-slate-400 mt-1 leading-relaxed">
            Ekstrak <span className="font-mono text-slate-200">KALENDAR_P_Android_Kotlin.zip</span> dan buka folder root dengan JDK 17 (Android Studio Ladybug / Meerkat+).
          </p>
        </div>
        <div className="bg-[#111927] border border-slate-800 rounded-xl p-4">
          <p className="font-semibold text-white">02. Sahkan Ujian Unit</p>
          <p className="text-slate-400 mt-1 leading-relaxed">
            Jalankan <span className="font-mono text-slate-200">./gradlew testDebugUnitTest</span> untuk menguji hashing PBKDF2-SHA256 & pencetus 5× ketikan tarikh 5.
          </p>
        </div>
        <div className="bg-[#111927] border border-slate-800 rounded-xl p-4">
          <p className="font-semibold text-white">03. Bina APK Sebenar</p>
          <p className="text-slate-400 mt-1 leading-relaxed">
            Pilih <span className="font-mono text-slate-200">Build → Build APK(s)</span> atau jalankan <span className="font-mono text-slate-200">./gradlew assembleDebug</span> untuk menghasilkan APK KALENDAR P.
          </p>
        </div>
      </div>

      {/* Interactive File Tree + Code Viewer */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 items-start">
        <div className="lg:col-span-4 bg-[#111927] border border-slate-800 rounded-xl p-3 max-h-[600px] overflow-y-auto space-y-4">
          {CATEGORIES.map((category) => {
            const catFiles = files.filter((f) => f.category === category);
            if (catFiles.length === 0) return null;
            return (
              <div key={category}>
                <div className="flex items-center gap-1.5 px-2 py-1 text-xs font-semibold text-slate-400">
                  <FolderOpen className="w-3.5 h-3.5 text-slate-500" />
                  <span>{category}</span>
                </div>
                <div className="mt-1 space-y-0.5">
                  {catFiles.map((file) => {
                    const active = selectedFile?.path === file.path;
                    return (
                      <button
                        key={file.path}
                        type="button"
                        onClick={() => setSelectedPath(file.path)}
                        className={`w-full text-left px-2.5 py-2 rounded-lg text-xs font-mono flex items-center gap-2 transition-colors cursor-pointer ${
                          active
                            ? 'bg-sky-500/15 text-sky-300'
                            : 'text-slate-300 hover:bg-slate-800/70 hover:text-white'
                        }`}
                      >
                        <FileCode2 className="w-3.5 h-3.5 shrink-0 opacity-75" />
                        <span className="truncate">{file.name}</span>
                      </button>
                    );
                  })}
                </div>
              </div>
            );
          })}
        </div>

        <div className="lg:col-span-8 bg-[#0D1420] border border-slate-800 rounded-xl overflow-hidden flex flex-col">
          {selectedFile ? (
            <>
              <div className="px-4 py-3 bg-[#111927] border-b border-slate-800 flex items-center justify-between gap-3">
                <span className="text-xs font-mono text-slate-300 truncate">
                  {selectedFile.path}
                </span>
                <button
                  type="button"
                  onClick={handleCopyCode}
                  className="inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg text-xs font-medium text-slate-300 hover:text-white hover:bg-slate-800 transition-colors shrink-0 cursor-pointer"
                >
                  {copied ? (
                    <>
                      <Check className="w-3.5 h-3.5 text-emerald-400" />
                      <span>Disalin</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3.5 h-3.5" />
                      <span>Salin Kod</span>
                    </>
                  )}
                </button>
              </div>
              <pre className="p-4 text-xs font-mono text-slate-200 leading-relaxed overflow-auto max-h-[550px]">
                <code>{selectedFile.content}</code>
              </pre>
            </>
          ) : (
            <div className="p-8 text-sm text-slate-400">Tiada fail dipilih.</div>
          )}
        </div>
      </div>
    </div>
  );
};
