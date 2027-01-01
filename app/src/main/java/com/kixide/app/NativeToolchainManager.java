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
            SafFileImporter.copyTree(context.getContentResolver(), treeUri, destination, 30000, MAX_IMPORT_BYTES);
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
        if (!manifest.isFile()) return new NativeToolchainInfo(root, null, null, null, 23, false,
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
            String version = probe(clang);
            if (version.startsWith("Unable to start") || version.startsWith("Compiler test timed out")
                    || version.startsWith("Clang returned exit code"))
                throw new IOException(version);
            return new NativeToolchainInfo(root, clang, clangxx, sysroot, api, true,
                    "Ready — " + firstLine(version) + " | target armv7a-linux-androideabi" + api);
        } catch (Exception ex) {
            return new NativeToolchainInfo(root, null, null, null, 23, false, ex.getMessage());
        }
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
        final File root, clang, clangxx, sysroot;
        final int minimumApi;
        final boolean ready;
        final String status;
        NativeToolchainInfo(File root, File clang, File clangxx, File sysroot, int minimumApi, boolean ready, String status) {
            this.root = root; this.clang = clang; this.clangxx = clangxx; this.sysroot = sysroot;
            this.minimumApi = minimumApi; this.ready = ready; this.status = status;
        }
    }
    static final class BuildResult {
        final boolean success;
        final String log;
        BuildResult(boolean success, String log) { this.success = success; this.log = log; }
    }
}
