# PDFAll-RK (v1.0.0)

A **100% offline**, zero-network-permission Android PDF utility built with Kotlin and Jetpack Compose. All document reading, conversion, editing, compression, and encryption happen strictly on-device.

## Features

### PDF Reader
- **Offline Viewer**: Pinch-to-zoom, double-tap zoom, bottom page scrubber, and memory-safe lazy page rendering via an `LruCache`-backed renderer.
- **Night / Invert Reading Mode**: Color-inversion filter for comfortable dark reading.
- **Encrypted File Support**: Inline password prompt that decrypts temporarily into app cache and cleans up when closed.

### Core PDF Tools
- **Merge PDFs**: Combine multiple PDFs in custom order.
- **Split PDF**: Extract custom page ranges (e.g., `1-3, 5, 8-10`), split every page, or split into fixed page chunks.
- **Organize Pages**: Reorder, rotate (`90°`), and delete/restore pages with thumbnail previews.
- **Images to PDF**: Combine JPG, PNG, or WebP photos with configurable page size (`A4`, `Letter`, `Fit`), margins, and JPEG quality, with EXIF orientation normalization and memory-bounded decoding.
- **PDF to Images**: Export pages to `Pictures/PDFAll-RK/` as `JPG` or `PNG` at `Standard` (`1.5x`) or `High HD` (`2.5x`) resolution.
- **Compress PDF**: Recompress embedded images (`Low`, `Medium`, `High` presets) using temp-file-backed memory management.
- **Watermark & Page Numbers**: Apply custom translucent text watermarks (diagonal, header, footer) and page numbering.
- **Security & Privacy Tools**:
  - **Lock PDF (AES-256)**: Encrypt PDFs locally using `StandardProtectionPolicy` (AES-256).
  - **Unlock PDF**: Remove password protection from unlocked PDFs.
  - **Clean Metadata**: Strip document info fields (`Author`, `Title`, `Subject`, `Keywords`, `Creator`, `Producer`) and embedded XMP metadata streams.

### Security, Files & System Integration
- **Zero-Delay App Lock**: Instant lock on launch and background transitions (`ProcessLifecycleOwner`) with salted PBKDF2-HMAC-SHA256 4-digit PIN and `BiometricPrompt` fingerprint unlock, plus `FLAG_SECURE` privacy protection in Recents.
- **External Open With & Share Support**: Open PDFs (`ACTION_VIEW`, `ACTION_SEND`) and share multiple PDFs or images (`ACTION_SEND_MULTIPLE`) directly from other apps, gated safely behind App Lock when enabled.
- **Recent Documents & Themes**: Room-backed recent files list with search and action sheets, plus `System`, `Dark`, and `Light` theme support persisted via DataStore.

## Tech Stack
- **Language & UI**: Kotlin, Jetpack Compose, Material 3, Navigation Compose
- **DI & Async**: Hilt, Kotlin Coroutines & Flow
- **Persistence**: Room (`recent_files`), Jetpack DataStore (`app_lock_prefs`, `theme_prefs`)
- **PDF & Image Processing**: `pdfbox-android` (memory-safe temp-file mode), Android native `PdfRenderer`, `androidx.exifinterface`, Coil 3
- **Security**: `androidx.biometric`, `FLAG_SECURE`, Scoped Storage (`MediaStore` with `IS_PENDING` cleanup)
- **Min / Target SDK**: Android 8.0 (API 26) – Android 15 (API 35)

## Build & Test

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build minified release APK (unsigned)
./gradlew assembleRelease
```

Outputs are saved on device under `Downloads/PDFAll-RK/` (PDFs) and `Pictures/PDFAll-RK/` (exported images).
