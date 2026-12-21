import type { VaultSecurityConfig } from '../types';

export const MIN_LEGACY_PIN_LENGTH = 4;
export const MIN_NEW_PIN_LENGTH = 6;
export const MAX_PIN_LENGTH = 8;

const PBKDF2_ITERATIONS = 150_000;
const IV_BYTES = 12;
const SALT_BYTES = 16;

export function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

export function base64ToBytes(b64: string): Uint8Array {
  const binary = atob(b64);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function bytesToHex(bytes: Uint8Array): string {
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function constantTimeEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

async function derivePbkdf2Bits(pin: string, salt: Uint8Array, iterations: number): Promise<Uint8Array> {
  const keyMaterial = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(pin),
    'PBKDF2',
    false,
    ['deriveBits']
  );
  const bits = await crypto.subtle.deriveBits(
    {
      name: 'PBKDF2',
      hash: 'SHA-256',
      salt: salt as BufferSource,
      iterations,
    },
    keyMaterial,
    256
  );
  return new Uint8Array(bits);
}

async function deriveKeyEncryptionKey(pin: string, salt: Uint8Array, iterations: number): Promise<CryptoKey> {
  const keyMaterial = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(pin),
    'PBKDF2',
    false,
    ['deriveKey']
  );
  return crypto.subtle.deriveKey(
    {
      name: 'PBKDF2',
      hash: 'SHA-256',
      salt: salt as BufferSource,
      iterations,
    },
    keyMaterial,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt']
  );
}

export async function sha256Hex(buffer: ArrayBuffer): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', buffer);
  return bytesToHex(new Uint8Array(digest));
}

/**
 * Initializes a brand-new Private Space security profile:
 * - Hashes PIN with PBKDF2-SHA256 + 16-byte random salt (never stores plaintext PIN).
 * - Generates a fresh 256-bit AES-GCM Data Encryption Key (DEK).
 * - Wraps (encrypts) the DEK using a PIN-derived Key Encryption Key (KEK).
 */
export async function createInitialSecurityConfig(pin: string): Promise<{
  config: VaultSecurityConfig;
  dek: CryptoKey;
}> {
  if (!/^\d+$/.test(pin) || pin.length < MIN_NEW_PIN_LENGTH || pin.length > MAX_PIN_LENGTH) {
    throw new Error('PIN baharu mesti mengandungi antara 6 hingga 8 digit.');
  }
  const pinSalt = crypto.getRandomValues(new Uint8Array(SALT_BYTES));
  const pinHash = await derivePbkdf2Bits(pin, pinSalt, PBKDF2_ITERATIONS);

  const kekSalt = crypto.getRandomValues(new Uint8Array(SALT_BYTES));
  const kek = await deriveKeyEncryptionKey(pin, kekSalt, PBKDF2_ITERATIONS);

  // Generate raw 256-bit DEK and wrap it with KEK
  const rawDek = crypto.getRandomValues(new Uint8Array(32));
  const wrapIv = crypto.getRandomValues(new Uint8Array(IV_BYTES));
  const wrappedDek = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: wrapIv as BufferSource },
    kek,
    rawDek as BufferSource
  );

  const dek = await crypto.subtle.importKey(
    'raw',
    rawDek as BufferSource,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt']
  );
  rawDek.fill(0);

  const config: VaultSecurityConfig = {
    id: 'singleton',
    pinSaltBase64: bytesToBase64(pinSalt),
    pinHashBase64: bytesToBase64(pinHash),
    pinIterations: PBKDF2_ITERATIONS,
    pinLength: pin.length,
    kekSaltBase64: bytesToBase64(kekSalt),
    wrappedDekBase64: bytesToBase64(new Uint8Array(wrappedDek)),
    wrappedDekIvBase64: bytesToBase64(wrapIv),
    biometricEnabled: false,
    webAuthnCredentialIdBase64: null,
    requirePinAfterBiometric: true,
    autoLockOnBackground: true,
    failedAttempts: 0,
    lockoutUntilMs: 0,
  };

  return { config, dek };
}

/**
 * Verifies the entered PIN in constant time and unwraps the AES-256-GCM DEK in memory.
 */
export async function verifyPinAndUnwrapDek(
  pin: string,
  config: VaultSecurityConfig
): Promise<CryptoKey | null> {
  const pinSalt = base64ToBytes(config.pinSaltBase64);
  const expectedHash = base64ToBytes(config.pinHashBase64);
  const candidateHash = await derivePbkdf2Bits(pin, pinSalt, config.pinIterations);

  if (!constantTimeEqual(candidateHash, expectedHash)) {
    return null;
  }

  const kekSalt = base64ToBytes(config.kekSaltBase64);
  const kek = await deriveKeyEncryptionKey(pin, kekSalt, config.pinIterations);
  const wrappedDek = base64ToBytes(config.wrappedDekBase64);
  const wrapIv = base64ToBytes(config.wrappedDekIvBase64);

  const rawDekBuffer = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: wrapIv as BufferSource },
    kek,
    wrappedDek as BufferSource
  );
  const rawDek = new Uint8Array(rawDekBuffer);

  const dek = await crypto.subtle.importKey(
    'raw',
    rawDek as BufferSource,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt']
  );
  rawDek.fill(0);
  return dek;
}

/**
 * Changes the Private Space PIN by verifying [currentPin], transiently unwrapping the raw DEK,
 * re-wrapping it with a newly derived KEK, and immediately zeroing raw key bytes so the
 * session DEK never needs to be extractable.
 */
export async function rewrapDekWithNewPin(
  currentPin: string,
  newPin: string,
  existingConfig: VaultSecurityConfig
): Promise<VaultSecurityConfig | null> {
  if (!/^\d+$/.test(newPin) || newPin.length < MIN_NEW_PIN_LENGTH || newPin.length > MAX_PIN_LENGTH) {
    throw new Error('PIN baharu mesti mengandungi antara 6 hingga 8 digit.');
  }
  const curPinSalt = base64ToBytes(existingConfig.pinSaltBase64);
  const expectedHash = base64ToBytes(existingConfig.pinHashBase64);
  const candidateHash = await derivePbkdf2Bits(currentPin, curPinSalt, existingConfig.pinIterations);
  if (!constantTimeEqual(candidateHash, expectedHash)) {
    return null;
  }

  const curKekSalt = base64ToBytes(existingConfig.kekSaltBase64);
  const curKek = await deriveKeyEncryptionKey(currentPin, curKekSalt, existingConfig.pinIterations);
  const curWrappedDek = base64ToBytes(existingConfig.wrappedDekBase64);
  const curWrapIv = base64ToBytes(existingConfig.wrappedDekIvBase64);

  const rawDekBuffer = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: curWrapIv as BufferSource },
    curKek,
    curWrappedDek as BufferSource
  );
  const rawDek = new Uint8Array(rawDekBuffer);

  try {
    const pinSalt = crypto.getRandomValues(new Uint8Array(SALT_BYTES));
    const pinHash = await derivePbkdf2Bits(newPin, pinSalt, PBKDF2_ITERATIONS);

    const kekSalt = crypto.getRandomValues(new Uint8Array(SALT_BYTES));
    const newKek = await deriveKeyEncryptionKey(newPin, kekSalt, PBKDF2_ITERATIONS);
    const wrapIv = crypto.getRandomValues(new Uint8Array(IV_BYTES));

    const wrappedDek = await crypto.subtle.encrypt(
      { name: 'AES-GCM', iv: wrapIv as BufferSource },
      newKek,
      rawDek as BufferSource
    );

    return {
      ...existingConfig,
      pinSaltBase64: bytesToBase64(pinSalt),
      pinHashBase64: bytesToBase64(pinHash),
      pinIterations: PBKDF2_ITERATIONS,
      pinLength: newPin.length,
      kekSaltBase64: bytesToBase64(kekSalt),
      wrappedDekBase64: bytesToBase64(new Uint8Array(wrappedDek)),
      wrappedDekIvBase64: bytesToBase64(wrapIv),
      failedAttempts: 0,
      lockoutUntilMs: 0,
    };
  } finally {
    rawDek.fill(0);
  }
}

/**
 * Encrypts a file ArrayBuffer using AES-256-GCM with a unique 12-byte random IV and optional
 * recordId AAD binding, then immediately decrypts and verifies SHA-256 digest before returning
 * to guarantee zero corruption prior to any MOVE confirmation.
 */
export async function encryptAndVerifyFile(
  plainBuffer: ArrayBuffer,
  dek: CryptoKey,
  recordId?: string
): Promise<{
  ciphertext: ArrayBuffer;
  ivBase64: string;
  sha256Hex: string;
  aadBound: boolean;
  verified: boolean;
}> {
  const expectedSha = await sha256Hex(plainBuffer);
  const iv = crypto.getRandomValues(new Uint8Array(IV_BYTES));
  const additionalData = recordId ? new TextEncoder().encode(recordId) : undefined;
  const gcmParams: AesGcmParams = additionalData
    ? { name: 'AES-GCM', iv: iv as BufferSource, additionalData: additionalData as BufferSource }
    : { name: 'AES-GCM', iv: iv as BufferSource };

  const ciphertext = await crypto.subtle.encrypt(gcmParams, dek, plainBuffer);

  // Integrity check: decrypt and verify exact SHA-256 match
  const decryptedCheck = await crypto.subtle.decrypt(gcmParams, dek, ciphertext);
  const actualSha = await sha256Hex(decryptedCheck);
  const verified = actualSha === expectedSha && decryptedCheck.byteLength === plainBuffer.byteLength;

  if (!verified) {
    throw new Error('Pengesahan integriti AES-256-GCM gagal. Fail asal tidak disentuh.');
  }

  return {
    ciphertext,
    ivBase64: bytesToBase64(iv),
    sha256Hex: expectedSha,
    aadBound: Boolean(additionalData),
    verified: true,
  };
}

export async function decryptFileBuffer(
  ciphertext: ArrayBuffer,
  ivBase64: string,
  dek: CryptoKey,
  recordId?: string
): Promise<ArrayBuffer> {
  const iv = base64ToBytes(ivBase64);
  const additionalData = recordId ? new TextEncoder().encode(recordId) : undefined;
  const gcmParams: AesGcmParams = additionalData
    ? { name: 'AES-GCM', iv: iv as BufferSource, additionalData: additionalData as BufferSource }
    : { name: 'AES-GCM', iv: iv as BufferSource };
  return crypto.subtle.decrypt(gcmParams, dek, ciphertext);
}

/**
 * Checks whether the current browser context supports a real WebAuthn platform authenticator
 * (Touch ID / Windows Hello / Android Biometric). Never fakes biometric authentication.
 */
export async function isPlatformBiometricSupported(): Promise<boolean> {
  if (typeof window === 'undefined' || !window.PublicKeyCredential) {
    return false;
  }
  try {
    return await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable();
  } catch {
    return false;
  }
}

export async function registerWebAuthnBiometric(): Promise<string> {
  const challenge = crypto.getRandomValues(new Uint8Array(32));
  const userId = crypto.getRandomValues(new Uint8Array(16));

  const credential = (await navigator.credentials.create({
    publicKey: {
      challenge,
      rp: {
        name: 'KALENDAR P',
        id: window.location.hostname,
      },
      user: {
        id: userId,
        name: 'kalendar-p-private-space',
        displayName: 'Pemilik KALENDAR P',
      },
      pubKeyCredParams: [
        { type: 'public-key', alg: -7 },
        { type: 'public-key', alg: -257 },
      ],
      authenticatorSelection: {
        authenticatorAttachment: 'platform',
        userVerification: 'required',
      },
      timeout: 45_000,
    },
  })) as PublicKeyCredential | null;

  if (!credential) {
    throw new Error('Pendaftaran biometrik dibatalkan.');
  }
  return bytesToBase64(new Uint8Array(credential.rawId));
}

export async function verifyWebAuthnBiometric(credentialIdBase64: string): Promise<boolean> {
  const challenge = crypto.getRandomValues(new Uint8Array(32));
  const credId = base64ToBytes(credentialIdBase64);

  const assertion = await navigator.credentials.get({
    publicKey: {
      challenge,
      allowCredentials: [
        {
          id: credId as BufferSource,
          type: 'public-key',
          transports: ['internal'],
        },
      ],
      userVerification: 'required',
      timeout: 45_000,
    },
  });

  return assertion !== null;
}
