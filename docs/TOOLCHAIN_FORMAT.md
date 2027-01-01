# KIX IDE offline Android toolchain

KIX IDE performs APK builds locally on the Android device. It does not call a remote build server. Compiler and Android platform files are imported by the user.

## Required package layout

Import the folder below or ZIP it and import the ZIP. A ZIP may contain one wrapper directory around the package.

    kix-toolchain/
    ├── kix-toolchain.json
    ├── platforms/
    │   └── android-35/
    │       └── android.jar
    ├── compiler/
    │   ├── ecj.dex.jar
    │   ├── d8.dex.jar
    │   └── apksig.dex.jar
    └── bin/
        ├── aapt2
        └── zipalign

## Manifest example

    {
      "name": "KIX Offline Android Toolchain",
      "version": "0.2.1",
      "hostAbi": "armeabi-v7a",
      "targetAbis": ["armeabi-v7a"],
      "compileSdk": 35,
      "androidJar": "platforms/android-35/android.jar",
      "ecjDexJar": "compiler/ecj.dex.jar",
      "d8DexJar": "compiler/d8.dex.jar",
      "apksigDexJar": "compiler/apksig.dex.jar",
      "aapt2": "bin/aapt2",
      "zipalign": "bin/zipalign"
    }

All paths are relative to the manifest directory. KIX rejects paths that escape the imported package.

## Tool requirements

### Android platform

- android.jar must come from the Android platform whose API level is declared by compileSdk.
- The builder uses this JAR as the Java boot/class path and as the AAPT2 framework include.

### ECJ Java compiler

- ecj.dex.jar must be a ZIP/JAR containing classes.dex.
- It must expose org.eclipse.jdt.core.compiler.batch.BatchCompiler and its static compile(String, PrintWriter, PrintWriter, CompilationProgress) method.
- The app invokes ECJ inside its Android process using DexClassLoader.
- A desktop-only ECJ JAR containing only .class files is not sufficient; it must be converted to DEX for the Android runtime.

### D8

- d8.dex.jar must contain classes.dex and expose com.android.tools.r8.D8 with a static main(String[]) entrypoint.
- D8 runs in-process through DexClassLoader.
- It receives --min-api, --lib android.jar, the compiled application classes JAR and any JAR dependencies under app/libs/.

### AAPT2 and zipalign

These are executed as local processes. They must be Android ARMv7 executables linked for Android's Bionic environment, or Android shell scripts that launch compatible Android ARMv7 child tools. KIX checks the ELF class, byte order and ARM machine identifier before accepting native executables.

- AAPT2 must support compile --dir ... -o ... and link -o ... --manifest ... -I ... --java ... operations.
- zipalign must support zipalign -f -p 4 input.apk output.apk.

Official Android SDK Build Tools downloaded for desktop Linux x86-64 are not Android/ARM executables. Renaming them or placing them in an ARM folder does not make them compatible. A matching ELF header is a preliminary check, not a full audit of linker dependencies.

### APK signing and verification (apksig)

- apksig.dex.jar must contain classes.dex and the com.android.apksig API, including ApkSigner and ApkVerifier.
- KIX loads apksig with DexClassLoader and calls ApkSigner.Builder to sign, then ApkVerifier to verify the result.
- Signing takes place in the application process. Keystore passwords are not placed in command-line arguments or saved in preferences.


## VS-style code editor

The Code page opens by default. The editor keeps multiple source files in tabs, marks unsaved changes, supports saving and closing tabs, and shows line numbers, current line/column and file type. Syntax coloring is available for common Java, Kotlin, C/C++, JavaScript/TypeScript, Python, XML/HTML, JSON, CSS and SQL files.

Swipe from the left edge of the editor or tap the menu icon to open the project tree. The explorer supports expanding folders, selecting the destination folder, and creating files or folders. The editor also provides find-in-file, automatic indentation on Enter, and automatic closing pairs for braces, brackets and quotes. Files are stored in the active KIX project workspace.

This is a lightweight Android-native editor, not the full desktop Visual Studio editor engine: code completion, language servers, diagnostics, debugger integration, refactoring and Git integration remain future work.

## Build pipeline implemented in KIX

1. Find the application module and AndroidManifest.xml.
2. Read minSdkVersion and targetSdkVersion from the manifest.
3. Compile resources with AAPT2 when a res folder exists, then link the manifest/resources and generate R.java.
4. Compile application Java and generated R.java with ECJ (Java 8 source/target).
5. Package compiled .class files and convert them to DEX with D8.
6. Merge the AAPT2 resource APK, DEX files, assets and jniLibs/armeabi-v7a.
7. Align the APK with zipalign.
8. Sign with the user-imported JKS or PKCS12 keystore using the apksig library.
9. Run ApkVerifier and check the final APK archive/manifest/ABI.

The build toolchain and Java compiler run on-device. The build output is saved in KIX private storage; use Export APK on the Build page to copy it to shared storage.

## Supported project layout (initial local builder)

    MyApp/
    └── app/
        ├── build.gradle
        └── src/main/
            ├── AndroidManifest.xml
            ├── java/
            ├── res/
            ├── assets/
            └── jniLibs/
                └── armeabi-v7a/

If the project has no app/ directory, KIX treats the selected project root as the application module. JAR dependencies under app/libs/ are passed to ECJ and D8.

This is a native first-stage builder, not a Gradle interpreter: Gradle scripts are not executed and their plugins, Maven dependencies, AAR dependency resolution, manifest merging, product flavors, resource shrinking, bundles and dynamic features are not supported yet. Use a self-contained source/resource project that follows the layout above.

## Signing keys

Debug builds use the development-only KIX debug keystore bundled in the app. Its alias and password are public by design and must never be used for release distribution. For Release builds, import a JKS or PKCS12 key from the Build page, then enter its alias, keystore password and key password. Passwords are held in memory only for the build and char buffers are cleared after signing. The user's release keystore is copied into KIX private app storage.

For release distribution, use your own private key and keep a secure backup. A development/debug key is not suitable as a long-term release identity. Never share your keystore or passwords.

## ARMv7 behavior and limitations

- The Android application is Java-only at this stage. It runs on 32-bit Android systems that support its minSdk; native libraries added to KIX itself must be built for armeabi-v7a.
- App native libraries are copied only from app/src/main/jniLibs/armeabi-v7a/. Other ABI folders containing .so files cause the build to stop rather than silently package an incompatible library.
- The build output is checked for AndroidManifest.xml and unexpected native ABIs.
- KIX does not yet compile C/C++ source code or build AABs. NDK/Clang integration is a later milestone.
- A correct manifest and ELF header do not guarantee every imported tool will run: all transitive shared-library dependencies must also be available on the Android device.

## Import safety

- Toolchain folder and ZIP imports are copied into private storage.
- ZIP path traversal entries are rejected.
- Toolchain imports are capped at 30,000 entries and 1 GiB expanded size.
- Imported compiler executables are user-supplied code. Import only packages you trust.
