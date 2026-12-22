# Security Policy & Audit Summary

## Offline-First Architecture
- **Zero Network Permissions:** `android.permission.INTERNET` is absent from the merged manifest.
- **Zero Legacy Storage Permissions:** Uses Android Storage Access Framework (SAF) only.
- **Zero Trackers & Zero Exported Attack Surface:** `0/432` trackers; `0` exported Activities (except launcher `MainActivity`), Services, Receivers, or Providers.
- **APK Integrity:** Signed with APK Signature Scheme v3 (`minSdk 29`, `allowBackup="false"`, `usesCleartextTraffic="false"`).

## Security Verification Summary (v2.2.1)
- **Dependency CVE Scan (Trivy):** `0` vulnerabilities across 205 resolved dependencies (patched 12 transitive BouncyCastle CVEs by pinning `1.87`).
- **Source SAST (Semgrep & mobsfscan):** `0` real vulnerabilities across 119 Kotlin source files.
- **Secret Scanning (Gitleaks):** `0` leaked secrets across full Git history.
- **Dynamic & Fuzzing Pentest (ADB):** `0` Logcat secret leaks, `0` plaintext PIN/password files in sandbox, and `0` crashes/OOMs against JS, XXE, decompression bomb, and corrupted PDF payloads.
- **MobSF Triage:** `0` Manifest/Certificate warnings. Flagged `AES-CBC`/`AES-ECB`/`MD5`/`SHA-1` rules originate strictly inside third-party Apache PDFBox (`com.tom_roush.pdfbox`) as mandated by the ISO 32000 PDF standard.
