# KALENDAR P — Native Android Kotlin (Private Space)

Projek Native Android Kotlin lengkap yang boleh dibuka terus dalam **Android Studio** untuk membina fail APK sebenar (`KALENDAR P`).

## Seni Bina Keselamatan & Pengasingan Data

1. **Persekitaran Kalendar Biasa vs Private Space**
   - `PublicCalendarDatabase` (`public_calendar.db`) hanya menyimpan acara kalendar biasa.
   - `PrivateVaultDatabase` (`private_vault.db`) terasing sepenuhnya dan **disulitkan pada lapisan kedua menggunakan SQLCipher (`net.zetetic:sqlcipher-android`)** dengan kunci rawak 32-bait yang dibungkus oleh `AndroidKeyStore`. Pangkalan data lama yang belum disulitkan akan dimigrasikan secara selamat tanpa menyentuh `filesDir/vault_blobs/`.
   - Skrin utama kalendar (`CalendarScreen.kt`) tidak memaparkan sebarang rujukan atau petunjuk kepada Private Space.

2. **Akses Tersembunyi & Pengesahan**
   - Tekan mana-mana tarikh yang mengandungi nombor **5** (**5**, **15**, atau **25**) sebanyak **5 kali berturut-turut** (`SecretTriggerDetector.kt`).
   - Melancarkan `BiometricPrompt` (`BIOMETRIC_STRONG`) dan/atau PIN Keselamatan.
   - PIN baharu mewajibkan **6 hingga 8 digit** (pengguna lama 4–5 digit masih boleh log masuk dan menerima gesaan naik taraf lembut tanpa terkunci keluar). PIN di-hash menggunakan `PBKDF2WithHmacSHA256` (120,000 lelaran + salt rawak 16-bait) dan disulitkan lagi dengan kunci Android Keystore (`SecurityConfigStore.kt`).

3. **Storan Peribadi, Penyulitan AES-256-GCM & Sandaran Tersulit (SAF)**
   - Semua fail disimpan secara eksklusif dalam `context.filesDir/vault_blobs/<uuid>.enc` (sandbox dalaman aplikasi) dengan penanda `.nomedia`.
   - Tidak pernah menulis ke folder `DCIM`, `Pictures`, `Movies`, `Documents`, atau mendaftar ke `MediaStore`.
   - Menggunakan penyulitan berblok (chunked) **AES-256-GCM** (`CryptoManager.kt`) dengan kunci 256-bit dalam `AndroidKeyStore` (mewajibkan peranti dibuka kunci pada Android 9+) dan AAD indeks blok untuk menghalang pengubahsuaian atau pemotongan.
   - **COPY TO PRIVATE SPACE**: Salin & sulitan penuh; fail asal kekal.
   - **MOVE TO PRIVATE SPACE**: Salin -> Sulitkan -> Sahkan integriti tag GCM & hash SHA-256 penuh -> Hanya selepas lulus pengesahan barulah memohon dialog kebenaran sistem Android (`MediaStore.createDeleteRequest` / `DocumentsContract.deleteDocument`) untuk memadam fail asal.
   - **Sandaran Tersulit Tempatan (SAF)** (`VaultBackupManager.kt`): Membolehkan eksport dan import satu fail arkib tunggal tersulit (PBKDF2 200,000 lelaran + AES-256-GCM berblok + SHA-256) dilindungi kata laluan berasingan melalui Storage Access Framework.

4. **Perlindungan Tambahan**
   - `WindowManager.LayoutParams.FLAG_SECURE` diaktifkan secara segerak pada skrin Pengesahan & Private Space bagi menghalang tangkapan skrin dan pratinjau Recent Apps.
   - `AutoLockObserver` (`ProcessLifecycleOwner` + pemasa monotonik 2 minit) mengunci Private Space secara automatik apabila aplikasi ke latar belakang **atau selepas 2 minit tanpa aktiviti**, memadam cache sementara dengan penimpaan sifar serta mengosongkan papan klip sensitif.
   - **Pengesanan Peranti Di-Root / Bootloader Terbuka** (`DeviceIntegrityChecker.kt`): Memaparkan amaran keselamatan telus (tanpa menyekat akses) sekiranya isyarat root atau bootloader terbuka dikesan.
   - **Pembersihan Papan Klip Automatik** (`SensitiveClipboardManager.kt`): Menanda teks sensitif dengan `ClipDescription.EXTRA_IS_SENSITIVE` (Android 13+) dan memadamnya secara automatik selepas 60 saat atau serta-merta semasa kunci sesi.
   - `android:allowBackup="false"` serta `backup_rules.xml` & `data_extraction_rules.xml` mengecualikan storan Private Space daripada sandaran awan.

## Had Teknikal Android (Pendedahan Telus)

Sebagai aplikasi Android biasa (user-space), **KALENDAR P** membina pengasingan melalui Android Application Sandbox, SQLCipher, dan penyulitan AES-256-GCM. Ia **tidak** mempunyai keistimewaan OEM/sistem seperti Samsung Knox Secure Folder atau profil Android 15 System Private Space, maka ia tidak boleh:
- Mencipta profil pengguna Android kedua secara sistem (`UserManager.createProfileForUser` memerlukan kebenaran sistem/privileged).
- Mengasingkan aplikasi pihak ketiga secara automatik.
- Mengunci semua aplikasi lain pada tahap sistem operasi.

## Cara Membina APK dalam Android Studio

1. Ekstrak folder projek `KALENDAR P` dan buka dalam **Android Studio** (Ladybug / Meerkat atau lebih baharu, JDK 17).
2. Tunggu Gradle Sync selesai memuat turun kebergantungan (Compose, Room, SQLCipher, Biometric, Media3).
3. Jalankan ujian unit: `./gradlew testDebugUnitTest`
4. Bina APK: **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** atau jalankan `./gradlew assembleDebug` / `./gradlew assembleRelease`.
