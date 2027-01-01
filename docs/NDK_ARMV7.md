# ARMv7 on-device C/C++ toolchain

KIX IDE's native build integration runs Clang **on the Android device** and emits \`armeabi-v7a\` shared libraries. This is different from installing Google's desktop NDK on a Windows/Linux PC and selecting a 32-bit output ABI.

## Required package

The imported package must contain:

    kix-android-armv7-clang/
    ├── kix-ndk.json
    ├── bin/
    │   ├── clang
    │   └── clang++
    └── sysroot/
        └── usr/
            ├── include/
            └── lib/

Example manifest:

    {
      "name": "KIX Android ARMv7 Clang",
      "version": "1.0",
      "hostAbi": "armeabi-v7a",
      "targetTriple": "armv7a-linux-androideabi",
      "minimumApi": 23,
      "clang": "bin/clang",
      "clangxx": "bin/clang++",
      "sysroot": "sysroot"
    }

Both compiler drivers must be 32-bit little-endian ARM ELF executables (\`EM_ARM\`) that run under Android/Bionic on the device, or Android shell launchers for equivalent Android ARMv7 tools. KIX runs \`clang --version\` during validation; an ELF header alone is not considered sufficient.

A standard NDK archive named for a desktop host, such as \`windows-x86_64\` or \`linux-x86_64\`, cannot run on a 32-bit ARM Android phone. Such an archive can produce ARMv7 binaries when run on a desktop, but its compiler executable is built for the desktop host. KIX therefore rejects it.

## Current build action

Open a \`.c\`, \`.cpp\`, \`.cc\` or \`.cxx\` file in the editor and press the build/play control. KIX invokes the matching Clang driver with the ARMv7 Android target and imported sysroot. The generated library is written to:

    app/src/main/jniLibs/armeabi-v7a/lib<source-name>.so

For a project without an \`app/src/main\` folder, the fallback is \`src/main/jniLibs/armeabi-v7a/\`.

This initial integration compiles the active source file into one shared library. It does not yet implement CMake, ndk-build, multi-file native targets, Gradle externalNativeBuild, debugger support, or automatic JNI registration. Source files that depend on other translation units must be linked through a future native project-target feature or combined into a self-contained source file for now.

Compiler/sysroot packages are executable code. Import only toolchains from sources you trust.
