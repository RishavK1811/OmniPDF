# OmniPDF — Offline PDF Toolkit

<p align="left">
  <img src="https://img.shields.io/badge/Android-API%2029%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android API 29+" />
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Privacy-100%25%20Offline-09090B?style=flat-square" alt="100% Offline" />
  <a href="https://github.com/RishavK1811/OmniPDF/releases/latest">
    <img src="https://img.shields.io/badge/Release-v1.0.0-FF453A?style=flat-square" alt="Release v1.0.0" />
  </a>
</p>

**OmniPDF** is a fast, **100% offline** Android PDF reader, converter, and security utility built with Kotlin and Jetpack Compose. Every operation — rendering, merging, splitting, compression, EXIF-aware image conversion, and AES-256 encryption — executes strictly on-device with zero network or storage permissions.

---

## Download

Get the latest signed APK from GitHub Releases:

- **Latest Release**: [OmniPDF Releases](https://github.com/RishavK1811/OmniPDF/releases/latest)
- **Signed APK**: `OmniPDF-v1.0.0-signed.apk`
- **Package ID**: `com.rishav.omnipdf`
- **Signing Certificate SHA-256**:
  ```text
  D5:95:EB:DA:10:07:8E:04:1E:4B:31:E7:FD:FF:84:54:DC:FD:F9:47:A8:4C:FE:EE:7D:F1:4F:2D:A1:52:9E:78
  ```

---

## Key Features

### Document Reader & Management
- **Native PDF Viewer**: Powered by Android's `PdfRenderer` with an `LruCache`-backed page cache, pinch-to-zoom (`1x`–`4x`), double-tap zoom, tap-to-hide floating controls, and bottom page scrubber.
- **Night / Invert Reading Mode**: Instant color-inversion filter matrix on a matte dark canvas for low-light reading.
- **Editorial 3-Tab Workspace**: Clean `Files`, `Tools`, and `Settings` tabs supporting `System`, `Dark`, and `Light` themes persisted via DataStore.
- **Recent Files & Quick Search**: Room-backed document history with inline filename/tool search, stale-URI handling, and native action sheets.
- **Open-With & Share-To Integration**: Supports system `ACTION_VIEW` (`application/pdf`), `ACTION_SEND` (`application/pdf`, `image/*`), and `ACTION_SEND_MULTIPLE` (`application/pdf`, `image/*`) directly into the viewer, Merge PDF, or Images to PDF screens.

### Complete Offline PDF Toolkit
- **Images to PDF**: Combine JPG, PNG, and WebP photos with `A4`, `Letter`, or `Fit` sizing, configurable margins, JPEG quality slider, power-of-2 subsampling (`2480px` long-edge cap), and automatic EXIF orientation correction.
- **PDF to Images**: Export all pages or selected page ranges as `JPG` or `PNG` at `Standard` (`1.5x`) or `High HD` (`2.5x`) resolution into `Pictures/OmniPDF/`.
- **Merge PDFs**: Reorder and combine multiple PDFs cleanly using temp-file-backed memory management.
- **Split PDF**: Extract custom ranges (e.g., `1-3, 5, 8-10`), split every page individually, or split into fixed page chunks.
- **Organize Pages**: Thumbnail grid preview with `90°` page rotation, reordering, and delete/restore toggles.
- **Compress PDF**: `Low`, `Medium`, and `High` presets that downscale oversized embedded XObjects and re-encode streams safely while preserving transparency masks.
- **Watermark & Page Numbers**: Apply translucent text watermarks (Diagonal, Header, Footer) and automatic page numbering (`Bottom Center` / `Bottom Right`).
- **AES-256 Lock & Unlock**: Encrypt PDFs locally via `StandardProtectionPolicy` (AES-256) or decrypt password-protected files offline.
- **Clean Metadata**: Strip Info dictionary fields (`Author`, `Title`, `Subject`, `Keywords`, `Creator`, `Producer`) and remove embedded XMP metadata streams.

### Instant Zero-Delay App Lock
- **Flexible Unlock Modes**: Configure **PIN Only**, **Fingerprint Only**, or **PIN + Fingerprint** (`BiometricPrompt` with `setConfirmationRequired(false)` for single-touch unlock).
- **Zero-Delay Lock Controller**: Uses `ProcessLifecycleOwner` to lock immediately on launch and background (`ON_STOP`) transitions (`0ms` delay) with smart single-shot exemptions (`suppressNextLockOnce`) for SAF document pickers and Android Share sheets.
- **Recents Privacy (`FLAG_SECURE`)**: Automatically prevents Recents thumbnails and screenshots while App Lock is enabled.

---

## Security & Privacy Architecture

| Defense Layer | Implementation |
| --- | --- |
| **Network & Storage Isolation** | Zero network (`INTERNET`, `ACCESS_NETWORK_STATE`) and zero storage permissions in the merged manifest; external XML/DTD entity resolution disabled at startup. |
| **PIN Cryptography & Rate Limiting** | `PBKDF2WithHmacSHA256` (`120,000` iterations, `16`-byte `SecureRandom` salt, constant-time `MessageDigest.isEqual`) + persisted progressive `30s` cooldown after `5` consecutive wrong PIN attempts in DataStore. |
| **Backup & Extraction Guard** | `android:allowBackup="false"`, API 31+ `data_extraction_rules.xml`, and API 29–30 `backup_rules.xml` excluding Room (`pdfall_rk.db`) and DataStore preference files. |
| **Path Traversal & Intent Validation** | External `content://` shares staged safely under internal cache with strict `[A-Za-z0-9._-]` filename sanitization, canonical child path assertions, MIME validation, and `%PDF-` magic-header inspection. |
| **DoS & Memory Safety** | Rejects image bombs above `25,000px`, caps PDF processing at `1,000` pages, recycles bitmaps in `finally`, purges orphan temp files at startup, and cleans failed `MediaStore` `IS_PENDING` rows. |
| **Release Hardening** | `isDebuggable = false`, R8 code shrinking + resource shrinking, and `-assumenosideeffects` stripping of `Log.v` / `Log.d` / `Log.i` calls in release builds. |

---

## Tech Stack

| Layer | Technology |
| --- | --- |
| **Language & UI** | Kotlin, Jetpack Compose, Material 3, Navigation Compose |
| **Architecture & DI** | Clean Architecture / MVVM, Hilt, Coroutines & `Flow` |
| **Storage & Preferences** | Room (`recent_files`), Jetpack DataStore (`app_lock_prefs`, `theme_prefs`), Scoped Storage (`MediaStore`) |
| **PDF & Media Engines** | `pdfbox-android` (`MemoryUsageSetting.setupTempFileOnly()`), Android Native `PdfRenderer`, `androidx.exifinterface`, Coil 3 |
| **Security & Biometrics** | `androidx.biometric`, `PBKDF2WithHmacSHA256`, `FLAG_SECURE`, App Lock lifecycle controller |
| **Automated Tests** | 92 JVM Unit Tests (JUnit 4, Coroutines Test, Robolectric, Room & DataStore) |

---

## Build from Source

### Prerequisites
- Android Studio / JDK 17+
- Android SDK Platform 35 (Min SDK 29 / Android 10+)

### Clone, Test & Debug Build

```bash
git clone https://github.com/RishavK1811/OmniPDF.git
cd OmniPDF

# Run all 92 unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
```

### Release Signing Setup

1. Generate a local upload/release keystore (replace placeholders with your own values):
   ```bash
   keytool -genkeypair -v \
     -keystore my-release-key.jks \
     -alias my-key-alias \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Create `keystore.properties` in the project root (ignored by `.gitignore`):
   ```properties
   storeFile=my-release-key.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=my-key-alias
   keyPassword=YOUR_KEY_PASSWORD
   ```
3. Build the minified signed release APK:
   ```bash
   ./gradlew assembleRelease
   ```

---

## Author

**Rishav Kumar** ([@RishavK1811](https://github.com/RishavK1811))
