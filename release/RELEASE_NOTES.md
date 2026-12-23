# Novartis ML — Release Notes & Packaging Report

- **App Name**: Novartis ML
- **Package / Application ID**: `com.aistudio.novartisml.kxrqvn` (namespace: `com.example`)
- **App Version**: `1.0` (`versionCode: 1`)
- **Backend Platform Version**: `v3.0.0`
- **Build Variant**: `debug` (debuggable) — no production release keystore was present in this environment
- **Minimum Android SDK**: API 24 (Android 7.0)
- **Target / Compile SDK**: API 37
- **Supported ABIs**: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`

## Artifacts in `release/`

| File | Description |
| --- | --- |
| `novartis-ml-v1.0-debug.apk` | Verified debug-signed Android APK ready for immediate installation |
| `novartis-ml-backend-v3.0.0.zip` | Complete FastAPI ML backend deployment bundle + tests + docs |
| `BACKEND_SETUP.md` | Standalone backend setup and Android connection guide |
| `SHA256SUMS.txt` | SHA-256 checksums for APK and backend archive |
| `apk_inspection.txt` | Raw `aapt2`, `apksigner`, `zipalign`, and ZIP integrity verification output |
| `build_debug.log` | Full Gradle `:app:assembleDebug` build log |
| `output-metadata.json` | AGP APK output metadata |

## Verified APK Inspection Summary

- **APK Size**: ~25 MB
- **APK SHA-256**: `c38a74600227e4ad1f4979c3cc789695a98129e2a2bbb4e9ff6aa5ef85de8979`
- **Launchable Activity**: `com.example.MainActivity`
- **Signature Verification**: `apksigner verify` passed (APK Signature Scheme **v2**; v1: false, v3+: false; 1 signer)
- **Signing Certificate**: `CN=Android Debug, O=Android, C=US` (RSA 2048-bit)
- **Certificate SHA-256**: `83d62fec2b3e25c0ae555c52d6076df3f6c9159c4eb2ecf4b00e4418152bd940`
- **Zip Alignment**: 4-byte aligned (`zipalign -c 4`: OK)
- **Permissions**:
  - Declared in `AndroidManifest.xml`: `android.permission.INTERNET`, `android.permission.ACCESS_NETWORK_STATE`
  - Merged by dependencies: `com.google.android.providers.gsf.permission.READ_GSERVICES`, `com.aistudio.novartisml.kxrqvn.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`
- **Security Flags**: `android:allowBackup="false"`, `networkSecurityConfig` blocks cleartext HTTP globally except explicit loopback dev hosts (`localhost`, `127.0.0.1`, `10.0.2.2`).

## Test & Verification Summary

- **Python Backend & Scientific Integrity Tests**: `python3 -m unittest discover -s tests -p "test_*.py" -v` — **9/9 passed** (0.797s)
- **Android Unit & Robolectric Tests**: `./gradlew :app:testDebugUnitTest --console=plain` — **BUILD SUCCESSFUL**
- **Secret / Placeholder / Localhost Audit**: No hardcoded API keys, private keys, synthetic training fallbacks, or hardcoded production localhost endpoints found.
- **Runtime Emulator / ADB Test**: **Not performed** (no Android emulator or ADB is available in this build container).

## Installing the Debug APK

### Option 1: Direct sideloading on Android device
1. Download `release/novartis-ml-v1.0-debug.apk` from the workspace file explorer / export.
2. Transfer it to an Android 7.0+ (API 24+) device.
3. Open the file on the device and approve **Install unknown apps** if prompted.

### Option 2: ADB install from your workstation
```bash
adb install -r release/novartis-ml-v1.0-debug.apk
```

After launching the app, deploy the backend from `release/novartis-ml-backend-v3.0.0.zip` (see `BACKEND_SETUP.md`) and configure its HTTPS URL and `NOVARTIS_API_TOKEN` in the **Backend** screen.

## Configuring Secure Release Signing (Production APK)

A production release APK was **not** built because `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`, and `my-upload-key.jks` were not present in this environment. The existing `app/build.gradle.kts` `release` signing configuration is already wired to read secrets exclusively from environment variables:

```kotlin
signingConfigs {
  create("release") {
    val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
    storeFile = file(keystorePath)
    storePassword = System.getenv("STORE_PASSWORD")
    keyAlias = "upload"
    keyPassword = System.getenv("KEY_PASSWORD")
  }
}
```

To build a release-signed APK securely **without committing keys or passwords**:

1. **Generate an upload keystore outside the repository**:
   ```bash
   keytool -genkeypair -v -keystore ~/keys/novartis-upload-key.jks \
     -alias upload -keyalg RSA -keysize 4096 -validity 10000
   ```
   Back up the keystore and passwords in an encrypted password manager / CI secret store. Ensure `*.jks` and `*.keystore` remain gitignored.

2. **Supply credentials via environment variables (or CI secrets)**:
   ```bash
   export KEYSTORE_PATH="$HOME/keys/novartis-upload-key.jks"
   export STORE_PASSWORD="<from-secret-manager>"
   export KEY_PASSWORD="<from-secret-manager>"
   ./gradlew :app:assembleRelease
   ```
   For GitHub Actions, store the base64-encoded keystore, `STORE_PASSWORD`, and `KEY_PASSWORD` as encrypted repository secrets, decode the keystore to a runner temp path during the build step, and remove it in an `always()` cleanup step.

3. **Verify the resulting release APK**:
   ```bash
   apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
   sha256sum app/build/outputs/apk/release/app-release.apk
   ```
   Also consider enabling `isMinifyEnabled = true` and `isShrinkResources = true` (after verifying ProGuard/R8 rules for Moshi/Retrofit/Firebase) before Play Store distribution.
