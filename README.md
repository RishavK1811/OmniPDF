<div align="center">
  <img src="docs/assets/omnipdf-logo.png" width="112" alt="OmniPDF logo" />

# OmniPDF — Offline PDF Toolkit

Fast, 100% offline Android PDF reader, annotator, redactor, and toolkit built with Kotlin and Jetpack Compose.

  <p>
    <img src="https://img.shields.io/badge/Release-v1.2.0-FF453A?style=flat-square" alt="Release v1.2.0" />
    <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+ (API 29+)" />
    <img src="https://img.shields.io/badge/Network-Zero%20Permissions-09090B?style=flat-square" alt="Zero Network Permissions" />
    <img src="https://img.shields.io/badge/License-MIT-4285F4?style=flat-square" alt="MIT License" />
  </p>
</div>

**OmniPDF** runs every PDF operation strictly on-device—rendering, searching, annotating, redacting, merging, splitting, compressing, EXIF-aware image conversion, and AES-256 encryption—with zero network permissions and zero legacy storage permissions.

---

## Key Features

### Reader & Viewer Experience
- **Native PDF Rendering**: Backed by Android `PdfRenderer` with an `LruCache`-managed page cache and automatic crisp re-rendering at higher zoom levels.
- **Zoom & Pan**: `1.0x`–`5.0x` focal-point pinch-to-zoom, smooth animated `2.5x` double-tap zoom (and reset to `1.0x`), and accurate pan clamping.
- **Chrome-Only Night Mode**: Top-right Night / Light toggle switches only the viewer UI chrome and outer canvas backdrop while keeping every PDF page's content, photos, colors, and white paper 100% original and un-inverted.
- **Offline Text Search**: Cancellable `PDFTextStripper` + `TextPosition` search (`250ms` debounce) with live match counter, Previous/Next jump, auto-scroll, and zoom-accurate amber/yellow highlight overlays.
- **Extract & Copy Page Text**: Extracts selectable page text into a Material 3 sheet with Compose `SelectionContainer` drag-selection and a one-tap **Copy Full Page** action (plus scanned-page detection).
- **Embedded Table of Contents & Bookmarks**: Extracts PDF outline trees (`Chapters`) with depth indentation and persistent Room-backed user `Bookmarks` (1-tap toggle, rename, delete).
- **Fast Page Scrubber & Go-to-Page**: Draggable bottom page scrubber with floating `"Page X / N"` indicator plus a tappable numeric **Go to Page** jump dialog.
- **Open-With & Share-To Integration**: Handles `ACTION_VIEW`, `ACTION_SEND`, and `ACTION_SEND_MULTIPLE` for PDFs and images gated behind App Lock.

### Annotation & Editing
- **In-Viewer Annotation Mode**: Toggle **Edit** in the viewer toolbar to draw/annotate with 1 finger while keeping 2-finger pinch-zoom and pan active:
  - **Paint (Pen)**: Quadratic Bezier smoothed strokes (`1dp`–`20dp`).
  - **Highlighter**: Semi-transparent (`0.35f` alpha, butt cap) marker strokes (`10dp`–`36dp`) keeping underlying text readable.
  - **Add Text**: Tap anywhere to place multiline text (`10sp`–`36sp`), drag to reposition, tap to edit or delete.
  - **Eraser + Undo / Redo**: Tap or swipe to remove strokes or text boxes with full Undo/Redo history.
  - **Full All-Colours Picker**: Curated quick swatches plus an expandable **HSV Colour Picker** (2D Saturation/Value box, Hue spectrum bar, live preview, and `#RRGGBB` hex input).
- **Permanent Offline Export**: Embeds strokes, translucent highlights, and rotation-aware text onto PDF pages via `PDFBox-Android` and exports a new copy (`OmniPDF_Edited_<timestamp>.pdf`) to `Downloads/OmniPDF/`.

### Core PDF Tools
- **Images to PDF**: Combine JPG, PNG, and WebP photos with `A4`, `Letter`, or `Fit` sizing, configurable margins, JPEG quality slider, subsampling (`2480px` cap), and EXIF orientation normalization.
- **PDF to Images**: Export all pages or page ranges as `JPG` or `PNG` at `Standard` (`1.5x`) or `High HD` (`2.5x`) into `Pictures/OmniPDF/`.
- **Merge PDFs**: Reorder and combine multiple PDFs using temp-file-backed memory management.
- **Split PDF**: Extract custom ranges (e.g., `1-3, 5, 8-10`), split every page, or split into fixed page chunks.
- **Organize Pages**: Thumbnail grid preview with `90°` rotation, reordering, and delete/restore toggles.
- **Compress PDF**: `Low`, `Medium`, and `High` presets downscaling oversized embedded XObjects while preserving transparency masks.
- **Watermark & Page Numbers**: Translucent text watermarks (Diagonal, Header, Footer) and automatic page numbering.

### Privacy & Security
- **True Offline Privacy Redaction**: Accessible from both the viewer overflow menu and the **Redact PDF** card in Tools. Selectively flattens only pages containing redaction boxes into `~210 DPI` (max `2400px`) rasterized pages painted with opaque black rectangles—leaving zero underlying text streams, annotations, links, or form fields—while preserving un-redacted pages as crisp searchable vector PDF pages and optionally scrubbing hidden metadata (`OmniPDF_Redacted_<timestamp>.pdf`).
- **AES-256 Lock, Unlock & Metadata Cleaner**: Local `StandardProtectionPolicy` (AES-256) encryption, decryption, and Info/XMP metadata removal.
- **Privacy-Safe Clipboard**: Marks copied clips with `ClipDescription.EXTRA_IS_SENSITIVE` on Android 13+ (API 33+) and optionally auto-clears the clipboard after 45 seconds (toggleable in Settings) only if the in-memory SHA-256 hash still matches what OmniPDF copied.
- **Zero-Delay App Lock**: `PBKDF2WithHmacSHA256` (`120,000` iterations, `16`-byte `SecureRandom` salt, constant-time comparison, persisted `5`-strike progressive `30s` cooldown), `BiometricPrompt` fingerprint unlock, `ProcessLifecycleOwner` `0ms` background locking, and `FLAG_SECURE` Recents/screenshot protection.

---

## Security & Privacy Architecture

| Defense Layer | Verified Implementation |
| --- | --- |
| **Manifest & Permissions** | Release APK requests only `USE_BIOMETRIC`, `USE_FINGERPRINT`, and `com.rishav.omnipdf.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. **Zero** `INTERNET`, `ACCESS_NETWORK_STATE`, or `WRITE_EXTERNAL_STORAGE` permissions. |
| **Transport & Backup Guards** | `android:allowBackup="false"`, `android:usesCleartextTraffic="false"`, API 31+ `data_extraction_rules.xml`, and API 29–30 `backup_rules.xml` excluding Room (`pdfall_rk.db`) and DataStore preferences. |
| **Scoped Storage & Path Safety** | Exports strictly via `MediaStore` (`Downloads/OmniPDF/`, `Pictures/OmniPDF/`); external `content://` shares staged under internal cache with `[A-Za-z0-9._-]` filename sanitization, canonical child assertions, and `%PDF-` header checks. |
| **DoS & Parser Hardening** | External XML/DTD/schema resolution disabled at startup; outline traversal enforces `COSBase` + object identity cycle detection (`maxDepth = 6`, `maxNodes = 2000`); `1,000`-page and `25,000px` image bomb caps. |
| **Release Build Hardening** | `isDebuggable = false`, R8 minification + resource shrinking, `-assumenosideeffects` stripping of `Log.v/d/i/w` calls, and LeakCanary excluded from `releaseRuntimeClasspath`. |

---

## Testing & Verification Summary

- **Automated Unit Tests (`./gradlew testDebugUnitTest`)**: `110` tests passing across `26` test suites (`0` failures, `0` errors, `0` skipped) covering PDFBox engines, irreversible redaction flattening, normalized annotation/search coordinate mapping, outline cycle protection, Room `Migration(1, 2)`, App Lock PBKDF2 cryptography, and 45s SHA-256 clipboard auto-clear.
- **Android Lint (`./gradlew lintDebug`)**: `0` errors and `0` warnings.
- **Release Binary Verification (`aapt2` / `apksigner` / Gradle)**: Verified `com.rishav.omnipdf` (`versionCode = 3`, `versionName = "1.2.0"`, `minSdk = 29`, `targetSdk = 35`), zero `INTERNET` / `WRITE_EXTERNAL_STORAGE` permissions, `usesCleartextTraffic="false"`, APK Signature Scheme v2 verification, and `CLEAN` `releaseRuntimeClasspath` (no LeakCanary).
- **Secret Scan (`gitleaks`)**: Confirmed zero real secrets or credentials in commit history and `app/src` (the single scanner match is the constant identifier `AES_256_KEY_LENGTH` in `PdfSecurityEngine.kt`).

---

## Download & Integrity Verification

Download the latest signed APK from GitHub Releases:

- **Latest Release**: [OmniPDF Releases](https://github.com/RishavK1811/OmniPDF/releases/latest)
- **Signed APK**: `OmniPDF-v1.2.0-signed.apk`
- **Package ID**: `com.rishav.omnipdf` *(migrated from `com.offlinepdf.app` in `v1.0.0` to avoid package collisions; uninstall older `com.offlinepdf.app` builds before installing if upgrading from a pre-migration build)*
- **Minimum Android Version**: Android 10 (API 29+)
- **APK SHA-256 (`OmniPDF-v1.2.0-signed.apk`)**:
  ```text
  c659c33f9f317304bc3c53e33d989121c9b38be172ca93519a542dc7a018b50e
  ```
- **Signing Certificate SHA-256**:
  ```text
  D5:95:EB:DA:10:07:8E:04:1E:4B:31:E7:FD:FF:84:54:DC:FD:F9:47:A8:4C:FE:EE:7D:F1:4F:2D:A1:52:9E:78
  ```

---

## Build from Source

### Prerequisites
- Android Studio / JDK 17+
- Android SDK Platform 35 (`minSdk = 29`, `targetSdk = 35`)

### Clone, Test & Debug Build
```bash
git clone https://github.com/RishavK1811/OmniPDF.git
cd OmniPDF

# Run all unit tests and lint checks
./gradlew testDebugUnitTest lintDebug

# Build debug APK
./gradlew assembleDebug
```

### Release Signing Setup
1. Generate a local release keystore:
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
   ./gradlew clean assembleRelease
   ```

---

## License & Author

Licensed under the [MIT License](LICENSE).  
**Rishav Kumar** ([@RishavK1811](https://github.com/RishavK1811))
