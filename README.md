<div align="center">
  <img src="docs/assets/omnipdf-logo.png" width="112" alt="OmniPDF logo" />

# OmniPDF — Offline PDF Toolkit

Fast, 100% offline Android PDF reader, annotator, redactor, and toolkit built with Kotlin and Jetpack Compose.

  <p>
    <img src="https://img.shields.io/badge/Release-v2.1.0-FF453A?style=flat-square" alt="Release v2.1.0" />
    <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+ (API 29+)" />
    <img src="https://img.shields.io/badge/Network-Zero%20Permissions-09090B?style=flat-square" alt="Zero Network Permissions" />
    <img src="https://img.shields.io/badge/License-MIT-4285F4?style=flat-square" alt="MIT License" />
  </p>
</div>

**OmniPDF** runs every PDF operation strictly on-device—rendering, searching, annotating, redacting, merging, splitting, compressing, EXIF-aware image conversion, and AES-256 encryption—with zero network permissions and zero legacy storage permissions.

---

## Key Features

### Reader & Viewer Experience
- **Native PDF Rendering**: Backed by Android `PdfRenderer` with adaptive RAM-tier `RGB_565` base-page `LruCache` (`LOW_4GB` / `MID_6GB` / `HIGH_8GB_PLUS`), bundled Android Baseline Profile, ref-counted `SessionPdfCache` temp-file reuse, and PDFBox `setupMixed` disk-spill OOM protection.
- **Deep-Zoom Viewport Tiles & Reading Comfort**: `1.0x`–`8.0x` focal-point pinch-to-zoom with a debounced (`160ms`) single-slot `RGB_565` viewport tile overlay aligned via custom `Layout` under zero-recomposition `graphicsLayer`, animated `2.5x` double-tap zoom, persisted **Keep Screen On**, and **Vertical Scroll ↔ Horizontal Book Swipe** (`HorizontalPager` with gesture-safe scroll locking).
- **Chrome-Only Night Mode**: Top-right Night / Light toggle switches only the viewer UI chrome and outer canvas backdrop while keeping every PDF page's content, photos, colors, and white paper 100% original and un-inverted.
- **Offline Text Search**: Cancellable `PDFTextStripper` + `TextPosition` search (`250ms` debounce) with live match counter, Previous/Next jump, auto-scroll, and zoom-accurate amber/yellow highlight overlays.
- **Extract & Copy Page Text**: Extracts selectable page text into a Material 3 sheet with Compose `SelectionContainer` drag-selection and a one-tap **Copy Full Page** action (plus scanned-page detection).
- **Embedded Table of Contents & Bookmarks**: Extracts PDF outline trees (`Chapters`) with depth indentation and persistent Room-backed user `Bookmarks` (1-tap toggle, rename, delete).
- **Fast Page Scrubber & Go-to-Page**: Draggable bottom page scrubber with floating `"Page X / N"` indicator plus a tappable numeric **Go to Page** jump dialog.
- **Share-Sheet & App Shortcuts**: Hardened `ACTION_VIEW`, `ACTION_SEND`, and `ACTION_SEND_MULTIPLE` handling (`content://`-only, 50-item cap, App Lock gated) with a single-PDF Quick Action sheet (**View PDF**, **KYC Watermark**, **Redact PDF**) plus 3 long-press launcher shortcuts (**Scan PDF**, **Watermark**, **Merge PDF**).

### Annotation & Editing
- **In-Viewer Annotation Mode**: Toggle **Edit** in the viewer toolbar to draw/annotate with 1 finger while keeping 2-finger pinch-zoom and pan active:
  - **Paint (Pen)**: Quadratic Bezier smoothed strokes (`1dp`–`20dp`).
  - **Highlighter**: Semi-transparent (`0.35f` alpha, butt cap) marker strokes (`10dp`–`36dp`) keeping underlying text readable.
  - **Add Text**: Tap anywhere to place multiline text (`10sp`–`36sp`), drag to reposition, tap to edit or delete.
  - **Eraser + Undo / Redo**: Tap or swipe to remove strokes or text boxes with full Undo/Redo history.
  - **Full All-Colours Picker**: Curated quick swatches plus an expandable **HSV Colour Picker** (2D Saturation/Value box, Hue spectrum bar, live preview, and `#RRGGBB` hex input).
- **Permanent Offline Export**: Embeds strokes, translucent highlights, and rotation-aware text onto PDF pages via `PDFBox-Android` and exports a new copy (`OmniPDF_Edited_<timestamp>.pdf`) to `Downloads/OmniPDF/`.

### Core PDF Tools
- **Scan Document (CameraX)**: 100% offline multi-page camera scanner with tap-to-focus, flash/torch, EXIF-aware decoding, draggable 4-corner perspective crop, 4 `ColorMatrix` filters (`Original`, `Magic Color`, `Whiteboard`, `B&W`), reorder/delete review grid, and A4 PDF export.
- **Images to PDF**: Combine JPG, PNG, and WebP photos with `A4`, `Letter`, or `Fit` sizing, configurable margins, JPEG quality slider, subsampling (`2480px` cap), and EXIF orientation normalization.
- **PDF to Images**: Export all pages or page ranges (including password-protected PDFs) as `JPG` or `PNG` at `Standard` or `High HD` into `Pictures/OmniPDF/`.
- **Merge PDFs**: Reorder and combine multiple PDFs using temp-file-backed memory management.
- **Split PDF**: Extract custom ranges (e.g., `1-3, 5, 8-10`), split every page, or split into fixed page chunks.
- **Organize Pages**: Thumbnail grid preview backed by a bounded `LruCache` + `onTrimMemory` eviction, with `90°` rotation, reordering, and delete/restore toggles.
- **Compress PDF (Preset & Target Size)**: Existing `Low`/`Medium`/`High` presets plus exact **Target Size** mode (`100 KB`, `200 KB`, `500 KB`, `1 MB`, or custom `10–50,000 KB`) using binary search inside `work_temp` and optional grayscale fallback.
- **Auto-Crop Margins**: Non-destructive PDF `cropBox` trimming with live Page-1 preview mask, `Per Page` / `Uniform Book` modes, padding presets (`2%` / `4%` / `7%`), rotation safety, and blank-page skipping while preserving vector text.
- **KYC Watermark & Page Numbers**: Single, header/footer, and staggered `TILED_GRID` watermarks with custom angle (`-60°..+60°`), HSV color picker, optional page ranges, dated KYC presets + `+ Date`, live Page-1 preview, and automatic page numbering.
- **Saved Signature Vault & Sign PDF**: Private local transparent-PNG vault (excluded from backups), Bezier drawing pad, auto-cropped hit-boxes, and rotation-aware placement (`OmniPDF_Signed_<timestamp>.pdf`).

### Privacy & Security
- **True Offline Privacy Redaction**: Accessible from both the viewer overflow menu and the **Redact PDF** card in Tools. Selectively flattens only pages containing redaction boxes into `~210 DPI` (max `2400px`) rasterized pages painted with opaque black rectangles—leaving zero underlying text streams, annotations, links, or form fields—while preserving un-redacted pages as crisp searchable vector PDF pages and optionally scrubbing hidden metadata (`OmniPDF_Redacted_<timestamp>.pdf`).
- **Metadata Inspector, Wiper & SHA-256 Integrity**: Inspect Info/custom fields, XMP streams, encryption, and PDF version; wipe all metadata without flattening; verify files via streaming 8 KB SHA-256 checksums.
- **AES-256 Lock, Unlock & Metadata Cleaner**: Local `StandardProtectionPolicy` (AES-256) encryption, decryption, and Info/XMP metadata removal.
- **Privacy-Safe Clipboard**: Marks copied clips with `ClipDescription.EXTRA_IS_SENSITIVE` on Android 13+ (API 33+) and optionally auto-clears the clipboard after 45 seconds (toggleable in Settings) only if the in-memory SHA-256 hash still matches what OmniPDF copied.
- **Zero-Delay App Lock & Offline Recovery**: `PBKDF2WithHmacSHA256` (`120,000` iterations, `16`-byte `SecureRandom` salt, constant-time comparison, persisted `5`-strike progressive `30s` cooldown), Class 2 & Class 3 (`BIOMETRIC_STRONG or BIOMETRIC_WEAK`) fingerprint unlock with window-focus safety for side-mounted sensors, **Forgot PIN** zero-data-loss recovery (device credential + PBKDF2-hashed 16-char Crockford recovery key), `ProcessLifecycleOwner` `0ms` background locking, and `FLAG_SECURE` Recents/screenshot protection.
- **Zero-Internet Smart Update Checker**: Opens the static, CSP-hardened GitHub Pages checker (`docs/update.html`) in the system browser so the app stays 100% offline.

---

## Security & Privacy Architecture

| Defense Layer | Verified Implementation |
| --- | --- |
| **Manifest & Permissions** | Release APK requests only `CAMERA` (optional hardware, runtime-gated for Scan Document), `USE_BIOMETRIC`, `USE_FINGERPRINT`, and `com.rishav.omnipdf.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. **Zero** `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, or `WRITE_EXTERNAL_STORAGE` permissions. |
| **Transport & Backup Guards** | `android:allowBackup="false"`, `android:usesCleartextTraffic="false"`, API 31+ `data_extraction_rules.xml`, and API 29–30 `backup_rules.xml` excluding Room (`pdfall_rk.db`), DataStore preferences, and saved signatures (`files/signatures`). |
| **Scoped Storage & Path Safety** | Exports strictly via `MediaStore` (`Downloads/OmniPDF/`, `Pictures/OmniPDF/`); external `content://` shares staged under internal cache with `[A-Za-z0-9._-]` filename sanitization, canonical child assertions, and `%PDF-` header checks. |
| **DoS & Parser Hardening** | External XML/DTD/schema resolution disabled at startup; outline traversal enforces `COSBase` + object identity cycle detection (`maxDepth = 6`, `maxNodes = 2000`); `1,000`-page and `25,000px` image bomb caps. |
| **Release Build Hardening** | `isDebuggable = false`, R8 minification + resource shrinking, `-assumenosideeffects` stripping of `Log.v/d/i/w` calls, and LeakCanary excluded from `releaseRuntimeClasspath`. |

---

## Testing & Verification Summary

- **Automated Unit Tests (`./gradlew testDebugUnitTest`)**: `172` tests passing (`0` failures, `0` errors, `0` skipped) covering PDFBox engines, irreversible redaction flattening, document scanning, margin auto-crop, target-size binary-search compression, signature embedding, metadata inspection/wiping, streaming SHA-256, external intent validation, adaptive RAM tiers & `setupMixed` budgets, deep-zoom viewport tile geometry, `SessionPdfCache` ref-counted LRU eviction, Room `MIGRATION_2_3`, 64-page concurrent `Dispatchers.IO` render stress testing, `RGB_565` conversion, `onTrimMemory` eviction, biometric status mapping, and offline recovery key cryptography.
- **Android Lint (`./gradlew lintDebug`)**: `0` errors, `0` `UseKtx` hints.
- **Release Binary Verification (`aapt2` / `apksigner` / `unzip`)**: Verified `com.rishav.omnipdf` (`versionCode = 5`, `versionName = "2.1.0"`, `minSdk = 29`, `targetSdk = 35`), bundled `assets/dexopt/baseline.prof` (`8,853` bytes), zero `INTERNET` / `WRITE_EXTERNAL_STORAGE` permissions, and APK Signature Scheme v2 verification.
- **Secret Scan (`gitleaks`)**: Confirmed zero real secrets or credentials in commit history and `app/src` (the single scanner match is the constant identifier `AES_256_KEY_LENGTH` in `PdfSecurityEngine.kt`).

---

## Download & Integrity Verification

Download the latest signed APK from GitHub Releases:

- **Latest Release**: [OmniPDF Releases](https://github.com/RishavK1811/OmniPDF/releases/latest)
- **Signed APK**: `OmniPDF-v2.1.0-signed.apk` (`17.22 MiB`)
- **Package ID**: `com.rishav.omnipdf` *(migrated from `com.offlinepdf.app` in `v1.0.0` to avoid package collisions; uninstall older `com.offlinepdf.app` builds before installing if upgrading from a pre-migration build)*
- **Minimum Android Version**: Android 10 (API 29+)
- **APK SHA-256 (`OmniPDF-v2.1.0-signed.apk`)**:
  ```text
  b673c7421d28c36a21b7c2401f5663250cfba8833a8c90948bb9ed275e91ec9b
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
