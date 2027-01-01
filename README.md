# KIX IDE

A Java-first mobile Integrated Development Environment inspired by AIDE, with a low-dependency Android UI and an ARMv7-focused offline build pipeline.

## Current workbench

- VS-style source editor as the default screen, with multiple open-file tabs, modified-file markers, save/close controls and a slide-out project explorer opened by a left-edge swipe.
- Syntax coloring for Java, Kotlin, C/C++, JavaScript/TypeScript, Python, XML/HTML, JSON, CSS, SQL and related source formats, with line numbers, find, auto-indent and paired brackets/quotes.
- Create files and folders directly inside the active project workspace.
- Project Explorer with SAF folder import, private project copies, starter project and a lightweight text editor.
- Compiler Manager for importing a complete offline Android toolchain from a folder or ZIP. The selected toolchain is remembered across launches.
- Local Android APK pipeline: AAPT2 resource compile/link, ECJ Java compilation, D8 dexing, APK assembly, zipalign, in-process apksig signing and verification.
- APK export to user-selected shared storage.
- 18 saved color themes, including Midnight, AMOLED Black, Dracula, Nord, Monokai, Solarized Dark/Light, Ocean, Forest, GitHub Dark/Light, One Dark, Tokyo Night, Night Owl, Rose, Coffee and Terminal Green.
- Separate workbench and code-editor font pickers with system families such as Roboto, Sans, Serif, Monospace, Rounded, Casual and Cursive, plus imported custom TTF/OTF fonts.
- Adjustable editor font size from 10 to 28 sp.

## Build KIX IDE itself

Requirements:

- JDK 17
- Android SDK Platform 35
- Android Build Tools 35.0.0
- Gradle 8.7

From the repository root:

    gradle --no-daemon :app:assembleDebug

The APK is written to app/build/outputs/apk/debug/.

KIX IDE has minSdk 23 and intentionally avoids AndroidX and runtime UI dependencies. It is Java-only today, so it can run on supported 32-bit Android devices; native libraries added to KIX itself must target armeabi-v7a.

## Build another Android app inside KIX IDE

The on-device builder does not download dependencies or use a remote build server. Import the complete Android ARMv7 toolchain package described in docs/TOOLCHAIN_FORMAT.md. Debug builds use a bundled development-only key automatically; Release builds require a user-imported JKS/PKCS12 key.

The first-stage builder supports a simple Android module layout with Java source, manifest, resources, assets, JAR dependencies and optional ARMv7 native libraries. It does not execute Gradle or resolve Maven/AAR dependencies yet. Desktop Linux SDK binaries are not compatible with Android/ARMv7.

The public debug key is for local testing only and must never be used to publish an app. Release passwords are held in memory only while signing. The user's release keystore is copied into private app storage; protect and back up release keys.

## Development stages

1. Local Java/Android APK pipeline and appearance customization.
2. Improved Java editor: syntax highlighting, tabs, completion, diagnostics and project templates.
3. Native C/C++ compiler and NDK sysroot support.
4. Gradle-compatible project import and dependency resolution.
5. More build artifact controls, APK installation and debugger support.
