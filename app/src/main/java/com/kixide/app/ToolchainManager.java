package com.kixide.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Imports, validates and remembers user-supplied KIX build toolchains. */
final class ToolchainManager {
    static final String TARGET_ABI = "armeabi-v7a";
    private static final String PREFS = "kix_toolchains";
    private static final String KEY_ACTIVE = "active_toolchain";
    private final Context context;
    private final SharedPreferences preferences;
    private final File root;

    ToolchainManager(Context context) throws IOException {
        this.context = context.getApplicationContext();
        this.preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.root = new File(this.context.getFilesDir(), "toolchains");
        if (!root.exists() && !root.mkdirs()) throw new IOException("Cannot create toolchain storage.");
    }

    synchronized ToolchainInfo importFolder(Uri treeUri) throws IOException {
        String id = "toolchain-" + System.currentTimeMillis();
        File destination = new File(root, id);
        if (!destination.mkdirs()) throw new IOException("Cannot create toolchain folder.");
        try {
            SafFileImporter.copyTree(context.getContentResolver(), treeUri, destination,
                    20000, 768L * 1024L * 1024L);
            preferences.edit().putString(KEY_ACTIVE, id).apply();
            return getActiveToolchain();
        } catch (IOException ex) {
            deleteRecursively(destination);
            throw ex;
        }
    }

    synchronized ToolchainInfo importZip(Uri zipUri) throws IOException {
        String id = "toolchain-" + System.currentTimeMillis();
        File destination = new File(root, id);
        if (!destination.mkdirs()) throw new IOException("Cannot create toolchain folder.");
        int entries = 0;
        long totalBytes = 0;
        try (InputStream raw = context.getContentResolver().openInputStream(zipUri)) {
            if (raw == null) throw new IOException("Cannot open the selected ZIP.");
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw))) {
                ZipEntry entry;
                byte[] buffer = new byte[16 * 1024];
                while ((entry = zip.getNextEntry()) != null) {
                    entries++;
                    if (entries > 20000) throw new IOException("ZIP has too many entries.");
                    String name = entry.getName();
                    if (name == null || name.startsWith("/") || name.startsWith("\\")
                            || name.contains("../") || name.equals("..") || name.contains("/..")) {
                        throw new IOException("Unsafe ZIP entry rejected: " + name);
                    }
                    File output = new File(destination, name).getCanonicalFile();
                    String base = destination.getCanonicalPath() + File.separator;
                    if (!output.getPath().startsWith(base)) throw new IOException("ZIP path traversal rejected.");
                    if (entry.isDirectory()) {
                        if (!output.exists() && !output.mkdirs()) throw new IOException("Cannot create ZIP folder.");
                    } else {
                        File parent = output.getParentFile();
                        if (!parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create ZIP folder.");
                        try (FileOutputStream out = new FileOutputStream(output)) {
                            int read;
                            while ((read = zip.read(buffer)) != -1) {
                                totalBytes += read;
                                if (totalBytes > 768L * 1024L * 1024L) throw new IOException("ZIP expands beyond 768 MB.");
                                out.write(buffer, 0, read);
                            }
                        }
                    }
                    zip.closeEntry();
                }
            }
            preferences.edit().putString(KEY_ACTIVE, id).apply();
            return getActiveToolchain();
        } catch (IOException ex) {
            deleteRecursively(destination);
            throw ex;
        }
    }

    synchronized ToolchainInfo getActiveToolchain() {
        String id = preferences.getString(KEY_ACTIVE, null);
        if (id == null) return null;
        File importedFolder = new File(root, id);
        if (!importedFolder.isDirectory()) return null;

        // ZIP archives commonly wrap the package in one top-level directory.
        File packageRoot = locatePackageRoot(importedFolder);
        File manifest = new File(packageRoot, "kix-toolchain.json");
        String name = packageRoot.getName();
        String version = "unknown";
        String hostAbi = "";
        String entrypoint = "bin/kix-build";
        String[] targetAbis = new String[0];
        String error = null;
        if (manifest.isFile()) {
            try {
                byte[] data = readSmallFile(manifest, 64 * 1024);
                JSONObject json = new JSONObject(new String(data, "UTF-8"));
                name = json.optString("name", name);
                version = json.optString("version", version);
                hostAbi = json.optString("hostAbi", "");
                entrypoint = json.optString("entrypoint", entrypoint);
                JSONArray array = json.optJSONArray("targetAbis");
                if (array != null) {
                    targetAbis = new String[array.length()];
                    for (int i = 0; i < array.length(); i++) targetAbis[i] = array.optString(i);
                }
            } catch (Exception ex) {
                error = "Invalid kix-toolchain.json: " + ex.getMessage();
            }
        } else {
            error = "Manifest missing. Add kix-toolchain.json to the toolchain root.";
        }

        File executable = new File(packageRoot, entrypoint);
        try {
            String rootPath = packageRoot.getCanonicalPath() + File.separator;
            if (!executable.getCanonicalPath().startsWith(rootPath)) {
                error = "Toolchain entrypoint points outside the imported package.";
                executable = null;
            }
        } catch (IOException ex) {
            error = "Cannot resolve toolchain entrypoint.";
            executable = null;
        }
        boolean exists = executable != null && executable.isFile();
        boolean abiListed = false;
        for (String abi : targetAbis) if (TARGET_ABI.equals(abi)) abiListed = true;
        boolean hostMatches = TARGET_ABI.equals(hostAbi);
        boolean executableCompatible = executable != null && isAndroidArm32Executable(executable);
        if (exists && executableCompatible) {
            // SAF and ZIP imports do not preserve executable permission bits.
            //noinspection ResultOfMethodCallIgnored
            executable.setExecutable(true, true);
        }
        boolean ready = error == null && exists && hostMatches && abiListed && executableCompatible;
        String status;
        if (ready) status = "Ready — ARMv7 build runner detected.";
        else if (error != null) status = error;
        else if (!hostMatches) status = "Host compiler ABI must be " + TARGET_ABI + ".";
        else if (!abiListed) status = "Toolchain manifest must list " + TARGET_ABI + " in targetAbis.";
        else if (!exists) status = "Build entrypoint not found: " + entrypoint;
        else status = "Entrypoint is not a recognized Android ARM32 executable or /system/bin/sh script.";
        return new ToolchainInfo(id, packageRoot, name, version, hostAbi, entrypoint, executable, ready, status);
    }

    private static File locatePackageRoot(File importedFolder) {
        if (new File(importedFolder, "kix-toolchain.json").isFile()) return importedFolder;
        File[] children = importedFolder.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory() && new File(child, "kix-toolchain.json").isFile()) return child;
            }
        }
        return importedFolder;
    }

    private static boolean isAndroidArm32Executable(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] header = new byte[64];
            int offset = 0;
            while (offset < header.length) {
                int n = in.read(header, offset, header.length - offset);
                if (n < 0) break;
                offset += n;
            }
            if (offset >= 20 && header[0] == 0x7f && header[1] == 'E'
                    && header[2] == 'L' && header[3] == 'F') {
                int elfClass = header[4] & 0xff;
                int data = header[5] & 0xff;
                int machine = ((header[18] & 0xff) | ((header[19] & 0xff) << 8));
                return elfClass == 1 && data == 1 && machine == 40;
            }
            String prefix = new String(header, 0, Math.max(0, offset), "UTF-8");
            return prefix.startsWith("#!/system/bin/sh") || prefix.startsWith("#!/system/bin/env sh");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static byte[] readSmallFile(File file, int max) throws IOException {
        if (file.length() > max) throw new IOException("Manifest is too large.");
        try (InputStream in = new FileInputStream(file)) {
            byte[] result = new byte[(int) file.length()];
            int offset = 0, n;
            while (offset < result.length && (n = in.read(result, offset, result.length - offset)) > 0) offset += n;
            return result;
        }
    }

    synchronized void clearActiveToolchain() {
        preferences.edit().remove(KEY_ACTIVE).apply();
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static final class ToolchainInfo {
        final String id;
        final File root;
        final String name;
        final String version;
        final String hostAbi;
        final String entrypoint;
        final File executable;
        final boolean ready;
        final String status;
        ToolchainInfo(String id, File root, String name, String version, String hostAbi,
                      String entrypoint, File executable, boolean ready, String status) {
            this.id = id; this.root = root; this.name = name; this.version = version;
            this.hostAbi = hostAbi; this.entrypoint = entrypoint; this.executable = executable;
            this.ready = ready; this.status = status;
        }
    }
}
