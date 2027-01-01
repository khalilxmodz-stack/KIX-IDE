package com.kixide.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Owns the active, app-private project workspace. */
final class ProjectManager {
    private static final String PREFS = "kix_workspace";
    private static final String KEY_PROJECT = "active_project";
    private final Context context;
    private final SharedPreferences preferences;
    private final File workspace;
    private File activeProject;

    ProjectManager(Context context) throws IOException {
        this.context = context.getApplicationContext();
        this.preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.workspace = new File(this.context.getFilesDir(), "workspace");
        if (!workspace.exists() && !workspace.mkdirs()) throw new IOException("Cannot create workspace.");
        String saved = preferences.getString(KEY_PROJECT, null);
        if (saved != null) {
            File candidate = new File(saved);
            if (candidate.isDirectory() && isInside(workspace, candidate)) activeProject = candidate;
        }
        if (activeProject == null) createStarterProject();
    }

    synchronized File getActiveProject() { return activeProject; }

    synchronized File createStarterProject() throws IOException {
        File project = new File(workspace, "StarterAndroidProject");
        if (!project.exists() && !project.mkdirs()) throw new IOException("Cannot create starter project.");
        writeRaw(new File(project, "settings.gradle"),
                "pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\n" +
                "dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }\n" +
                "rootProject.name = \"StarterAndroidProject\"\ninclude(\":app\")\n");
        writeRaw(new File(project, "build.gradle"),
                "plugins { id \"com.android.application\" version \"8.6.1\" apply false }\n");
        writeRaw(new File(project, "gradle.properties"),
                "org.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8\norg.gradle.parallel=false\n");
        File app = new File(project, "app");
        File javaDir = new File(app, "src/main/java/com/example/starter");
        File manifestDir = new File(app, "src/main");
        if (!javaDir.mkdirs() && !javaDir.isDirectory()) throw new IOException("Cannot create Java source folder.");
        writeRaw(new File(app, "build.gradle"),
                "plugins { id \"com.android.application\" }\n\n" +
                "android {\n    namespace \"com.example.starter\"\n    compileSdk 35\n" +
                "    defaultConfig { applicationId \"com.example.starter\"; minSdk 23; targetSdk 28; versionCode 1; versionName \"1.0\"; ndk { abiFilters \"armeabi-v7a\" } }\n" +
                "    compileOptions { sourceCompatibility JavaVersion.VERSION_1_8; targetCompatibility JavaVersion.VERSION_1_8 }\n}\n");
        writeRaw(new File(manifestDir, "AndroidManifest.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"Starter App\" android:theme=\"@android:style/Theme.Material.Light.NoActionBar\"><activity android:name=\".MainActivity\" android:exported=\"true\"><intent-filter><action android:name=\"android.intent.action.MAIN\"/><category android:name=\"android.intent.category.LAUNCHER\"/></intent-filter></activity></application></manifest>\n");
        writeRaw(new File(javaDir, "MainActivity.java"),
                "package com.example.starter;\n\nimport android.app.Activity;\nimport android.os.Bundle;\nimport android.widget.TextView;\n\n" +
                "public class MainActivity extends Activity {\n    @Override public void onCreate(Bundle state) {\n        super.onCreate(state);\n" +
                "        TextView label = new TextView(this);\n        label.setText(\"Hello from KIX IDE!\");\n        label.setTextSize(24);\n        setContentView(label);\n    }\n}\n");
        setActiveProject(project);
        return project;
    }

    synchronized void importProjectTree(Uri treeUri) throws IOException {
        File destination = new File(workspace, "ImportedProject");
        deleteRecursively(destination);
        if (!destination.mkdirs()) throw new IOException("Cannot create import destination.");
        SafFileImporter.copyTree(context.getContentResolver(), treeUri, destination, 12000, 512L * 1024L * 1024L);
        if (new File(destination, "build.gradle").isFile() || new File(destination, "settings.gradle").isFile()
                || new File(destination, "app").isDirectory()) {
            setActiveProject(destination);
        } else {
            File[] children = destination.listFiles();
            if (children != null && children.length == 1 && children[0].isDirectory()
                    && (new File(children[0], "settings.gradle").isFile()
                    || new File(children[0], "build.gradle").isFile())) {
                setActiveProject(children[0]);
            } else {
                throw new IOException("The selected folder does not look like an Android/Gradle project. Import was copied, but not activated.");
            }
        }
    }

    private void setActiveProject(File project) {
        activeProject = project;
        preferences.edit().putString(KEY_PROJECT, project.getAbsolutePath()).apply();
    }

    synchronized List<ProjectEntry> listEntries() {
        List<ProjectEntry> result = new ArrayList<>();
        collect(activeProject, activeProject, result, 0, 180);
        return result;
    }

    private void collect(File root, File folder, List<ProjectEntry> result, int depth, int limit) {
        if (depth > 6 || result.size() >= limit) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        List<File> sorted = new ArrayList<>();
        Collections.addAll(sorted, children);
        Collections.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File child : sorted) {
            if (result.size() >= limit) break;
            String relative = root.toURI().relativize(child.toURI()).getPath();
            result.add(new ProjectEntry(child, relative, depth, child.isDirectory()));
            if (child.isDirectory()) collect(root, child, result, depth + 1, limit);
        }
    }

    synchronized List<ProjectEntry> listChildren(File folder) throws IOException {
        ensureProjectFile(folder);
        if (!folder.isDirectory()) throw new IOException("Selected path is not a directory.");
        List<ProjectEntry> result = new ArrayList<>();
        File[] children = folder.listFiles();
        if (children == null) return result;
        List<File> sorted = new ArrayList<>();
        Collections.addAll(sorted, children);
        Collections.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File child : sorted) {
            if (".git".equals(child.getName()) || ".gradle".equals(child.getName())
                    || ".idea".equals(child.getName()) || "node_modules".equals(child.getName())
                    || "build".equals(child.getName()) || ".DS_Store".equals(child.getName())) continue;
            ensureProjectFile(child);
            String relative = activeProject.toURI().relativize(child.toURI()).getPath();
            result.add(new ProjectEntry(child, relative, 0, child.isDirectory()));
            if (result.size() >= 250) break;
        }
        return result;
    }

    synchronized File createFile(File parent, String name) throws IOException {
        validateChildName(name);
        ensureProjectFile(parent);
        if (!parent.isDirectory()) throw new IOException("Destination folder does not exist.");
        File file = new File(parent, name).getCanonicalFile();
        ensureProjectFile(file);
        if (file.exists()) throw new IOException("A file or folder with this name already exists.");
        if (!file.createNewFile()) throw new IOException("Cannot create file: " + name);
        return file;
    }

    synchronized File createFolder(File parent, String name) throws IOException {
        validateChildName(name);
        ensureProjectFile(parent);
        if (!parent.isDirectory()) throw new IOException("Destination folder does not exist.");
        File folder = new File(parent, name).getCanonicalFile();
        ensureProjectFile(folder);
        if (folder.exists()) throw new IOException("A file or folder with this name already exists.");
        if (!folder.mkdir()) throw new IOException("Cannot create folder: " + name);
        return folder;
    }

    private static void validateChildName(String name) throws IOException {
        if (name == null || name.trim().length() == 0 || ".".equals(name) || "..".equals(name)
                || name.indexOf('/') >= 0 || name.indexOf('\\\\') >= 0) {
            throw new IOException("Enter a valid file or folder name without path separators.");
        }
        String trimmed = name.trim();
        if (!trimmed.equals(name) || trimmed.length() > 120) {
            throw new IOException("Name must be trimmed and no longer than 120 characters.");
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) throw new IOException("Names cannot contain control characters.");
        }
    }

    synchronized String readText(File file) throws IOException {
        ensureProjectFile(file);
        if (!file.isFile()) throw new IOException("This is not a file.");
        if (file.length() > 512 * 1024) throw new IOException("Files larger than 512 KB are not opened in the built-in editor.");
        StringBuilder value = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) value.append(buffer, 0, count);
        }
        return value.toString();
    }

    synchronized void writeText(File file, String value) throws IOException {
        ensureProjectFile(file);
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(value);
            writer.flush();
        }
    }

    private void ensureProjectFile(File file) throws IOException {
        if (activeProject == null || !isInside(activeProject, file)) throw new IOException("File is outside the active project.");
    }

    private static boolean isInside(File parent, File child) {
        try {
            String base = parent.getCanonicalPath() + File.separator;
            return child.getCanonicalPath().startsWith(base) || child.getCanonicalPath().equals(parent.getCanonicalPath());
        } catch (IOException ex) { return false; }
    }

    private static void writeRaw(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(content);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static final class ProjectEntry {
        final File file;
        final String relativePath;
        final int depth;
        final boolean directory;
        ProjectEntry(File file, String relativePath, int depth, boolean directory) {
            this.file = file;
            this.relativePath = relativePath;
            this.depth = depth;
            this.directory = directory;
        }
    }
}
