# HVAC Voice Invoice & Reports (v2 test build)

Speak one job note → get an **Estimate**, an **Invoice** and a **Service
Report** PDF. Built only for US HVAC technicians. No account, no backend,
everything stored on the phone.

- applicationId: `com.hvacvoice.reports`
- versionCode 2, versionName 1.1
- Kotlin native, framework widgets only, zero third-party dependencies
- Speech: Android `SpeechRecognizer` (en-US) with type-instead fallback and
  a built-in sample job for testing without speaking
- Parser: on-device HVAC vocabulary rules (`HvacParser.java`, unit-tested)
- PDFs: generated on-device (`PdfDocument`), shared via the Android
  share sheet (text / email / WhatsApp)
- v2: continuous voice listening until Done (no 3-5s cutoff), in-app PDF
  preview, distinct Estimate PDF, sample job never counts/duplicates,
  Ready status, sticky totals/save/send bars, add-your-own rates, business
  logo on PDFs, splash screen, polished bottom navigation, Light/Dark mode
  (PDFs stay light).
- Free tier: 5 completed document sets per month; empty/deleted drafts
  never count. Pro screen shows $19.99/month or $149/year; this test
  build has a clearly labelled test unlock (Play Billing comes later).

## Build

GitHub Actions workflow: `.github/workflows/build-apk.yml`.
Line 13 holds the project ZIP download link — replace only that link for
each new version, commit, then Actions → Run workflow → download the
`hvac-voice-invoice-reports-apk` artifact.

Toolchain (same proven setup as the font app): JDK 17, Gradle 8.14.5
(wrapper), AGP 8.13.2, Kotlin 2.2.21, compileSdk/targetSdk 36, minSdk 26.

## Signing

If the repo has `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and
`KEY_PASSWORD` secrets, builds are signed with that permanent key and
updates install over the old app. Without secrets the build falls back
to the default debug key; debug-signed builds from different runs may
need uninstall/reinstall (which resets app data).
