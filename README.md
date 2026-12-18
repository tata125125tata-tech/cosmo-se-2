# COSMO GAME STORE

Native Android application for [Cosmo Game Store](https://cosmo-game-store-adult.pages.dev/), repository: `tata125125tata-tech/cosmo-se-2`.

## Direct Debug APK Download

Once the GitHub Actions workflow runs on `main`/`master` or a `v*` tag, the latest debug APK is available directly at:

- **Latest Direct APK:** `https://github.com/tata125125tata-tech/cosmo-se-2/releases/latest/download/cosmo-game-store-debug.apk`
- **All Releases:** `https://github.com/tata125125tata-tech/cosmo-se-2/releases`

## Automated GitHub Actions Workflow

The workflow at `.github/workflows/build-debug-apk.yml` automatically:

1. Sets up JDK 21 and Gradle `9.3.1`.
2. Restores `debug.keystore` from `debug.keystore.base64` (preserving consistent debug signing).
3. Runs `ExampleUnitTest` and builds `:app:assembleDebug`.
4. Uploads `cosmo-game-store-debug.apk` and its `.sha256` checksum as a workflow artifact.
5. Creates or updates a GitHub Release (`latest-debug` on branch pushes, or the pushed `v*` tag) for direct APK downloads.

## Local Build

```bash
base64 -d debug.keystore.base64 > debug.keystore
gradle :app:assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
