package com.kixide.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Executes the imported KIX build-runner contract and streams its console output. */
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
        return process.waitFor();
    }
}
