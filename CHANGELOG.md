# Changelog

All notable changes to **OmniPDF** are documented in this file.

## [2.1.0] - 2026-12-20

### Added
- **Adaptive Device-RAM Optimization (`DeviceMemoryProfile`)**: Detects `LOW_4GB`, `MID_6GB`, and `HIGH_8GB_PLUS` tiers once via `ActivityManager.MemoryInfo` (plus `isLowRamDevice` override) to dynamically tune viewer `LruCache` budgets (`32`/`56`/`96 MB`), base render width caps (`1080`/`1280`/`1440px`), thumbnail sizes (`280`/`340`/`400px`), prefetch/cancel distances, zoom tile dimensions (`1536`/`1920`/`2304px`), and `SessionPdfCache` limits.
- **Deep-Zoom Viewport Tile Rendering (`ZoomTileGeometry`, `NativePdfRenderEngine.renderPageRegion`)**: Upgrades viewer zoom up to `8.0x` with a single-slot debounced (`160ms`) `RGB_565` viewport tile overlay aligned via custom `Layout` over its exact normalized page sub-rect, preventing pixelation, OOM crashes, drift, and infinite reload loops (overscan + `< 12%` scale hysteresis).
- **Android Baseline Profile (`profileinstaller:1.4.1`, `app/src/main/baseline-prof.txt`)**: Bundles `assets/dexopt/baseline.prof` targeting startup, App Lock, navigation, viewer/rendering, and Compose hot paths.
- **Active Session PDF Cache (`SessionPdfCache`)**: Ref-counted LRU cache (`cacheDir/work_temp/session_cache/`) keyed by `(uri, fileSize, lastModified)` reused across the viewer, Metadata Inspector, SHA-256 integrity checks, and PDF-to-Images to eliminate redundant `ContentResolver` copies (bypassed safely when metadata is unavailable; deferred deletion while leased).
- **PDFBox `MemoryUsageSetting.setupMixed` Disk-Spill Protection**: Allocates fresh per-load `setupMixed` settings (`16 MB` / `24 MB` / `40 MB` RAM caps by device tier) spilling overflow buffers into `cacheDir/work_temp/pdfbox_scratch` across PDFBox engines to prevent `OutOfMemoryError` on large PDFs.
- **Lossless Room DB Index (`PdfAllDatabase` v3, `MIGRATION_2_3`)**: Adds `index_recent_files_lastAccessedAt` to speed up `ORDER BY lastAccessedAt DESC` queries while preserving all existing history rows.

### Changed & Fixed
- **Fast-Scroll Concurrency Crash Fix**: Eliminated `lateinit var renderJob` (`UninitializedPropertyAccessException` on `Dispatchers.IO`) and `lateinit var job` in `PdfViewerViewModel` using `CoroutineStart.LAZY` + `coroutineContext[Job]` + atomic `ConcurrentHashMap.put/remove(key, self)` (hardened `OrganizePagesViewModel` identically), and replaced `activeRenderJobs.entries.toList().forEach` with weakly-consistent `activeRenderJobs.forEach` to eliminate a concurrent `NoSuchElementException` race.
- **Viewer Compose Stability & Memory Trim**: Added `@Immutable` annotations to hot UI state/models, stabilized item-scope callbacks inside `LazyColumn`/`HorizontalPager`, kept `RGB_565` rendering with `withContext(NonCancellable)` around native `PdfRenderer.Page.render`, and refined tier-aware `onTrimMemory` thresholds without ever recycling bitmaps exposed to Compose UI.
- **Locale Stripping**: Confirmed `androidResources { localeFilters += "en" }` strips unused third-party locale resources.
- **Update Checker Flow**: Uses the hardened static `docs/update.html` GitHub Pages checker flow with `404` and releases fallback handling.

## [2.0.0] — 2026-12-19

### Added
- **Offline CameraX Document Scanner (`DocumentScanProcessor`, `DocumentScannerScreen`)**: Multi-page camera scanner (`PreviewView`) with tap-to-focus, flash/torch, EXIF-aware decoding, draggable 4-corner perspective crop (`Matrix.setPolyToPoly`), 4 `ColorMatrix` filters (`Original`, `Magic Color`, `Whiteboard`, `B&W`), reorder/delete review grid, and A4 PDF export (runtime `CAMERA` permission only, zero ML Kit/Play Services).
- **Saved Signature Vault & Sign PDF (`SignatureVaultManager`, `PdfSignatureEngine`, `SignaturePadSheet`)**: Private transparent-PNG vault excluded from backups, Bezier drawing pad with undo/clear/labels, auto-cropped transparent margins, rotation-aware multi-signature placement, and `OmniPDF_Signed_<timestamp>.pdf` export.
- **Exact Target-Size Compression (`PdfCompressionEngine.compressToTargetSize`)**: `Preset` | `Target Size` toggle with `100 KB`, `200 KB`, `500 KB`, `1 MB`, and custom `10–50,000 KB` limits, binary-search quality ladder inside `work_temp`, optional grayscale fallback, and single final MediaStore write.
- **Offline Smart Margin Auto-Crop (`PdfMarginCropEngine`, `MarginCropScreen`)**: Non-destructive PDF `cropBox` trimming preserving vector text, links, and bookmarks; live Page-1 preview mask, `Per Page` / `Uniform Book` modes, padding presets (`Tight 2%`, `Comfortable 4%`, `Generous 7%`), rotation/offset safety, blank-page skip, and page-range filter.
- **KYC Watermark Stamp Upgrades (`PdfOverlayEngine`, `WatermarkScreen`)**: Staggered `TILED_GRID` layout, custom angle (`-60°..+60°`), HSV color picker reuse, optional page ranges, WinAnsi text sanitization, dated KYC presets + `+ Date`, and live Page-1 preview canvas.
- **Offline Metadata Inspector & Wiper (`PdfMetadataEngine`, `MetadataInspectorScreen`)**: Inspects Info/custom fields, PDF version, encryption, and Catalog/page XMP streams, and wipes all metadata without flattening (`OmniPDF_CleanMetadata_<timestamp>.pdf`).
- **Streaming SHA-256 Integrity Check (`FileIntegrityHelper`)**: 8 KB streaming SHA-256 computation, copy hash, and expected-hash verifier in Metadata Inspector and PDF Viewer.
- **Reading Comfort Controls**: Persisted **Keep Screen On** (`FLAG_KEEP_SCREEN_ON`) and **Vertical Scroll ↔ Horizontal Book Swipe** (`HorizontalPager` with gesture-safe scroll locking).
- **Offline "Forgot PIN" Recovery (`AppLockPreferences`, `BiometricAuthHelper`, `RecoveryDialogs`)**: Zero-data-loss PIN reset via API 29+ device credential (`BiometricPrompt` + Android 10 `KeyguardManager` fallback) or PBKDF2-hashed 16-char Crockford recovery key with 5-attempt / 30s lockout, one-time save dialog, and **Regenerate Recovery Key** in Settings.
- **Share-Sheet Integration & Static App Shortcuts (`ExternalIntentParser`, `shortcuts.xml`)**: Hardened `ACTION_SEND`/`ACTION_SEND_MULTIPLE` (`content://`-only, dedup, 50-item cap, App Lock gated), single-PDF Quick Action sheet (**View PDF**, **KYC Watermark**, **Redact PDF**), and 3 long-press launcher shortcuts (**Scan PDF**, **Watermark**, **Merge PDF**).
- **Zero-Internet Smart Update Checker (`UpdateCheckHelper`, `docs/update.html`)**: Browser-launched update check in Settings backed by a hardened CSP / DOM-only static GitHub Pages checker.

### Changed & Fixed
- **High-Zoom Continuous Loading Fix**: Separated base `1x` `LruCache` from a single-entry `activeZoomedPage` slot (`<= 2400px`, `<= 20 MB`), quantized zoom buckets (`1.0x`/`2.0x`/`2.8x`), `180ms` debounce, stale-while-revalidate display, and removed manual `recycle()` in `entryRemoved`.
- **Side-Mounted Fingerprint Fix**: Unified `BIOMETRIC_STRONG or BIOMETRIC_WEAK`, unwrapped `ContextWrapper` to `FragmentActivity`, waited for `RESUMED` + `isWindowFocused` before auto-prompting, and added clear error hints and retry UI.
- **Performance & Memory**: Moved `PDFBoxResourceLoader.init` onto `Dispatchers.IO`, converted opaque viewer base pages and cached thumbnails to `RGB_565` (50% lower resident bitmap RAM, ~2× cache capacity), added current-page render priority with `±2` off-screen cancellation and `120ms` adjacent prefetch, handled `TRIM_MEMORY_RUNNING_LOW`/`CRITICAL` cleanly alongside `UI_HIDDEN`/`BACKGROUND`, replaced `OrganizePagesViewModel`'s unbounded thumbnail map with a bounded `LruCache`, added `localeFilters += "en"` and `DebugProbesKt.bin` packaging exclude, Compose list `key`/`contentType`/`derivedStateOf` optimizations, and resolved all `UseKtx` Lint hints.
- **Update Checker (`docs/update.html`)**: Added explicit HTTP `404` missing-release handling and updated fallback links to `https://github.com/RishavK1811/OmniPDF/releases`.
- **PDF to Images**: Added optional password support and viewer overflow-menu pre-selection.
- **Icon Deprecations**: Replaced deprecated `Icons.Outlined.ManageSearch` with `Icons.AutoMirrored.Outlined.ManageSearch`.

## [1.2.0] — 2026-12-18

### Added
- **True Offline Privacy Redaction (`PdfRedactionEngine`)**:
  - Selective irreversible flattening of redacted pages (`~210 DPI`, capped at `2400px`) using Android `PdfRenderer` with safe PDFBox `PDFRenderer` fallback, opaque black boxes with `2px` safety margin, and zero carried-over text streams, annotations, links, or form fields.
  - Untouched pages are imported intact to keep vector text sharp and searchable.
  - Optional hidden metadata scrubbing (`PDDocumentInformation` + XMP catalog removal) checked by default, exporting `OmniPDF_Redacted_<timestamp>.pdf` via `MediaStore`.
  - Accessible from both the viewer overflow menu (**Redact Sensitive Info**) and the **Redact PDF** tool card in **Tools → Security**.
- **Bookmarks, Embedded TOC & Fast Navigation (`PdfOutlineEngine`, `BookmarkDao`, `PdfAllDatabase` v2)**:
  - Embedded Table of Contents extraction (`Chapters` tab) with depth indentation, 1-based page numbers, cycle detection (`COSBase` + item identity), `maxDepth = 6`, and `maxNodes = 2000`.
  - Persistent per-document bookmarks stored in Room (`bookmarks` table with unique `(documentKey, pageIndex)` index) via non-destructive `Migration(1, 2)`, preserving all existing `recent_files` rows.
  - 1-tap bookmark toggle in the viewer top bar, rename/delete controls, draggable Page Scrubber with floating `"Page X / N"` badge, and tappable numeric **Go to Page** dialog.
- **Offline Text Search & Privacy-Safe Clipboard (`PdfTextSearchEngine`, `SecureClipboardHelper`)**:
  - Cancellable `Dispatchers.Default` search (`250ms` debounce) using `PDFTextStripper` + display-adjusted `TextPosition` bounding boxes, live match count, Prev/Next auto-scroll, and zoom-accurate highlight overlays.
  - Per-page text extraction sheet (`SelectionContainer` + **Copy Full Page** + scanned-page notice).
  - `ClipDescription.EXTRA_IS_SENSITIVE` on Android 13+ and optional 45-second clipboard auto-clear (with in-memory SHA-256 hash verification before clearing), configurable in **Settings → App Security**.
- **New Launcher Icon**: Circular curled-page OmniPDF logo across `mdpi`–`xxxhdpi` adaptive foreground, legacy square, round, and Android 13+ monochrome layers, plus `docs/assets/omnipdf-logo.png`.

### Changed
- **Viewer Reading & Zoom UX**:
  - Night Mode toggle now themes only viewer chrome and canvas backdrop/gutters—PDF pages always remain un-inverted on white paper.
  - Expanded pinch-to-zoom range to `1.0x`–`5.0x` with centroid focal-point zooming, `240ms` animated `2.5x` double-tap zoom (resetting to `1.0x` above `1.1x`), touch-slop separation from vertical list scrolling, and debounced high-resolution page re-rendering with safe delayed bitmap recycling.

## [1.1.0] — 2026-12-18

### Added
- **In-Viewer Offline PDF Annotation Suite (`PdfAnnotationEngine`)**:
  - **Paint (Pen)** with quadratic Bezier smoothing (`1dp`–`20dp`), **Highlighter** (`10dp`–`36dp`, `0.35f` alpha, butt cap), **Add Text** (`10sp`–`36sp`, multiline, draggable & editable), **Eraser**, and Undo/Redo history.
  - Quick preset swatches and an expandable **Full HSV Colour Picker** (2D Saturation/Value box, Hue slider, and live Hex editor).
  - Normalized (`0f..1f`) coordinate mapping across `0°`/`90°`/`180°`/`270°` rotations and `CropBox`/`MediaBox` offsets, exporting `OmniPDF_Edited_<timestamp>.pdf` via `MediaStore`.

## [1.0.0] — 2026-12-18

### Added
- Initial hardened offline release of **OmniPDF** (`com.rishav.omnipdf`, `minSdk = 29`, `targetSdk = 35`), rebranded from PDFAll-RK.
- Full offline PDF toolkit: Images to PDF, PDF to Images, Merge, Split, Organize Pages, Compress, Watermark & Page Numbers, AES-256 Lock/Unlock, and Metadata Cleaner.
- Zero-delay App Lock (`PBKDF2WithHmacSHA256`, `BiometricPrompt`, `FLAG_SECURE`), `allowBackup="false"`, `usesCleartextTraffic="false"`, R8 minification & log stripping, and zero network/storage permissions.
