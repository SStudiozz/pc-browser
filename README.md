# P.C. Browser

P.C. Browser is a landscape-first Android browser fork built on the DuckDuckGo Android codebase. It provides a desktop-style Linux/Chromium browsing identity, compact browser controls, touch-friendly pointer and controller input modes, and an integrated Performance Inspector for active-tab diagnostics.

This repository contains the complete source code and build configuration for P.C. Browser. It uses the existing Android browser engine and preserves core web capabilities, including JavaScript, cookies, storage, downloads, permissions, TLS validation, and WebView networking.

## Highlights

- Linux x86_64 desktop-style user-agent and viewport defaults.
- Landscape-oriented desktop browsing mode.
- Virtual mouse, controller, and automatic input modes.
- Pointer Lock-aware input switching for compatible games and interactive sites.
- Integrated Performance Inspector with recording, provenance-aware metrics, bottleneck evidence, confidence, recording comparison, and JSON export.
- Android build automation through GitHub Actions.

## Build locally

The project requires JDK 21, Android SDK/API 36, Node.js from `.nvmrc`, and Git submodules:

```bash
git clone --recursive https://github.com/SStudiozz/pc-browser.git
cd pc-browser
npm ci
./gradlew :app:assembleInternalDebug -PuseProprietaryFont=false -x lint
```

If the repository was cloned without submodules, initialize them with:

```bash
git submodule update --init --recursive
```

See [docs/BUILDING.md](docs/BUILDING.md) for environment details and troubleshooting.

## GitHub Actions builds

Pushes to the `pc-browser` branch run [`.github/workflows/pc-browser-build.yml`](.github/workflows/pc-browser-build.yml). Successful builds publish an internal debug APK as a GitHub release asset. These APKs are development builds and are not Play Store releases.

## Contributing

Bug reports, documentation improvements, tests, and focused code changes are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue or pull request. Security reports should follow [SECURITY.md](SECURITY.md).

## Project status

P.C. Browser is an independent fork and is not affiliated with or endorsed by DuckDuckGo. The package namespace remains compatible with the inherited Android project to preserve the current build and migration path; it is not a claim of ownership of DuckDuckGo trademarks or services.

## License and attribution

The inherited source and P.C. Browser modifications are distributed under the Apache License 2.0 unless a file or dependency states otherwise. Read [LICENSE](LICENSE) and [NOTICE](NOTICE) before redistributing. [docs/UPSTREAM.md](docs/UPSTREAM.md) describes the fork relationship and retained upstream notices.
