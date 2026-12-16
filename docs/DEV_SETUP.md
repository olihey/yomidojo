# Dev setup — Windows + IntelliJ IDEA Community → Android device

Android-only for now (no Mac — PLAN.md §12). This is the IDE-light path: IntelliJ IDEA
Community as the editor, the Android SDK installed separately via command-line tools.

## 1. JDK 17
AGP 8.7 / Kotlin 2.1 require **JDK 17** (not 21, not 11).
```
winget install EclipseAdoptium.Temurin.17.JDK
```
Set `JAVA_HOME` to the install dir; add `%JAVA_HOME%\bin` to `PATH`.

## 2. IntelliJ IDEA Community + plugins
```
winget install JetBrains.IntelliJIDEA.Community
```
Settings → Plugins → Marketplace → install **Android** and **Kotlin Multiplatform** → restart.

## 3. Android SDK (Community does not bundle it)
Download "Command line tools only" from https://developer.android.com/studio and unzip so the
path is exactly:
```
C:\Android\Sdk\cmdline-tools\latest\bin\sdkmanager.bat
```
(the `latest` nesting is mandatory). Then:
```
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
sdkmanager --licenses
```
Environment:
- `ANDROID_HOME = C:\Android\Sdk`  (AGP reads this; no local.properties needed)
- add `%ANDROID_HOME%\platform-tools` to `PATH`  (for `adb`)

## 4. Open the project
IntelliJ → **Open** → select the repo root. It regenerates the missing
`gradle/wrapper/gradle-wrapper.jar` and runs the first Gradle sync (no system Gradle needed).

- If it complains about the JDK: Settings → Build, Execution, Deployment → Build Tools →
  Gradle → **Gradle JDK = 17**.
- The first sync reality-checks the pinned version matrix (PLAN.md §13). Most likely snag is
  `cmp-navigation` (alpha) vs the Compose Multiplatform version — change one version at a time.

Verify the logic spikes pass:
```
./gradlew :core:domain:testDebugUnitTest :core:scanner:testDebugUnitTest
```

## 5. Connect the Galaxy Tab
- Install the Samsung USB driver (or Samsung Smart Switch, which bundles it).
- On the tab: Settings → About tablet → Software information → tap **Build number** 7× →
  Developer options → enable **USB debugging**.
- Plug in via USB, tap **Allow** on the debugging prompt.
- Confirm: `adb devices` lists the tab as `device`.

## 6. Build & deploy
Run button: with the Android plugin a `composeApp` run config appears — pick the tab, hit Run.

Or via Gradle / terminal:
```
./gradlew :composeApp:installDebug
adb shell am start -n com.oliverheyme.yomidojo/.MainActivity
```
APK-only: `./gradlew :composeApp:assembleDebug` → `composeApp/build/outputs/apk/debug/`.

## Notes
- `minSdk` is 26 (Android 8.0) — fine for any modern Galaxy Tab.
- Wrapper jar is not committed; IntelliJ generates it on first open. IDE-less bootstrap:
  `winget install Gradle.Gradle` then `gradle wrapper --gradle-version 8.11.1`.
- iOS build is deferred until a Mac exists (PLAN.md §12, §16).

## Release builds (GitHub Actions)

`.github/workflows/release.yml` builds the Android APK and the macOS `.dmg` and attaches them to a
GitHub Release.

- **Publish:** `git tag v0.3.0 && git push origin v0.3.0` creates the Release `v0.3.0`.
- **Manual:** Actions → Release → Run workflow. With a tag it creates a *draft* Release (review,
  then publish); with no tag it's a dry run and the files are only under the run's artifacts.

Everything below is optional. Add secrets under Settings → Secrets and variables → Actions.

| Secret | Enables |
|---|---|
| `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`, `MICROSOFT_OAUTH_CLIENT_ID` | Google Drive / OneDrive sign-in in the built apps (same values as `local.properties`). Without them those sign-ins say "not set up". |
| `ANDROID_KEYSTORE_BASE64` (`base64 -i release.jks`), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` | A signed, minified **release** APK. Without them the Release gets the debug-signed APK (`…-debug.apk`), which sideloads fine but can't go to Play and can't update a release-signed install. |
| `MACOS_CERTIFICATE_P12_BASE64`, `MACOS_CERTIFICATE_PASSWORD` (optional `MACOS_SIGNING_IDENTITY`) | A **signed** `.dmg` with the self-signed certificate below: Keychain items and Local Network permission stay granted across updates. Gatekeeper still warns on first open (right-click → Open, or `xattr -dr com.apple.quarantine /Applications/YomiDojo.app`). Without them the `.dmg` is ad-hoc signed (`…-unsigned.dmg`) and every new build asks again for Keychain access. |
| plus `APPLE_ID`, `APPLE_TEAM_ID`, `APPLE_APP_PASSWORD` (with a Developer ID Application certificate in the `MACOS_*` secrets and `MACOS_SIGNING_IDENTITY` = `Developer ID Application: Name (TEAMID)`) | Signed **and notarized**, no Gatekeeper warning. Needs a paid Apple Developer account. |

The `.dmg` is Apple Silicon only (built on the `macos-latest` runner). The version shown inside the apps
still comes from `versionName` / `packageVersion` in `composeApp/build.gradle.kts`; bump those
before tagging.

### Self-signed Mac certificate (one-time, on the Mac)

One certificate signs both the CI `.dmg` and your local builds, so updating from either keeps
the Keychain and Local Network grants. Keep the `.p12` and its password somewhere safe (password
manager): a new certificate means one more round of "Allow" prompts.

```sh
mkdir -p ~/yomidojo-cert && cd ~/yomidojo-cert
printf '%s\n' '[req]' 'distinguished_name = dn' 'x509_extensions = ext' 'prompt = no' \
  '[dn]' 'CN = Developer ID Application: YomiDojo Self-Signed' \
  '[ext]' 'basicConstraints = critical,CA:false' 'keyUsage = critical,digitalSignature' \
  'extendedKeyUsage = critical,codeSigning' > cert.cnf
# /usr/bin/openssl (LibreSSL) writes a .p12 that macOS can import; Homebrew OpenSSL 3 would need -legacy.
/usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -config cert.cnf -keyout key.pem -out cert.pem
/usr/bin/openssl pkcs12 -export -inkey key.pem -in cert.pem -name "YomiDojo Self-Signed" -out yomidojo-signing.p12   # asks you to pick a password
security import yomidojo-signing.p12 -k ~/Library/Keychains/login.keychain-db -T /usr/bin/codesign   # asks for that password
rm key.pem
security find-certificate -c "YomiDojo Self-Signed" >/dev/null && echo "certificate is in the login keychain"
base64 -i yomidojo-signing.p12 | pbcopy   # clipboard = the MACOS_CERTIFICATE_P12_BASE64 secret
```

Then add two repository secrets (Settings → Secrets and variables → Actions):
`MACOS_CERTIFICATE_P12_BASE64` (paste the clipboard) and `MACOS_CERTIFICATE_PASSWORD` (the password
you picked). `MACOS_SIGNING_IDENTITY` isn't needed; it defaults to the name above. The Common Name
starts with `Developer ID Application: ` only because Compose adds that prefix to whatever identity
it's given; Apple doesn't trust this certificate, so Gatekeeper still warns on first open.

**Local builds with the same certificate:** add to your user `~/.gradle/gradle.properties` (not the
repo's `gradle.properties`):

```properties
compose.desktop.mac.sign=true
compose.desktop.mac.signing.identity=Developer ID Application: YomiDojo Self-Signed
```

`./gradlew :composeApp:packageDmg` then signs with it. If macOS asks to let `codesign` use the key,
choose "Always Allow". Check an installed app with `codesign -dv /Applications/YomiDojo.app 2>&1 |
grep Authority` (should show `Authority=Developer ID Application: YomiDojo Self-Signed`). The first
signed build still asks for Keychain access once, because it replaces an ad-hoc signed one; updates
after that don't.
