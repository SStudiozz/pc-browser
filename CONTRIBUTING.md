# Contributing to P.C. Browser

Thank you for helping improve P.C. Browser. Contributions should be focused, reproducible, and compatible with the existing Android architecture.

## Ways to help

Contributors of all experience levels are welcome. You can help by testing development APKs on different devices, reporting bugs, improving documentation or translations, reviewing the desktop browsing and input experience, adding tests, or working on focused Kotlin, Java, XML, and Gradle changes. Small pull requests are a great way to get started.

## The contribution workflow

1. Check the [open issues](https://github.com/SStudiozz/pc-browser/issues) and existing pull requests.
2. Open an issue first for a large feature or architectural change so the approach can be discussed.
3. Fork the repository, create a focused branch, and make the smallest complete change.
4. Run the relevant checks and open a pull request with a clear summary, testing notes, and screenshots where useful.

## Before opening an issue

Search existing issues first. Include the app version or commit, Android version, device model, input mode, and clear reproduction steps. For browser or website problems, include the affected URL only when it is safe to share publicly and remove personal data.

Use the issue templates for bug reports and feature discussions. Do not include passwords, session tokens, private browsing history, or performance exports containing sensitive URLs.

## Before opening a pull request

1. Explain the user-visible problem and the approach taken.
2. Keep unrelated formatting and refactoring out of the change.
3. Preserve Android browser security behavior, TLS validation, permissions, cookies, storage, downloads, and privacy protections.
4. Add or update tests when behavior changes.
5. Run `git diff --check` and the narrowest relevant Gradle checks available locally.
6. Describe any checks that could not run because an Android SDK, emulator, or device was unavailable.

The public GitHub Actions workflow builds the internal debug APK from the `pc-browser` branch. A successful build is not a substitute for physical-device testing.

## Performance Inspector changes

Do not fabricate measurements. Every new metric must identify its provenance: directly measured, browser-reported, native Android-reported, estimated, or unsupported. Hardware GPU utilization, exact VRAM, and physical GPU bandwidth must remain unsupported unless a reliable platform interface is available.

## Code style

Follow the existing Kotlin, Java, XML, Gradle, and TypeScript conventions. Prefer small, reviewable commits with imperative messages. Update documentation when behavior, build requirements, or user-facing settings change.

## License

By contributing, you agree that your contribution is provided under the Apache License 2.0, consistent with the repository license and applicable file-level notices.
