<div align="center">
  <img src="docs/assets/omnipdf-logo.png" width="112" alt="OmniPDF logo" />

# OmniPDF — Offline PDF Toolkit

Minimalist, fast, **100% offline-first** Android PDF reader, editor, converter, and toolkit built with Kotlin and Jetpack Compose — **zero `INTERNET` permission** and zero tracking.

  <p>
    <img src="https://img.shields.io/badge/Release-v2.3.5-FF453A?style=flat-square" alt="Release v2.3.5" />
    <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+ (API 29+)" />
    <img src="https://img.shields.io/badge/Network-Zero%20Permissions-09090B?style=flat-square" alt="Zero Network Permissions" />
    <img src="https://img.shields.io/badge/License-MIT-4285F4?style=flat-square" alt="MIT License" />
  </p>

  <p>
    <a href="https://github.com/RishavK1811/OmniPDF/releases/tag/v2.3.5"><strong>Download OmniPDF v2.3.5</strong></a>
  </p>
</div>

**OmniPDF** (`com.rishav.omnipdf`, `v2.3.5`, `versionCode = 12`) runs every PDF and document operation strictly on-device—viewing, direct text editing, annotating, signing, redacting, Word (`.docx`) to PDF conversion, PDF to JPG/PNG/TIFF export, merging, splitting, compressing, scanning, and AES-256 encryption—with zero network permissions and zero tracking.

---

## Key Features

### Minimalist PDF Viewer (Floating Pill Dock)
- **Floating Pill Bottom Dock**: Sleek centered `RoundedCornerShape(28.dp)` dock with 4 primary ergonomic actions (**Pages**, **Edit Text**, **Annotate**, and **Tools**) styled with Material 3 tonal surfaces, `1.dp` hairline borders, and subtle static elevation—zero blur or heavy GPU effects.
- **Decluttered Top Bar & Grouped Sheets**: Clean top bar with Back, filename (plus subtle unsaved indicator dot), and strictly 2 reading-mode buttons (**Search** and **More `⋮`**). Secondary document and reading controls live cleanly inside **More** and **Tools** modal bottom sheets.
- **Mode-Adaptive Contextual Bars**: Entering **Direct Text Edit**, **Annotate**, **Redaction**, or **Signature** mode smoothly replaces the default pill dock in the same bottom slot—no stacked double bars.
- **Single-Tap Immersive Reading & Smart Page Pill**: Single-tap toggles top/bottom chrome via `graphicsLayer` animations (`OmniMotion`). A compact, auto-hiding tabular page indicator pill (e.g., `7 / 42`) fades out after `1.5s` of scroll inactivity and opens **Go to Page** on tap.
- **Deep-Zoom Viewport Tiles & Reading Comfort**: `1.0x`–`8.0x` focal-point pinch-to-zoom with a debounced `RGB_565` viewport tile overlay, animated `2.5x` double-tap zoom, persisted **Keep Screen On**, **Vertical Scroll ↔ Horizontal Page Swipe**, and chrome-only **Light / Pure AMOLED Black (`#000000`) Dark Mode** (keeps PDF page colours original).

### Offline Word (`.docx`) to PDF
- **100% On-Device, Zero Extra Libraries**: Built purely with Android built-in APIs (`ZipInputStream`, `XmlPullParser`, `PdfDocument`, `StaticLayout`, `Canvas`)—no Apache POI, docx4j, or LibreOffice bloat.
- **Vector Text & Unicode Support**: Renders searchable, selectable A4 (`595 × 842 pt`) PDF pages with full native Unicode support (English, Hindi/Devanagari, `₹`, symbols), headings (`Title`, `Subtitle`, `Heading1`–`Heading6`), bold/italic/underline/strikethrough runs, bullet & numbered lists, tables with clean grid borders, explicit/soft page breaks, and OOM-safe sampled embedded images.
- **Hardened Archive & XML Parsing**: Magic-byte screening for legacy `.doc` (OLE2 `D0 CF 11 E0`) and non-ZIP files, encrypted `.docx` detection, Zip Bomb caps (`50 MB` total uncompressed, `10 MB` single XML, `500` entries, `100:1` compression ratio check), Zip Slip / path-traversal rejection, and XXE-safe `XmlPullParser` (`FEATURE_PROCESS_DOCDECL = false`, external entities disabled).

### Direct Text Edit & PDF Tools
- **Direct Text Edit**: Edit selectable PDF text directly on-page with an isolated `work_temp` editing session, bounded disk-backed Undo/Redo snapshots, and clean exit cleanup.
- **Annotate**: In-viewer freehand Pen, semi-transparent Highlighter, draggable multiline Text, Eraser, Undo/Redo, and HSV color picker exporting `Downloads/OmniPDF/` copies.
- **Signature**: Local transparent-PNG **Signature Vault** (excluded from backups), Bezier drawing pad, and rotation-aware placement.
- **Redaction**: Irreversible selective flattening of redacted pages with opaque black boxes while preserving un-redacted pages as vector PDF text.
- **Watermark & Page Numbers**: Single, header/footer, and staggered tiled watermarks with angle, HSV color picker, optional page ranges, KYC presets, live Page-1 preview, and page numbering.
- **Organize Pages**: Thumbnail grid with bounded `LruCache`, `90°` rotation, reordering, and delete/restore toggles.
- **Compress PDF**: `Low` / `Medium` / `High` presets plus exact **Target Size** mode via binary search in `work_temp`.
- **Protect / Unlock (AES-256)**: Local `StandardProtectionPolicy` encryption, decryption, and Info/XMP metadata scrubbing.
- **Search & Copy**: Cancellable offline text search with match counter and highlight overlays, plus page text extraction and privacy-safe clipboard copying.
- **Camera Scan (CameraX)**: Multi-page offline document scanner with 4-corner perspective crop, color filters, and A4 PDF export.
- **Merge, Split, Auto-Crop Margins, Images to PDF, Print, Share & Document Info**: Full offline suite including Metadata Inspector, streaming SHA-256 integrity verification, and Android system Share / Print integration.

### PDF to JPG, PNG & TIFF Export
- **3 Output Formats in One Screen**:
  - **JPG** (`image/jpeg`, `.jpg`) — smallest size (default).
  - **PNG** (`image/png`, `.png`) — lossless sharp text.
  - **TIFF** (`image/tiff`, `.tif`) — zero-dependency, pure-Kotlin **Little-Endian Baseline TIFF 6.0 RGB** encoder with lossless **PackBits (`32773`)** compression, streaming 64-row strips via a single reusable row buffer.
- **Calibrated Quality Presets (`RENDER_MODE_FOR_PRINT`)**:
  - **Low**: `120 DPI`, JPEG quality `75`
  - **Medium**: `200 DPI`, JPEG quality `86`
  - **High**: `300 DPI HD`, JPEG quality `95` (print-grade A4 `2479 × 3508 px`)
- **Low-RAM OOM Protection**: Caps exports at `12 MP` / `4096 px` max edge on standard devices and `8.8 MP` / `3600 px` on `isLowRamDevice`, streaming one page at a time directly to `MediaStore` and recycling bitmaps immediately in `finally`.

### App Lock, Privacy & Open-Source Licenses
- **Biometric / PIN App Lock & Recovery**: `PBKDF2WithHmacSHA256` hashed PIN with progressive cooldown, Class 2/3 fingerprint unlock, **Forgot PIN** offline 16-character recovery key, and `FLAG_SECURE` Recents/screenshot protection.
- **OmniPDF Logo & Instant Background Re-Lock**: Safely renders the real OmniPDF launcher icon on both PIN and Biometric lock screens (no `<adaptive-icon>` crash) and immediately re-locks on `MainActivity.onStop()` when leaving the app—while single-shot, 2-minute expiring suppression exempts internal SAF file pickers, Camera, and Share sheets. Biometric prompts trigger once per lock cycle with zero infinite prompt loops.
- **About & Open-Source Licenses**: Offline-only **Open-Source Licenses** bottom sheet directly below the **Version** row in **About & Privacy**, listing the exact libraries and bundled fonts shipped in the release build.

---

## Performance & Architecture Highlights

- **~16 MB Release APKs** with ABI splits (`arm64-v8a`, `armeabi-v7a`, `universal`) and resource shrinking.
- **Zero-Bloat Stack**: Native Kotlin + Jetpack Compose + Material 3; `.docx` conversion, Baseline TIFF 6.0 encoding, and Open-Source Licenses add zero external dependencies.
- **Bounded Memory & Zero-Retention Ephemeral Disk Cache**:
  - Adaptive RAM-tier `RGB_565` bitmap `LruCache` with unified `trimMemory(level)` (`TRIM_MEMORY_UI_HIDDEN`/`BACKGROUND` trims to 25%; `RUNNING_LOW`/`CRITICAL`/`MODERATE`/`COMPLETE` evicts all without recycling bitmaps drawn by Compose).
  - Direct `contentResolver.openFileDescriptor(uri, "r")` PDF viewing and thumbnail rendering where supported to avoid unnecessary full-file cache copies.
  - **Zero-Retention Ephemeral Disk Cache**: session PDF copies, staged `external_inbox` files, and temporary working files are deleted immediately on PDF close/switch, `ON_STOP`, `onTrimMemory`, and cold start—leaving Room Recent Files history intact. Each PDFBox operation runs in an isolated `pdfbox_scratch/op_*` directory cleaned in `finally`.
- **Release Optimization**: R8 minification, `-assumenosideeffects` stripping of `Log.v`/`d`/`i` in release (retaining `Log.w`/`e`), and bundled ART Baseline Profiles (`assets/dexopt/baseline.prof`).
- **Smooth Startup & Pure AMOLED Dark Mode**: Zero-delay Android 12+ native `splashScreen` exit animation, light / pure `#000000` AMOLED dark matched launch window backgrounds, and a one-shot GPU `graphicsLayer` Home entrance that honors low-RAM and reduced-motion settings.

---

## Native Rust Core & Benchmarks

Measured on host x86_64 JVM with `omnipdf-core` compiled in `--release` mode (`opt-level = 3`, LTO) via `OMNIPDF_RUN_BENCHMARKS=true ./gradlew :app:testDebugUnitTest --tests "com.offlinepdf.app.benchmark.RustVsKotlinBenchmarkTest"`:

| Module / Workload | Kotlin / PDFBox Median (ms) | Rust Median (ms) | Speedup | Parity |
| --- | --- | --- | --- | --- |
| `PdfOps Split/Delete (80 -> 20 pages)` | `5.578` | `0.788` | **`7.08x`** | `PASS` |
| `PdfOps Merge (2 x 50 pages)` | `11.317` | `1.640` | **`6.90x`** | `PASS` |
| `PdfMetadata Scrub (100 pages)` | `8.931` | `1.645` | **`5.43x`** | `PASS` |
| `PdfMetadata Read (100 pages)` | `6.030` | `1.223` | **`4.93x`** | `PASS` |
| `PdfOps Rotate (80 pages)` | `6.191` | `1.361` | **`4.55x`** | `PASS` |
| `PdfOutline Read (100 pages, 50 bookmarks)` | `3.773` | `1.312` | **`2.88x`** | `PASS` |
| `EdgeDetector YBuffer (1280x720 -> 320, rot90)` | `0.883` | `0.381` | **`2.32x`** | `PASS` |
| `EdgeDetector Bitmap (1920x1080 -> 480)` | `2.251` | `1.358` | **`1.66x`** | `PASS` |
| `BaselineTiffEncoder (A4 150 DPI, 1241x1754)` | `13.388` | `9.905` | **`1.35x`** | `PASS` |
| `DocxParser.parse(Stream) (180p, 10tbl, 3png)` | `1.896` | `1.772` | **`1.07x`** | `PASS` |
| `DocxParser.parseFileWithMediaFiles (prod path)` | `1.896` | `2.170` | `0.87x` | `PASS` |
| `BaselineTiffEncoder (A4 300 DPI, 2481x3508)` | `32.852` | `38.579` | `0.85x` | `PASS` |
| `SignatureAlphaBounds (2048x1024 IntArray)` | `0.770` | `1.160` | `0.66x` | `PASS` |
| `PackBits (1 MB mixed buffer)` | `1.052` | `2.127` | `0.49x` | `PASS` |

*(Host `SignatureAlphaBounds` includes an 8 MB `IntArray` JNI copy; on Android `ARGB_8888`, `AndroidBitmap_lockPixels` skips that allocation. `rustEngineVersion()` UniFFI overhead: `2.884 µs/call`.)*

- **`#![forbid(unsafe_code)]` Rust core:** Every engine module (`pdf_ops.rs`, `pdf_meta_outline.rs`, `edge_detect.rs`, `bitmap_ops.rs`, `docx.rs`, `tiff.rs`) forbids `unsafe` and avoids panics; all FFI is isolated inside `jni_bridge.rs` with `catch_unwind`.
- **Zero-copy JNI & 16 KB ELF alignment:** Uses `DirectByteBuffer` for CameraX Y-plane frames and `AndroidBitmap_lockPixels` (`libjnigraphics`) for `ARGB_8888` bitmaps, linked with `-Wl,-z,max-page-size=16384` (`0x4000` `LOAD` alignment for Android 15+).
- **Zero `INTERNET` permission:** Release APKs request only `CAMERA`, `USE_BIOMETRIC`, and `USE_FINGERPRINT` — no network libraries, telemetry, or cloud calls.

---

## Permissions & Security

| Permission / Flag | Status in Release | Purpose |
| --- | --- | --- |
| `android.permission.CAMERA` | Requested (runtime-gated, optional hardware) | Offline document scanning (CameraX) |
| `android.permission.USE_BIOMETRIC` | Requested | App Lock fingerprint/biometric unlock |
| `android.permission.INTERNET` | **Not requested** | 100% offline — zero network calls or tracking |
| `android:debuggable` | **`false`** | Hardened release build |
| `android:allowBackup` | **`false`** | Excludes local DB, DataStore, and signatures from backup |
| `android:usesCleartextTraffic` | **`false`** | Disables cleartext traffic |

*(Legacy `android.permission.USE_FINGERPRINT` is retained alongside `USE_BIOMETRIC` for side-mounted/power-button and rear capacitive fingerprint sensor compatibility across Android 10–15 OEM ROMs.)*

---

## Download & SHA-256 Verification (`v2.3.5`)

Download the signed release APKs from [OmniPDF v2.3.5 Release](https://github.com/RishavK1811/OmniPDF/releases/tag/v2.3.5):

| APK Variant | Size | Target Devices | SHA-256 Checksum |
| --- | --- | --- | --- |
| `OmniPDF-v2.3.5-arm64-v8a.apk` | `9.58 MiB` | Recommended for most modern phones | `b5173103a84c1d77cf81bba06b46f2d11bd5e1ef0d6bc6460b1d5ad57701917a` |
| `OmniPDF-v2.3.5-armeabi-v7a.apk` | `9.52 MiB` | Older 32-bit devices | `71d8923e77abf718ebd1c09e10b443c5fade5f21e1ada10e50a7aadf6816e20d` |
| `OmniPDF-v2.3.5-universal.apk` | `10.62 MiB` | Universal (all supported ABIs) | `e79f7d8d314ca7cd5c1ef1f83680f2696ecc3ec5209ee52c5aad41952a21d814` |

- **Package ID**: `com.rishav.omnipdf`
- **Minimum Android Version**: Android 10 (API 29+)
- **Signing Certificate SHA-256**:
  ```text
  D5:95:EB:DA:10:07:8E:04:1E:4B:31:E7:FD:FF:84:54:DC:FD:F9:47:A8:4C:FE:EE:7D:F1:4F:2D:A1:52:9E:78
  ```

---

## Build from Source

### Prerequisites
- Android Studio / JDK 17+
- Android SDK Platform 35 (`compileSdk = 35`, `minSdk = 29`, `targetSdk = 35`)

### Tech Stack & Bundled Fonts
Verified against `app/build.gradle.kts`, `gradle/libs.versions.toml`, and `OpenSourceLicensesSheet.kt`:
- **Kotlin** (`2.2.10`) & **Kotlinx Coroutines** (`1.9.0`) — `Apache 2.0`
- **AndroidX & Jetpack Compose** (BOM `2026.06.01`, Core KTX, Activity Compose, Lifecycle, Navigation, Material 3, Room `2.7.2`, DataStore `1.1.7`, Biometric `1.1.0`, ExifInterface `1.4.1`, ProfileInstaller `1.4.1`) — `Apache 2.0`
- **Dagger Hilt** (`2.61`) — `Apache 2.0`
- **CameraX** (`1.5.2`) — `Apache 2.0`
- **Coil** (`3.2.0`) — `Apache 2.0`
- **PDFBox-Android** (`2.0.27.0`) — `Apache 2.0`
- **Bouncy Castle** (`1.87` pinned constraints for AES-256 security fixes) — `MIT`
- **Bundled Fonts (`res/font/`)**: `Plus Jakarta Sans`, `Inter`, and `DM Sans` — `SIL OFL 1.1`

### Clone, Test & Build
```bash
git clone https://github.com/RishavK1811/OmniPDF.git
cd OmniPDF

# Run unit tests and build debug APK
./gradlew testDebugUnitTest assembleDebug

# Build minified signed release APKs (arm64-v8a, armeabi-v7a, universal)
./gradlew assembleRelease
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
3. Run `./gradlew assembleRelease`.

---

## License & Author

Licensed under the [MIT License](LICENSE).  
**Rishav Kumar** ([@RishavK1811](https://github.com/RishavK1811))
