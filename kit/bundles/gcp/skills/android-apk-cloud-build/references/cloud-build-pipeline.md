# Cloud Build pipeline for an Android APK

Nothing compiles on the laptop. A script uploads only the `android/` folder to Cloud Build,
which runs the unit tests, builds and signs the release APK in a cached builder image, and
copies the APK plus a `build.json` to a bucket; the script downloads both, checks them and
publishes them where the server serves them.

## Pieces

| Piece | Where | Notes |
|---|---|---|
| Builder image | Artifact Registry, tag = first 12 hex of the Dockerfile's SHA-256 | Built once per Dockerfile change (~1 min); `assets/builder.Dockerfile` |
| Pipeline | `android/cloudbuild.yaml` | `assets/cloudbuild.yaml`; one step, `E2_HIGHCPU_8`, ~1.5 min |
| Signing key | Secret Manager: `<app>-android-keystore` (base64 PKCS12) and `<app>-android-keystore-password` | Created once by a `bootstrap` command; local `0600` copy |
| Sources | `gs://<bucket>/<folder>/source/` | Staging dir in an allowed region |
| Outputs | `gs://<bucket>/<folder>/builds/<code>-<sha>/app.apk`, `build.json` | Cloud Build `artifacts.objects` |
| Published | `<state dir>/android/app.apk` + `latest.json` | What the server serves |

## Builder image

- Base `eclipse-temurin:17-jdk-jammy`, Android command-line tools, `platforms;android-35`,
  `build-tools;35.0.0`, and a plain Gradle distribution (no wrapper jar to commit). Check the
  Gradle zip against its published `.sha256`.
- Pin versions that are known to work together: Gradle 8.11.x, Android Gradle Plugin 8.7.x,
  Kotlin 2.0.x, JDK 17.
- Build it with `gcloud builds submit <dir> --tag <image> --gcs-source-staging-dir ...`; the
  build script checks `gcloud artifacts docker images describe <image>` first and only
  builds when the tag is missing.

## The pipeline step

```bash
umask 077
printf '%s' "$$KEYSTORE_B64" | base64 -d > /tmp/release.p12   # secretEnv, never echoed
unset KEYSTORE_B64
export KEYSTORE_FILE=/tmp/release.p12
gradle --no-daemon --console=plain \
  -PversionCode="$$VERSION_CODE" -PversionName="$$VERSION_NAME" \
  -PserverUrl="$$SERVER_URL" -PappId="$$APP_ID" \
  testReleaseUnitTest assembleRelease
rm -f /tmp/release.p12
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk | grep '^Signer #1 certificate'
```

- In `cloudbuild.yaml`, every shell `$` is `$$`; Cloud Build substitutes `${_NAME}` and
  fails on unknown `$NAME`.
- Pass substitutions with `--substitutions=^~^_A=1~_B=x y`: the `^~^` prefix changes the
  separator so a value may contain commas. Refuse values with `~` or a newline.
- The signing config reads the key from environment variables in `app/build.gradle.kts`;
  without them (a local try) fall back to the debug key so the build still works.
- Run the JVM unit tests in the same step: `testReleaseUnitTest`. Use
  `testImplementation("org.json:json:<version>")` so `org.json` is real in tests (the
  `android.jar` copy is a stub), and `unitTests.isReturnDefaultValues = true`.
- Do not set `logging: GCS_ONLY` without a logs bucket; the default works with
  `gcloud builds submit` streaming.

## Signing key bootstrap

```bash
openssl req -x509 -newkey rsa:3072 -sha256 -days 10950 -nodes \
  -subj "/CN=My App Android" -keyout key.pem -out cert.pem
KEY_PASSWORD="$(python3 -c 'import secrets;print(secrets.token_urlsafe(32))')" \
  openssl pkcs12 -export -name app -inkey key.pem -in cert.pem -out release.p12 \
  -passout env:KEY_PASSWORD
```

- No JDK needed: OpenSSL 3 PKCS12 (AES-256, PBKDF2) is read by JDK 17 and `apksigner`.
  Same password for store and key; the alias is the `-name`.
- Never pass the password on a command line: `-passout env:` for OpenSSL, `--data-file` from
  a `0600` temp file for `gcloud secrets create`.
- Order: write the local `0600` copy (key and password) **before** creating the secrets, so
  a half-failed bootstrap never loses the password.
- Grant `roles/secretmanager.secretAccessor` **on the two secrets only** to the service
  account that runs the builds. `gcloud builds submit` without `--service-account` uses the
  project's default (often the Compute Engine default service account): check with
  `gcloud builds list --format='value(serviceAccount)'`.
- Make `bootstrap` a preview by default and act only with `--yes`.

## Build script (any language; the reference was Python stdlib)

1. Read settings (project, region, bucket folder, account, app id, server URL) from the
   tool's settings file; refuse to run with a clear list of what is missing.
2. Pin the account on every call: `gcloud --project=... --account=...`.
3. Export the folder to build from **HEAD** (`git archive HEAD android`), not the working
   tree, unless asked (`--worktree`); that is what was committed and reviewed.
4. Version: `versionCode` = commit count of HEAD (grows with every merge to main);
   `versionName` = `1.<count> R<release> (<short sha>)`, the release read from the
   project's release table. Keep it within `[\w .:+()-]`, 64 chars: the server and the
   app's user-agent parsing rely on it.
5. Ensure the builder image, submit, download the outputs, then **publish**: compare the
   APK's SHA-256 and size with `build.json`, check it starts with `PK`, and move both files
   into place atomically (`0600`, temp file + rename).
6. Print the install URL.

## Gotchas

- `gcloud builds submit` fails with HTTP 412 `gcp.resourceLocations` in EU-restricted
  organisations: always `--gcs-source-staging-dir gs://<bucket in the allowed region>/...`.
- Secrets with automatic replication violate the same policy: `--replication-policy=user-managed
  --locations=<region>`.
- A private-data scanner that compares tracked files with your own settings flags examples
  that equal them (your region, your bucket folder name, a real commit id in a test). Use
  other examples (`us-central1`, `gs://my-build-bucket/apk`, `abc1234`) and, for your real
  folder, a name that appears nowhere in the code.
- The first `assembleRelease` downloads AGP and Kotlin (about a minute); nothing to cache
  for a 2-minute build.
- `lintVitalRelease` runs inside `assembleRelease`; framework-only code with the usual
  `Build.VERSION.SDK_INT` guards passed it on the first try.
