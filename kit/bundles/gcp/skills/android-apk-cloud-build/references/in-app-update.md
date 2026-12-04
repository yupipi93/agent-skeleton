# In-app update, offering the app, and showing the version

The server publishes the APK (`GET /api/app/android.apk`) and its metadata
(`GET /api/app/android`: version code, name, SHA-256, size). The app installs newer builds
itself; a phone browser is offered the app; every surface shows which release is running.

## The updater (`assets/Updater.kt`)

1. Started only from the foreground: a button in the web UI (through the JS bridge
   `installUpdate()`), the native settings screen, or a tap on the "new version" notification
   (which opens the activity with an `ACTION_UPDATE` intent; never start an install from the
   background service).
2. Fetch the metadata first and stop unless `versionCode > BuildConfig.VERSION_CODE`
   ("you already have the latest").
3. Download with the app's own HTTP stack (the one that already reaches the server, also over
   a VPN or tailnet) with a size cap; check it starts with `PK` and matches the published
   size and SHA-256.
4. `PackageInstaller.createSession(MODE_FULL_INSTALL)` with `setAppPackageName`, write the
   bytes, `fsync`, and `commit` with a `PendingIntent.getBroadcast` to an **explicit,
   non-exported** receiver, `FLAG_MUTABLE` on API 31+ (the installer adds its status
   extras). Abandon the session if anything fails before the commit.
5. In the receiver: `STATUS_PENDING_USER_ACTION` -> start the confirmation intent
   (`EXTRA_INTENT`, `getParcelableExtra(..., Intent::class.java)` on API 33+) **and** post it
   as a notification ("tap to install"): Android 10+ silently blocks activity starts from
   the background when the owner switched app during the download.
6. Declare `REQUEST_INSTALL_PACKAGES`; the first time, the system confirmation leads the
   owner to "allow installs from this app".

### Gotchas found by audits

- **Same build offered again from Recents**: the update intent stays the task's base intent
  and a reopen from Recents or a restored process replays it. Act on it only when
  `savedInstanceState == null` and `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` is not set, and keep
  the "strictly newer" check in the updater itself.
- **One update at a time**: keep a busy state from the start until the installer's final
  answer, with a cap (a few minutes) that restarts at the commit (a slow download must not
  eat it). Remember the active session id and ignore answers for older sessions
  (`EXTRA_SESSION_ID`), or a late cancel of an old dialog clears the new one.
- Give "new version" and "tap to install" different notification ids and do not post
  "new version" while an install waits for its confirmation. Clear both in the
  `MY_PACKAGE_REPLACED` receiver.
- Hex digests: `"%02x".format(byte)` is unsigned for negative bytes; still test against a
  known vector (`sha256("abc") = ba7816bf...15ad`), not against the same formatter.
- An app built before the updater existed cannot install itself: its "update" just
  downloads the file (the WebView download listener). Say so in the UI for that version and
  give the owner the direct link once.

## Offering the app (web side)

- Tell the app from its user agent suffix (`MyAppAndroid/1.<code> ...`), with the bridge's
  `versionCode()` winning when present (an older app lacks it).
- Inside the app: offer the update only when the published code is higher.
- In an Android browser (`/Android/i`, not the app): offer "Download the app" (the APK URL).
  Nothing on iPhone or desktop.
- A banner over the views, dismissible per build (store the dismissed version code; a newer
  build shows it again), plus a section in Settings with installed and published versions and
  a "check now" button.

## Showing the release

- Web: bake the release and commit in at build time (`define` in the bundler config),
  computed from the project's release table (highest row of the "Releases" table, starting
  the scan **after** the heading line) and `git rev-parse --short HEAD`; show
  "Release 42 (abc1234)" in Settings > About and under every settings tab. A public snapshot
  without the release table shows the commit only.
- APK: put the release in the version name (`1.<count> R<release> (<sha>)`).
- Settings with many sections: tabs (`role="tablist"`, arrows, Home and End, one
  `tabpanel` per tab). **Keep every panel mounted and `hidden`**: rendering only the active
  tab dropped edits in progress (a signature, a half-filled form) on a tab switch. Make the
  dialog's focus trap skip controls disabled through their `fieldset` (`el.matches(':disabled')`).
