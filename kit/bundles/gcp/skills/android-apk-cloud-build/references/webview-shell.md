# The WebView shell and its notifications

A Kotlin app with framework APIs only (no AndroidX: nothing to resolve but the Android Gradle
Plugin and Kotlin), `minSdk 26`, `targetSdk 35`, about ten files.

## Files

| File | Job |
|---|---|
| `MainActivity.kt` | Full-screen WebView on the server origin; insets; uploads, downloads, back, outside links, offline page, JS bridge, launcher shortcuts, deep links from notifications |
| `SettingsActivity.kt` | Server origin, notifications on or off, permission, battery exemption, test notification, "check for update", version |
| `NotifyService.kt` | Foreground service that long-polls the server and posts notifications |
| `Notifier.kt` | Channels and every notification the app posts |
| `NotifyProtocol.kt` | Pure parsing and decisions (JVM-tested): answer parsing, URLs, back-off, ids, titles, version and digest checks |
| `Http.kt` | Blocking GET with timeouts, size cap and a cancel that works before the connection exists |
| `Prefs.kt` | SharedPreferences: server, switch, cursor (`since`, `epoch`), last contact |
| `BootReceiver.kt` | Starts the service after boot and after an app update; clears stale update notices |
| `Updater.kt` | In-app update (`in-app-update.md`) |

## MainActivity checklist

- **Server origin** baked in at build time (`-PserverUrl=https://host:port`, validated in
  Gradle against `^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$`) and editable in Settings.
  `usesCleartextTraffic="false"`.
- **Edge-to-edge**: on API 30+ call `window.setDecorFitsSystemWindows(false)` and pad the
  root view with `systemBars() | ime() | displayCutout()` insets, returning
  `WindowInsets.CONSUMED`. Set light or dark bar icons from the night mode with
  `insetsController.setSystemBarsAppearance`. Add `uiMode` to `configChanges` and redo
  them in `onConfigurationChanged`.
- **WebView settings**: JavaScript and DOM storage on, `mediaPlaybackRequiresUserGesture`
  off (audio summaries), file and content access off, a user agent suffix
  `MyAppAndroid/<versionName>` (the web UI reads it to know it runs in the app).
- **Navigation**: `shouldOverrideUrlLoading` keeps same-origin URLs (compare scheme, host
  and effective port) and opens everything else with `ACTION_VIEW` (mail, phone, other sites).
- **Uploads**: `onShowFileChooser` + `params.createIntent()` + `startActivityForResult`,
  answered in `onActivityResult` with `FileChooserParams.parseResult`.
- **Downloads**: `setDownloadListener` -> `DownloadManager` for same-origin URLs.
- **Back**: `onBackPressed` goes back in the WebView history first (`targetSdk 35` without
  `enableOnBackInvokedCallback` still calls it).
- **Offline page**: on a main-frame `onReceivedError`, load a small inline HTML page
  ("can't reach the server", Retry, Settings) with `loadDataWithBaseURL(null, ...)`.
- **JS bridge** (`addJavascriptInterface(Bridge(), "MyAppAndroid")`): only harmless methods:
  `retry()`, `openSettings()`, `version()`, `versionCode()`, `installUpdate()`. Every page
  of the origin can call them, so none takes arbitrary input.
- **Deep links**: notifications open the activity with an extra like `#/chat/<id>`;
  `launchMode="singleTask"`; in `onNewIntent` set `location.hash` with
  `evaluateJavascript("location.hash = ${JSONObject.quote(link)}")` when the page is loaded.
- **Shortcuts**: dynamic ones from code (`ShortcutManager.dynamicShortcuts`), so the
  application id is not hardcoded in XML.
- **Icons**: convert the favicon SVG to VectorDrawables by hand: an adaptive foreground
  scaled into the 66 dp safe zone (a `<group>` with scale and translate), a solid background,
  a `<monochrome>` layer (themed icons) and a white notification silhouette with the inner
  shapes cut out (`fillType="evenOdd"`). Only `mipmap-anydpi-v26` is needed at `minSdk 26`.

## Notifications without Firebase

### Server protocol

`GET /api/notify?since=<seq>&epoch=<id>&wait=<s>` answers
`{epoch, seq, items: [...newer than since], pending: [every notifiable ref]}`.

- **Sequence numbers are the server's**, given when a ref is first seen or its time moves
  forward. Message timestamps are not a cursor: a source that syncs late (mail) delivers
  items older than the last chat and would never be announced.
- **Baseline**: the very first observation (and a lost state file) gives everything sequence
  0, so a new phone or a reset never floods. A client whose `epoch` differs, or whose
  `since` is above `seq`, gets no items and takes the current `seq` as its baseline.
- Keep a ref's entry for some days after it leaves the list, so marking something unread
  again does not ring twice. Persist the state atomically.
- **Long poll**: hold the answer up to ~55 s, checking every 2 s, and answer early when
  there is something new **or the pending set changed** (the phone cancels notifications of
  items that left). Stop on the client's `close`, cap concurrent waiters, and memoise the
  list on the identity of all its inputs (snapshots, marks, filters) plus a minute.
- Build the list from **every** pending item, not from a UI list capped per section.
- Announce one item per conversation (an activity entry about a chat already listed is
  the same message).
- Serve the APK (`GET /api/app/android.apk`, `application/vnd.android.package-archive`) and
  its metadata (`GET /api/app/android`: version code, name, SHA-256, size), both validated
  field by field.

### NotifyService

- `startForeground` in `onCreate`, type `specialUse` on API 34+ with a
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property in the manifest. A silent `IMPORTANCE_MIN`
  channel for the ongoing notification ("connected · 10:42").
- Loop on a worker thread: poll with a read timeout longer than the server's wait; on error
  back off 5 s doubling to 5 min; never poll faster than every 2 s whatever the server does.
- **Deliberate stops are not failures**: keep a generation counter; `interrupt()` increments
  it, cancels the call in flight and wakes the loop. A poll whose generation changed while it
  ran is dropped without counting a failure. (A boolean flag either lost the interrupt or
  dropped the next good answer.)
- **Network changes**: `registerDefaultNetworkCallback`; interrupt on `onLost`, and on
  `onAvailable` when the network differs from the last one (Wi-Fi to mobile arrives without
  a loss under a VPN).
- **Cancel before connect**: `HttpURLConnection.disconnect()` does nothing before the
  connection exists; keep a `cancelled` flag, `connect()` explicitly, then check it again.
- After each answer: post the new items (oldest first, photo fetched with a short timeout),
  cancel the notifications whose ref is no longer pending (read on another device), keep a
  group summary when two or more are shown. Find what is on screen with
  `activeNotifications` and an extra on each notification, not a stored set.
- Ask for `POST_NOTIFICATIONS` on API 33+ and for the battery exemption
  (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, permission declared) from Settings:
  without it Doze suspends the network and notifications arrive late.
- Start it from the activity, from `BOOT_COMPLETED` and from `MY_PACKAGE_REPLACED` (both
  allowed to start a `specialUse` service on Android 15). A start from the background can
  throw on Android 12+: catch and let the app start it when opened.
- When the owner turns notifications off, also cancel the item notifications, including
  when the service never ran.

### Channels

Messages `IMPORTANCE_HIGH`, mail `DEFAULT`, connection `MIN`, updates `LOW`. Give each
kind of app notification its own id (service, summary, "new version", "tap to install") so
one never replaces another.
