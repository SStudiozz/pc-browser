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

## Join the project

Everyone is welcome to help build P.C. Browser. You do not need to be an Android expert or a long-time open-source contributor. Useful contributions include:

- testing APKs on different Android devices and reporting reproducible bugs;
- improving the mouse, controller, desktop-mode, and landscape browsing experience;
- working on the Performance Inspector and performance evidence quality;
- improving accessibility, translations, documentation, icons, and visual design;
- reviewing pull requests, suggesting ideas, and helping other contributors get started.

To get involved, browse the [open issues](https://github.com/SStudiozz/pc-browser/issues), open a focused issue describing an idea or bug, or submit a pull request. Start with a small documentation, test, or bug-fix change if you are new to the project. The [contribution guide](CONTRIBUTING.md) explains the workflow, and the public Actions build gives contributors fast feedback on Android compilation.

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

Bug reports, documentation improvements, tests, translations, design feedback, and focused code changes are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue or pull request. Security reports should follow [SECURITY.md](SECURITY.md).

## Project status

P.C. Browser is an independent community fork and is not affiliated with or endorsed by DuckDuckGo.

### Why does the code still contain `com.duckduckgo.mobile.android`?

That is the app's internal Android package identifier, similar to an internal filename or database key. It is not the name shown in the launcher: the visible app name is **P.C. Browser**. It remains unchanged for now because the inherited project, upgrade paths, stored app data, and parts of the source refer to it. Changing it would be a separate migration project that could affect existing installations and data. Keeping this identifier does not give P.C. Browser ownership of DuckDuckGo trademarks, services, or proprietary assets.

## License and attribution

The inherited source and P.C. Browser modifications are distributed under the Apache License 2.0 unless a file or dependency states otherwise. Read [LICENSE](LICENSE) and [NOTICE](NOTICE) before redistributing. [docs/UPSTREAM.md](docs/UPSTREAM.md) describes the fork relationship and retained upstream notices.
