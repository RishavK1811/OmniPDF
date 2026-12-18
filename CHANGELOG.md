# Changelog

All notable changes to **OmniPDF** are documented in this file.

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
