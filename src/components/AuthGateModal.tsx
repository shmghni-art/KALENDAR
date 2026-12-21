import React, { useEffect, useState } from 'react';
import { ArrowLeft, Fingerprint, Lock, ShieldCheck } from 'lucide-react';
import type { VaultSecurityConfig } from '../types';
import {
  createInitialSecurityConfig,
  isPlatformBiometricSupported,
  verifyPinAndUnwrapDek,
  verifyWebAuthnBiometric,
} from '../crypto/webVaultCrypto';
import { getSecurityConfig, putSecurityConfig } from '../storage/privateVaultDb';

interface AuthGateModalProps {
  existingConfig: VaultSecurityConfig | null;
  onConfigChanged: (updated: VaultSecurityConfig) => void;
  onAuthenticated: (dek: CryptoKey, config: VaultSecurityConfig) => void;
  onCancel: () => void;
}

export const AuthGateModal: React.FC<AuthGateModalProps> = ({
  existingConfig,
  onConfigChanged,
  onAuthenticated,
  onCancel,
}) => {
  const [liveConfig, setLiveConfig] = useState<VaultSecurityConfig | null>(existingConfig);
  const isFirstSetup = liveConfig === null;

  const [biometricSupported, setBiometricSupported] = useState(false);
  const [biometricPassed, setBiometricPassed] = useState(
    isFirstSetup || !liveConfig?.biometricEnabled || !liveConfig?.webAuthnCredentialIdBase64
  );
  const [pin, setPin] = useState('');
  const [confirmPin, setConfirmPin] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [lockoutSeconds, setLockoutSeconds] = useState(0);

  useEffect(() => {
    setLiveConfig(existingConfig);
  }, [existingConfig]);

  useEffect(() => {
    isPlatformBiometricSupported().then(setBiometricSupported);
  }, []);

  useEffect(() => {
    if (!liveConfig) {
      setLockoutSeconds(0);
      return;
    }
    const updateRemaining = () => {
      const diff = liveConfig.lockoutUntilMs - Date.now();
      setLockoutSeconds(diff > 0 ? Math.ceil(diff / 1000) : 0);
    };
    updateRemaining();
    const timer = window.setInterval(updateRemaining, 500);
    return () => window.clearInterval(timer);
  }, [liveConfig]);

  const handleBiometricVerify = async () => {
    if (!liveConfig?.webAuthnCredentialIdBase64) return;
    setBusy(true);
    setError(null);
    try {
      const ok = await verifyWebAuthnBiometric(liveConfig.webAuthnCredentialIdBase64);
      if (ok) {
        setBiometricPassed(true);
      } else {
        setError('Pengesahan biometrik dibatalkan atau gagal.');
      }
    } catch (err) {
      setError(
        err instanceof Error
          ? `Biometrik pelayar tidak tersedia dalam bingkai ini (${err.message}). Sila teruskan dengan PIN.`
          : 'Biometrik tidak tersedia. Sila teruskan dengan PIN.'
      );
      setBiometricPassed(true);
    } finally {
      setBusy(false);
    }
  };

  const handleSubmitPin = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);

    if (isFirstSetup) {
      if (pin.length < 6 || pin.length > 8) {
        setError('PIN keselamatan baharu mesti mengandungi antara 6 hingga 8 digit.');
        return;
      }
    } else if (pin.length < 4) {
      setError('PIN keselamatan tidak sah.');
      return;
    }

    setBusy(true);
    try {
      // Always read authoritative security state from IndexedDB before validating
      const authoritativeConfig = await getSecurityConfig();

      if (!authoritativeConfig) {
        if (pin.length < 6 || pin.length > 8) {
          setError('PIN keselamatan baharu mesti mengandungi antara 6 hingga 8 digit.');
          setBusy(false);
          return;
        }
        if (pin !== confirmPin) {
          setError('PIN pengesahan tidak sepadan.');
          setBusy(false);
          return;
        }
        const { config, dek } = await createInitialSecurityConfig(pin);
        await putSecurityConfig(config);
        setLiveConfig(config);
        onConfigChanged(config);
        setPin('');
        setConfirmPin('');
        onAuthenticated(dek, config);
        return;
      }

      const remainingMs = authoritativeConfig.lockoutUntilMs - Date.now();
      if (remainingMs > 0) {
        const secs = Math.ceil(remainingMs / 1000);
        setLiveConfig(authoritativeConfig);
        setLockoutSeconds(secs);
        setError(`Akses dikunci sementara. Cuba semula dalam ${secs} saat.`);
        setBusy(false);
        return;
      }

      const dek = await verifyPinAndUnwrapDek(pin, authoritativeConfig);
      if (!dek) {
        const nextAttempts = authoritativeConfig.failedAttempts + 1;
        const lockoutMs =
          nextAttempts >= 10 ? 5 * 60_000 : nextAttempts >= 5 ? 30_000 : 0;
        const updated: VaultSecurityConfig = {
          ...authoritativeConfig,
          failedAttempts: nextAttempts,
          lockoutUntilMs: lockoutMs > 0 ? Date.now() + lockoutMs : 0,
        };
        await putSecurityConfig(updated);
        setLiveConfig(updated);
        onConfigChanged(updated);
        setPin('');
        setError(
          lockoutMs > 0
            ? `PIN salah (${nextAttempts} percubaan gagal). Akses dikunci selama ${lockoutMs / 1000} saat.`
            : `PIN keselamatan tidak sah (${nextAttempts}/5 sebelum kunci sementara).`
        );
        setBusy(false);
        return;
      }

      const resetConfig: VaultSecurityConfig = {
        ...authoritativeConfig,
        pinLength: pin.length,
        failedAttempts: 0,
        lockoutUntilMs: 0,
      };
      if (
        authoritativeConfig.failedAttempts > 0 ||
        authoritativeConfig.lockoutUntilMs > 0 ||
        authoritativeConfig.pinLength !== pin.length
      ) {
        await putSecurityConfig(resetConfig);
      }
      setLiveConfig(resetConfig);
      onConfigChanged(resetConfig);
      setPin('');
      onAuthenticated(dek, resetConfig);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Pengesahan keselamatan gagal.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="min-h-screen bg-[#0B111B] text-[#F8FAFC] flex items-center justify-center p-4">
      <div className="w-full max-w-md bg-[#111927] border border-slate-800 rounded-2xl p-6 sm:p-8">
        <button
          type="button"
          onClick={onCancel}
          className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-400 hover:text-slate-200 transition-colors cursor-pointer"
        >
          <ArrowLeft className="w-4 h-4" />
          <span>Kembali ke Kalendar</span>
        </button>

        <div className="mt-6 flex items-center gap-3">
          <div className="w-11 h-11 rounded-xl bg-slate-800/80 border border-slate-700 flex items-center justify-center text-sky-400">
            {!biometricPassed ? <Fingerprint className="w-5 h-5" /> : <Lock className="w-5 h-5" />}
          </div>
          <div>
            <h1 className="text-xl font-bold tracking-tight text-white">
              {isFirstSetup
                ? 'Sediakan Private Space'
                : !biometricPassed
                  ? 'Pengesahan Biometrik'
                  : 'Pengesahan PIN Private Space'}
            </h1>
            <p className="text-xs text-slate-400 mt-0.5">
              KALENDAR P · AES-256-GCM · PBKDF2-SHA256
            </p>
          </div>
        </div>

        <p className="mt-4 text-sm text-slate-300 leading-relaxed">
          {isFirstSetup
            ? 'Cipta PIN keselamatan untuk menjana kunci penyulitan AES-256-GCM. PIN disimpan sebagai hash PBKDF2-SHA256 (150,000 lelaran) dan tidak pernah disimpan dalam teks biasa.'
            : !biometricPassed
              ? 'Sahkan identiti biometrik peranti terlebih dahulu, diikuti PIN keselamatan untuk menyahsulit kunci ruang peribadi.'
              : 'Masukkan PIN keselamatan anda untuk menyahsulit kunci AES-256-GCM ke dalam memori sesi.'}
        </p>

        {!isFirstSetup && !biometricPassed ? (
          <div className="mt-6 space-y-3">
            <button
              type="button"
              disabled={busy}
              onClick={handleBiometricVerify}
              className="w-full min-h-[46px] px-4 py-2.5 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-sm font-semibold inline-flex items-center justify-center gap-2 transition-colors cursor-pointer disabled:opacity-50"
            >
              <Fingerprint className="w-4 h-4" />
              <span>{busy ? 'Menunggu pengesahan...' : 'Imbas Biometrik / Cap Jari'}</span>
            </button>

            {(!liveConfig?.requirePinAfterBiometric || !biometricSupported) && (
              <button
                type="button"
                onClick={() => setBiometricPassed(true)}
                className="w-full min-h-[44px] px-4 py-2 rounded-xl border border-slate-700 text-slate-300 hover:bg-slate-800 text-sm font-medium transition-colors cursor-pointer"
              >
                Guna PIN Keselamatan
              </button>
            )}

            {error && (
              <p className="text-xs text-red-400 leading-relaxed" role="alert">
                {error}
              </p>
            )}
          </div>
        ) : (
          <form onSubmit={handleSubmitPin} className="mt-6 space-y-4">
            <div>
              <label htmlFor="vault-pin" className="block text-xs font-medium text-slate-300 mb-1.5">
                {isFirstSetup ? 'PIN Keselamatan Baharu (6–8 digit)' : 'PIN Keselamatan'}
              </label>
              <input
                id="vault-pin"
                type="password"
                inputMode="numeric"
                autoComplete="off"
                autoFocus
                maxLength={8}
                value={pin}
                onChange={(e) => {
                  const digits = e.target.value.replace(/\D/g, '');
                  setPin(digits);
                  setError(null);
                }}
                placeholder="••••••"
                className="w-full px-4 py-3 text-lg tracking-[0.35em] font-mono tabular-nums bg-[#0B111B] border border-slate-700 rounded-xl text-white placeholder:text-slate-600 focus:outline-none focus:ring-2 focus:ring-sky-500/40 focus:border-sky-500"
              />
            </div>

            {isFirstSetup && (
              <div>
                <label
                  htmlFor="vault-pin-confirm"
                  className="block text-xs font-medium text-slate-300 mb-1.5"
                >
                  Sahkan PIN Keselamatan
                </label>
                <input
                  id="vault-pin-confirm"
                  type="password"
                  inputMode="numeric"
                  autoComplete="off"
                  maxLength={8}
                  value={confirmPin}
                  onChange={(e) => {
                    const digits = e.target.value.replace(/\D/g, '');
                    setConfirmPin(digits);
                    setError(null);
                  }}
                  placeholder="••••••"
                  className="w-full px-4 py-3 text-lg tracking-[0.35em] font-mono tabular-nums bg-[#0B111B] border border-slate-700 rounded-xl text-white placeholder:text-slate-600 focus:outline-none focus:ring-2 focus:ring-sky-500/40 focus:border-sky-500"
                />
              </div>
            )}

            {error && (
              <p className="text-xs text-red-400 leading-relaxed" role="alert">
                {error}
              </p>
            )}

            <button
              type="submit"
              disabled={busy || lockoutSeconds > 0}
              className="w-full min-h-[46px] px-4 py-2.5 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-sm font-semibold transition-colors cursor-pointer disabled:opacity-50"
            >
              {busy
                ? 'Menyahsulit...'
                : lockoutSeconds > 0
                  ? `Dikunci (${lockoutSeconds}s)`
                  : isFirstSetup
                    ? 'Simpan PIN & Aktifkan Private Space'
                    : 'Buka Private Space'}
            </button>
          </form>
        )}

        <div className="mt-6 pt-4 border-t border-slate-800/80 flex items-start gap-2.5 text-xs text-slate-400 leading-relaxed">
          <ShieldCheck className="w-4 h-4 text-slate-500 shrink-0 mt-0.5" />
          <p>
            {biometricSupported
              ? 'Pada pelayar web, biometrik platform (WebAuthn) bertindak sebagai lapisan pertama sebelum PIN menyahsulit kunci AES-256-GCM. Projek Native Android Kotlin menggunakan Android BiometricPrompt + AndroidKeyStore + FLAG_SECURE.'
              : 'Pada pelayar web, pengesahan menggunakan PIN PBKDF2-SHA256 dengan had percubaan automatik. Projek Native Android Kotlin yang disertakan melaksanakan Android BiometricPrompt, AndroidKeyStore dan FLAG_SECURE sepenuhnya.'}
          </p>
        </div>
      </div>
    </div>
  );
};
