package com.kixide.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Executes the imported KIX build-runner contract and verifies the resulting APK. */
final class BuildRunner {
    interface LogSink { void onLine(String line); }

    private BuildRunner() {}

    static int run(File project, File output, String variant,
                   ToolchainManager.ToolchainInfo toolchain, LogSink sink)
            throws IOException, InterruptedException {
        if (toolchain == null || !toolchain.ready || toolchain.executable == null) {
            throw new IOException("No validated ARMv7 toolchain is active.");
        }
        if (project == null || !project.isDirectory()) throw new IOException("No active project.");
        if (!output.exists() && !output.mkdirs()) throw new IOException("Cannot create build output folder.");
        clearDirectory(output);

        ProcessBuilder builder = new ProcessBuilder(
                toolchain.executable.getAbsolutePath(),
                "--project", project.getAbsolutePath(),
                "--output", output.getAbsolutePath(),
                "--variant", variant,
                "--abi", ToolchainManager.TARGET_ABI
        );
        builder.directory(project);
        builder.redirectErrorStream(true);
        builder.environment().put("KIX_TARGET_ABI", ToolchainManager.TARGET_ABI);
        builder.environment().put("ANDROID_ABI", ToolchainManager.TARGET_ABI);
        builder.environment().put("KIX_VARIANT", variant);
        Process process = builder.start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (sink != null) sink.onLine(line);
            }
        }
        int exitCode = process.waitFor();
        if (exitCode == 0) {
            File apk = findValidApk(output, 0);
            if (apk == null) {
                throw new IOException("Build runner returned success but no valid ARMv7-compatible APK containing AndroidManifest.xml was produced.");
            }
            if (sink != null) sink.onLine("Verified APK: " + apk.getAbsolutePath());
        }
        return exitCode;
    }

    private static File findValidApk(File folder, int depth) {
        if (folder == null || depth > 5) return null;
        File[] children = folder.listFiles();
        if (children == null) return null;
        for (File child : children) {
            if (child.isDirectory()) {
                File nested = findValidApk(child, depth + 1);
                if (nested != null) return nested;
            } else if (child.isFile() && child.getName().toLowerCase().endsWith(".apk")
                    && hasAndroidManifestAndTargetAbi(child)) {
                return child;
            }
        }
        return null;
    }

    private static boolean hasAndroidManifestAndTargetAbi(File apk) {
        try (ZipFile zip = new ZipFile(apk)) {
            if (zip.getEntry("AndroidManifest.xml") == null) return false;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("lib/") && name.endsWith(".so")
                        && !name.startsWith("lib/" + ToolchainManager.TARGET_ABI + "/")) {
                    return false;
                }
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void clearDirectory(File folder) throws IOException {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) deleteRecursively(child);
    }

    private static void deleteRecursively(File file) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        if (file.exists() && !file.delete()) throw new IOException("Cannot remove previous build output: " + file.getName());
    }
}
