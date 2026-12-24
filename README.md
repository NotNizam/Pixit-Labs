# PIXIT-SE — Release Source

## Project identity
- App name: PIXIT-SE
- Application ID: `com.pixitse.launcher`
- Version: `1.0` (versionCode 1)
- Language: Kotlin
- Build system: Gradle wrapper
- Minimum Android: API 26 (Android 8.0)
- Compile / target SDK: API 36
- Home screens: three (preserved from the supplied source)

## Source contents
The active application source is under `app/src/main`. The project contains the launcher, WidgetEngine, folders, dock styling, dock pets, photo frames, drawer motion and media notification listener implementations.

## Termux setup
1. Extract this project into your chosen directory.
2. Create `local.properties` with your Android SDK path. The supplied `local.properties.example` shows the Termux path used during development.
3. Ensure the Gradle wrapper can download/use Gradle 8.11.1 and that Android SDK platform/build tools for API 36 are installed.
4. Run `./gradlew assembleDebug` for a test build.

## Create your private release signing key (one time)
Run this from the project directory:

```bash
keytool -genkeypair -v -keystore pixit-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias pixitse
```

Keep `pixit-release.jks` and its passwords private and backed up in a secure location. Losing the key can prevent future updates from being installed over this release.

Copy `keystore.properties.example` to `keystore.properties`, then fill in the actual values. Keep both `keystore.properties` and `pixit-release.jks` private; they are excluded from the project backup script and `.gitignore`.

## Build signed release APK

```bash
./build-release.sh
```

The script creates a pre-build source backup, runs `clean assembleRelease`, and copies the signed APK to:

`$HOME/storage/downloads/PIXIT-SE-1.0-release.apk`

The Gradle release task checks that the signing properties and keystore exist. Release minification remains disabled to avoid introducing behavior changes during finalization.

## Debug build

```bash
./gradlew assembleDebug
```

## Important
- Do not share the keystore, `keystore.properties`, or passwords.
- Do not change `applicationId` after distributing the app; Android treats a changed ID as a different app.
- Keep the same signing key for every future update.
- The source archive does not include a release APK because the release must be signed with the owner's private key.
