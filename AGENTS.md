# AGENTS.md — Workspace Engineering & Device Safety Rules

All AI agents and contributors working in this repository MUST enforce the **Banking-Safe Mobile Engineering Standard** defined here and in [DEVICE_SAFETY_POLICY.md](DEVICE_SAFETY_POLICY.md).

---

## 1. Banking-Safe Mobile Safety Policy (Mandatory Rules)

1. **BANNED-by-Default Permissions, Services & System Hacks**
   - NEVER add or ship any of the following in any Android app in this repository unless the user explicitly acknowledges the banking-app risk in advance:
     - `BIND_ACCESSIBILITY_SERVICE` / `AccessibilityService` / `accessibility_service_config.xml`
     - `SYSTEM_ALERT_WINDOW`
     - `BIND_DEVICE_ADMIN`
     - `REQUEST_INSTALL_PACKAGES`
     - `PACKAGE_USAGE_STATS`
     - `WRITE_SETTINGS`
     - `QUERY_ALL_PACKAGES`
     - `READ_SMS` / `RECEIVE_SMS`
     - `BIND_NOTIFICATION_LISTENER_SERVICE`
     - `BIND_VPN_SERVICE`
     - Root / `su` / instrumentation hooks or persistent USB/Wireless Debugging (ADB) hacks.

2. **Release-Signed, Non-Debuggable APKs Only**
   - NEVER ship `android:debuggable="true"` or debug-signed APKs (`app-debug.apk`) as a user deliverable.
   - `youtube-android-app/app/src/main/AndroidManifest.xml` MUST:
     - Request ONLY `android.permission.INTERNET`.
     - Set `android:allowBackup="false"` and `android:usesCleartextTraffic="false"`.
     - Declare ZERO services and NEVER set `android:debuggable="true"`.
   - `youtube-android-app/app/build.gradle.kts` MUST:
     - Configure a `signingConfigs` `release` block.
     - Set `isDebuggable = false` and `isMinifyEnabled = true` in `buildTypes.release`.

3. **Allowed Sandboxed Patterns & Zero-Sideload First**
   - Always recommend zero-sideload native OS options (such as **Android Private DNS** or browser/PWA) first whenever feasible.
   - When shipping an Android app (e.g., ShieldPulse YT v2.0.0), keep all filtering strictly inside the app's own sandboxed `WebView` (`allowFileAccess = false`, `allowContentAccess = false`, `MIXED_CONTENT_NEVER_ALLOW`, strict URL validation).
   - Clearly warn users about sideloading implications on banking devices.

4. **Protect User OS Security Controls**
   - NEVER instruct users to permanently disable **Samsung Auto Blocker** or **Google Play Protect**, or to leave **Developer Options / USB Debugging / Wireless Debugging** turned on.
   - If a user temporarily pauses Auto Blocker to install a verified release-signed APK, always instruct them to turn it right back ON immediately afterward.
   - Keep **User Device Recovery Steps** clearly documented (see `DEVICE_SAFETY_POLICY.md` Section 5).

5. **Zero Anti-Fraud Evasion**
   - NEVER write code, scripts, or instructions designed to evade, spoof, hide from, or bypass banking anti-fraud checks, RASP SDKs, Samsung Knox, Google Play Protect, or Play Integrity checks.

---

## 2. Required Verification Before Handoff or Release

Before finalizing any change to Android source, Gradle config, CI workflows, install guides, or packaging scripts:

1. Run the automated Device Safety Gate:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\tests\verify-device-safety.ps1
   ```
   It MUST exit `0` with 100% passing checks.
2. Confirm `.github/workflows/build-youtube-apk.yml` executes:
   - Pre-build manifest & Gradle safety audit
   - `./gradlew test assembleRelease`
   - Post-build compiled APK verification (`apksigner verify` and `aapt2` check confirming `INTERNET`-only permissions and `debuggable=false`)
3. Run project QA suites (`tests\verify-youtube.ps1` and `tests\verify.ps1`) and ensure no legacy AccessibilityService files (`YouTubeAdBlockerService.kt`, `accessibility_service_config.xml`) remain anywhere in `youtube-android-app/` or synced git mirrors.

---

## 3. Quick User Device Recovery Reference

If a banking app flagged a phone after an older v1.0.0 / debug / Accessibility build:
1. Disable any third-party Accessibility service and uninstall the old v1.0.0 / debug APK.
2. Turn **OFF** Developer Options, USB Debugging, and Wireless Debugging.
3. Turn **ON** Samsung Auto Blocker and Google Play Protect (run a Play Protect scan).
4. Reboot the phone and reopen the banking app.

See [DEVICE_SAFETY_POLICY.md](DEVICE_SAFETY_POLICY.md) for the complete policy and rationale.
