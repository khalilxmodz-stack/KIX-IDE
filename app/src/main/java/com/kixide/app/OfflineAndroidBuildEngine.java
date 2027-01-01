package com.kixide.app;

import android.content.Context;
import dalvik.system.DexClassLoader;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Offline Android APK pipeline:
 * AAPT2 resources -> ECJ Java compile -> D8 dex -> APK merge -> zipalign -> apksig signing.
 *
 * The tool binaries and DEX-enabled Java tool JARs are user-imported; no remote service is used.
 */
final class OfflineAndroidBuildEngine {
    interface LogSink { void log(String line); }

    static final class SigningConfig {
        final File keystore;
        final String alias;
        final String storePassword;
        final String keyPassword;

        SigningConfig(File keystore, String alias, String storePassword, String keyPassword) {
            this.keystore = keystore;
            this.alias = alias;
            this.storePassword = storePassword;
            this.keyPassword = keyPassword;
        }
    }

    static final class BuildResult {
        final File apk;
        final long elapsedMillis;
        BuildResult(File apk, long elapsedMillis) {
            this.apk = apk;
            this.elapsedMillis = elapsedMillis;
        }
    }

    private final Context context;
    private final LogSink log;

    OfflineAndroidBuildEngine(Context context, LogSink log) {
        this.context = context.getApplicationContext();
        this.log = log;
    }

    BuildResult build(File project, File outputDirectory, String variant,
                      ToolchainManager.ToolchainInfo toolchain, SigningConfig signing)
            throws Exception {
        long started = System.currentTimeMillis();
        requireToolchain(toolchain);
        if (project == null || !project.isDirectory()) throw new IOException("No active project folder.");
        if (signing == null || signing.keystore == null || !signing.keystore.isFile()) {
            throw new IOException("Import an Android signing keystore before building an APK.");
        }
        if (signing.alias == null || signing.alias.trim().length() == 0
                || signing.storePassword == null || signing.keyPassword == null) {
            throw new IOException("Signing alias and both keystore passwords are required.");
        }

        File app = new File(project, "app").isDirectory() ? new File(project, "app") : project;
        File manifest = firstExisting(new File(app, "src/main/AndroidManifest.xml"),
                new File(app, "AndroidManifest.xml"));
        if (manifest == null) throw new IOException("AndroidManifest.xml was not found in app/src/main or project root.");
        File javaRoot = new File(app, "src/main/java");
        File resRoot = new File(app, "src/main/res");
        File assetsRoot = new File(app, "src/main/assets");
        File jniRoot = new File(app, "src/main/jniLibs");
        File libsRoot = new File(app, "libs");

        int minSdk = readManifestInt(manifest, "minSdkVersion", 23);
        int targetSdk = readManifestInt(manifest, "targetSdkVersion", Math.max(28, minSdk));
        if (minSdk < 21) log("Note: minSdk " + minSdk + " is below the tested KIX IDE baseline (21).");

        File work = new File(context.getCacheDir(), "kix-build-" + System.currentTimeMillis());
        if (!work.mkdirs()) throw new IOException("Cannot create temporary build directory.");
        File generated = new File(work, "generated");
        File classes = new File(work, "classes");
        File dex = new File(work, "dex");
        File tmp = new File(work, "tmp");
        mkdir(generated); mkdir(classes); mkdir(dex); mkdir(tmp);
        try {
            log("KIX offline build started");
            log("Project: " + project.getName());
            log("Variant: " + variant.toUpperCase(Locale.US));
            log("Target ABI: " + ToolchainManager.TARGET_ABI);
            log("Compile SDK: " + toolchain.compileSdk + " | minSdk: " + minSdk + " | targetSdk: " + targetSdk);

            File resourceApk = new File(work, "resources.ap_");
            compileAndLinkResources(toolchain, app, manifest, resRoot, generated, resourceApk, minSdk, targetSdk, work);

            List<File> javaSources = new ArrayList<>();
            collectFiles(javaRoot, ".java", javaSources);
            collectFiles(generated, ".java", javaSources);
            if (javaSources.isEmpty()) {
                throw new IOException("No Java source files found. Add source files under app/src/main/java.");
            }
            log("Compiling " + javaSources.size() + " Java source file(s) with Eclipse Compiler (ECJ)...");
            compileJava(toolchain, javaSources, classes, libsRoot, tmp);

            File classesJar = new File(work, "classes.jar");
            jarDirectory(classes, classesJar);
            log("Converting Java bytecode to DEX with D8...");
            runD8(toolchain, classesJar, libsRoot, dex, minSdk, tmp);

            File unsignedApk = new File(work, "unsigned.apk");
            log("Assembling resources, DEX, assets and ARMv7 native libraries...");
            assembleApk(resourceApk, dex, assetsRoot, jniRoot, unsignedApk);

            File alignedApk = new File(work, "aligned.apk");
            log("Running zipalign...");
            runCommand(new String[] {
                    toolchain.zipalign.getAbsolutePath(), "-f", "-p", "4",
                    unsignedApk.getAbsolutePath(), alignedApk.getAbsolutePath()
            }, project, tmp, "zipalign", toolchain);

            mkdir(outputDirectory);
            File finalApk = new File(outputDirectory, project.getName() + "-" + variant + ".apk");
            if (finalApk.exists() && !finalApk.delete()) throw new IOException("Cannot replace previous APK.");
            log("Signing APK with the imported apksig library...");
            signAndVerify(toolchain, alignedApk, finalApk, signing, minSdk, tmp);
            log("APK signature verified.");
            verifyApk(finalApk);
            log("BUILD SUCCESSFUL");
            log("APK: " + finalApk.getAbsolutePath());
            return new BuildResult(finalApk, System.currentTimeMillis() - started);
        } finally {
            deleteRecursively(work);
        }
    }

    private void compileAndLinkResources(ToolchainManager.ToolchainInfo toolchain, File app, File manifest,
                                         File resRoot, File generated, File resourceApk,
                                         int minSdk, int targetSdk, File work) throws Exception {
        File effectiveManifest = ensureManifestPackage(manifest, app, work);
        File compiledResources = new File(work, "compiled-resources.zip");
        List<String> args = new ArrayList<>();
        args.add(toolchain.aapt2.getAbsolutePath());
        args.add("compile");
        args.add("--dir");
        args.add(resRoot.getAbsolutePath());
        args.add("-o");
        args.add(compiledResources.getAbsolutePath());
        if (resRoot.isDirectory() && hasFiles(resRoot)) {
            log("Compiling Android resources with AAPT2...");
            runCommand(args.toArray(new String[0]), resRoot, work, "aapt2 compile", toolchain);
        } else {
            log("No res/ directory content found; skipping AAPT2 resource compile.");
        }

        List<String> link = new ArrayList<>();
        link.add(toolchain.aapt2.getAbsolutePath());
        link.add("link");
        link.add("-o");
        link.add(resourceApk.getAbsolutePath());
        link.add("--manifest");
        link.add(effectiveManifest.getAbsolutePath());
        link.add("-I");
        link.add(toolchain.androidJar.getAbsolutePath());
        link.add("--java");
        link.add(generated.getAbsolutePath());
        link.add("--min-sdk-version");
        link.add(String.valueOf(minSdk));
        link.add("--target-sdk-version");
        link.add(String.valueOf(targetSdk));
        link.add("--auto-add-overlay");
        if (compiledResources.isFile() && compiledResources.length() > 0) {
            link.add("-R");
            link.add(compiledResources.getAbsolutePath());
        }
        log("Linking Android manifest and resources...");
        runCommand(link.toArray(new String[0]), effectiveManifest.getParentFile(), work, "aapt2 link", toolchain);
        if (!resourceApk.isFile() || resourceApk.length() == 0) {
            throw new IOException("AAPT2 did not create resources.ap_.");
        }
    }

    private void compileJava(ToolchainManager.ToolchainInfo toolchain, List<File> sources,
                             File classes, File libsRoot, File optimized) throws Exception {
        StringBuilder command = new StringBuilder();
        command.append("-proc:none -encoding UTF-8 -source 8 -target 8 ");
        command.append("-bootclasspath ").append(quote(toolchain.androidJar.getAbsolutePath())).append(' ');
        List<File> classpath = new ArrayList<>();
        classpath.add(toolchain.androidJar);
        collectFiles(libsRoot, ".jar", classpath);
        if (!classpath.isEmpty()) {
            command.append("-classpath ");
            for (int i = 0; i < classpath.size(); i++) {
                if (i > 0) command.append(File.pathSeparator);
                command.append(quote(classpath.get(i).getAbsolutePath()));
            }
            command.append(' ');
        }
        command.append("-d ").append(quote(classes.getAbsolutePath())).append(' ');
        for (File source : sources) command.append(quote(source.getAbsolutePath())).append(' ');

        Class<?> compiler;
        try {
            // Prefer the ECJ library packaged inside KIX so an imported DEX ECJ JAR is optional.
            compiler = Class.forName("org.eclipse.jdt.core.compiler.batch.BatchCompiler");
        } catch (ClassNotFoundException embeddedMissing) {
            File optimizedDex = new File(optimized, "ecj");
            mkdir(optimizedDex);
            DexClassLoader loader = new DexClassLoader(
                    toolchain.ecjDexJar.getAbsolutePath(), optimizedDex.getAbsolutePath(),
                    null, context.getClassLoader());
            compiler = Class.forName("org.eclipse.jdt.core.compiler.batch.BatchCompiler", true, loader);
        }
        Method compile = findBatchCompileMethod(compiler);
        StringWriter output = new StringWriter();
        StringWriter errors = new StringWriter();
        PrintWriter out = new PrintWriter(output);
        PrintWriter err = new PrintWriter(errors);
        Object success = compile.invoke(null, command.toString(), out, err, null);
        out.flush();
        err.flush();
        if (output.getBuffer().length() > 0) log(output.toString());
        if (errors.getBuffer().length() > 0) log(errors.toString());
        if (!(success instanceof Boolean) || !((Boolean) success)) {
            throw new IOException("Java compilation failed. Review ECJ diagnostics above.");
        }
    }

    private Method findBatchCompileMethod(Class<?> compiler) throws NoSuchMethodException {
        for (Method method : compiler.getMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if ("compile".equals(method.getName()) && params.length == 4
                    && params[0] == String.class && PrintWriter.class.isAssignableFrom(params[1])
                    && PrintWriter.class.isAssignableFrom(params[2])) return method;
        }
        throw new NoSuchMethodException("ECJ BatchCompiler.compile(String, PrintWriter, PrintWriter, CompilationProgress) not found.");
    }

    private void runD8(ToolchainManager.ToolchainInfo toolchain, File classesJar,
                       File libsRoot, File dexOutput, int minSdk, File optimized) throws Exception {
        File optimizedDex = new File(optimized, "d8");
        mkdir(optimizedDex);
        DexClassLoader loader = new DexClassLoader(
                toolchain.d8DexJar.getAbsolutePath(), optimizedDex.getAbsolutePath(),
                null, context.getClassLoader());
        Class<?> d8 = Class.forName("com.android.tools.r8.D8", true, loader);
        Method main = d8.getMethod("main", String[].class);
        List<String> args = new ArrayList<>();
        args.add("--min-api");
        args.add(String.valueOf(minSdk));
        args.add("--lib");
        args.add(toolchain.androidJar.getAbsolutePath());
        args.add("--output");
        args.add(dexOutput.getAbsolutePath());
        args.add(classesJar.getAbsolutePath());
        List<File> dependencies = new ArrayList<>();
        collectFiles(libsRoot, ".jar", dependencies);
        for (File dependency : dependencies) args.add(dependency.getAbsolutePath());
        try {
            main.invoke(null, (Object) args.toArray(new String[0]));
        } catch (java.lang.reflect.InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            throw new IOException("D8 failed: " + (cause == null ? ex.getMessage() : cause.toString()), cause);
        }
        if (!new File(dexOutput, "classes.dex").isFile()) {
            throw new IOException("D8 completed without producing classes.dex.");
        }
    }

    private void assembleApk(File resourcesApk, File dexDirectory, File assetsRoot,
                             File jniRoot, File output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(output))) {
            copyZipEntries(resourcesApk, zip);
            List<File> dexFiles = new ArrayList<>();
            collectFiles(dexDirectory, ".dex", dexFiles);
            Collections.sort(dexFiles, new Comparator<File>() {
            @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
            if (dexFiles.isEmpty()) throw new IOException("D8 produced no DEX files.");
            for (File dex : dexFiles) addFile(zip, dex, dex.getName());

            List<File> assets = new ArrayList<>();
            collectAllFiles(assetsRoot, assets);
            for (File asset : assets) {
                String relative = relativeTo(assetsRoot, asset);
                addFile(zip, asset, "assets/" + relative);
            }

            File abiRoot = new File(jniRoot, ToolchainManager.TARGET_ABI);
            List<File> nativeLibraries = new ArrayList<>();
            collectFiles(abiRoot, ".so", nativeLibraries);
            File[] jniAbis = jniRoot.listFiles();
            if (jniAbis != null) {
                for (File abi : jniAbis) {
                    if (abi.isDirectory() && !ToolchainManager.TARGET_ABI.equals(abi.getName())
                            && containsSoFiles(abi)) {
                        throw new IOException("Project contains native libraries for " + abi.getName()
                                + ". KIX is building only " + ToolchainManager.TARGET_ABI + ".");
                    }
                }
            }
            for (File library : nativeLibraries) {
                if (!isArm32Elf(library)) throw new IOException("Native library is not ELF ARM32: " + library.getName());
                addFile(zip, library, "lib/" + ToolchainManager.TARGET_ABI + "/" + relativeTo(abiRoot, library));
            }
        }
    }

    private void copyZipEntries(File source, ZipOutputStream target) throws IOException {
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(source))) {
            ZipEntry entry;
            byte[] buffer = new byte[16 * 1024];
            while ((entry = in.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || name.startsWith("META-INF/") || name.endsWith(".dex")) continue;
                target.putNextEntry(new ZipEntry(name));
                int read;
                while ((read = in.read(buffer)) != -1) target.write(buffer, 0, read);
                target.closeEntry();
            }
        }
    }

    private void addFile(ZipOutputStream zip, File file, String entryName) throws IOException {
        zip.putNextEntry(new ZipEntry(entryName.replace(File.separatorChar, '/')));
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) zip.write(buffer, 0, read);
        }
        zip.closeEntry();
    }

    private void runCommand(String[] command, File directory, File temporary, String label,
                            ToolchainManager.ToolchainInfo toolchain) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(directory);
        builder.redirectErrorStream(true);
        java.util.Map<String, String> environment = builder.environment();
        environment.put("TMPDIR", temporary.getAbsolutePath());
        if (toolchain != null) {
            File binDirectory = toolchain.aapt2.getParentFile();
            File libraryDirectory = new File(toolchain.root, "lib");
            String oldPath = environment.get("PATH");
            environment.put("PATH", binDirectory.getAbsolutePath()
                    + (oldPath == null ? "" : File.pathSeparator + oldPath));
            String oldLibraryPath = environment.get("LD_LIBRARY_PATH");
            StringBuilder libraryPath = new StringBuilder();
            if (libraryDirectory.isDirectory()) libraryPath.append(libraryDirectory.getAbsolutePath());
            if (binDirectory.isDirectory()) {
                if (libraryPath.length() > 0) libraryPath.append(File.pathSeparator);
                libraryPath.append(binDirectory.getAbsolutePath());
            }
            if (oldLibraryPath != null && oldLibraryPath.length() > 0) {
                if (libraryPath.length() > 0) libraryPath.append(File.pathSeparator);
                libraryPath.append(oldLibraryPath);
            }
            if (libraryPath.length() > 0) environment.put("LD_LIBRARY_PATH", libraryPath.toString());
            environment.put("KIX_TOOLCHAIN_ROOT", toolchain.root.getAbsolutePath());
            environment.put("ANDROID_SDK_ROOT", toolchain.root.getAbsolutePath());
        }
        Process process;
        try {
            process = builder.start();
        } catch (IOException ex) {
            throw new IOException("Could not start " + label + ": " + ex.getMessage(), ex);
        }
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
                log(line);
            }
        }
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IOException(label + " exited with code " + exit
                    + (output.length() == 0 ? "." : ":\n" + output));
        }
    }

    private void signAndVerify(ToolchainManager.ToolchainInfo toolchain, File inputApk,
                               File outputApk, SigningConfig config, int minSdk, File optimized)
            throws Exception {
        File optimizedDex = new File(optimized, "apksig");
        mkdir(optimizedDex);
        DexClassLoader loader = new DexClassLoader(
                toolchain.apksigDexJar.getAbsolutePath(), optimizedDex.getAbsolutePath(),
                null, context.getClassLoader());

        char[] storePassword = config.storePassword.toCharArray();
        char[] keyPassword = config.keyPassword.toCharArray();
        KeyStore keyStore = null;
        Exception loadFailure = null;
        try {
            String[] types = new String[] {"PKCS12", "JKS"};
            for (String type : types) {
                try {
                    KeyStore candidate = KeyStore.getInstance(type);
                    try (FileInputStream in = new FileInputStream(config.keystore)) {
                        candidate.load(in, storePassword);
                    }
                    keyStore = candidate;
                    break;
                } catch (Exception ex) {
                    loadFailure = ex;
                }
            }
            if (keyStore == null) {
                throw new IOException("Could not open signing keystore as PKCS12 or JKS.",
                        loadFailure);
            }

            Key key = keyStore.getKey(config.alias, keyPassword);
            if (!(key instanceof PrivateKey)) {
                throw new IOException("The selected keystore alias does not contain a private key.");
            }
            Certificate[] chain = keyStore.getCertificateChain(config.alias);
            if (chain == null || chain.length == 0) {
                Certificate certificate = keyStore.getCertificate(config.alias);
                if (certificate == null) throw new IOException("No signing certificate found for alias " + config.alias + ".");
                chain = new Certificate[] { certificate };
            }
            List<X509Certificate> certificates = new ArrayList<>();
            for (Certificate certificate : chain) {
                if (!(certificate instanceof X509Certificate)) {
                    throw new IOException("Signing certificate is not X.509.");
                }
                certificates.add((X509Certificate) certificate);
            }

            Class<?> signerConfigBuilderClass =
                    Class.forName("com.android.apksig.ApkSigner$SignerConfig$Builder", true, loader);
            Object signerConfigBuilder = signerConfigBuilderClass
                    .getConstructor(String.class, PrivateKey.class, List.class)
                    .newInstance(config.alias, (PrivateKey) key, certificates);
            Object signerConfig = signerConfigBuilderClass.getMethod("build").invoke(signerConfigBuilder);

            Class<?> signerBuilderClass = Class.forName("com.android.apksig.ApkSigner$Builder", true, loader);
            Object signerBuilder = signerBuilderClass.getConstructor(List.class)
                    .newInstance(Collections.singletonList(signerConfig));
            signerBuilderClass.getMethod("setInputApk", File.class).invoke(signerBuilder, inputApk);
            signerBuilderClass.getMethod("setOutputApk", File.class).invoke(signerBuilder, outputApk);
            signerBuilderClass.getMethod("setMinSdkVersion", int.class).invoke(signerBuilder, minSdk);
            signerBuilderClass.getMethod("setV1SigningEnabled", boolean.class).invoke(signerBuilder, true);
            signerBuilderClass.getMethod("setV2SigningEnabled", boolean.class).invoke(signerBuilder, true);
            Object signer = signerBuilderClass.getMethod("build").invoke(signerBuilder);
            signer.getClass().getMethod("sign").invoke(signer);

            Class<?> verifierBuilderClass = Class.forName("com.android.apksig.ApkVerifier$Builder", true, loader);
            Object verifierBuilder = verifierBuilderClass.getConstructor(File.class).newInstance(outputApk);
            Object verifier = verifierBuilderClass.getMethod("build").invoke(verifierBuilder);
            Object verification = verifier.getClass().getMethod("verify").invoke(verifier);
            Object verified = verification.getClass().getMethod("isVerified").invoke(verification);
            if (!(verified instanceof Boolean) || !((Boolean) verified)) {
                String details = "";
                try {
                    Object errors = verification.getClass().getMethod("getErrors").invoke(verification);
                    details = String.valueOf(errors);
                } catch (Exception ignored) {}
                throw new IOException("APK signature verification failed: " + details);
            }
        } catch (java.lang.reflect.InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            throw new IOException("apksig failed: " + (cause == null ? ex.getMessage() : cause.toString()), cause);
        } finally {
            Arrays.fill(storePassword, '\0');
            Arrays.fill(keyPassword, '\0');
        }
    }

    private void verifyApk(File apk) throws IOException {
        if (!apk.isFile() || apk.length() < 1024) throw new IOException("Signed APK is missing or unexpectedly small.");
        boolean manifest = false;
        boolean dex = false;
        try (ZipFile zip = new ZipFile(apk)) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if ("AndroidManifest.xml".equals(name)) manifest = true;
                if ("classes.dex".equals(name)) dex = true;
                if (name.startsWith("lib/") && name.endsWith(".so")
                        && !name.startsWith("lib/" + ToolchainManager.TARGET_ABI + "/")) {
                    throw new IOException("APK includes a non-ARMv7 native library: " + name);
                }
            }
        } catch (IOException ex) {
            throw new IOException("Final APK is not a valid ZIP archive: " + ex.getMessage(), ex);
        }
        if (!manifest) throw new IOException("Final APK is missing AndroidManifest.xml.");
        if (!dex) throw new IOException("Final APK is missing classes.dex.");
    }

    private File ensureManifestPackage(File manifest, File app, File work) throws IOException {
        String xml = readText(manifest);
        if (Pattern.compile("\\bpackage\\s*=").matcher(xml).find()) return manifest;

        // R.java belongs to the Gradle namespace; applicationId is only the installed package ID.
        String packageName = readGradleValue(new File(app, "build.gradle"), "namespace");
        if (packageName == null) packageName = readGradleValue(new File(app.getParentFile(), "build.gradle"), "namespace");
        if (packageName == null) packageName = readGradleValue(new File(app, "build.gradle"), "applicationId");
        if (packageName == null) packageName = "com.kixide.generated";

        Matcher root = Pattern.compile("<manifest\\b").matcher(xml);
        if (!root.find()) throw new IOException("AndroidManifest.xml has no <manifest> root element.");
        int insertAt = root.end();
        String updated = xml.substring(0, insertAt) + " package=\"" + packageName + "\"" + xml.substring(insertAt);
        File generatedManifest = new File(work, "AndroidManifest.xml");
        try (FileOutputStream out = new FileOutputStream(generatedManifest)) {
            out.write(updated.getBytes(StandardCharsets.UTF_8));
        }
        log("Manifest package attribute was missing; using " + packageName + ".");
        return generatedManifest;
    }

    private static String readGradleValue(File gradleFile, String key) {
        if (!gradleFile.isFile()) return null;
        try {
            Matcher matcher = Pattern.compile("\\b" + key + "\\s*(?:=\\s*)?[\\\"']([^\\\"']+)[\\\"']")
                    .matcher(readText(gradleFile));
            return matcher.find() ? matcher.group(1).trim() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int readManifestInt(File manifest, String key, int fallback) {
        try {
            String text = readText(manifest);
            Matcher matcher = Pattern.compile("android:" + key + "\\s*=\\s*['\"]([0-9]+)['\"]")
                    .matcher(text);
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String readText(File file) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    private static void requireToolchain(ToolchainManager.ToolchainInfo toolchain) throws IOException {
        if (toolchain == null || !toolchain.ready) {
            throw new IOException(toolchain == null ? "Import the offline Android toolchain first." : toolchain.status);
        }
    }

    private static File firstExisting(File a, File b) {
        if (a.isFile()) return a;
        if (b.isFile()) return b;
        return null;
    }

    private static void mkdir(File folder) throws IOException {
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("Cannot create folder: " + folder);
    }

    private static boolean hasFiles(File folder) {
        File[] files = folder.listFiles();
        if (files == null) return false;
        for (File file : files) {
            if (file.isFile()) return true;
            if (file.isDirectory() && hasFiles(file)) return true;
        }
        return false;
    }

    private static boolean containsSoFiles(File folder) {
        List<File> files = new ArrayList<>();
        collectFiles(folder, ".so", files);
        return !files.isEmpty();
    }

    private static boolean isArm32Elf(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] h = new byte[20];
            if (in.read(h) < h.length) return false;
            return h[0] == 0x7f && h[1] == 'E' && h[2] == 'L' && h[3] == 'F'
                    && h[4] == 1 && h[5] == 1
                    && (((h[18] & 0xff) | ((h[19] & 0xff) << 8)) == 40);
        } catch (IOException ex) {
            return false;
        }
    }

    private static void collectFiles(File folder, String suffix, List<File> result) {
        if (folder == null || !folder.isDirectory()) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectFiles(child, suffix, result);
            else if (child.isFile() && child.getName().toLowerCase(Locale.US).endsWith(suffix)) result.add(child);
        }
    }

    private static void collectAllFiles(File folder, List<File> result) {
        if (folder == null || !folder.isDirectory()) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectAllFiles(child, result);
            else if (child.isFile()) result.add(child);
        }
    }

    private static boolean containsJavaOrDexClassFiles(File folder) {
        return folder != null && folder.isDirectory() && folder.list() != null;
    }

    private static void jarDirectory(File directory, File output) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(new FileOutputStream(output))) {
            List<File> files = new ArrayList<>();
            collectAllFiles(directory, files);
            for (File file : files) addJarFile(jar, directory, file);
        }
    }

    private static void addJarFile(JarOutputStream jar, File root, File file) throws IOException {
        String name = relativeTo(root, file);
        jar.putNextEntry(new JarEntry(name));
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) jar.write(buffer, 0, read);
        }
        jar.closeEntry();
    }

    private static String relativeTo(File root, File file) {
        String base = root.getAbsolutePath();
        String full = file.getAbsolutePath();
        if (full.startsWith(base + File.separator)) return full.substring(base.length() + 1);
        return file.getName();
    }

    private void log(String line) {
        if (log != null && line != null && line.length() > 0) log.log(line);
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
