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
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** Imports and validates the complete offline Android build toolchain. */
final class ToolchainManager {
    static final String TARGET_ABI = "armeabi-v7a";
    private static final String PREFS = "kix_toolchains";
    private static final String KEY_ACTIVE = "active_toolchain";
    private static final long MAX_IMPORT_BYTES = 1024L * 1024L * 1024L;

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
                    30000, MAX_IMPORT_BYTES);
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
                    if (entries > 30000) throw new IOException("ZIP has too many entries.");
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
                                if (totalBytes > MAX_IMPORT_BYTES) throw new IOException("Toolchain ZIP expands beyond 1 GiB.");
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

        File packageRoot = locatePackageRoot(importedFolder);
        File manifest = new File(packageRoot, "kix-toolchain.json");
        String name = packageRoot.getName();
        String version = "unknown";
        String hostAbi = "";
        boolean targetAbiListed = false;
        String androidJarPath = "platforms/android-35/android.jar";
        String ecjPath = "compiler/ecj.dex.jar";
        String d8Path = "compiler/d8.dex.jar";
        String aapt2Path = "bin/aapt2";
        String zipalignPath = "bin/zipalign";
        String apksignerPath = "bin/apksigner";
        int compileSdk = 35;
        String error = null;

        if (!manifest.isFile()) {
            error = "Toolchain manifest missing: kix-toolchain.json";
        } else {
            try {
                JSONObject json = new JSONObject(new String(readSmallFile(manifest, 64 * 1024), "UTF-8"));
                name = json.optString("name", name);
                version = json.optString("version", version);
                hostAbi = json.optString("hostAbi", "");
                JSONArray targetAbis = json.optJSONArray("targetAbis");
                if (targetAbis != null) {
                    for (int i = 0; i < targetAbis.length(); i++) {
                        if (TARGET_ABI.equals(targetAbis.optString(i))) targetAbiListed = true;
                    }
                }
                androidJarPath = json.optString("androidJar", androidJarPath);
                ecjPath = json.optString("ecjDexJar", ecjPath);
                d8Path = json.optString("d8DexJar", d8Path);
                aapt2Path = json.optString("aapt2", aapt2Path);
                zipalignPath = json.optString("zipalign", zipalignPath);
                apksignerPath = json.optString("apksigner", apksignerPath);
                compileSdk = json.optInt("compileSdk", compileSdk);
            } catch (Exception ex) {
                error = "Invalid kix-toolchain.json: " + ex.getMessage();
            }
        }

        File androidJar = resolve(packageRoot, androidJarPath);
        File ecjDexJar = resolve(packageRoot, ecjPath);
        File d8DexJar = resolve(packageRoot, d8Path);
        File aapt2 = resolve(packageRoot, aapt2Path);
        File zipalign = resolve(packageRoot, zipalignPath);
        File apksigner = resolve(packageRoot, apksignerPath);

        if (error == null && !TARGET_ABI.equals(hostAbi)) {
            error = "Toolchain hostAbi must be " + TARGET_ABI + ".";
        } else if (error == null && !targetAbiListed) {
            error = "Toolchain targetAbis must include " + TARGET_ABI + ".";
        } else if (error == null && !validZip(androidJar, "android/app/Activity.class")) {
            error = "Android platform android.jar is missing or invalid: " + androidJarPath;
        } else if (error == null && !validZip(ecjDexJar, "classes.dex")) {
            error = "ECJ compiler must be a DEX-enabled JAR containing classes.dex: " + ecjPath;
        } else if (error == null && !validZip(d8DexJar, "classes.dex")) {
            error = "D8 must be supplied as a DEX-enabled JAR containing classes.dex: " + d8Path;
        } else if (error == null && !isAndroidArm32Executable(aapt2)) {
            error = "AAPT2 is missing or is not an Android ARMv7 executable: " + aapt2Path;
        } else if (error == null && !isAndroidArm32Executable(zipalign)) {
            error = "zipalign is missing or is not an Android ARMv7 executable: " + zipalignPath;
        } else if (error == null && !isAndroidArm32Executable(apksigner)) {
            error = "apksigner is missing or is not an Android ARMv7 executable: " + apksignerPath;
        }

        if (error == null) {
            aapt2.setExecutable(true, true);
            zipalign.setExecutable(true, true);
            apksigner.setExecutable(true, true);
        }
        boolean ready = error == null;
        String status = ready
                ? "Ready — ECJ, D8, AAPT2, zipalign and APK signer validated for ARMv7."
                : error;
        return new ToolchainInfo(id, packageRoot, name, version, hostAbi, compileSdk,
                androidJar, ecjDexJar, d8DexJar, aapt2, zipalign, apksigner, ready, status);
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

    private static File resolve(File root, String relative) {
        try {
            File file = new File(root, relative).getCanonicalFile();
            String base = root.getCanonicalPath() + File.separator;
            return file.getPath().startsWith(base) ? file : new File(root, "__invalid_path__");
        } catch (IOException ex) {
            return new File(root, "__invalid_path__");
        }
    }

    private static boolean validZip(File file, String requiredEntry) {
        if (file == null || !file.isFile()) return false;
        try (ZipFile zip = new ZipFile(file)) {
            return requiredEntry == null || zip.getEntry(requiredEntry) != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static boolean isAndroidArm32Executable(File file) {
        if (file == null || !file.isFile()) return false;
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
        final int compileSdk;
        final File androidJar;
        final File ecjDexJar;
        final File d8DexJar;
        final File aapt2;
        final File zipalign;
        final File apksigner;
        final boolean ready;
        final String status;

        ToolchainInfo(String id, File root, String name, String version, String hostAbi, int compileSdk,
                      File androidJar, File ecjDexJar, File d8DexJar, File aapt2, File zipalign,
                      File apksigner, boolean ready, String status) {
            this.id = id;
            this.root = root;
            this.name = name;
            this.version = version;
            this.hostAbi = hostAbi;
            this.compileSdk = compileSdk;
            this.androidJar = androidJar;
            this.ecjDexJar = ecjDexJar;
            this.d8DexJar = d8DexJar;
            this.aapt2 = aapt2;
            this.zipalign = zipalign;
            this.apksigner = apksigner;
            this.ready = ready;
            this.status = status;
        }
    }
}
