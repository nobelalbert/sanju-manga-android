# Device Safety Policy — Banking-Safe Mobile Engineering Standard

> **Core Principle:** No utility app or convenience tool may ever weaken a user's personal mobile device security posture or trigger banking app anti-fraud / device-compromise blocks.

This policy governs **ShieldPulse YT (v2.0.0+)** and all future mobile applications, build pipelines, documentation, and agent-assisted changes in this workspace.

---

## 1. Why Banking Apps Flag Certain Android Apps & Device Settings

Modern mobile banking apps rely on layered Runtime Application Self-Protection (RASP), Google **Play Integrity API**, and OEM security frameworks (such as **Samsung Knox / Auto Blocker**). They proactively lock accounts or block login when they detect signals commonly abused by Android banking trojans:

| Risk Signal | Why Banking Anti-Fraud Flags It |
|---|---|
| **`BIND_ACCESSIBILITY_SERVICE` (`AccessibilityService`)** | Grants global screen-content reading (`canRetrieveWindowContent`) and synthetic touch injection (`canPerformGestures`). Banking malware uses this to steal credentials, read 2FA codes, and click "Approve Transfer" automatically. Even a benign sideloaded app with an active Accessibility Service is routinely blocked by banking apps. |
| **Debug-Signed / `debuggable=true` APKs (`app-debug.apk`)** | Allows JDWP debugger attachment, runtime memory inspection, and signature mismatch with production release trust models. |
| **`allowBackup="true"` & `usesCleartextTraffic="true"`** | Permits unencrypted local backup extraction via ADB and unencrypted HTTP MITM interception. |
| **Developer Options / USB or Wireless Debugging (ADB)** | Signals an exposed debugging interface capable of sideloading, injecting input, or inspecting runtime state. |
| **Disabled Samsung Auto Blocker / Google Play Protect** | Indicates system-wide sideloading and malware-scanning defenses have been lowered. |
| **Overlay, Device Admin, SMS, Notification, Package-Query, or Local-VPN Privileges** | Commonly leveraged for tapjacking overlays (`SYSTEM_ALERT_WINDOW`), OTP theft (`READ_SMS` / `BIND_NOTIFICATION_LISTENER_SERVICE`), uninstall prevention (`BIND_DEVICE_ADMIN`), silent malware drops (`REQUEST_INSTALL_PACKAGES`), banking-app reconnaissance (`QUERY_ALL_PACKAGES`), or traffic interception (`BIND_VPN_SERVICE`). |

---

## 2. Banned-by-Default Permissions, Services & Capabilities

The following permissions, services, and system hacks are **BANNED by default** across all Android applications unless the user explicitly acknowledges the banking-app compromise risk in advance:

1. `android.permission.BIND_ACCESSIBILITY_SERVICE` / any `AccessibilityService` subclass or `accessibility_service_config.xml`
2. `android.permission.SYSTEM_ALERT_WINDOW` (draw-over-other-apps / overlays)
3. `android.permission.BIND_DEVICE_ADMIN` (Device Administrator)
4. `android.permission.REQUEST_INSTALL_PACKAGES` (install unknown apps / silent installer)
5. `android.permission.PACKAGE_USAGE_STATS` (app usage monitoring)
6. `android.permission.WRITE_SETTINGS` (modify global system settings)
7. `android.permission.QUERY_ALL_PACKAGES` (full installed-app enumeration)
8. `android.permission.READ_SMS` and `android.permission.RECEIVE_SMS` (SMS/OTP reading)
9. `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` (reading notifications across apps)
10. `android.permission.BIND_VPN_SERVICE` (system-wide local VPN interception)
11. Root / `su` / Magisk / Xposed / Frida / instrumentation frameworks
12. Persistent USB Debugging, Wireless Debugging (ADB), or PC-tethered ADB accessibility loops on a banking device

### Strict Anti-Evasion Rule
- **NEVER** attempt to evade, spoof, hide from, obfuscate against, or bypass banking anti-fraud SDKs, RASP checks, Samsung Knox, Google Play Protect, or Play Integrity checks.
- Banking safety is achieved exclusively through **legitimate, minimal-privilege, sandboxed engineering** — never through evasion.

---

## 3. Allowed Sandboxed & Banking-Safe Patterns

Always recommend and build in this priority order (safest first):

### Tier 1 — Zero-Sideload Native OS Options (Recommended First)
- **Android Private DNS (DNS-over-TLS):** Built directly into Android (`Settings > Connections > More connection settings > Private DNS`, e.g., `dns.adguard-dns.com`). Requires zero APK installation, zero sideloading, and zero elevated permissions.
- **Standard Browser / PWA:** Using a trusted Play Store browser or Progressive Web App with built-in content protections.

### Tier 2 — Sandboxed Release-Signed App (ShieldPulse YT v2.0.0 Architecture)
When a dedicated Android app is requested, it must remain strictly sandboxed inside its own process:
- **Minimal Manifest:** Request ONLY `android.permission.INTERNET` (zero services, zero overlays, zero accessibility, zero cross-app hooks).
- **Hardened `<application>` Flags:**
  - `android:allowBackup="false"`
  - `android:usesCleartextTraffic="false"`
  - Never declare `android:debuggable="true"`
- **Hardened In-App WebView:**
  - Request interception (`shouldInterceptRequest`) restricted to the app's own `WebView`.
  - Strict URL allowlisting / scheme blocking (reject `file://`, `content://`, `javascript:` navigation).
  - `allowFileAccess = false`, `allowContentAccess = false`, `mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW`.
- **Hardened Release Build (`app/build.gradle.kts`):**
  - `isDebuggable = false`
  - `isMinifyEnabled = true` (with ProGuard/R8 rules keeping required callbacks)
  - Dedicated `signingConfigs` `release` block — **never** ship `app-debug.apk` or debug-signed builds to a user's personal phone.
- **Sideloading Transparency:** Clearly warn users about sideloading implications on banking devices and instruct them to re-enable Samsung Auto Blocker immediately after installing any sideloaded release APK.

---

## 4. Mandatory Automated Safety Gates (Local & CI)

Every Android project in this workspace MUST pass automated safety verification before merge or release:

1. **Local Automated Audit:** Run `powershell -ExecutionPolicy Bypass -File .\tests\verify-device-safety.ps1` (exits `0` only on 100% pass). It audits:
   - `AndroidManifest.xml` validity, zero banned permissions/services, `allowBackup="false"`, `usesCleartextTraffic="false"`, and absence of `debuggable="true"`.
   - Complete absence of `accessibility_service_config.xml` and `YouTubeAdBlockerService.kt` (and any `AccessibilityService` implementation).
   - `app/build.gradle.kts` release buildType (`isDebuggable = false`, `isMinifyEnabled = true`, `signingConfigs` release block).
   - `.github/workflows/build-youtube-apk.yml` pre-build audit, `assembleRelease` build, and post-build `aapt2`/`apkanalyzer` APK inspection.
   - Presence of the Banking-Safe Mobile Safety Policy in `AGENTS.md`, `DEVICE_SAFETY_POLICY.md`, and `~/.gemini/config/GEMINI.md`.
2. **CI Pre-Build & Post-Build Compiled APK Audit:**
   - Pre-build manifest and Gradle checks fail fast before compiling.
   - Build runs `./gradlew test assembleRelease` (never shipping debug APKs).
   - Post-build verification runs `apksigner verify` and `aapt2 dump badging` / `xmltree` against the compiled `app-release.apk` to prove `application-debuggable` is absent and only `android.permission.INTERNET` is declared.

---

## 5. User Device Recovery Steps (If a Banking App Previously Flagged Your Phone)

If a banking app blocked access after installing an older Accessibility-based or debug-signed APK (such as v1.0.0), follow these steps to restore a clean device security state:

1. **Disable & Uninstall Legacy Apps:**
   - Open `Settings > Accessibility > Installed apps` and turn OFF any third-party Accessibility service (e.g., older ShieldPulse YT v1.0.0).
   - Uninstall the legacy `v1.0.0` / debug APK completely (`Settings > Apps > ShieldPulse YT > Uninstall`).
2. **Turn OFF Developer Options & Debugging:**
   - Open `Settings > Developer options` and disable **USB debugging** and **Wireless debugging**.
   - Toggle **Developer options** itself **OFF**.
3. **Re-Enable Built-In Security Protections:**
   - **Samsung devices:** Open `Settings > Security and privacy > Auto Blocker` and turn **Auto Blocker ON**.
   - **All Android devices:** Open **Google Play Store > Profile icon > Play Protect > Settings (gear)** and ensure **Scan apps with Play Protect** is **ON**, then run a manual scan.
4. **Reboot & Re-Open Your Banking App:**
   - Restart the phone so all cached Accessibility/ADB states clear cleanly.
   - Re-open your banking app (if the bank placed a temporary security hold, complete their in-app verification or contact bank support to confirm the device is clean).
5. **Going Forward:**
   - Prefer **Tier 1 (Android Private DNS)** with zero sideloading whenever possible.
   - If installing **ShieldPulse YT v2.0.0 (Banking-Safe Edition)**, turn **Samsung Auto Blocker back ON** immediately after installation completes.
