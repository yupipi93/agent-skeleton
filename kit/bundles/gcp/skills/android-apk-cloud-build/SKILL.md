---
name: android-apk-cloud-build
description: "Ship an existing web tool as a native-feeling Android APK: WebView shell, notifications without Firebase, touch gestures, in-app updates, built and signed in Cloud Build (nothing compiles locally). Use when asked for an APK, an Android app of a web tool, mobile gestures or app self-update."
---

# Android APK from a web tool, built in Cloud Build

Wrap a web tool you already run (local behind a tailnet, or on Cloud Run) in a small Kotlin
Android app that feels native, notifies, updates itself, and is compiled, tested and signed
in Google Cloud Build so the laptop never needs a JDK or the Android SDK. Everything here
comes from a real build that went through six audited releases; the gotchas are the bugs
those audits found.

## When to use

- "Make an APK / an Android app of <tool>", "que funcione como nativa", "con notificaciones".
- Add swipe actions, pull to refresh or page swipes to a web UI used on phones.
- Let an app update itself from your own server, or offer the APK to Android browsers.
- Set up (or debug) an Android build pipeline in Cloud Build.

## Decide the shape first

| Option | Pick it when | Catch |
|---|---|---|
| **WebView shell** (this skill) | The site is private (tailnet, VPN, IAP), you want your own notification service, settings and updater | You write ~1,000 lines of Kotlin |
| Trusted Web Activity (Bubblewrap) | The site is public and you can serve `/.well-known/assetlinks.json` | Chrome verifies Digital Asset Links **through Google's servers**: a private host fails and the app shows a URL bar |
| Installed PWA (WebAPK) | Push is optional | No custom service, no sideloaded updates, Web Push needs a public push path |

Notifications: Firebase (FCM) is reliable through Doze but needs a Firebase project and a
service account on the server. For a single owner on a private network, a **foreground
service that long-polls the server** works with no third party (see
`references/webview-shell.md`).

## Steps

1. **Server side.** Add a notification feed with server-side sequence numbers and a long poll,
   and two routes that serve the published APK and its metadata
   (`references/webview-shell.md`, "Server protocol").
2. **App.** Start from the shell in `references/webview-shell.md`: framework APIs only (no
   AndroidX), `minSdk 26`, `targetSdk 35`, adaptive icon drawn from the site's favicon SVG.
3. **Pipeline.** Copy `assets/builder.Dockerfile` and `assets/cloudbuild.yaml`; create the
   signing key once; build with a script that uploads only the app folder
   (`references/cloud-build-pipeline.md`).
4. **Gestures** in the web UI, not in Kotlin, so desktop touch screens get them too
   (`references/touch-gestures.md`).
5. **Self-update** through a PackageInstaller session (`references/in-app-update.md`,
   `assets/Updater.kt`).
6. **Verify** on the phone layout with headless Chrome and synthetic touch events before
   asking a human to install (`references/touch-gestures.md`, "Testing").
7. **Audit** each release with a fresh reviewer: every release of the reference build had at
   least one real finding (kit skill `backlog-release-audit`).

## Gotchas (the short list)

- **No local compile.** Do not install a JDK to "just check": push the build to Cloud Build;
  a full test + release build takes about 2 minutes on `E2_HIGHCPU_8`.
- **EU-only org policies**: `gcloud builds submit` stages sources in a `us` bucket by
  default and fails with 412 `gcp.resourceLocations`; pass `--gcs-source-staging-dir` in an
  allowed region. Secrets need `--replication-policy=user-managed --locations=<region>`.
- **Same key forever**: Android installs an update only if it is signed with the same key.
  Keep the PKCS12 in Secret Manager **and** a `0600` local copy; write the local copy before
  creating the secrets.
- **Edge-to-edge is forced** at `targetSdk 35` on Android 15: pad the root view with the
  system-bar, cutout and IME insets or the page hides under the bars.
- **Foreground service type**: `dataSync` is capped at 6 h a day on Android 15; use
  `specialUse` (sideloaded apps need no Play justification) and ask for the battery
  exemption, or Doze cuts the long poll.
- **Notifications from the full list**: compute them from every pending item, never from a
  UI list capped at N per section (items past the cap were never announced).
- **Swipe rows without `setPointerCapture`**: touch pointers are captured implicitly by the
  element they went down on; an explicit capture hid the moves from the long-press menu,
  which then opened during slow swipes.
- **Callback refs for gesture hooks**: on phones the list unmounts while an item is open;
  listeners bound through a `useRef` + `useEffect([ref])` stay on the dead node.
- **Self-update re-runs from Recents**: the update intent stays the task's base intent;
  install only a strictly newer build and ignore `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`.
- **Your own settings leak**: example values that equal your real settings (region, bucket
  folder, commit ids) are personal data in a public repo; keep examples generic.

## References

| File | What |
|---|---|
| `references/cloud-build-pipeline.md` | Builder image, `cloudbuild.yaml`, signing key, build script, versioning, publishing |
| `references/webview-shell.md` | Kotlin shell, insets, uploads and downloads, offline page, JS bridge, notification service, server protocol |
| `references/touch-gestures.md` | Swipe rows, pull to refresh, page swipes, CSS, compact phone layout, testing with synthetic touches |
| `references/in-app-update.md` | PackageInstaller session, confirmation, background-launch limits, offering the app to browsers, release shown in the UI |
| `assets/builder.Dockerfile`, `assets/cloudbuild.yaml`, `assets/Updater.kt` | Templates to copy and rename |
