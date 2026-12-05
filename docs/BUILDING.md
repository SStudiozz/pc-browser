# Building P.C. Browser

## Requirements

- JDK 21
- Android SDK with API 36 and the required build-tools installed
- Node.js matching `.nvmrc`
- Git with recursive submodule support
- A Linux, macOS, or Windows development environment supported by Android Studio/Gradle

The sandbox used for repository maintenance may not contain an Android SDK. In that case, use GitHub Actions or a configured Android development machine for compilation.

## Checkout

```bash
git clone --recursive https://github.com/SStudiozz/pc-browser.git
cd pc-browser
npm ci
```

For an existing checkout:

```bash
git submodule update --init --recursive
```

## Debug build

```bash
./gradlew :app:assembleInternalDebug \
  -PuseProprietaryFont=false \
  -x lint
```

The APK is written under `app/build/outputs/apk/`. The repository workflow collects the internal debug APK and publishes it as a GitHub release asset.

## Notes

The application package namespace remains inherited from the upstream Android project for compatibility with the current source and migration path. The visible application name is P.C. Browser. This repository is an independent fork and is not an official DuckDuckGo build.
