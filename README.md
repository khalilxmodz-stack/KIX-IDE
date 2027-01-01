# KIX IDE

A lightweight, Java-first Android IDE foundation inspired by AIDE, designed to remain usable on older and 32-bit ARM Android devices.

## Current foundation (0.1.0)

- Platform-only Android Java UI; no AndroidX or third-party runtime UI dependencies.
- Project Explorer with SAF folder import, a private project copy, a starter project, and a small text-file editor.
- Compiler Manager with folder and ZIP import, safe ZIP extraction, persistent active-toolchain selection, and automatic restore on launch.
- ARMv7 (armeabi-v7a) toolchain manifest and entrypoint validation.
- Build screen for Debug and Release variants with a console and APK-output verification.
- Build output is rejected as unsuccessful unless the runner exits with code 0 and produces a ZIP-valid APK containing AndroidManifest.xml.

## Build the KIX IDE Android app

Requirements:

- JDK 17
- Android SDK Platform 35
- Android Build Tools 35.0.0
- Gradle 8.7

From the repository root:

    gradle --no-daemon :app:assembleDebug

The APK is written to app/build/outputs/apk/debug/.

The app uses minSdk 23 and is Java-only at this stage, so it can run on supported 32-bit Android devices. The abiFilters setting for armeabi-v7a configures native libraries added to this app in later stages; it does not turn Java bytecode into 32-bit machine code or force a Java-only APK to run exclusively in a 32-bit process.

## Imported toolchain contract

KIX IDE does not bundle an Android compiler or SDK yet. The Build screen delegates work to a user-imported on-device build runner. The package must contain kix-toolchain.json and an Android/ARMv7-compatible entrypoint. See docs/TOOLCHAIN_FORMAT.md.

A desktop Linux x86/x64 toolchain is not compatible with an ARMv7 Android host. A matching ELF header is only a preliminary check; runtime linker dependencies and child tools must also be Android-compatible.

## Storage and safety

- Imported project and toolchain files are copied to app-private storage, so their original SAF location is not required after import.
- Active project and toolchain selections are persisted between launches.
- ZIP path traversal is rejected and import sizes are capped.
- Compiler entrypoints are executable code. Import only toolchains from sources you trust.

## Planned next steps

1. Real on-device Java/Android build engine and Android SDK package layout.
2. Native C/C++ compiler integration and NDK sysroot support.
3. Syntax highlighting, tabs, search, project templates, and diagnostics.
4. APK signing, installation, and artifact management.
