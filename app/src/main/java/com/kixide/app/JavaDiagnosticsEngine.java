package com.kixide.app;

import android.content.Context;

import org.eclipse.jdt.core.compiler.batch.BatchCompiler;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the real Eclipse Java compiler against every Java source in the active Android module. */
final class JavaDiagnosticsEngine {
    private static final int MAX_SOURCES = 700;
    private static final long MAX_SINGLE_SOURCE = 1024L * 1024L;
    private static final long MAX_TOTAL_SOURCE = 24L * 1024L * 1024L;
    private static final Pattern NAMESPACE = Pattern.compile("\\bnamespace\\s*(?:=\\s*)?[\"']([^\"']+)[\"']");
    private static final Pattern MANIFEST_PACKAGE = Pattern.compile("\\bpackage\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern DIAGNOSTIC_HEADER = Pattern.compile(
            "^\\s*\\d+\\.\\s+(ERROR|WARNING|INFO)\\s+in\\s+(.+?)\\s+\\(at line\\s+(\\d+)\\)\\s*$");
    private final Context context;

    JavaDiagnosticsEngine(Context context) {
        this.context = context.getApplicationContext();
    }

    Result analyze(File projectRoot, File activeFile, String activeBuffer,
                   ToolchainManager.ToolchainInfo toolchain) {
        long started = System.currentTimeMillis();
        if (projectRoot == null || !projectRoot.isDirectory()) {
            return Result.unavailable("No active project is open.", started);
        }
        if (toolchain == null || !toolchain.ready || toolchain.androidJar == null
                || !toolchain.androidJar.isFile()) {
            return Result.unavailable("Import the Android SDK toolchain to enable real Java diagnostics. Structural checks remain available.", started);
        }

        File app = new File(projectRoot, "app").isDirectory() ? new File(projectRoot, "app") : projectRoot;
        File sourceRoot = new File(app, "src/main/java");
        if (!sourceRoot.isDirectory()) sourceRoot = new File(app, "src");
        List<File> sources = new ArrayList<>();
        collectJava(sourceRoot, sources, 0);
        if (sources.size() > MAX_SOURCES) {
            return Result.unavailable("Project has more than " + MAX_SOURCES
                    + " Java files. Reduce the source set before live diagnostics.", started);
        }

        long total = 0;
        for (File file : sources) {
            if (file.length() > MAX_SINGLE_SOURCE) {
                return Result.unavailable("Skipping full diagnostics because " + file.getName()
                        + " exceeds 1 MB.", started);
            }
            total += file.length();
            if (total > MAX_TOTAL_SOURCE) {
                return Result.unavailable("Project Java sources exceed the 24 MB live-analysis limit.", started);
            }
        }

        File work = new File(context.getCacheDir(), "kix-java-diagnostics-" + System.nanoTime());
        File generated = new File(work, "generated");
        File classes = new File(work, "classes");
        try {
            mkdir(work);
            mkdir(generated);
            mkdir(classes);

            String namespace = findNamespace(app);
            if (namespace != null) {
                writeGeneratedSources(app, generated, namespace);
            }

            List<File> compileSources = new ArrayList<>(sources);
            if (activeFile != null && activeBuffer != null && activeFile.isFile()
                    && isInside(projectRoot, activeFile)) {
                File activeSnapshot = new File(work, "active-source.java");
                writeText(activeSnapshot, activeBuffer);
                compileSources.removeIf(file -> sameFile(file, activeFile));
                compileSources.add(activeSnapshot);
            }
            collectJava(generated, compileSources, 0);

            if (compileSources.isEmpty()) {
                return new Result(true, false, new ArrayList<>(),
                        "No Java files found under app/src/main/java.", System.currentTimeMillis() - started);
            }
            Collections.sort(compileSources, Comparator.comparing(File::getAbsolutePath));

            String command = buildCompilerCommand(app, toolchain, classes, compileSources);
            StringWriter standardOutput = new StringWriter();
            StringWriter standardError = new StringWriter();
            PrintWriter out = new PrintWriter(standardOutput);
            PrintWriter err = new PrintWriter(standardError);
            boolean success = BatchCompiler.compile(command, out, err, null);
            out.flush();
            err.flush();

            String compilerText = standardOutput.toString();
            if (standardError.getBuffer().length() > 0) {
                compilerText += (compilerText.length() == 0 ? "" : "\n")
                        + standardError.toString();
            }
            List<Diagnostic> diagnostics = parseDiagnostics(compilerText, projectRoot, activeSnapshotPath(work), activeFile);
            String summary = success
                    ? "ECJ: no errors." : "ECJ found " + count(diagnostics, "ERROR")
                    + " error(s) and " + count(diagnostics, "WARNING") + " warning(s).";
            return new Result(true, success, diagnostics, summary,
                    System.currentTimeMillis() - started);
        } catch (Throwable ex) {
            return Result.unavailable("ECJ analysis failed: " + safeMessage(ex), started);
        } finally {
            deleteRecursively(work);
        }
    }

    private static File activeSnapshotPath(File work) {
        return new File(work, "active-source.java");
    }

    private static String buildCompilerCommand(File app, ToolchainManager.ToolchainInfo toolchain,
                                               File classes, List<File> sources) throws IOException {
        List<File> classpath = new ArrayList<>();
        classpath.add(toolchain.androidJar);
        File libs = new File(app, "libs");
        collectJars(libs, classpath, 0);
        StringBuilder command = new StringBuilder();
        command.append("-proc:none -encoding UTF-8 -source 8 -target 8 ");
        command.append("-warn:none ");
        command.append("-bootclasspath ").append(quote(toolchain.androidJar.getAbsolutePath())).append(' ');
        StringBuilder joinedClasspath = new StringBuilder();
        for (File entry : classpath) {
            if (joinedClasspath.length() > 0) joinedClasspath.append(File.pathSeparator);
            joinedClasspath.append(entry.getAbsolutePath());
        }
        command.append("-classpath ").append(quote(joinedClasspath.toString())).append(' ');
        command.append("-d ").append(quote(classes.getAbsolutePath())).append(' ');
        for (File source : sources) {
            command.append(quote(source.getAbsolutePath())).append(' ');
        }
        return command.toString();
    }

    private static List<Diagnostic> parseDiagnostics(String output, File projectRoot, File activeSnapshot, File activeOriginal) {
        List<Diagnostic> result = new ArrayList<>();
        if (output == null || output.length() == 0) return result;
        String[] lines = output.replace("\r", "").split("\n");
        for (int i = 0; i < lines.length; i++) {
            Matcher header = DIAGNOSTIC_HEADER.matcher(lines[i]);
            if (!header.matches()) continue;

            String severity = header.group(1);
            String pathText = header.group(2).trim();
            int line = parseInt(header.group(3), 1);
            int column = 1;
            String snippet = "";
            String message = "";
            int cursor = i + 1;

            if (cursor < lines.length && lines[cursor].trim().length() > 0
                    && !DIAGNOSTIC_HEADER.matcher(lines[cursor]).matches()) {
                snippet = lines[cursor];
                cursor++;
            }
            if (cursor < lines.length && lines[cursor].contains("^")) {
                column = Math.max(1, lines[cursor].indexOf('^') + 1);
                cursor++;
            }
            while (cursor < lines.length) {
                String value = lines[cursor].trim();
                if (value.length() == 0 || value.startsWith("----------")
                        || DIAGNOSTIC_HEADER.matcher(lines[cursor]).matches()) break;
                if (message.length() > 0) message += " ";
                message += value;
                cursor++;
            }
            if (message.length() == 0) message = severity + " reported by ECJ.";

            File file = resolveDiagnosticFile(pathText, projectRoot, activeSnapshot, activeOriginal);
            result.add(new Diagnostic(file, file == null ? pathText : file.getName(),
                    line, column, severity, message, snippet));
            i = Math.max(i, cursor - 1);
        }
        Collections.sort(result, (a, b) -> {
            int rank = severityRank(a.severity) - severityRank(b.severity);
            if (rank != 0) return rank;
            int file = a.displayFile.compareToIgnoreCase(b.displayFile);
            if (file != 0) return file;
            return a.line - b.line;
        });
        return result;
    }

    private static File resolveDiagnosticFile(String value, File projectRoot, File snapshot) {
        try {
            File file = new File(value);
            if (!file.isAbsolute()) file = new File(projectRoot, value);
            file = file.getCanonicalFile();
            if (file.equals(snapshot.getCanonicalFile())) return activeOriginal;
            return isInside(projectRoot, file) ? file : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int count(List<Diagnostic> diagnostics, String severity) {
        int count = 0;
        for (Diagnostic issue : diagnostics) if (severity.equals(issue.severity)) count++;
        return count;
    }

    private static int severityRank(String value) {
        if ("ERROR".equals(value)) return 0;
        if ("WARNING".equals(value)) return 1;
        return 2;
    }

    private static void writeGeneratedSources(File app, File generatedRoot, String namespace)
            throws IOException {
        File javaPackage = new File(generatedRoot, namespace.replace('.', File.separatorChar));
        mkdir(javaPackage);
        File resRoot = new File(app, "src/main/res");
        Map<String, Set<String>> resources = scanResources(resRoot);
        StringBuilder r = new StringBuilder("package ").append(namespace).append(";\n")
                .append("public final class R {\n");
        for (Map.Entry<String, Set<String>> entry : resources.entrySet()) {
            r.append(" public static final class ").append(entry.getKey()).append(" {\n");
            for (String name : entry.getValue()) {
                r.append("  public static int ").append(name).append(";\n");
            }
            r.append(" }\n");
        }
        r.append("}\n");
        writeText(new File(javaPackage, "R.java"), r.toString());

        String appId = namespace;
        String gradle = readSmallText(new File(app, "build.gradle"), 256 * 1024);
        Matcher appIdMatcher = Pattern.compile("\\bapplicationId\\s*(?:=\\s*)?[\"']([^\"']+)[\"']")
                .matcher(gradle);
        if (appIdMatcher.find()) appId = appIdMatcher.group(1);
        String buildConfig = "package " + namespace + ";\n"
                + "public final class BuildConfig {\n"
                + " public static final boolean DEBUG = true;\n"
                + " public static final String APPLICATION_ID = \"" + appId + "\";\n"
                + " public static final String BUILD_TYPE = \"debug\";\n"
                + " public static final int VERSION_CODE = 1;\n"
                + " public static final String VERSION_NAME = \"0.1.0\";\n"
                + "}\n";
        writeText(new File(javaPackage, "BuildConfig.java"), buildConfig);
    }

    private static Map<String, Set<String>> scanResources(File resRoot) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (!resRoot.isDirectory()) return result;
        File[] folders = resRoot.listFiles();
        if (folders == null) return result;
        for (File folder : folders) {
            if (!folder.isDirectory()) continue;
            String type = folder.getName().split("-")[0].replaceAll("[^A-Za-z0-9_]", "");
            if (type.length() == 0) continue;
            if ("values".equals(type)) {
                File[] xmls = folder.listFiles((dir, name) -> name.toLowerCase(Locale.US).endsWith(".xml"));
                if (xmls == null) continue;
                for (File xml : xmls) {
                    String source;
                    try { source = readSmallText(xml, 1024 * 1024); }
                    catch (IOException ignored) { continue; }
                    Matcher resource = Pattern.compile("<\\s*(string|color|dimen|bool|integer|style|array|plurals|attr|declare-styleable|id|item)\\b[^>]*\\bname\\s*=\\s*[\"']([^\"']+)[\"']")
                            .matcher(source);
                    while (resource.find()) {
                        String itemType = resource.group(1);
                        String name = safeIdentifier(resource.group(2));
                        String actualType = "item".equals(itemType) ? "id"
                                : "declare-styleable".equals(itemType) ? "styleable" : itemType;
                        addResource(result, actualType, name);
                    }
                }
            } else {
                File[] files = folder.listFiles();
                if (files == null) continue;
                for (File file : files) {
                    if (!file.isFile()) continue;
                    String name = file.getName();
                    int dot = name.lastIndexOf('.');
                    if (dot > 0) name = name.substring(0, dot);
                    addResource(result, type, safeIdentifier(name));
                }
            }
        }
        return result;
    }

    private static void addResource(Map<String, Set<String>> resources, String type, String name) {
        if (name.length() == 0 || type.length() == 0) return;
        resources.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(name);
    }

    private static String findNamespace(File app) throws IOException {
        String gradle = readSmallText(new File(app, "build.gradle"), 256 * 1024);
        Matcher matcher = NAMESPACE.matcher(gradle);
        if (matcher.find()) return matcher.group(1);
        File manifest = new File(app, "src/main/AndroidManifest.xml");
        if (!manifest.isFile()) manifest = new File(app, "AndroidManifest.xml");
        Matcher packageMatcher = MANIFEST_PACKAGE.matcher(readSmallText(manifest, 512 * 1024));
        return packageMatcher.find() ? packageMatcher.group(1) : null;
    }

    private static String safeIdentifier(String value) {
        String result = value.replaceAll("[^A-Za-z0-9_]", "_");
        if (result.length() == 0 || Character.isDigit(result.charAt(0))) return "_" + result;
        return result;
    }

    private static void collectJava(File folder, List<File> result, int depth) {
        if (folder == null || !folder.isDirectory() || depth > 24 || result.size() > MAX_SOURCES) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                String name = child.getName();
                if (".git".equals(name) || ".gradle".equals(name) || "build".equals(name)
                        || "generated".equals(name) || "node_modules".equals(name)) continue;
                collectJava(child, result, depth + 1);
            } else if (child.isFile() && child.getName().endsWith(".java")) {
                result.add(child);
            }
        }
    }

    private static void collectJars(File folder, List<File> result, int depth) {
        if (folder == null || !folder.isDirectory() || depth > 8) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectJars(child, result, depth + 1);
            else if (child.isFile() && child.getName().toLowerCase(Locale.US).endsWith(".jar"))
                result.add(child);
        }
    }

    private static String readSmallText(File file, int maxBytes) throws IOException {
        if (!file.isFile()) return "";
        if (file.length() > maxBytes) throw new IOException(file.getName() + " is too large to inspect.");
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = in.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeText(File file, String value) throws IOException {
        File parent = file.getParentFile();
        mkdir(parent);
        try (java.io.OutputStream out = new java.io.FileOutputStream(file)) {
            out.write(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static int parseInt(String value, int fallback) {
        try { return Integer.parseInt(value); } catch (Exception ignored) { return fallback; }
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.length() == 0 ? current.getClass().getSimpleName() : message;
    }

    private static boolean isInside(File root, File file) {
        try {
            String base = root.getCanonicalPath() + File.separator;
            String path = file.getCanonicalPath();
            return path.startsWith(base) || path.equals(root.getCanonicalPath());
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean sameFile(File a, File b) {
        try { return a.getCanonicalFile().equals(b.getCanonicalFile()); }
        catch (IOException ex) { return a.equals(b); }
    }

    private static void mkdir(File folder) throws IOException {
        if (folder != null && !folder.exists() && !folder.mkdirs())
            throw new IOException("Cannot create " + folder.getAbsolutePath());
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static final class Diagnostic {
        final File file;
        final String displayFile;
        final int line;
        final int column;
        final String severity;
        final String message;
        final String sourceLine;

        Diagnostic(File file, String displayFile, int line, int column,
                   String severity, String message, String sourceLine) {
            this.file = file;
            this.displayFile = displayFile;
            this.line = line;
            this.column = column;
            this.severity = severity;
            this.message = message;
            this.sourceLine = sourceLine;
        }
    }

    static final class Result {
        final boolean available;
        final boolean success;
        final List<Diagnostic> diagnostics;
        final String summary;
        final long elapsedMillis;

        Result(boolean available, boolean success, List<Diagnostic> diagnostics,
               String summary, long elapsedMillis) {
            this.available = available;
            this.success = success;
            this.diagnostics = diagnostics;
            this.summary = summary;
            this.elapsedMillis = elapsedMillis;
        }

        static Result unavailable(String message, long started) {
            return new Result(false, false, new ArrayList<>(), message,
                    System.currentTimeMillis() - started);
        }
    }
}
