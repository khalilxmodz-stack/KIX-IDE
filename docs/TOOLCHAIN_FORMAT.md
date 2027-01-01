# KIX IDE toolchain package format

KIX IDE does not ship a compiler in this first stage. Users import a toolchain folder or ZIP, which is copied into the app-private storage area. The active package is remembered between launches.

## Package layout

The ZIP root (or selected folder root) must contain:

```text
kix-toolchain/
├── kix-toolchain.json
└── bin/
    └── kix-build
```

A ZIP may include one additional wrapper directory around this package; KIX IDE searches the import root and its immediate child folders for the manifest.

## Manifest

```json
{
  "name": "KIX Android ARM Toolchain",
  "version": "0.1.0",
  "hostAbi": "armeabi-v7a",
  "targetAbis": ["armeabi-v7a"],
  "entrypoint": "bin/kix-build"
}
```

- `hostAbi` describes the CPU/OS ABI of the compiler executable that runs on the phone.
- `targetAbis` describes the native ABIs the build tool can produce.
- `entrypoint` is relative to the package root. It must not escape that root.
- A native ELF entrypoint must be little-endian ELF32 for ARM (e_machine = EM_ARM). A shell entrypoint must start with `#!/system/bin/sh` or `#!/system/bin/env sh`; every native child tool it invokes must also be Android/ARMv7 compatible.

A Linux x86/x64 compiler, or a Linux ARM binary linked against glibc, is not made Android-compatible merely by renaming it. The manifest and ELF checks are preliminary checks, not a complete ABI/linker dependency audit.

## Build command contract

KIX IDE invokes the entrypoint directly (not through a desktop shell):

```sh
bin/kix-build \
  --project /absolute/path/to/project \
  --output /absolute/path/to/output \
  --variant debug \
  --abi armeabi-v7a
```

The tool may also read `KIX_TARGET_ABI`, `ANDROID_ABI`, and `KIX_VARIANT` from its environment. It should return exit code 0 only after writing a valid APK to the supplied output directory. The APK must contain AndroidManifest.xml. Any native shared libraries packaged in the APK must be under `lib/armeabi-v7a/`; APKs containing other native ABIs are rejected. Non-zero exit codes are shown in the Build Console.

## Security and import limits

- Folder and ZIP imports are copied into app-private storage.
- ZIP path traversal entries are rejected.
- Folder imports are limited to 20,000 files and 768 MiB.
- ZIP extraction is limited to 20,000 entries and 768 MiB expanded content.
- Imported code is user-supplied executable content. Only import toolchains from sources you trust.
