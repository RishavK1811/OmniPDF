cat << 'EOF' > README.md
# PDFAll-RK

<p align="left">
  <img src="https://img.shields.io/badge/Platform-Android-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Language-Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Privacy-100%25%20Offline-FF453A?style=flat-square" alt="100% Offline" />
  <img src="https://img.shields.io/badge/Release-v1.0.0-111113?style=flat-square" alt="Release v1.0.0" />
</p>

**PDFAll-RK** is a 100% offline, security-hardened Android PDF utility built with Kotlin and Jetpack Compose. It requires **zero internet permissions**, processes every document locally on-device, and pairs a minimalist Matte Dark / Crisp Paper Light interface with instant PIN + Biometric App Lock.

---

## Download

Grab the latest signed release APK directly from the [GitHub Releases](https://github.com/RishavK1811/PDFAll-RK/releases/latest) page.

- **Package ID:** `com.offlinepdf.app`
- **Signing Certificate SHA-256:**  
  `D5:95:EB:DA:10:07:8E:04:1E:4B:31:E7:FD:FF:84:54:DC:FD:F9:47:A8:4C:FE:EE:7D:F1:4F:2D:A1:52:9E:78`

---

## Key Features

### Document Reader & Management
- **Distraction-Free PDF Viewer:** Smooth vertical rendering powered by Android's native `PdfRenderer`, floating page scrubber, and **Night / Invert Mode**.
- **Document-First `Files` Tab:** Instant search across recent files, quick action strip, and native bottom-sheet actions (`Open`, `Share`, `Remove`).
- **System Integration:** Native **Open With** (`ACTION_VIEW`) and **Share to PDFAll-RK** (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) support from WhatsApp, File Managers, and Gallery.

### Complete Offline PDF Toolkit (`Tools` Tab)
- **Convert:** Images to PDF (custom margins & page sizes) and PDF to Images (JPG/PNG).
- **Organize:** Merge multiple PDFs, Split PDF by ranges or individual pages, and visually Organize / Rotate / Reorder pages.
- **Optimize & Edit:** Multi-level PDF Compression, Text Watermarks, and Page Numbers.
- **PDF Security:** AES-256 PDF Password Protection (Lock), Unlock PDF, and Metadata Cleaner.

### Instant Zero-Delay App Lock
- Choose between **PIN Only**, **Fingerprint Only**, or **PIN + Fingerprint**.
- Locks immediately (`0ms` delay) when backgrounded or closed, with smart exemptions for SAF file pickers and system share sheets.
- Automatic `FLAG_SECURE` window protection to block screenshots and hide previews in Android Recents when locked.

---

## Security & Privacy Architecture

- **Zero Network Access:** No `INTERNET` or `ACCESS_NETWORK_STATE` permissions in the merged manifest.
- **Strong Cryptography:** PINs are hashed using `PBKDF2WithHmacSHA256` (120,000 iterations + 16-byte `SecureRandom` salt) with constant-time verification (`MessageDigest.isEqual`) and persisted brute-force rate limiting (30s cooldown after 5 failed attempts).
- **Backup & Extraction Hardening:** `android:allowBackup="false"` with explicit `data_extraction_rules.xml` and `backup_rules.xml` excluding Room DB and DataStore preferences.
- **Defensive Input Parsing:** Filename sanitization, canonical path traversal guards, `%PDF-` magic header validation, decompression bomb guards (`>25,000px` rejection), and 1,000-page DoS caps.
- **Hardened Release Build:** R8 code shrinking, resource shrinking, `isDebuggable = false`, and release log stripping.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language & UI | Kotlin, Jetpack Compose, Material 3 (Matte Dark & Paper Light) |
| Architecture | Clean Architecture, MVVM, Hilt DI, Kotlin Coroutines & Flow |
| PDF Processing | `PDFBox-Android`, Android Native `PdfRenderer` |
| Persistence | Room Database (Recents), Jetpack DataStore (App Lock & Theme) |
| Security | `androidx.biometric`, PBKDF2-HMAC-SHA256, AES-256 PDF Encryption |
| Testing | 92 JVM Unit Tests (Engines, Security Hardening, App Lock, UseCases) |

---

## Build from Source

```bash
# Clone the repository
git clone [https://github.com/RishavK1811/PDFAll-RK.git](https://github.com/RishavK1811/PDFAll-RK.git)
cd PDFAll-RK

# Run all 92 unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
