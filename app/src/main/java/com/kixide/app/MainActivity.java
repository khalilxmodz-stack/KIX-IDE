package com.kixide.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Main KIX IDE workbench, optimized for compact Android screens and ARMv7 devices. */
public class MainActivity extends Activity {
    private static final int REQUEST_PROJECT = 4101;
    private static final int REQUEST_TOOLCHAIN_FOLDER = 4102;
    private static final int REQUEST_TOOLCHAIN_ZIP = 4103;
    private static final int REQUEST_KEYSTORE = 4104;
    private static final int REQUEST_FONT = 4105;
    private static final int REQUEST_EXPORT_APK = 4106;
    private static final int REQUEST_NDK_FOLDER = 4107;
    private static final int REQUEST_NDK_ZIP = 4108;

    private int BG, PANEL, PANEL_ALT, TEXT, MUTED, ACCENT, BLUE, RED;
    private ProjectManager projects;
    private ToolchainManager toolchains;
    private NativeToolchainManager nativeToolchains;
    private SigningManager signing;
    private AppearanceManager appearance;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private LinearLayout root;
    private LinearLayout page;
    private LinearLayout panel;
    private TextView buildLog;
    private CodeWorkspaceView editorWorkspace;
    private String editorAppearanceKey;
    private File lastBuiltApk;
    private File pendingExportApk;
    private String lastBuildLogText = "";
    private EditText signingAlias;
    private EditText storePassword;
    private EditText keyPassword;
    private int selectedPage = 0;
    private boolean buildRunning = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        appearance = new AppearanceManager(this);
        signing = new SigningManager(this);
        String savedApk = getSharedPreferences("kix_builds", MODE_PRIVATE).getString("last_apk_path", null);
        if (savedApk != null) {
            File candidate = new File(savedApk);
            if (candidate.isFile()) lastBuiltApk = candidate;
        }
        applyTheme();
        try {
            projects = new ProjectManager(this);
            toolchains = new ToolchainManager(this);
            nativeToolchains = new NativeToolchainManager(this);
        } catch (IOException ex) {
            showFatal(ex.getMessage());
            return;
        }
        render();
    }

    private void applyTheme() {
        AppearanceManager.Theme theme = appearance.getTheme();
        BG = theme.background;
        PANEL = theme.panel;
        PANEL_ALT = theme.panelAlt;
        TEXT = theme.text;
        MUTED = theme.muted;
        ACCENT = theme.accent;
        BLUE = theme.blue;
        RED = theme.red;
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(PANEL);
    }

    private Typeface uiFont() { return appearance.getUiTypeface(); }
    private Typeface editorFont() { return appearance.getEditorTypeface(); }

    private void render() {
        applyTheme();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(17), dp(13), dp(17), dp(13));
        header.setBackgroundColor(PANEL);
        TextView brand = new TextView(this);
        brand.setText("KIX  IDE");
        brand.setTextColor(TEXT);
        brand.setTextSize(21);
        brand.setTypeface(uiFont(), Typeface.BOLD);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView arch = new TextView(this);
        arch.setText("ARMv7  •  32-BIT");
        arch.setTextColor(ACCENT);
        arch.setTextSize(10);
        arch.setTypeface(uiFont(), Typeface.BOLD);
        header.addView(arch);
        root.addView(header);

        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(dp(5), dp(7), dp(5), dp(7));
        nav.setBackgroundColor(PANEL);
        addNavButton(nav, "Code", 0);
        addNavButton(nav, "Files", 1);
        addNavButton(nav, "Tools", 2);
        addNavButton(nav, "Build", 3);
        addNavButton(nav, "Style", 4);
        root.addView(nav);

        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        if (selectedPage == 0) {
            page.setPadding(0, 0, 0, 0);
            root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            page.setPadding(dp(15), dp(16), dp(15), dp(28));
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.addView(page);
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        setContentView(root);
        showPage(selectedPage);
    }

    private void addNavButton(LinearLayout nav, String label, final int index) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(11);
        button.setTypeface(uiFont(), Typeface.BOLD);
        button.setTextColor(selectedPage == index ? ACCENT : MUTED);
        button.setBackgroundTintList(ColorStateList.valueOf(selectedPage == index ? PANEL_ALT : PANEL));
        button.setPadding(dp(1), 0, dp(1), 0);
        button.setOnClickListener(v -> { selectedPage = index; render(); });
        nav.addView(button, new LinearLayout.LayoutParams(0, dp(43), 1));
    }

    private void showPage(int index) {
        page.removeAllViews();
        panel = null;
        if (index == 0) renderCodeEditor();
        else if (index == 1) renderExplorer();
        else if (index == 2) renderCompilers();
        else if (index == 3) renderBuild();
        else renderAppearance();
    }

    private void renderExplorer() {
        addTitle("Project Explorer", "Browse and edit a private working copy of your Android project.");
        panelStart();
        addLabel("ACTIVE WORKSPACE", ACCENT, 10, true);
        File active = projects.getActiveProject();
        addText(active.getName(), TEXT, 17, true);
        addText(active.getAbsolutePath(), MUTED, 10, false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button open = makeButton("Import folder", true);
        open.setOnClickListener(v -> chooseProject());
        Button sample = makeButton("New sample", false);
        sample.setOnClickListener(v -> {
            try {
                projects.createStarterProject();
                editorWorkspace = null;
                editorAppearanceKey = null;
                selectedPage = 0;
                render();
                toast("Starter project created");
            } catch (IOException ex) { toast(ex.getMessage()); }
        });
        actions.addView(open, new LinearLayout.LayoutParams(0, dp(46), 1));
        actions.addView(sample, new LinearLayout.LayoutParams(0, dp(46), 1));
        panel.addView(actions);
        panelEnd();

        addSectionTitle("PROJECT FILES");
        for (ProjectManager.ProjectEntry entry : projects.listEntries()) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(9 + entry.depth * 11), dp(9), dp(7), dp(9));
            row.setBackgroundColor(entry.directory ? PANEL : BG);
            TextView icon = new TextView(this);
            icon.setText(entry.directory ? "▸" : "·");
            icon.setTextColor(entry.directory ? ACCENT : BLUE);
            icon.setTextSize(17);
            icon.setTypeface(uiFont());
            row.addView(icon, new LinearLayout.LayoutParams(dp(23), -2));
            TextView name = new TextView(this);
            name.setText(entry.file.getName());
            name.setTextColor(entry.directory ? TEXT : MUTED);
            name.setTextSize(appearance.getFontSize() - 1);
            name.setTypeface(uiFont(), entry.directory ? Typeface.BOLD : Typeface.NORMAL);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            if (!entry.directory) {
                TextView ext = new TextView(this);
                ext.setText(extension(entry.file.getName()));
                ext.setTextColor(MUTED);
                ext.setTextSize(9);
                ext.setTypeface(uiFont());
                row.addView(ext);
                row.setOnClickListener(v -> editFile(entry.file));
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(2);
            page.addView(row, params);
        }
        addText("Imported projects are copied to KIX IDE private storage. Your source folder is not modified.", MUTED, 11, false);
    }

    private void renderCompilers() {
        addTitle("Offline Toolchain", "Import once. KIX stores a private copy and restores the active toolchain automatically.");
        ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        panelStart();
        addLabel("ACTIVE TOOLCHAIN", ACCENT, 10, true);
        if (info == null) {
            addText("No Android build toolchain imported", TEXT, 16, true);
            addText("Import a complete ARMv7 toolchain ZIP or folder to enable local builds.", MUTED, 12, false);
        } else {
            addText(info.name + "  •  " + info.version, TEXT, 16, true);
            addText("Host ABI: " + info.hostAbi + "  |  Compile SDK: " + info.compileSdk, MUTED, 11, false);
            addText("Location: " + info.root.getAbsolutePath(), MUTED, 10, false);
            addText(info.status, info.ready ? ACCENT : RED, 11, true);
        }
        Button folder = makeButton("Import toolchain folder", true);
        folder.setOnClickListener(v -> chooseToolchainFolder());
        panel.addView(folder);
        Button zip = makeButton("Import toolchain ZIP", false);
        zip.setOnClickListener(v -> chooseToolchainZip());
        panel.addView(zip);
        Button clear = makeButton("Forget active toolchain", false);
        clear.setOnClickListener(v -> {
            toolchains.clearActiveToolchain();
            render();
            toast("Active toolchain cleared");
        });
        panel.addView(clear);
        panelEnd();


        NativeToolchainManager.NativeToolchainInfo nativeInfo = nativeToolchains.getActiveToolchain();
        panelStart();
        addLabel("C / C++ — ON-DEVICE ARMv7 CLANG", ACCENT, 10, true);
        if (nativeInfo == null) {
            addText("No native compiler imported.", TEXT, 14, true);
            addText("Import a Clang build that runs on Android ARMv7 and includes its Android sysroot.", MUTED, 11, false);
        } else {
            addText(nativeInfo.status, nativeInfo.ready ? ACCENT : RED, 11, true);
            if (nativeInfo.root != null) addText(nativeInfo.root.getAbsolutePath(), MUTED, 10, false);
        }
        Button ndkFolder = makeButton("Import ARMv7 NDK folder", true);
        ndkFolder.setOnClickListener(v -> chooseNativeToolchainFolder());
        panel.addView(ndkFolder);
        Button ndkZip = makeButton("Import ARMv7 NDK ZIP", false);
        ndkZip.setOnClickListener(v -> chooseNativeToolchainZip());
        panel.addView(ndkZip);
        Button clearNative = makeButton("Forget native toolchain", false);
        clearNative.setOnClickListener(v -> {
            nativeToolchains.clear();
            render();
            toast("Native compiler selection cleared.");
        });
        panel.addView(clearNative);
        panelEnd();

        addSectionTitle("REQUIRED COMPONENTS");
        addCode("platforms/android-35/android.jar\n" +
                "compiler/ecj.dex.jar\n" +
                "compiler/d8.dex.jar\n" +
                "compiler/apksig.dex.jar\n" +
                "bin/aapt2\n" +
                "bin/zipalign\n" +
                "kix-toolchain.json");
        addText("ECJ and D8 must be packaged as DEX-enabled JARs containing classes.dex. AAPT2 and zipalign must be built for Android ARMv7 (or be Android shell scripts that launch compatible child tools). Desktop Linux x86/x64 SDK binaries cannot run here.", MUTED, 11, false);
        addText("Full package specification: docs/TOOLCHAIN_FORMAT.md", BLUE, 11, false);
    }

    private void renderBuild() {
        addTitle("Build APK", "Build Android applications locally on this device — no build server is used.");
        panelStart();
        addLabel("TARGET", ACCENT, 10, true);
        addText("Android APK  •  armeabi-v7a  •  32-bit native libraries", TEXT, 15, true);
        ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        addText("Project: " + projects.getActiveProject().getName(), MUTED, 11, false);
        addText("Toolchain: " + (info == null ? "Not imported" : info.name), MUTED, 11, false);
        if (info != null) addText(info.status, info.ready ? ACCENT : RED, 11, false);
        Button debug = makeButton("Build Debug APK", true);
        debug.setOnClickListener(v -> startBuild("debug"));
        panel.addView(debug);
        Button release = makeButton("Build Release APK", false);
        release.setOnClickListener(v -> startBuild("release"));
        panel.addView(release);
        panelEnd();

        panelStart();
        addLabel("APK SIGNING", ACCENT, 10, true);
        File key = signing.getKeystore();
        addText("Debug: built-in KIX debug key\nRelease: " + (key == null ? "private keystore not imported" : key.getName()),
                key == null ? MUTED : ACCENT, 12, true);
        Button importKey = makeButton("Import JKS / PKCS12 keystore", false);
        importKey.setOnClickListener(v -> chooseKeystore());
        panel.addView(importKey);

        signingAlias = new EditText(this);
        signingAlias.setSingleLine(true);
        signingAlias.setText(signing.getAlias());
        signingAlias.setHint("Key alias (for example: androiddebugkey)");
        styleInput(signingAlias);
        panel.addView(signingAlias, new LinearLayout.LayoutParams(-1, dp(48)));

        storePassword = new EditText(this);
        storePassword.setSingleLine(true);
        storePassword.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        storePassword.setHint("Keystore password");
        styleInput(storePassword);
        panel.addView(storePassword, new LinearLayout.LayoutParams(-1, dp(48)));

        keyPassword = new EditText(this);
        keyPassword.setSingleLine(true);
        keyPassword.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyPassword.setHint("Key password");
        styleInput(keyPassword);
        panel.addView(keyPassword, new LinearLayout.LayoutParams(-1, dp(48)));
        panelEnd();

        addSectionTitle("BUILD PIPELINE");
        addCode("AAPT2 resources + manifest\n" +
                "ECJ Java compilation\n" +
                "D8 .class -> classes.dex\n" +
                "APK assembly + assets + jniLibs\n" +
                "zipalign -> apksig sign + verify");
        addSectionTitle("BUILD CONSOLE");
        buildLog = new TextView(this);
        buildLog.setTextColor(TEXT);
        buildLog.setTextSize(11);
        buildLog.setTypeface(editorFont());
        buildLog.setPadding(dp(12), dp(12), dp(12), dp(12));
        buildLog.setBackgroundColor(PANEL);
        buildLog.setText(lastBuildLogText.length() == 0
                ? "Ready. Import a complete offline toolchain and a signing keystore.\n"
                : lastBuildLogText);
        page.addView(buildLog, new LinearLayout.LayoutParams(-1, dp(220)));
        if (lastBuiltApk != null && lastBuiltApk.isFile()) {
            addText("Last signed APK: " + lastBuiltApk.getName(), ACCENT, 11, true);
            Button export = makeButton("Export APK to Downloads / Storage", true);
            export.setOnClickListener(v -> chooseApkExport());
            page.addView(export);
        }
        addText("Debug builds are signed automatically with the bundled development key. Release builds require your own private keystore and passwords. Never use the public debug key for publishing.", MUTED, 11, false);
    }

    private void renderAppearance() {
        addTitle("Appearance", "Choose from 18 color themes, separate workbench/editor fonts, and adjustable code text size.");

        panelStart();
        addLabel("COLOR THEMES", ACCENT, 10, true);
        AppearanceManager.Theme[] themes = appearance.getThemes();
        for (int i = 0; i < themes.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            AppearanceManager.Theme left = themes[i];
            Button a = makeSwatch(left, left.id.equals(appearance.getTheme().id));
            a.setOnClickListener(v -> {
                appearance.setTheme(left.id);
                render();
            });
            row.addView(a, new LinearLayout.LayoutParams(0, dp(46), 1));
            if (i + 1 < themes.length) {
                AppearanceManager.Theme right = themes[i + 1];
                Button b = makeSwatch(right, right.id.equals(appearance.getTheme().id));
                b.setOnClickListener(v -> {
                    appearance.setTheme(right.id);
                    render();
                });
                row.addView(b, new LinearLayout.LayoutParams(0, dp(46), 1));
            }
            panel.addView(row);
        }
        panelEnd();

        panelStart();
        addLabel("WORKBENCH FONT", ACCENT, 10, true);
        addText("Changes menus, buttons and labels.", MUTED, 10, false);
        for (String font : appearance.getFonts()) {
            boolean selected = font.equals(appearance.getFont());
            Button choice = makeButton((selected ? "✓  " : "") + font, selected);
            choice.setOnClickListener(v -> {
                if ("Custom".equals(font)) chooseFont();
                else {
                    appearance.setFont(font);
                    render();
                }
            });
            panel.addView(choice);
        }
        panelEnd();

        panelStart();
        addLabel("CODE EDITOR FONT", ACCENT, 10, true);
        addText("Choose a fixed-width font or a readable proportional font for source files.", MUTED, 10, false);
        for (String font : appearance.getEditorFonts()) {
            boolean selected = font.equals(appearance.getEditorFont());
            Button choice = makeButton((selected ? "✓  " : "") + font, selected);
            choice.setOnClickListener(v -> {
                if ("Custom".equals(font)) chooseFont();
                else {
                    appearance.setEditorFont(font);
                    render();
                }
            });
            panel.addView(choice);
        }
        addText("Custom fonts accept TTF or OTF files. A custom font is stored privately inside KIX IDE.", MUTED, 10, false);
        panelEnd();

        panelStart();
        addLabel("EDITOR FONT SIZE", ACCENT, 10, true);
        TextView size = new TextView(this);
        size.setText(appearance.getFontSize() + " sp");
        size.setTextColor(TEXT);
        size.setTextSize(17);
        size.setTypeface(uiFont(), Typeface.BOLD);
        LinearLayout controls = new LinearLayout(this);
        Button smaller = makeButton("A −", false);
        smaller.setOnClickListener(v -> {
            appearance.setFontSize(appearance.getFontSize() - 1);
            render();
        });
        Button larger = makeButton("A +", true);
        larger.setOnClickListener(v -> {
            appearance.setFontSize(appearance.getFontSize() + 1);
            render();
        });
        controls.addView(smaller, new LinearLayout.LayoutParams(0, dp(46), 1));
        controls.addView(size, new LinearLayout.LayoutParams(0, dp(46), 1));
        controls.addView(larger, new LinearLayout.LayoutParams(0, dp(46), 1));
        controls.setGravity(Gravity.CENTER);
        panel.addView(controls);
        panelEnd();
    }

    private Button makeSwatch(AppearanceManager.Theme theme, boolean selected) {
        Button button = makeButton((selected ? "✓  " : "") + theme.title, selected);
        button.setTextColor(theme.text);
        button.setBackgroundTintList(ColorStateList.valueOf(theme.panelAlt));
        button.setTextSize(11);
        return button;
    }

    private void startBuild(final String variant) {
        if (buildRunning) { toast("A build is already running."); return; }
        final ToolchainManager.ToolchainInfo info = toolchains.getActiveToolchain();
        if (info == null || !info.ready) {
            toast(info == null ? "Import the offline Android toolchain first." : info.status);
            selectedPage = 2;
            render();
            return;
        }

        final boolean debugBuild = "debug".equals(variant);
        final File keystore;
        final String alias;
        final String storePass;
        final String keyPass;
        if (debugBuild) {
            try {
                keystore = signing.getDebugKeystore();
            } catch (IOException ex) {
                toast("Cannot prepare built-in debug key: " + ex.getMessage());
                return;
            }
            alias = SigningManager.DEBUG_ALIAS;
            storePass = SigningManager.DEBUG_PASSWORD;
            keyPass = SigningManager.DEBUG_PASSWORD;
        } else {
            keystore = signing.getKeystore();
            if (keystore == null) {
                toast("Import your private JKS or PKCS12 release keystore first.");
                return;
            }
            alias = signingAlias == null ? signing.getAlias() : signingAlias.getText().toString().trim();
            storePass = storePassword == null ? "" : storePassword.getText().toString();
            keyPass = keyPassword == null ? "" : keyPassword.getText().toString();
            signing.setAlias(alias);
            if (alias.length() == 0 || storePass.length() == 0 || keyPass.length() == 0) {
                toast("Enter the release keystore alias and both passwords.");
                return;
            }
        }

        buildRunning = true;
        lastBuildLogText = "Starting offline " + variant + " build...\n";
        if (buildLog != null) buildLog.setText(lastBuildLogText);
        final File output = new File(getFilesDir(), "builds/" + projects.getActiveProject().getName() + "/" + variant);
        worker.execute(() -> {
            try {
                OfflineAndroidBuildEngine engine = new OfflineAndroidBuildEngine(this,
                        line -> runOnUiThread(() -> appendBuildLog(line + "\n")));
                OfflineAndroidBuildEngine.SigningConfig config =
                        new OfflineAndroidBuildEngine.SigningConfig(keystore, alias, storePass, keyPass);
                OfflineAndroidBuildEngine.BuildResult result =
                        engine.build(projects.getActiveProject(), output, variant, info, config);
                runOnUiThread(() -> {
                    buildRunning = false;
                    appendBuildLog("\nBuild completed in " + (result.elapsedMillis / 1000.0) + " seconds.");
                    appendBuildLog("\nSigned APK: " + result.apk.getAbsolutePath());
                    lastBuiltApk = result.apk;
                    getSharedPreferences("kix_builds", MODE_PRIVATE).edit()
                            .putString("last_apk_path", result.apk.getAbsolutePath()).apply();
                    if (storePassword != null) storePassword.setText("");
                    if (keyPassword != null) keyPassword.setText("");
                    toast("APK built and signed successfully.");
                    if (selectedPage == 3) render();
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    buildRunning = false;
                    appendBuildLog("\nBUILD FAILED: " + ex.getMessage());
                    if (storePassword != null) storePassword.setText("");
                    if (keyPassword != null) keyPassword.setText("");
                    toast("Build failed: " + ex.getMessage());
                });
            }
        });
    }

    private void appendBuildLog(String text) {
        lastBuildLogText += text;
        if (buildLog != null) buildLog.append(text);
    }

    private void chooseApkExport() {
        if (lastBuiltApk == null || !lastBuiltApk.isFile()) {
            toast("No completed APK is available.");
            return;
        }
        pendingExportApk = lastBuiltApk;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/vnd.android.package-archive");
        intent.putExtra(Intent.EXTRA_TITLE, pendingExportApk.getName());
        startActivityForResult(intent, REQUEST_EXPORT_APK);
    }

    private void exportApk(Uri destination) {
        final File source = pendingExportApk;
        if (source == null || !source.isFile()) {
            toast("The APK file no longer exists.");
            return;
        }
        worker.execute(() -> {
            try (FileInputStream in = new FileInputStream(source);
                 OutputStream out = getContentResolver().openOutputStream(destination, "w")) {
                if (out == null) throw new IOException("Cannot open the selected destination.");
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                out.flush();
                runOnUiThread(() -> toast("APK exported successfully."));
            } catch (Exception ex) {
                runOnUiThread(() -> toast("APK export failed: " + ex.getMessage()));
            }
        });
    }

    private void chooseProject() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PROJECT);
    }

    private void chooseToolchainFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_TOOLCHAIN_FOLDER);
    }

    private void chooseToolchainZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_TOOLCHAIN_ZIP);
    }


    private void chooseNativeToolchainFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_NDK_FOLDER);
    }

    private void chooseNativeToolchainZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_NDK_ZIP);
    }

    private void chooseKeystore() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_KEYSTORE);
    }

    private void chooseFont() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_FONT);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        } catch (SecurityException ignored) {
            // Files are copied immediately into private storage.
        }

        if (requestCode == REQUEST_EXPORT_APK) {
            exportApk(uri);
        } else if (requestCode == REQUEST_PROJECT) {
            toast("Importing project...");
            worker.execute(() -> {
                try {
                    projects.importProjectTree(uri);
                    runOnUiThread(() -> { editorWorkspace = null; editorAppearanceKey = null; selectedPage = 1; render(); toast("Project imported."); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Project import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_TOOLCHAIN_FOLDER) {
            toast("Importing toolchain folder...");
            worker.execute(() -> {
                try {
                    ToolchainManager.ToolchainInfo result = toolchains.importFolder(uri);
                    runOnUiThread(() -> { selectedPage = 2; render(); toast(result.status); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Toolchain import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_TOOLCHAIN_ZIP) {
            toast("Extracting toolchain ZIP...");
            worker.execute(() -> {
                try {
                    ToolchainManager.ToolchainInfo result = toolchains.importZip(uri);
                    runOnUiThread(() -> { selectedPage = 2; render(); toast(result.status); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("ZIP import failed: " + ex.getMessage()));
                }
            });

        } else if (requestCode == REQUEST_NDK_FOLDER || requestCode == REQUEST_NDK_ZIP) {
            toast("Importing native ARMv7 compiler...");
            worker.execute(() -> {
                try {
                    NativeToolchainManager.NativeToolchainInfo result = requestCode == REQUEST_NDK_FOLDER
                            ? nativeToolchains.importFolder(uri) : nativeToolchains.importZip(uri);
                    runOnUiThread(() -> {
                        selectedPage = 2;
                        render();
                        toast(result.status);
                    });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Native toolchain import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_KEYSTORE) {
            worker.execute(() -> {
                try {
                    File file = signing.importKeystore(uri);
                    runOnUiThread(() -> { selectedPage = 3; render(); toast("Signing keystore imported: " + file.getName()); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Keystore import failed: " + ex.getMessage()));
                }
            });
        } else if (requestCode == REQUEST_FONT) {
            worker.execute(() -> {
                try {
                    File folder = new File(getFilesDir(), "fonts");
                    if (!folder.exists() && !folder.mkdirs()) throw new IOException("Cannot create font storage.");
                    File target = new File(folder, "kix-custom.ttf");
                    File temporary = new File(folder, "font.tmp");
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("Cannot read font file.");
                        try (FileOutputStream out = new FileOutputStream(temporary)) {
                            byte[] buffer = new byte[8192];
                            long total = 0;
                            int read;
                            while ((read = in.read(buffer)) != -1) {
                                total += read;
                                if (total > 20L * 1024L * 1024L) throw new IOException("Font exceeds 20 MB.");
                                out.write(buffer, 0, read);
                            }
                        }
                    }
                    if (target.exists() && !target.delete()) throw new IOException("Cannot replace existing font.");
                    if (!temporary.renameTo(target)) throw new IOException("Cannot save custom font.");
                    Typeface.createFromFile(target);
                    appearance.setFont("Custom");
                    appearance.setEditorFont("Custom");
                    runOnUiThread(() -> { selectedPage = 4; render(); toast("Custom font imported for the workbench and editor."); });
                } catch (Exception ex) {
                    runOnUiThread(() -> toast("Font import failed: " + ex.getMessage()));
                }
            });
        }
    }

    private String editorAppearanceKey() {
        return appearance.getTheme().id + "|" + appearance.getFont() + "|"
                + appearance.getEditorFont() + "|" + appearance.getFontSize();
    }



    private void handleNativeProjectBuild() {
        if (editorWorkspace != null) editorWorkspace.saveActiveFile();
        toast("Configuring and building the C/C++ project for armeabi-v7a...");
        worker.execute(() -> {
            NativeToolchainManager.BuildResult result =
                    nativeToolchains.buildNativeProject(projects.getActiveProject());
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle(result.success ? "Native project build succeeded" : "Native project build failed")
                    .setMessage(result.log)
                    .setPositiveButton("Close", null)
                    .show());
        });
    }

    private void handleEditorBuild() {
        File source = editorWorkspace == null ? null : editorWorkspace.getActiveFile();
        if (source != null && isNativeSourceFile(source)) {
            editorWorkspace.saveActiveFile();
            toast("Compiling native source for armeabi-v7a...");
            worker.execute(() -> {
                NativeToolchainManager.BuildResult result =
                        nativeToolchains.buildSharedLibrary(projects.getActiveProject(), source);
                runOnUiThread(() -> new AlertDialog.Builder(this)
                        .setTitle(result.success ? "Native build succeeded" : "Native build failed")
                        .setMessage(result.log)
                        .setPositiveButton("Close", null)
                        .show());
            });
            return;
        }
        selectedPage = 3;
        render();
    }

    private static boolean isNativeSourceFile(File file) {
        String name = file == null ? "" : file.getName().toLowerCase(java.util.Locale.US);
        return name.endsWith(".c") || name.endsWith(".cpp") || name.endsWith(".cc") || name.endsWith(".cxx");
    }

    private void renderCodeEditor() {
        String currentTheme = appearance.getTheme().id;
        if (editorWorkspace == null) {
            editorWorkspace = new CodeWorkspaceView(this, projects, toolchains, appearance, appearance.getTheme(),
                    new CodeWorkspaceView.Listener() {
                        @Override public void onBuildRequested() {
                            handleEditorBuild();
                        }
                        @Override public void onNativeBuildRequested() {
                            handleNativeProjectBuild();
                        }
                        @Override public void onExplorerRequested() {
                            selectedPage = 1;
                            render();
                        }
                    });
            editorAppearanceKey = editorAppearanceKey();
        } else if (!editorAppearanceKey().equals(editorAppearanceKey)) {
            editorWorkspace.applyTheme(appearance.getTheme());
            editorAppearanceKey = editorAppearanceKey();
        }
        page.setPadding(0, 0, 0, 0);
        page.addView(editorWorkspace, new LinearLayout.LayoutParams(-1, -1));
    }

    private void editFile(File file) {
        try {
            if (editorWorkspace == null) {
                editorWorkspace = new CodeWorkspaceView(this, projects, appearance, appearance.getTheme(),
                        new CodeWorkspaceView.Listener() {
                            @Override public void onBuildRequested() {
                                handleEditorBuild();
                            }
                        @Override public void onNativeBuildRequested() {
                            handleNativeProjectBuild();
                        }
                        @Override public void onExplorerRequested() {
                                selectedPage = 1;
                                render();
                            }
                        });
                editorAppearanceKey = editorAppearanceKey();
            }
            editorWorkspace.openFile(file, true);
            selectedPage = 0;
            render();
        } catch (Exception ex) {
            toast("Cannot open file: " + ex.getMessage());
        }
    }

    private void addTitle(String title, String subtitle) {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextColor(TEXT);
        heading.setTextSize(23);
        heading.setTypeface(uiFont(), Typeface.BOLD);
        page.addView(heading);
        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextColor(MUTED);
        sub.setTextSize(12);
        sub.setTypeface(uiFont());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(5);
        params.bottomMargin = dp(17);
        page.addView(sub, params);
    }

    private void panelStart() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(13), dp(13), dp(13), dp(13));
        box.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(15);
        page.addView(box, params);
        panel = box;
    }

    private void panelEnd() { panel = null; }

    private void addSectionTitle(String title) {
        addLabel(title, BLUE, 10, true);
    }

    private void addLabel(String value, int color, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setTypeface(uiFont(), bold ? Typeface.BOLD : Typeface.NORMAL);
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
        view.setTypeface(uiFont(), bold ? Typeface.BOLD : Typeface.NORMAL);
        view.setTextIsSelectable(true);
        LinearLayout target = panel == null ? page : panel;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        target.addView(view, params);
    }

    private void addCode(String value) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(ACCENT);
        view.setTextSize(11);
        view.setTypeface(Typeface.MONOSPACE);
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setBackgroundColor(BG);
        LinearLayout target = panel == null ? page : panel;
        target.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private Button makeButton(String value, boolean primary) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(11);
        button.setTypeface(uiFont(), Typeface.BOLD);
        button.setTextColor(primary ? BG : TEXT);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? ACCENT : PANEL_ALT));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(44));
        params.topMargin = dp(6);
        button.setLayoutParams(params);
        return button;
    }

    private void styleInput(EditText input) {
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setTextSize(appearance.getFontSize() - 1);
        input.setTypeface(uiFont());
        input.setPadding(dp(10), dp(7), dp(10), dp(7));
        input.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "FILE" : name.substring(dot + 1).toUpperCase();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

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
