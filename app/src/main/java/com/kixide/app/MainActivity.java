package com.kixide.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Main KIX IDE workspace. Kept platform-only to stay light on 32-bit Android devices. */
public class MainActivity extends Activity {
    private static final int REQUEST_PROJECT = 4101;
    private static final int REQUEST_TOOLCHAIN_FOLDER = 4102;
    private static final int REQUEST_TOOLCHAIN_ZIP = 4103;

    private static final int BG = 0xff0b1020;
    private static final int PANEL = 0xff141d30;
    private static final int PANEL_ALT = 0xff1b2940;
    private static final int TEXT = 0xffedf4ff;
    private static final int MUTED = 0xff96a7c2;
    private static final int ACCENT = 0xff65e6bd;
    private static final int BLUE = 0xff7da8ff;
    private static final int RED = 0xffff8b8b;

    private ProjectManager projects;
    private ToolchainManager toolchains;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout root;
    private LinearLayout page;
    private TextView projectLabel;
    private TextView buildLog;
    private int selectedPage = 0;
    private boolean buildRunning = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        try {
            projects = new ProjectManager(this);
            toolchains = new ToolchainManager(this);
        } catch (IOException ex) {
            showFatal(ex.getMessage());
            return;
        }
        render();
    }

    private void render() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(14));
        header.setBackgroundColor(PANEL);
        TextView brand = new TextView(this);
        brand.setText("KIX  IDE");
        brand.setTextColor(TEXT);
        brand.setTextSize(21);
        brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView arch = new TextView(this);
        arch.setText("ARMv7  •  32-BIT");
        arch.setTextColor(ACCENT);
        arch.setTextSize(10);
        arch.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(arch);
        root.addView(header);

        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(dp(10), dp(9), dp(10), dp(9));
        nav.setBackgroundColor(PANEL);
        addNavButton(nav, "Explorer", 0);
        addNavButton(nav, "Compilers", 1);
        addNavButton(nav, "Build", 2);
        root.addView(nav);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(16), dp(16), dp(28));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        showPage(selectedPage);
    }

    private void addNavButton(LinearLayout nav, String label, final int index) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setTextColor(selectedPage == index ? ACCENT : MUTED);
        button.setBackgroundTintList(ColorStateList.valueOf(selectedPage == index ? PANEL_ALT : PANEL));
        button.setOnClickListener(v -> { selectedPage = index; render(); });
        nav.addView(button, new LinearLayout.LayoutParams(0, dp(44), 1));
    }

    private void showPage(int index) {
        page.removeAllViews();
        if (index == 0) renderExplorer();
        else if (index == 1) renderCompilers();
        else renderBuild();
    }

    private void renderExplorer() {
        addTitle("Project Explorer", "Manage a local copy of your Android project.");
        File active = projects.getActiveProject();
        panelStart();
        addLabel("ACTIVE WORKSPACE", ACCENT, 10, true);
        addText(active.getName(), TEXT, 17, true);
        addText(active.getAbsolutePath(), MUTED, 11, false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button open = makeButton("Import project folder", true);
        open.setOnClickListener(v -> chooseProject());
        Button sample = makeButton("New sample", false);
        sample.setOnClickListener(v -> {
            try {
                projects.createStarterProject();
                showPage(0);
                toast("Starter project created");
            } catch (IOException ex) { toast(ex.getMessage()); }
        });
        actions.addView(open, new LinearLayout.LayoutParams(0, dp(48), 1));
        actions.addView(sample, new LinearLayout.LayoutParams(0, dp(48), 1));
        panel.addView(actions);
        panelEnd();

        addSectionTitle("FILES");
        for (ProjectManager.ProjectEntry entry : projects.listEntries()) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10 + entry.depth * 12), dp(10), dp(8), dp(10));
            row.setBackgroundColor(entry.directory ? PANEL : BG);
            TextView icon = new TextView(this);
            icon.setText(entry.directory ? "▸" : "·");
            icon.setTextColor(entry.directory ? ACCENT : BLUE);
            icon.setTextSize(17);
            row.addView(icon, new LinearLayout.LayoutParams(dp(24), -2));
            TextView name = new TextView(this);
            name.setText(entry.file.getName());
            name.setTextColor(entry.directory ? TEXT : MUTED);
            name.setTextSize(13);
            name.setTypeface(Typeface.DEFAULT, entry.directory ? Typeface.BOLD : Typeface.NORMAL);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            if (!entry.directory) {
                TextView ext = new TextView(this);
                ext.setText(extension(entry.file.getName()));
                ext.setTextColor(MUTED);
                ext.setTextSize(10);
                row.addView(ext);
                row.setOnClickListener(v -> editFile(entry.file));
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(2);
            page.addView(row, params);
        }
        addText("Files are copied into KIX IDE's private workspace. The original folder is not modified.", MUTED, 11, false);
    }

    private void renderCompilers() {
        addTitle("Compiler Manager", "Import a compiler folder or ZIP once. KIX IDE stores it privately and restores it on the next launch.");
        panelStart();
        addLabel("ACTIVE TOOLCHAIN", ACCENT, 10, true);
        ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        if (info == null) {
            addText("No compiler imported", TEXT, 17, true);
            addText("Import a KIX toolchain package to enable the Build pipeline.", MUTED, 12, false);
        } else {
            addText(info.name + "  •  " + info.version, TEXT, 17, true);
            addText("Host ABI: " + (info.hostAbi.length() == 0 ? "not declared" : info.hostAbi), MUTED, 12, false);
            addText("Location: " + info.root.getAbsolutePath(), MUTED, 10, false);
            addText(info.status, info.ready ? ACCENT : RED, 12, true);
        }
        Button folder = makeButton("Import compiler folder", true);
        folder.setOnClickListener(v -> chooseToolchainFolder());
        panel.addView(folder);
        Button zip = makeButton("Import compiler .zip", false);
        zip.setOnClickListener(v -> chooseToolchainZip());
        panel.addView(zip);
        Button clear = makeButton("Forget active toolchain", false);
        clear.setOnClickListener(v -> {
            toolchains.clearActiveToolchain();
            showPage(1);
            toast("Active toolchain cleared");
        });
        panel.addView(clear);
        panelEnd();

        addSectionTitle("EXPECTED PACKAGE");
        addCode("kix-toolchain/\n" +
                "├── kix-toolchain.json\n" +
                "└── bin/\n" +
                "    └── kix-build");
        addText("The build entrypoint must be an Android-compatible ARM32 executable or a /system/bin/sh script. A Linux desktop binary (x86/x64) will not run on an ARMv7 Android phone.", MUTED, 12, false);
        addText("See docs/TOOLCHAIN_FORMAT.md for the manifest and command-line contract.", BLUE, 12, false);
    }

    private void renderBuild() {
        addTitle("Build APK", "Build requests are sent to the imported on-device toolchain. The target ABI is fixed to armeabi-v7a.");
        panelStart();
        addLabel("BUILD TARGET", ACCENT, 10, true);
        addText("Android  •  armeabi-v7a  •  32-bit ARM", TEXT, 16, true);
        addText("Project: " + projects.getActiveProject().getName(), MUTED, 12, false);
        ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        addText("Toolchain: " + (info == null ? "Not imported" : info.name), MUTED, 12, false);
        if (info != null) addText(info.status, info.ready ? ACCENT : RED, 11, false);
        Button debug = makeButton("Build Debug APK", true);
        debug.setOnClickListener(v -> startBuild("debug"));
        panel.addView(debug);
        Button release = makeButton("Build Release APK", false);
        release.setOnClickListener(v -> startBuild("release"));
        panel.addView(release);
        panelEnd();

        addSectionTitle("BUILD CONSOLE");
        buildLog = new TextView(this);
        buildLog.setTextColor(0xffc7d4e8);
        buildLog.setTextSize(11);
        buildLog.setTypeface(Typeface.MONOSPACE);
        buildLog.setPadding(dp(12), dp(12), dp(12), dp(12));
        buildLog.setBackgroundColor(0xff070b14);
        buildLog.setText("Ready. Import a compatible KIX toolchain to start a build.\n");
        page.addView(buildLog, new LinearLayout.LayoutParams(-1, dp(190)));
        addText("Important: ARMv7 is the requested output ABI. The imported build tools must also be executable on the ARMv7 Android host; these are separate compatibility checks.", MUTED, 11, false);
    }

    private void startBuild(final String variant) {
        if (buildRunning) { toast("A build is already running"); return; }
        final ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        if (info == null || !info.ready) {
            toast(info == null ? "Import a compatible toolchain first" : info.status);
            selectedPage = 1;
            render();
            return;
        }
        buildRunning = true;
        if (buildLog != null) buildLog.setText("$ kix-build --variant " + variant + " --abi armeabi-v7a\n");
        final File output = new File(getFilesDir(), "builds/" + projects.getActiveProject().getName() + "/" + variant);
        worker.execute(() -> {
            try {
                int code = BuildRunner.run(projects.getActiveProject(), output, variant, info, line ->
                        runOnUiThread(() -> appendBuildLog(line + "\n")));
                runOnUiThread(() -> {
                    buildRunning = false;
                    appendBuildLog("\nBuild process exited with code " + code + ".");
                    if (code == 0) appendBuildLog("\nOutput directory: " + output.getAbsolutePath());
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    buildRunning = false;
                    appendBuildLog("\nBUILD FAILED: " + ex.getMessage());
                });
            }
        });
    }

    private void appendBuildLog(String text) {
        if (buildLog != null) buildLog.append(text);
    }

    private void chooseProject() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PROJECT);
    }

    private void chooseToolchainFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_TOOLCHAIN_FOLDER);
    }

    private void chooseToolchainZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_TOOLCHAIN_ZIP);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (SecurityException ignored) {
            // The selected content is still copied immediately into app-private storage.
        }
        if (requestCode == REQUEST_PROJECT) {
            toast("Importing project…");
            worker.execute(() -> {
                try {
                    projects.importProjectTree(uri);
                    runOnUiThread(() -> { selectedPage = 0; render(); toast("Project imported"); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Project import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_TOOLCHAIN_FOLDER) {
            toast("Importing compiler folder…");
            worker.execute(() -> {
                try {
                    ToolchainManager.ToolchainInfo result = toolchains.importFolder(uri);
                    runOnUiThread(() -> { selectedPage = 1; render(); toast(result.status); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Compiler import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_TOOLCHAIN_ZIP) {
            toast("Extracting compiler ZIP…");
            worker.execute(() -> {
                try {
                    ToolchainManager.ToolchainInfo result = toolchains.importZip(uri);
                    runOnUiThread(() -> { selectedPage = 1; render(); toast(result.status); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("ZIP import failed: " + ex.getMessage()));
                }
            });
        }
    }

    private void editFile(File file) {
        try {
            EditText editor = new EditText(this);
            editor.setText(projects.readText(file));
            editor.setTextColor(TEXT);
            editor.setTextSize(13);
            editor.setTypeface(Typeface.MONOSPACE);
            editor.setGravity(Gravity.TOP | Gravity.START);
            editor.setMinLines(12);
            editor.setPadding(dp(12), dp(10), dp(12), dp(10));
            editor.setBackgroundColor(PANEL);
            new AlertDialog.Builder(this)
                    .setTitle(file.getName())
                    .setView(editor)
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Save", (dialog, which) -> {
                        try {
                            projects.writeText(file, editor.getText().toString());
                            toast("Saved " + file.getName());
                        } catch (IOException ex) { toast("Save failed: " + ex.getMessage()); }
                    }).show();
        } catch (IOException ex) { toast(ex.getMessage()); }
    }

    private void addTitle(String title, String subtitle) {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextColor(TEXT);
        heading.setTextSize(23);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        page.addView(heading);
        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextColor(MUTED);
        sub.setTextSize(12);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(5);
        params.bottomMargin = dp(17);
        page.addView(sub, params);
    }

    private void panelStart() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(14), dp(14), dp(14));
        box.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(16);
        page.addView(box, params);
        panel = box;
    }
    private LinearLayout panel;

    private void panelEnd() { panel = null; }

    private void addSectionTitle(String title) {
        addLabel(title, BLUE, 10, true);
    }

    private void addLabel(String value, int color, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout target = panel == null ? page : panel;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(7);
        target.addView(view, params);
    }

    private void addText(String value, int color, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setTextIsSelectable(true);
        LinearLayout target = panel == null ? page : panel;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(9);
        target.addView(view, params);
    }

    private void addCode(String value) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(ACCENT);
        view.setTextSize(12);
        view.setTypeface(Typeface.MONOSPACE);
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setBackgroundColor(0xff070b14);
        page.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private Button makeButton(String value, boolean primary) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setTextColor(primary ? BG : TEXT);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? ACCENT : PANEL_ALT));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(46));
        params.topMargin = dp(7);
        button.setLayoutParams(params);
        return button;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "FILE" : name.substring(dot + 1).toUpperCase();
    }

    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showFatal(String message) {
        new AlertDialog.Builder(this).setTitle("KIX IDE startup error")
                .setMessage(message).setPositiveButton("Close", (d, w) -> finish()).show();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }
}
