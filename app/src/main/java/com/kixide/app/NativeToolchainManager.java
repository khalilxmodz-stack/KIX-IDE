package com.kixide.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Imports an on-device Android/ARMv7 Clang distribution. Desktop-host NDK archives
 * (Windows x86_64/Linux x86_64/macOS) are deliberately rejected.
 */
final class NativeToolchainManager {
    private static final String PREFS = "kix_native_toolchains";
    private static final String KEY_ACTIVE = "active_native_toolchain";
    private static final long MAX_IMPORT_BYTES = 1024L * 1024L * 1024L;
    private final Context context;
    private final SharedPreferences preferences;
    private final File storage;

    NativeToolchainManager(Context context) throws IOException {
        this.context = context.getApplicationContext();
        preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        storage = new File(this.context.getFilesDir(), "native-toolchains");
        if (!storage.exists() && !storage.mkdirs()) throw new IOException("Cannot create native toolchain storage.");
    }

    synchronized NativeToolchainInfo importFolder(Uri treeUri) throws IOException {
        File destination = new File(storage, "native-" + System.currentTimeMillis());
        if (!destination.mkdirs()) throw new IOException("Cannot create native toolchain folder.");
        try {
            SafFileImporter.copyTree(context.getContentResolver(), treeUri, destination, 100000, MAX_IMPORT_BYTES);
            markBinDirectoriesExecutable(destination, 0);
            return activateCandidate(destination);
        } catch (IOException ex) {
            deleteRecursively(destination);
            throw ex;
        }
    }

    synchronized NativeToolchainInfo importZip(Uri zipUri) throws IOException {
        File destination = new File(storage, "native-" + System.currentTimeMillis());
        if (!destination.mkdirs()) throw new IOException("Cannot create native toolchain folder.");
        int entries = 0;
        long bytes = 0;
        try (InputStream raw = context.getContentResolver().openInputStream(zipUri)) {
            if (raw == null) throw new IOException("Cannot open the selected archive.");
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw))) {
                ZipEntry entry;
                byte[] buffer = new byte[16384];
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > 30000) throw new IOException("Archive has too many entries.");
                    String name = entry.getName();
                    if (name == null || name.startsWith("/") || name.startsWith("\\")
                            || name.contains("../") || name.equals("..") || name.contains("/.."))
                        throw new IOException("Unsafe archive path rejected: " + name);
                    File out = new File(destination, name).getCanonicalFile();
                    String base = destination.getCanonicalPath() + File.separator;
                    if (!out.getPath().startsWith(base)) throw new IOException("Archive path traversal rejected.");
                    if (entry.isDirectory()) {
                        if (!out.exists() && !out.mkdirs()) throw new IOException("Cannot create archive directory.");
                    } else {
                        File parent = out.getParentFile();
                        if (!parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create archive directory.");
                        try (FileOutputStream stream = new FileOutputStream(out)) {
                            int read;
                            while ((read = zip.read(buffer)) != -1) {
                                bytes += read;
                                if (bytes > MAX_IMPORT_BYTES) throw new IOException("Archive expands beyond 1 GiB.");
                                stream.write(buffer, 0, read);
                            }
                        }
                    }
                    zip.closeEntry();
                }
            }
            markBinDirectoriesExecutable(destination, 0);
            return activateCandidate(destination);
        } catch (IOException ex) {
            deleteRecursively(destination);
            throw ex;
        }
    }

    synchronized NativeToolchainInfo getActiveToolchain() {
        String id = preferences.getString(KEY_ACTIVE, null);
        if (id == null) return null;
        File imported = new File(storage, id);
        if (!imported.isDirectory()) return null;
        File root = locateRoot(imported);
        File manifest = new File(root, "kix-ndk.json");
        if (!manifest.isFile()) return new NativeToolchainInfo(root, null, null, null, null, null, null, null,
                23, false, false,
                "Missing kix-ndk.json. See docs/NDK_ARMV7.md for the package layout.");

        try {
            if (manifest.length() > 64 * 1024) throw new IOException("NDK manifest is too large.");
            StringBuilder jsonText = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(manifest), StandardCharsets.UTF_8))) {
                String line; while ((line = reader.readLine()) != null) jsonText.append(line);
            }
            JSONObject json = new JSONObject(jsonText.toString());
            String hostAbi = json.optString("hostAbi", "");
            String target = json.optString("targetTriple", "armv7a-linux-androideabi");
            int api = json.optInt("minimumApi", 23);
            File clang = resolve(root, json.optString("clang", "bin/clang"));
            File clangxx = resolve(root, json.optString("clangxx", "bin/clang++"));
            File sysroot = resolve(root, json.optString("sysroot", "sysroot"));
            File cmake = resolve(root, json.optString("cmake", "cmake-host/bin/cmake"));
            File cmakeRoot = resolve(root, json.optString("cmakeRoot", "cmake-host/share/cmake"));
            File make = resolve(root, json.optString("make", "prebuilt/linux-arm/bin/make"));
            File cmakeToolchain = resolve(root, json.optString("toolchainFile", "build/cmake/android.toolchain.cmake"));
            if (!"armeabi-v7a".equals(hostAbi))
                throw new IOException("This package must declare hostAbi = armeabi-v7a (compiler runs on the Android ARMv7 device).");
            if (!target.startsWith("armv7a-linux-androideabi"))
                throw new IOException("Unsupported targetTriple. Expected armv7a-linux-androideabi.");
            if (api < 23 || api > 35) throw new IOException("minimumApi must be between 23 and 35.");
            if (!isAndroidArm32Executable(clang)) throw new IOException("clang is not an Android ARMv7 (32-bit) executable.");
            if (!isAndroidArm32Executable(clangxx)) throw new IOException("clang++ is not an Android ARMv7 (32-bit) executable.");
            if (!new File(sysroot, "usr/include").isDirectory())
                throw new IOException("Sysroot is missing usr/include.");
            if (!new File(sysroot, "usr/lib").isDirectory())
                throw new IOException("Sysroot is missing usr/lib.");
            clang.setExecutable(true, true);
            clangxx.setExecutable(true, true);
            setExecutable(new File(clang.getParentFile(), "ld.lld"));
            setExecutable(cmake);
            setExecutable(make);
            boolean cmakeReady = isAndroidArm32Executable(cmake) && isAndroidArm32Executable(make)
                    && cmakeRoot.isDirectory() && cmakeToolchain.isFile();
            String version = probe(clang);
            if (version.startsWith("Unable to start") || version.startsWith("Compiler test timed out")
                    || version.startsWith("Clang returned exit code"))
                throw new IOException(version);
            return new NativeToolchainInfo(root, clang, clangxx, sysroot, cmake, cmakeRoot,
                    make, cmakeToolchain, api, true, cmakeReady,
                    "Ready — " + firstLine(version) + " | target armv7a-linux-androideabi" + api
                    + (cmakeReady ? " | CMake ready" : " | CMake package not installed"));
        } catch (Exception ex) {
            return new NativeToolchainInfo(root, null, null, null, null, null, null, null,
                    23, false, false, ex.getMessage());
        }
    }


    /** Installs the CI-bundled toolchain asset once, without a network request. */
    synchronized NativeToolchainInfo installBundledFromAssets() throws IOException {
        NativeToolchainInfo existing = getActiveToolchain();
        if (existing != null && existing.ready && existing.root != null
                && new File(existing.root, "kix-ndk.json").isFile()) return existing;
        File destination = new File(storage, "native-bundled-r30");
        if (destination.isDirectory()) deleteRecursively(destination);
        if (!destination.mkdirs()) throw new IOException("Cannot create bundled NDK destination.");
        int entries = 0;
        long expanded = 0;
        try (InputStream raw = context.getAssets().open("kix-ndk-armv7.zip");
             ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw))) {
            ZipEntry entry;
            byte[] buffer = new byte[32 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 100000) throw new IOException("Bundled NDK contains too many entries.");
                String name = entry.getName();
                if (name == null || name.startsWith("/") || name.startsWith("\\")
                        || name.contains("../") || name.equals("..") || name.contains("/.."))
                    throw new IOException("Unsafe bundled NDK path: " + name);
                File output = new File(destination, name).getCanonicalFile();
                String base = destination.getCanonicalPath() + File.separator;
                if (!output.getPath().startsWith(base)) throw new IOException("Bundled NDK path escaped its destination.");
                if (entry.isDirectory()) {
                    if (!output.exists() && !output.mkdirs()) throw new IOException("Cannot create " + output);
                } else {
                    File parent = output.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
                    try (FileOutputStream out = new FileOutputStream(output)) {
                        int read;
                        while ((read = zip.read(buffer)) != -1) {
                            expanded += read;
                            if (expanded > MAX_IMPORT_BYTES)
                                throw new IOException("Bundled NDK expanded beyond 1 GiB.");
                            out.write(buffer, 0, read);
                        }
                    }
                }
                zip.closeEntry();
            }
            markBinDirectoriesExecutable(destination, 0);
            NativeToolchainInfo result = activateCandidate(destination);
            if (!result.ready) {
                deleteRecursively(destination);
                throw new IOException("Bundled ARMv7 NDK validation failed: " + result.status);
            }
            return result;
        } catch (IOException ex) {
            deleteRecursively(destination);
            throw ex;
        }
    }

    /** Build a whole C/C++ source tree using CMake or a safe multi-translation-unit fallback. */
    BuildResult buildNativeProject(File projectRoot) {
        NativeToolchainInfo info = getActiveToolchain();
        if (info == null || !info.ready) return new BuildResult(false,
                "No compatible Android ARMv7 Clang toolchain is installed.");
        try {
            File safeRoot = projectRoot.getCanonicalFile();
            File sourceRoot = findNativeSourceRoot(safeRoot);
            if (sourceRoot == null) throw new IOException(
                    "No C/C++ source folder found. Add files under app/src/main/cpp or src/main/cpp.");
            File cmakeLists = findCMakeLists(safeRoot, sourceRoot);
            if (cmakeLists != null) {
                if (!info.cmakeReady) throw new IOException(
                        "ARMv7 Clang is installed, but the bundled CMake/Make tools are missing. Reinstall the KIX bundle.");
                return buildWithCMake(safeRoot, sourceRoot, cmakeLists, info);
            }
            return buildMultipleSources(safeRoot, sourceRoot, info);
        } catch (Exception ex) {
            return new BuildResult(false, "Native project build failed: " + safeMessage(ex));
        }
    }

    private BuildResult buildWithCMake(File projectRoot, File sourceRoot,
                                       File cmakeLists, NativeToolchainInfo info) throws Exception {
        File buildDir = new File(context.getCacheDir(), "kix-cmake-" + System.nanoTime());
        mkdir(buildDir);
        try {
            List<String> configure = new ArrayList<>();
            configure.add(info.cmake.getAbsolutePath());
            configure.add("-S"); configure.add(cmakeLists.getParentFile().getAbsolutePath());
            configure.add("-B"); configure.add(buildDir.getAbsolutePath());
            configure.add("-G"); configure.add("Unix Makefiles");
            configure.add("-DCMAKE_TOOLCHAIN_FILE=" + info.cmakeToolchain.getAbsolutePath());
            configure.add("-DCMAKE_MAKE_PROGRAM=" + info.make.getAbsolutePath());
            configure.add("-DCMAKE_BUILD_TYPE=Release");
            configure.add("-DCMAKE_SYSTEM_NAME=Android");
            configure.add("-DCMAKE_SYSTEM_VERSION=" + info.minimumApi);
            configure.add("-DANDROID_PLATFORM=android-" + info.minimumApi);
            configure.add("-DANDROID_ABI=armeabi-v7a");
            configure.add("-DANDROID_STL=c++_static");
            configure.add("-DANDROID_NDK=" + info.root.getAbsolutePath());
            configure.add("-DCMAKE_C_COMPILER=" + info.clang.getAbsolutePath());
            configure.add("-DCMAKE_CXX_COMPILER=" + info.clangxx.getAbsolutePath());
            configure.add("-DCMAKE_POSITION_INDEPENDENT_CODE=ON");

            StringBuilder log = new StringBuilder();
            int configured = runLogged(configure, projectRoot, info, log, 300000L);
            if (configured != 0) return new BuildResult(false,
                    "CMake configure failed (exit " + configured + ").\n" + log);
            List<String> build = new ArrayList<>();
            build.add(info.cmake.getAbsolutePath());
            build.add("--build"); build.add(buildDir.getAbsolutePath());
            build.add("--parallel"); build.add("2");
            int built = runLogged(build, projectRoot, info, log, 600000L);
            if (built != 0) return new BuildResult(false,
                    "CMake build failed (exit " + built + ").\n" + log);

            List<File> libraries = new ArrayList<>();
            collectNativeLibraries(buildDir, libraries, 0);
            if (libraries.isEmpty()) throw new IOException(
                    "CMake completed, but no ARMv7 .so library was produced. Add an Android SHARED library target.");
            File jniRoot = createJniOutputRoot(projectRoot);
            StringBuilder copied = new StringBuilder();
            int accepted = 0;
            for (File library : libraries) {
                if (!isAndroidArm32Executable(library)) {
                    throw new IOException("CMake emitted a non-ARM32 or invalid ELF library: " + library.getName());
                }
                File target = new File(jniRoot, library.getName());
                copyFile(library, target);
                copied.append(target.getAbsolutePath()).append('\n');
                accepted++;
            }
            return new BuildResult(true, "CMake built " + accepted + " ARMv7 shared library/libraries:\n"
                    + copied + "\n" + log);
        } finally {
            deleteRecursively(buildDir);
        }
    }

    private BuildResult buildMultipleSources(File projectRoot, File sourceRoot,
                                             NativeToolchainInfo info) throws Exception {
        List<File> sources = new ArrayList<>();
        collectNativeSources(sourceRoot, sources, 0);
        if (sources.isEmpty()) throw new IOException("No .c/.cc/.cpp/.cxx source files found.");
        if (sources.size() > 300) throw new IOException("Native project contains more than 300 source files.");
        File buildDir = new File(context.getCacheDir(), "kix-native-" + System.nanoTime());
        mkdir(buildDir);
        try {
            List<File> includeDirs = new ArrayList<>();
            includeDirs.add(sourceRoot);
            collectHeaderDirs(sourceRoot, includeDirs, 0);
            File commonInclude = new File(projectRoot, "include");
            if (commonInclude.isDirectory()) includeDirs.add(commonInclude);
            boolean hasCpp = false;
            List<File> objects = new ArrayList<>();
            StringBuilder log = new StringBuilder();
            int index = 0;
            for (File source : sources) {
                boolean cpp = isCppFile(source);
                hasCpp |= cpp;
                File object = new File(buildDir, "unit-" + (++index) + "-"
                        + Integer.toHexString(source.getAbsolutePath().hashCode()) + ".o");
                List<String> command = compilerPrefix(cpp ? info.clangxx : info.clang, info);
                command.add("-c"); command.add("-fPIC"); command.add("-O2");
                command.add("-fvisibility=hidden");
                command.add("-Wno-unused-command-line-argument");
                for (File include : includeDirs) {
                    command.add("-I"); command.add(include.getAbsolutePath());
                }
                command.add(source.getAbsolutePath());
                command.add("-o"); command.add(object.getAbsolutePath());
                int exit = runLogged(command, projectRoot, info, log, 120000L);
                if (exit != 0) return new BuildResult(false,
                        "Compile failed at " + relative(projectRoot, source) + " (exit " + exit + ").\n" + log);
                if (!object.isFile()) throw new IOException("Compiler did not create " + object.getName());
                objects.add(object);
            }

            File jniRoot = createJniOutputRoot(projectRoot);
            File output = new File(jniRoot, "libkixnative.so");
            List<String> link = compilerPrefix(hasCpp ? info.clangxx : info.clang, info);
            link.add("-shared"); link.add("-fPIC"); link.add("-O2");
            link.add("-Wl,-z,max-page-size=16384");
            link.add("-Wl,-soname,libkixnative.so");
            link.add("-o"); link.add(output.getAbsolutePath());
            for (File object : objects) link.add(object.getAbsolutePath());
            int linked = runLogged(link, projectRoot, info, log, 180000L);
            if (linked != 0) return new BuildResult(false, "Native link failed (exit " + linked + ").\n" + log);
            if (!output.isFile() || !isAndroidArm32Executable(output))
                throw new IOException("Linked output is not a valid ARMv7 ELF shared library.");
            return new BuildResult(true, "Compiled " + sources.size() + " C/C++ source file(s) into:\n"
                    + output.getAbsolutePath() + "\n\n" + log);
        } finally {
            deleteRecursively(buildDir);
        }
    }

    private List<String> compilerPrefix(File compiler, NativeToolchainInfo info) {
        List<String> command = new ArrayList<>();
        command.add(compiler.getAbsolutePath());
        command.add("--target=armv7a-linux-androideabi" + info.minimumApi);
        command.add("--sysroot=" + info.sysroot.getAbsolutePath());
        command.add("-march=armv7-a");
        command.add("-mthumb");
        return command;
    }

    private int runLogged(List<String> command, File directory, NativeToolchainInfo info,
                          StringBuilder log, long timeoutMillis) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(directory);
        builder.redirectErrorStream(true);
        java.util.Map<String, String> environment = builder.environment();
        String oldPath = environment.get("PATH");
        StringBuilder path = new StringBuilder();
        if (info.cmake != null) appendPath(path, info.cmake.getParent());
        if (info.make != null) appendPath(path, info.make.getParent());
        appendPath(path, info.clang.getParent());
        if (oldPath != null) appendPath(path, oldPath);
        environment.put("PATH", path.toString());
        String oldLibraryPath = environment.get("LD_LIBRARY_PATH");
        File runtimeLib = new File(info.root, "cmake-host/lib");
        if (runtimeLib.isDirectory()) {
            environment.put("LD_LIBRARY_PATH", runtimeLib.getAbsolutePath()
                    + (oldLibraryPath == null || oldLibraryPath.length() == 0 ? "" : File.pathSeparator + oldLibraryPath));
        }
        if (info.cmakeRoot != null) environment.put("CMAKE_ROOT", info.cmakeRoot.getAbsolutePath());
        environment.put("ANDROID_NDK_ROOT", info.root.getAbsolutePath());
        environment.put("ANDROID_NDK", info.root.getAbsolutePath());
        Process process = builder.start();
        Thread reader = new Thread(() -> {
            try (BufferedReader stream = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = stream.readLine()) != null) {
                    synchronized (log) {
                        if (log.length() < 256 * 1024) log.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {}
        }, "kix-native-output");
        reader.setDaemon(true);
        reader.start();
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (true) {
            try {
                int exit = process.exitValue();
                reader.join(1500);
                return exit;
            } catch (IllegalThreadStateException running) {
                if (System.currentTimeMillis() > deadline) {
                    process.destroy();
                    try { process.destroyForcibly(); } catch (Throwable ignored) {}
                    throw new IOException("Native compiler timed out after " + timeoutMillis / 1000 + " seconds.");
                }
                try { Thread.sleep(100); }
                catch (InterruptedException ex) {
                    process.destroy();
                    Thread.currentThread().interrupt();
                    throw new IOException("Native build interrupted.", ex);
                }
            }
        }
    }

    private static void appendPath(StringBuilder value, String path) {
        if (path == null || path.length() == 0) return;
        if (value.length() > 0) value.append(File.pathSeparator);
        value.append(path);
    }

    private static File findNativeSourceRoot(File root) {
        File[] options = {
                new File(root, "app/src/main/cpp"),
                new File(root, "src/main/cpp"),
                new File(root, "cpp"),
                root
        };
        for (File candidate : options) if (candidate.isDirectory() && containsNativeSources(candidate)) return candidate;
        return null;
    }

    private static File findCMakeLists(File projectRoot, File sourceRoot) {
        File[] options = {
                new File(sourceRoot, "CMakeLists.txt"),
                new File(projectRoot, "app/CMakeLists.txt"),
                new File(projectRoot, "CMakeLists.txt")
        };
        for (File candidate : options) if (candidate.isFile()) return candidate;
        return null;
    }

    private static File createJniOutputRoot(File projectRoot) throws IOException {
        File main = new File(projectRoot, "app/src/main");
        if (!main.isDirectory()) main = new File(projectRoot, "src/main");
        File jni = new File(main, "jniLibs/armeabi-v7a");
        if (!jni.isDirectory() && !jni.mkdirs()) throw new IOException("Cannot create " + jni.getAbsolutePath());
        return jni;
    }

    private static void collectNativeSources(File folder, List<File> result, int depth) {
        if (folder == null || !folder.isDirectory() || depth > 20 || result.size() > 300) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                String name = child.getName();
                if ("build".equals(name) || ".git".equals(name) || ".gradle".equals(name)
                        || name.startsWith("cmake-build") || "node_modules".equals(name)) continue;
                collectNativeSources(child, result, depth + 1);
            } else if (child.isFile()) {
                String name = child.getName().toLowerCase(java.util.Locale.US);
                if (name.endsWith(".c") || name.endsWith(".cc") || name.endsWith(".cpp") || name.endsWith(".cxx"))
                    result.add(child);
            }
        }
    }

    private static void collectHeaderDirs(File folder, List<File> result, int depth) {
        if (folder == null || !folder.isDirectory() || depth > 20 || result.size() > 400) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        boolean hasHeaders = false;
        for (File child : children) {
            if (child.isFile()) {
                String name = child.getName().toLowerCase(java.util.Locale.US);
                if (name.endsWith(".h") || name.endsWith(".hh") || name.endsWith(".hpp") || name.endsWith(".hxx")) {
                    hasHeaders = true; break;
                }
            }
        }
        if (hasHeaders && !result.contains(folder)) result.add(folder);
        for (File child : children) {
            if (child.isDirectory()) {
                String name = child.getName();
                if ("build".equals(name) || ".git".equals(name) || ".gradle".equals(name)
                        || name.startsWith("cmake-build")) continue;
                collectHeaderDirs(child, result, depth + 1);
            }
        }
    }

    private static boolean containsNativeSources(File folder) {
        List<File> sources = new ArrayList<>();
        collectNativeSources(folder, sources, 0);
        return !sources.isEmpty();
    }

    private static boolean isCppFile(File file) {
        String name = file.getName().toLowerCase(java.util.Locale.US);
        return name.endsWith(".cc") || name.endsWith(".cpp") || name.endsWith(".cxx");
    }

    private static void collectNativeLibraries(File folder, List<File> result, int depth) {
        if (folder == null || !folder.isDirectory() || depth > 20 || result.size() > 100) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectNativeLibraries(child, result, depth + 1);
            else if (child.isFile() && child.getName().startsWith("lib") && child.getName().endsWith(".so"))
                result.add(child);
        }
    }

    private static String relative(File root, File file) {
        try {
            String base = root.getCanonicalPath() + File.separator;
            String full = file.getCanonicalPath();
            return full.startsWith(base) ? full.substring(base.length()) : file.getName();
        } catch (IOException ex) {
            return file.getName();
        }
    }

    private static void copyFile(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        try (InputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.flush();
        }
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private static void mkdir(File folder) throws IOException {
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create " + folder);
    }

    private static void setExecutable(File file) {
        if (file != null && file.isFile()) file.setExecutable(true, true);
    }

    private static void markBinDirectoriesExecutable(File directory, int depth) {
        if (directory == null || !directory.isDirectory() || depth > 24) return;
        if ("bin".equals(directory.getName())) {
            File[] entries = directory.listFiles();
            if (entries != null) for (File file : entries) if (file.isFile()) file.setExecutable(true, true);
        }
        File[] children = directory.listFiles();
        if (children != null) for (File child : children)
            if (child.isDirectory()) markBinDirectoriesExecutable(child, depth + 1);
    }

    BuildResult buildSharedLibrary(File projectRoot, File source) {
        NativeToolchainInfo info = getActiveToolchain();
        if (info == null || !info.ready) return new BuildResult(false, "No compatible on-device ARMv7 Clang toolchain is installed.");
        try {
            File safeRoot = projectRoot.getCanonicalFile();
            File safeSource = source.getCanonicalFile();
            if (!safeSource.getPath().startsWith(safeRoot.getPath() + File.separator) || !safeSource.isFile())
                throw new IOException("Source file is outside the active project.");
            String name = safeSource.getName().toLowerCase();
            boolean cpp = name.endsWith(".cpp") || name.endsWith(".cc") || name.endsWith(".cxx");
            if (!cpp && !name.endsWith(".c")) throw new IOException("Open a .c, .cpp, .cc or .cxx file first.");
            File main = new File(projectRoot, "app/src/main");
            if (!main.isDirectory()) main = new File(projectRoot, "src/main");
            File jni = new File(main, "jniLibs/armeabi-v7a");
            if (!jni.exists() && !jni.mkdirs()) throw new IOException("Cannot create jniLibs/armeabi-v7a.");
            String baseName = safeSource.getName().replaceAll("[^A-Za-z0-9_]", "_");
            int dot = baseName.lastIndexOf('.');
            if (dot > 0) baseName = baseName.substring(0, dot);
            if (baseName.length() == 0) baseName = "native";
            File output = new File(jni, "lib" + baseName + ".so");
            File compiler = cpp ? info.clangxx : info.clang;
            String target = "armv7a-linux-androideabi" + info.minimumApi;
            java.util.List<String> command = new java.util.ArrayList<>();
            command.add(compiler.getAbsolutePath());
            command.add("--target=" + target);
            command.add("--sysroot=" + info.sysroot.getAbsolutePath());
            command.add("-fPIC");
            command.add("-shared");
            command.add("-O2");
            command.add("-Wl,-soname," + output.getName());
            if (cpp) { command.add("-stdlib=libc++"); command.add("-static-libstdc++"); }
            command.add("-o");
            command.add(output.getAbsolutePath());
            command.add(safeSource.getAbsolutePath());
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(safeRoot);
            builder.redirectErrorStream(true);
            String systemPath = System.getenv("PATH");
            builder.environment().put("PATH", compiler.getParent() + (systemPath == null ? "" : ":" + systemPath));
            Process process = builder.start();
            StringBuilder log = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader stream = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = stream.readLine()) != null) {
                        synchronized (log) {
                            if (log.length() < 160 * 1024) log.append(line).append('\n');
                        }
                    }
                } catch (IOException ignored) {}
            }, "kix-clang-output");
            reader.setDaemon(true);
            reader.start();
            long deadline = System.currentTimeMillis() + 120000L;
            while (true) {
                try {
                    int exit = process.exitValue();
                    reader.join(1000);
                    String text;
                    synchronized (log) { text = log.toString(); }
                    if (exit != 0) return new BuildResult(false, "Clang failed (exit " + exit + ").\n" + text);
                    if (!output.isFile() || output.length() == 0) return new BuildResult(false, "Compiler returned success but did not create a .so.\n" + text);
                    if (!isAndroidArm32Executable(output)) {
                        //noinspection ResultOfMethodCallIgnored
                        output.delete();
                        return new BuildResult(false, "Compiler output is not a 32-bit ARM ELF shared library.\n" + text);
                    }
                    return new BuildResult(true, "Built ARMv7 library: " + output.getAbsolutePath() + "\n" + text);
                } catch (IllegalThreadStateException running) {
                    if (System.currentTimeMillis() > deadline) {
                        process.destroy();
                        return new BuildResult(false, "Clang timed out after 120 seconds.");
                    }
                    try { Thread.sleep(100); }
                    catch (InterruptedException ex) {
                        process.destroy();
                        Thread.currentThread().interrupt();
                        return new BuildResult(false, "Build interrupted.");
                    }
                }
            }
        } catch (Exception ex) {
            return new BuildResult(false, "Native build failed: " + ex.getMessage());
        }
    }


    private NativeToolchainInfo activateCandidate(File destination) {
        String previous = preferences.getString(KEY_ACTIVE, null);
        preferences.edit().putString(KEY_ACTIVE, destination.getName()).commit();
        NativeToolchainInfo candidate = getActiveToolchain();
        if (!candidate.ready) {
            if (previous == null) preferences.edit().remove(KEY_ACTIVE).commit();
            else preferences.edit().putString(KEY_ACTIVE, previous).commit();
        }
        return candidate;
    }

    synchronized void clear() { preferences.edit().remove(KEY_ACTIVE).apply(); }

    private static String probe(File compiler) {
        try {
            Process process = new ProcessBuilder(compiler.getAbsolutePath(), "--version").redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null && output.length() < 8192) output.append(line).append('\n');
                } catch (IOException ignored) {}
            });
            reader.setDaemon(true);
            reader.start();
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    int exit = process.exitValue();
                    reader.join(500);
                    if (exit != 0) return "Clang returned exit code " + exit;
                    String versionText = output.toString();
                    if (versionText.trim().length() == 0) return "Clang version probe returned no output.";
                    return versionText;
                } catch (IllegalThreadStateException running) {
                    Thread.sleep(100);
                }
            }
            process.destroy();
            return "Compiler test timed out.";
        } catch (Exception ex) {
            return "Unable to start ARMv7 compiler: " + ex.getMessage();
        }
    }

    private static String firstLine(String value) {
        int end = value.indexOf('\n');
        return end < 0 ? value.trim() : value.substring(0, end).trim();
    }

    private static File locateRoot(File imported) {
        if (new File(imported, "kix-ndk.json").isFile()) return imported;
        File[] children = imported.listFiles();
        if (children != null) for (File child : children)
            if (child.isDirectory() && new File(child, "kix-ndk.json").isFile()) return child;
        return imported;
    }

    private static File resolve(File root, String relative) throws IOException {
        File value = new File(root, relative).getCanonicalFile();
        String base = root.getCanonicalPath() + File.separator;
        if (!value.getPath().startsWith(base)) throw new IOException("NDK manifest contains a path outside its package.");
        return value;
    }

    private static boolean isAndroidArm32Executable(File file) {
        if (file == null || !file.isFile()) return false;
        try (InputStream in = new FileInputStream(file)) {
            byte[] header = new byte[64];
            int count = 0, read;
            while (count < header.length && (read = in.read(header, count, header.length - count)) > 0) count += read;
            if (count >= 20 && header[0] == 0x7f && header[1] == 'E' && header[2] == 'L' && header[3] == 'F') {
                int elfClass = header[4] & 255, data = header[5] & 255;
                int machine = (header[18] & 255) | ((header[19] & 255) << 8);
                return elfClass == 1 && data == 1 && machine == 40;
            }
            String prefix = new String(header, 0, count, StandardCharsets.UTF_8);
            return prefix.startsWith("#!/system/bin/sh") || prefix.startsWith("#!/system/bin/env sh");
        } catch (IOException ex) { return false; }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static final class NativeToolchainInfo {
        final File root, clang, clangxx, sysroot, cmake, cmakeRoot, make, cmakeToolchain;
        final int minimumApi;
        final boolean ready, cmakeReady;
        final String status;
        NativeToolchainInfo(File root, File clang, File clangxx, File sysroot,
                            File cmake, File cmakeRoot, File make, File cmakeToolchain,
                            int minimumApi, boolean ready, boolean cmakeReady, String status) {
            this.root = root;
            this.clang = clang;
            this.clangxx = clangxx;
            this.sysroot = sysroot;
            this.cmake = cmake;
            this.cmakeRoot = cmakeRoot;
            this.make = make;
            this.cmakeToolchain = cmakeToolchain;
            this.minimumApi = minimumApi;
            this.ready = ready;
            this.cmakeReady = cmakeReady;
            this.status = status;
        }
    }
    static final class BuildResult {
        final boolean success;
        final String log;
        BuildResult(boolean success, String log) { this.success = success; this.log = log; }
    }
}
