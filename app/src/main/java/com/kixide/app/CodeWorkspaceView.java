package com.kixide.app;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.ListPopupWindow;
import android.graphics.drawable.ColorDrawable;
import android.text.Spannable;
import android.text.style.BackgroundColorSpan;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A compact VS-style offline source workspace with tabs, syntax colors and a slide-out explorer.
 * This is intentionally implemented with Android framework widgets so it works on ARMv7 phones
 * without downloading a UI framework or requiring a network connection.
 */
final class CodeWorkspaceView extends FrameLayout {
    interface Listener {
        void onBuildRequested();
        void onNativeBuildRequested();
        void onExplorerRequested();
    }

    private final ProjectManager projects;
    private final AppearanceManager appearance;
    private final ToolchainManager toolchains;
    private final JavaDiagnosticsEngine diagnosticsEngine;
    private final ExecutorService diagnosticsWorker = Executors.newSingleThreadExecutor();
    private final Listener listener;
    private AppearanceManager.Theme theme;

    private final List<File> openFiles = new ArrayList<>();
    private final Map<String, String> buffers = new HashMap<>();
    private final Set<String> dirtyFiles = new HashSet<>();
    private final Set<String> expandedFolders = new HashSet<>();

    private File activeFile;
    private File selectedDirectory;
    private LinearLayout base;
    private LinearLayout tabsRow;
    private LinearLayout drawerRows;
    private LinearLayout drawerPanel;
    private View drawerScrim;
    private HorizontalScrollView tabsScroll;
    private EditText code;
    private TextView lineNumbers;
    private TextView fileTitle;
    private TextView status;

    private final Deque<EditorSnapshot> undoStack = new ArrayDeque<>();
    private final Deque<EditorSnapshot> redoStack = new ArrayDeque<>();
    private String historyText = "";
    private int historySelection;
    private boolean restoringHistory;
    private ListPopupWindow completionPopup;
    private final List<BackgroundColorSpan> bracketSpans = new ArrayList<>();
    private List<JavaDiagnosticsEngine.Diagnostic> javaDiagnostics = new ArrayList<>();
    private String diagnosticsSummary = "Not analyzed";
    private boolean diagnosticsRunning;
    private int diagnosticsGeneration;
    private final Runnable completionTask = new Runnable() {
        @Override public void run() { showCompletionSuggestions(); }
    };
    private final Runnable diagnosticsTask = new Runnable() {
        @Override public void run() { refreshJavaDiagnostics(); }
    };
    private boolean bindingText;
    private boolean applyingEdit;
    private int changeStart;
    private int changeBefore;
    private int changeCount;
    private boolean drawerOpen;
    private float edgeStartX;
    private float edgeStartY;
    private boolean edgeTracking;
    private boolean edgeConsumed;
    private final android.os.Handler handler = new android.os.Handler();
    private final Runnable highlightTask = new Runnable() {
        @Override public void run() {
            if (code != null && activeFile != null) {
                SyntaxHighlighter.apply(code.getText(), activeFile.getName(), theme);
                updateTabs();
            }
        }
    };

    CodeWorkspaceView(Context context, ProjectManager projects, ToolchainManager toolchains,
                      AppearanceManager appearance, AppearanceManager.Theme theme, Listener listener) {
        super(context);
        this.projects = projects;
        this.toolchains = toolchains;
        this.diagnosticsEngine = new JavaDiagnosticsEngine(context);
        this.appearance = appearance;
        this.theme = theme;
        this.listener = listener;
        this.selectedDirectory = projects.getActiveProject();
        expandedFolders.add(key(projects.getActiveProject()));
        setBackgroundColor(theme.background);
        setFocusable(true);
        buildUi();
        File initial = findInitialFile();
        if (initial != null) openFile(initial, false);
        else updateEditorHeader();
    }

    void applyTheme(AppearanceManager.Theme nextTheme) {
        cacheActiveBuffer();
        this.theme = nextTheme;
        buildUi();
        if (activeFile != null && activeFile.isFile()) {
            bindEditorText(buffers.containsKey(key(activeFile)) ? buffers.get(key(activeFile)) : "");
        } else {
            updateLineNumbers();
            updateEditorHeader();
        }
        updateTabs();
        if (drawerOpen) openDrawer();
    }

    void openFile(File file, boolean showKeyboard) {
        if (file == null || !file.isFile()) {
            toast("The selected item is not a file.");
            return;
        }
        if (!isTextFile(file)) {
            toast("This file type is not supported by the text editor.");
            return;
        }
        cacheActiveBuffer();
        if (!containsFile(file)) openFiles.add(file);
        activeFile = file;
        String path = key(file);
        try {
            if (!buffers.containsKey(path)) buffers.put(path, projects.readText(file));
            bindEditorText(buffers.get(path));
            updateTabs();
            updateEditorHeader();
            updateLineNumbers();
            if (drawerOpen) closeDrawer();
            if (showKeyboard && code != null) {
                code.requestFocus();
                code.postDelayed(() -> {
                    InputMethodManager imm = (InputMethodManager) getContext()
                            .getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(code, InputMethodManager.SHOW_IMPLICIT);
                }, 120);
            }
        } catch (IOException ex) {
            toast(ex.getMessage());
        }
    }

    boolean hasUnsavedFiles() {
        cacheActiveBuffer();
        return !dirtyFiles.isEmpty();
    }

    void saveActiveFile() {
        if (activeFile == null || code == null) {
            toast("Open a source file first.");
            return;
        }
        try {
            String text = code.getText().toString();
            projects.writeText(activeFile, text);
            buffers.put(key(activeFile), text);
            dirtyFiles.remove(key(activeFile));
            updateTabs();
            updateEditorHeader();
            setStatus("Saved  •  " + activeFile.getName());
            toast("Saved " + activeFile.getName());
        } catch (IOException ex) {
            toast("Save failed: " + ex.getMessage());
        }
    }

    private void buildUi() {
        handler.removeCallbacks(completionTask);
        handler.removeCallbacks(diagnosticsTask);
        if (completionPopup != null) { completionPopup.dismiss(); completionPopup = null; }
        removeAllViews();
        base = new LinearLayout(getContext());
        base.setOrientation(LinearLayout.VERTICAL);
        base.setBackgroundColor(theme.background);
        addView(base, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout toolbar = new LinearLayout(getContext());
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(7), dp(5), dp(7), dp(5));
        toolbar.setBackgroundColor(theme.panel);
        base.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(49)));

        TextView menu = toolButton("☰");
        menu.setContentDescription("Open project explorer");
        menu.setOnClickListener(v -> openDrawer());
        toolbar.addView(menu, new LinearLayout.LayoutParams(dp(38), -1));

        fileTitle = new TextView(getContext());
        fileTitle.setSingleLine(true);
        fileTitle.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        fileTitle.setTextColor(theme.text);
        fileTitle.setTextSize(12);
        fileTitle.setTypeface(appearance.getUiTypeface(), Typeface.BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -1, 1);
        titleParams.leftMargin = dp(5);
        titleParams.rightMargin = dp(4);
        toolbar.addView(fileTitle, titleParams);

        TextView save = toolButton("Save");
        save.setTextColor(theme.accent);
        save.setOnClickListener(v -> saveActiveFile());
        toolbar.addView(save, new LinearLayout.LayoutParams(dp(48), -1));

        TextView find = toolButton("Find");
        find.setOnClickListener(v -> showFindDialog());
        toolbar.addView(find, new LinearLayout.LayoutParams(dp(43), -1));

        TextView build = toolButton("▶");
        build.setTextColor(theme.accent);
        build.setContentDescription("Build APK");
        build.setOnClickListener(v -> {
            cacheActiveBuffer();
            if (listener != null) listener.onBuildRequested();
        });
        toolbar.addView(build, new LinearLayout.LayoutParams(dp(39), -1));

        HorizontalScrollView actionsScroll = new HorizontalScrollView(getContext());
        actionsScroll.setHorizontalScrollBarEnabled(false);
        actionsScroll.setBackgroundColor(theme.panelAlt);
        LinearLayout actionsRow = new LinearLayout(getContext());
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        addEditorAction(actionsRow, "Undo", this::undo);
        addEditorAction(actionsRow, "Redo", this::redo);
        addEditorAction(actionsRow, "Replace", this::showFindReplaceDialog);
        addEditorAction(actionsRow, "Go to", this::showGoToLineDialog);
        addEditorAction(actionsRow, "Terminal", () -> ProjectTerminal.show(getContext(), projects.getActiveProject(), theme));
        addEditorAction(actionsRow, "Problems", this::showDiagnostics);
        addEditorAction(actionsRow, "C/C++ Build", () -> {
            cacheActiveBuffer();
            if (listener != null) listener.onNativeBuildRequested();
        });
        actionsScroll.addView(actionsRow, new HorizontalScrollView.LayoutParams(-2, -1));
        base.addView(actionsScroll, new LinearLayout.LayoutParams(-1, dp(36)));

        tabsScroll = new HorizontalScrollView(getContext());
        tabsScroll.setHorizontalScrollBarEnabled(false);
        tabsScroll.setFillViewport(false);
        tabsScroll.setBackgroundColor(theme.panelAlt);
        tabsRow = new LinearLayout(getContext());
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setGravity(Gravity.CENTER_VERTICAL);
        tabsScroll.addView(tabsRow, new HorizontalScrollView.LayoutParams(-2, -1));
        base.addView(tabsScroll, new LinearLayout.LayoutParams(-1, dp(42)));

        ScrollView vertical = new ScrollView(getContext());
        vertical.setFillViewport(false);
        vertical.setBackgroundColor(theme.background);
        HorizontalScrollView horizontal = new HorizontalScrollView(getContext());
        horizontal.setHorizontalScrollBarEnabled(true);
        horizontal.setFillViewport(false);
        LinearLayout editorLine = new LinearLayout(getContext());
        editorLine.setOrientation(LinearLayout.HORIZONTAL);
        editorLine.setGravity(Gravity.TOP);
        editorLine.setBackgroundColor(theme.background);

        lineNumbers = new TextView(getContext());
        lineNumbers.setText("1");
        lineNumbers.setTextColor(theme.muted);
        lineNumbers.setTextSize(appearance.getFontSize());
        lineNumbers.setTypeface(Typeface.MONOSPACE);
        lineNumbers.setGravity(Gravity.TOP | Gravity.RIGHT);
        lineNumbers.setIncludeFontPadding(false);
        lineNumbers.setPadding(dp(9), dp(12), dp(9), dp(12));
        lineNumbers.setBackgroundColor(theme.panel);
        lineNumbers.setLineSpacing(dp(3), 1f);
        editorLine.addView(lineNumbers, new LinearLayout.LayoutParams(dp(45), -1));

        code = new CodeEditorEditText(getContext());
        ((CodeEditorEditText) code).setSelectionListener((start, end) -> {
            updateCaretStatus();
            updateMatchingBrackets();
        });
        code.setTextColor(theme.text);
        code.setHintTextColor(theme.muted);
        code.setHighlightColor((theme.accent & 0x00ffffff) | 0x55000000);
        code.setTextSize(appearance.getFontSize());
        code.setTypeface(appearance.getEditorTypeface());
        code.setGravity(Gravity.TOP | Gravity.LEFT);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        code.setSingleLine(false);
        code.setHorizontallyScrolling(true);
        code.setMinLines(26);
        code.setMinWidth(dp(690));
        code.setIncludeFontPadding(false);
        code.setLineSpacing(dp(3), 1f);
        code.setPadding(dp(10), dp(12), dp(18), dp(24));
        code.setBackgroundColor(theme.background);
        code.setText("");
        editorLine.addView(code, new LinearLayout.LayoutParams(-2, -2));

        horizontal.addView(editorLine, new HorizontalScrollView.LayoutParams(-2, -2));
        vertical.addView(horizontal, new ScrollView.LayoutParams(-1, -2));
        base.addView(vertical, new LinearLayout.LayoutParams(-1, 0, 1));

        status = new TextView(getContext());
        status.setTextColor(theme.text);
        status.setTextSize(10);
        status.setTypeface(appearance.getUiTypeface());
        status.setPadding(dp(10), 0, dp(10), 0);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setBackgroundColor(theme.panelAlt);
        base.addView(status, new LinearLayout.LayoutParams(-1, dp(27)));

        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                changeStart = start;
                changeBefore = before;
                changeCount = count;
            }
            @Override public void afterTextChanged(Editable editable) {
                if (bindingText || applyingEdit || activeFile == null) return;
                applyEditorTyping(editable);
                recordHistory(editable.toString(), Math.max(0, code.getSelectionStart()));
                String path = key(activeFile);
                buffers.put(path, editable.toString());
                dirtyFiles.add(path);
                updateEditorHeader();
                updateLineNumbers();
                updateCaretStatus();
                handler.removeCallbacks(highlightTask);
                handler.postDelayed(highlightTask, 180);
                handler.removeCallbacks(completionTask);
                handler.postDelayed(completionTask, 260);
                if (isJavaFile(activeFile)) {
                    handler.removeCallbacks(diagnosticsTask);
                    handler.postDelayed(diagnosticsTask, 650);
                } else {
                    diagnosticsGeneration++;
                    javaDiagnostics.clear();
                    diagnosticsSummary = "Open a Java file to analyze.";
                    diagnosticsRunning = false;
                }
                updateMatchingBrackets();
            }
        });
        updateEditorHeader();
        updateLineNumbers();

        drawerScrim = new View(getContext());
        drawerScrim.setBackgroundColor(0x99000000);
        drawerScrim.setVisibility(GONE);
        drawerScrim.setOnClickListener(v -> closeDrawer());
        addView(drawerScrim, new FrameLayout.LayoutParams(-1, -1));

        drawerPanel = new LinearLayout(getContext());
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setBackgroundColor(theme.panel);
        drawerPanel.setElevation(dp(16));
        drawerPanel.setVisibility(GONE);
        FrameLayout.LayoutParams drawerParams =
                new FrameLayout.LayoutParams(dp(286), -1, Gravity.LEFT | Gravity.TOP);
        addView(drawerPanel, drawerParams);
        populateDrawer();
        updateTabs();
    }

    private void applyEditorTyping(Editable editable) {
        if (changeBefore != 0 || changeCount != 1 || changeStart < 0
                || changeStart >= editable.length()) return;
        char typed = editable.charAt(changeStart);
        if (typed == '\n') {
            int cursor = code.getSelectionStart();
            if (cursor < 1 || cursor > editable.length()) return;
            int lineStart = editable.toString().lastIndexOf('\n', Math.max(0, cursor - 2)) + 1;
            String previousLine = editable.subSequence(lineStart, Math.max(lineStart, cursor - 1)).toString();
            StringBuilder indent = new StringBuilder();
            for (int i = 0; i < previousLine.length(); i++) {
                char c = previousLine.charAt(i);
                if (c == ' ' || c == '\t') indent.append(c);
                else break;
            }
            String trimmed = previousLine.trim();
            boolean opensBlock = trimmed.endsWith("{") || trimmed.endsWith("[")
                    || trimmed.endsWith("(") || trimmed.endsWith(":");
            String baseIndent = indent.toString();
            String nextIndent = baseIndent + (opensBlock ? "    " : "");
            boolean betweenBraces = opensBlock && cursor < editable.length()
                    && (editable.charAt(cursor) == '}' || editable.charAt(cursor) == ']'
                    || editable.charAt(cursor) == ')');
            applyingEdit = true;
            if (betweenBraces) {
                editable.insert(cursor, nextIndent + "\n" + baseIndent);
                code.setSelection(cursor + nextIndent.length());
            } else if (nextIndent.length() > 0) {
                editable.insert(cursor, nextIndent + "\n" + baseIndent);
                code.setSelection(cursor + nextIndent.length());
            }
            applyingEdit = false;
            return;
        }

        char closing = closingFor(typed);
        if (closing != 0 && changeStart + 1 <= editable.length()
                && (changeStart + 1 == editable.length() || editable.charAt(changeStart + 1) != closing)) {
            applyingEdit = true;
            editable.insert(changeStart + 1, String.valueOf(closing));
            code.setSelection(changeStart + 1);
            applyingEdit = false;
        }
    }

    private static char closingFor(char typed) {
        switch (typed) {
            case '(': return ')';
            case '[': return ']';
            case '{': return '}';
            case '"': return '"';
            case '\'': return '\'';
            case 96: return 96;
            default: return 0;
        }
    }

    private void bindEditorText(String value) {
        if (code == null) return;
        handler.removeCallbacks(completionTask);
        handler.removeCallbacks(diagnosticsTask);
        dismissCompletion();
        bracketSpans.clear();
        bindingText = true;
        code.setText(value == null ? "" : value);
        code.setSelection(code.length());
        bindingText = false;
        SyntaxHighlighter.apply(code.getText(), activeFile == null ? "" : activeFile.getName(), theme);
        resetHistory(code.getText().toString());
        diagnosticsGeneration++;
        javaDiagnostics.clear();
        diagnosticsSummary = isJavaFile(activeFile) ? "Waiting for Java analysis..." : "No Java source selected.";
        diagnosticsRunning = false;
        if (isJavaFile(activeFile)) {
            handler.removeCallbacks(diagnosticsTask);
            handler.postDelayed(diagnosticsTask, 250);
        }
        updateMatchingBrackets();
        updateLineNumbers();
        updateEditorHeader();
        updateCaretStatus();
    }

    private void cacheActiveBuffer() {
        if (activeFile != null && code != null && !bindingText) {
            buffers.put(key(activeFile), code.getText().toString());
        }
    }

    private void updateEditorHeader() {
        if (fileTitle == null) return;
        if (activeFile == null) {
            fileTitle.setText("KIX  /  No file open");
            return;
        }
        String marker = dirtyFiles.contains(key(activeFile)) ? "  ●" : "";
        fileTitle.setText(activeFile.getName() + marker);
    }

    private void updateLineNumbers() {
        if (lineNumbers == null) return;
        int lines = code == null ? 1 : Math.max(1, code.getLineCount());
        StringBuilder numbers = new StringBuilder();
        for (int i = 1; i <= lines; i++) {
            if (i > 1) numbers.append('\n');
            numbers.append(i);
        }
        lineNumbers.setText(numbers.toString());
        lineNumbers.setTextSize(appearance.getFontSize());
    }

    private void updateCaretStatus() {
        if (code == null || status == null) return;
        int selection = Math.max(0, code.getSelectionStart());
        int line = 1;
        int column = 1;
        Editable text = code.getText();
        for (int i = 0; i < selection && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        String language = activeFile == null ? "TEXT" : extension(activeFile.getName()).toUpperCase();
        status.setText("Ln " + line + ", Col " + column + "     " + language + "     UTF-8"
                + (activeFile != null && dirtyFiles.contains(key(activeFile)) ? "     Modified" : "")
                + (activeFile != null && isJavaFile(activeFile)
                ? "     " + (diagnosticsRunning ? "Analyzing Java..." : "Problems: " + javaDiagnostics.size()) : ""));
    }

    private void setStatus(String text) {
        if (status != null) status.setText(text);
    }

    private void updateTabs() {
        if (tabsRow == null) return;
        tabsRow.removeAllViews();
        if (openFiles.isEmpty()) {
            TextView empty = new TextView(getContext());
            empty.setText("  No open editors  •  use ☰ to browse files");
            empty.setTextColor(theme.muted);
            empty.setTextSize(11);
            empty.setGravity(Gravity.CENTER_VERTICAL);
            tabsRow.addView(empty, new LinearLayout.LayoutParams(-2, -1));
            return;
        }
        for (File file : new ArrayList<>(openFiles)) {
            final File tabFile = file;
            boolean active = file.equals(activeFile);
            LinearLayout tab = new LinearLayout(getContext());
            tab.setGravity(Gravity.CENTER_VERTICAL);
            tab.setPadding(dp(10), 0, dp(7), 0);
            tab.setBackgroundColor(active ? theme.background : theme.panelAlt);

            TextView name = new TextView(getContext());
            name.setText(file.getName() + (dirtyFiles.contains(key(file)) ? "  ●" : ""));
            name.setTextColor(active ? theme.text : theme.muted);
            name.setTextSize(11);
            name.setTypeface(appearance.getEditorTypeface(), active ? Typeface.BOLD : Typeface.NORMAL);
            name.setSingleLine(true);
            name.setMaxWidth(dp(150));
            name.setGravity(Gravity.CENTER_VERTICAL);
            tab.addView(name, new LinearLayout.LayoutParams(-2, -1));
            name.setOnClickListener(v -> switchTo(tabFile));

            TextView close = new TextView(getContext());
            close.setText("×");
            close.setTextSize(16);
            close.setTextColor(theme.muted);
            close.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dp(25), -1);
            closeParams.leftMargin = dp(3);
            tab.addView(close, closeParams);
            close.setOnClickListener(v -> requestCloseTab(tabFile));

            LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(-2, -1);
            tabParams.rightMargin = dp(1);
            tabsRow.addView(tab, tabParams);
        }
    }

    private void switchTo(File file) {
        if (file == null || file.equals(activeFile)) return;
        cacheActiveBuffer();
        activeFile = file;
        String value = buffers.get(key(file));
        if (value == null) {
            try {
                value = projects.readText(file);
                buffers.put(key(file), value);
            } catch (IOException ex) {
                toast(ex.getMessage());
                return;
            }
        }
        bindEditorText(value);
        updateTabs();
    }

    private void requestCloseTab(File file) {
        if (!dirtyFiles.contains(key(file))) {
            closeTabNow(file);
            return;
        }
        new AlertDialog.Builder(getContext())
                .setTitle("Unsaved changes")
                .setMessage(file.getName() + " has unsaved changes.")
                .setPositiveButton("Save", (dialog, which) -> {
                    if (file.equals(activeFile)) saveActiveFile();
                    else {
                        try {
                            projects.writeText(file, buffers.get(key(file)));
                            dirtyFiles.remove(key(file));
                        } catch (IOException ex) {
                            toast("Save failed: " + ex.getMessage());
                            return;
                        }
                    }
                    closeTabNow(file);
                })
                .setNegativeButton("Discard", (dialog, which) -> closeTabNow(file))
                .setNeutralButton("Cancel", null)
                .show();
    }

    private void closeTabNow(File file) {
        cacheActiveBuffer();
        openFiles.remove(file);
        buffers.remove(key(file));
        dirtyFiles.remove(key(file));
        if (file.equals(activeFile)) {
            activeFile = openFiles.isEmpty() ? null : openFiles.get(openFiles.size() - 1);
            if (activeFile == null) bindEditorText("");
            else bindEditorText(buffers.get(key(activeFile)));
        }
        updateTabs();
        updateEditorHeader();
        updateLineNumbers();
        updateCaretStatus();
    }

    private boolean containsFile(File file) {
        for (File opened : openFiles) if (opened.equals(file)) return true;
        return false;
    }

    private void showFindDialog() {
        if (code == null || activeFile == null) {
            toast("Open a source file first.");
            return;
        }
        EditText query = new EditText(getContext());
        query.setSingleLine(true);
        query.setHint("Search in current file");
        query.setTextColor(theme.text);
        query.setHintTextColor(theme.muted);
        query.setPadding(dp(12), dp(8), dp(12), dp(8));
        new AlertDialog.Builder(getContext())
                .setTitle("Find")
                .setView(query)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Find next", (dialog, which) -> {
                    String term = query.getText().toString();
                    if (term.length() == 0) return;
                    String source = code.getText().toString();
                    int from = Math.max(0, code.getSelectionEnd());
                    int found = source.indexOf(term, from);
                    if (found < 0) found = source.indexOf(term);
                    if (found >= 0) {
                        code.requestFocus();
                        code.setSelection(found, found + term.length());
                        updateCaretStatus();
                    } else {
                        toast("No match found.");
                    }
                }).show();
    }

    private void openDrawer() {
        if (drawerPanel == null) return;
        populateDrawer();
        drawerOpen = true;
        drawerScrim.setVisibility(VISIBLE);
        drawerPanel.setVisibility(VISIBLE);
        drawerPanel.bringToFront();
        drawerScrim.bringToFront();
        drawerPanel.bringToFront();
    }

    private void closeDrawer() {
        drawerOpen = false;
        if (drawerPanel != null) drawerPanel.setVisibility(GONE);
        if (drawerScrim != null) drawerScrim.setVisibility(GONE);
    }

    private void populateDrawer() {
        if (drawerPanel == null) return;
        drawerPanel.removeAllViews();
        LinearLayout titleBar = new LinearLayout(getContext());
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setPadding(dp(14), dp(8), dp(8), dp(8));
        TextView title = new TextView(getContext());
        title.setText("EXPLORER");
        title.setTextColor(theme.text);
        title.setTextSize(11);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleBar.addView(title, new LinearLayout.LayoutParams(0, dp(40), 1));
        TextView close = toolButton("×");
        close.setOnClickListener(v -> closeDrawer());
        titleBar.addView(close, new LinearLayout.LayoutParams(dp(34), dp(38)));
        drawerPanel.addView(titleBar);

        LinearLayout actions = new LinearLayout(getContext());
        actions.setPadding(dp(9), 0, dp(9), dp(8));
        TextView newFile = drawerAction("+ File");
        newFile.setOnClickListener(v -> promptCreate(false));
        TextView newFolder = drawerAction("+ Folder");
        newFolder.setOnClickListener(v -> promptCreate(true));
        actions.addView(newFile, new LinearLayout.LayoutParams(0, dp(38), 1));
        LinearLayout.LayoutParams folderParams = new LinearLayout.LayoutParams(0, dp(38), 1);
        folderParams.leftMargin = dp(6);
        actions.addView(newFolder, folderParams);
        drawerPanel.addView(actions);

        TextView path = new TextView(getContext());
        path.setText("  " + relativeDirectory(selectedDirectory));
        path.setTextColor(theme.muted);
        path.setTextSize(10);
        path.setSingleLine(true);
        path.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        path.setPadding(dp(12), dp(7), dp(12), dp(7));
        path.setBackgroundColor(theme.panelAlt);
        drawerPanel.addView(path);

        ScrollView scroll = new ScrollView(getContext());
        drawerRows = new LinearLayout(getContext());
        drawerRows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(drawerRows);
        drawerPanel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        appendFolder(projects.getActiveProject(), 0);
        TextView hint = new TextView(getContext());
        hint.setText("Swipe from the left edge to open this panel");
        hint.setTextColor(theme.muted);
        hint.setTextSize(9);
        hint.setPadding(dp(12), dp(8), dp(12), dp(10));
        drawerPanel.addView(hint);
    }

    private void appendFolder(File folder, int depth) {
        if (drawerRows == null || depth > 7) return;
        try {
            List<ProjectManager.ProjectEntry> children = projects.listChildren(folder);
            for (ProjectManager.ProjectEntry entry : children) {
                File file = entry.file;
                boolean directory = entry.directory;
                LinearLayout row = new LinearLayout(getContext());
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10 + depth * 13), 0, dp(8), 0);
                row.setMinimumHeight(dp(38));
                row.setBackgroundColor(directory ? theme.panel : theme.background);

                TextView icon = new TextView(getContext());
                icon.setText(directory ? (expandedFolders.contains(key(file)) ? "⌄" : "›") : fileIcon(file));
                icon.setTextColor(directory ? theme.accent : theme.blue);
                icon.setTextSize(15);
                icon.setGravity(Gravity.CENTER);
                row.addView(icon, new LinearLayout.LayoutParams(dp(24), -1));

                TextView name = new TextView(getContext());
                name.setText(file.getName());
                name.setTextColor(directory ? theme.text : theme.muted);
                name.setTextSize(12);
                name.setTypeface(directory ? Typeface.DEFAULT_BOLD : appearance.getUiTypeface());
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                row.addView(name, new LinearLayout.LayoutParams(0, -1, 1));
                drawerRows.addView(row, new LinearLayout.LayoutParams(-1, dp(39)));

                row.setOnClickListener(v -> {
                    if (directory) {
                        selectedDirectory = file;
                        if (expandedFolders.contains(key(file))) expandedFolders.remove(key(file));
                        else expandedFolders.add(key(file));
                        populateDrawer();
                    } else {
                        openFile(file, true);
                    }
                });
                if (directory && expandedFolders.contains(key(file))) appendFolder(file, depth + 1);
            }
        } catch (IOException ex) {
            toast("Cannot list folder: " + ex.getMessage());
        }
    }

    private void promptCreate(boolean folder) {
        EditText name = new EditText(getContext());
        name.setSingleLine(true);
        name.setTextColor(theme.text);
        name.setHintTextColor(theme.muted);
        name.setHint(folder ? "Folder name" : "Example.java");
        name.setPadding(dp(12), dp(8), dp(12), dp(8));
        new AlertDialog.Builder(getContext())
                .setTitle(folder ? "New folder" : "New file")
                .setMessage("Create inside: " + relativeDirectory(selectedDirectory))
                .setView(name)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (dialog, which) -> {
                    String value = name.getText().toString();
                    try {
                        if (folder) {
                            File created = projects.createFolder(selectedDirectory, value);
                            expandedFolders.add(key(selectedDirectory));
                            expandedFolders.add(key(created));
                            populateDrawer();
                            setStatus("Folder created  •  " + created.getName());
                            toast("Folder created.");
                        } else {
                            File created = projects.createFile(selectedDirectory, value);
                            buffers.put(key(created), "");
                            openFile(created, true);
                            setStatus("New file  •  " + created.getName());
                        }
                    } catch (IOException ex) {
                        toast("Create failed: " + ex.getMessage());
                    }
                }).show();
    }


    File getActiveFile() { return activeFile; }

    private void addEditorAction(LinearLayout row, String label, Runnable action) {
        TextView item = new TextView(getContext());
        item.setText(label);
        item.setTextColor(theme.text);
        item.setTextSize(11);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(12), 0, dp(12), 0);
        item.setMinWidth(dp(58));
        item.setOnClickListener(v -> action.run());
        row.addView(item, new LinearLayout.LayoutParams(-2, -1));
    }

    private void resetHistory(String value) {
        undoStack.clear();
        redoStack.clear();
        historyText = value == null ? "" : value;
        historySelection = code == null ? 0 : Math.max(0, code.getSelectionStart());
        restoringHistory = false;
    }

    private void recordHistory(String value, int selection) {
        if (restoringHistory || value.equals(historyText)) return;
        undoStack.addLast(new EditorSnapshot(historyText, historySelection));
        while (undoStack.size() > 120) undoStack.removeFirst();
        redoStack.clear();
        historyText = value;
        historySelection = selection;
    }

    private void undo() {
        if (code == null || activeFile == null || undoStack.isEmpty()) {
            toast("Nothing to undo.");
            return;
        }
        redoStack.addLast(new EditorSnapshot(code.getText().toString(), code.getSelectionStart()));
        restoreHistory(undoStack.removeLast());
    }

    private void redo() {
        if (code == null || activeFile == null || redoStack.isEmpty()) {
            toast("Nothing to redo.");
            return;
        }
        undoStack.addLast(new EditorSnapshot(code.getText().toString(), code.getSelectionStart()));
        restoreHistory(redoStack.removeLast());
    }

    private void restoreHistory(EditorSnapshot snapshot) {
        restoringHistory = true;
        bindingText = true;
        code.setText(snapshot.text);
        code.setSelection(Math.max(0, Math.min(snapshot.selection, code.length())));
        bindingText = false;
        restoringHistory = false;
        historyText = snapshot.text;
        historySelection = code.getSelectionStart();
        buffers.put(key(activeFile), snapshot.text);
        dirtyFiles.add(key(activeFile));
        SyntaxHighlighter.apply(code.getText(), activeFile.getName(), theme);
        updateLineNumbers();
        updateEditorHeader();
        updateTabs();
        updateCaretStatus();
        updateMatchingBrackets();
        if (isJavaFile(activeFile)) { handler.removeCallbacks(diagnosticsTask); handler.postDelayed(diagnosticsTask, 250); }
    }

    private void showCompletionSuggestions() {
        if (code == null || activeFile == null || !code.hasFocus()) return;
        String source = code.getText().toString();
        int cursor = Math.max(0, code.getSelectionStart());
        String prefix = CodeIntelligence.currentPrefix(source, cursor);
        if (prefix.length() < 2 || prefix.length() > 40) {
            dismissCompletion();
            return;
        }
        List<String> suggestions = CodeIntelligence.complete(activeFile.getName(), source, prefix);
        if (suggestions.isEmpty()) {
            dismissCompletion();
            return;
        }
        if (completionPopup == null) {
            completionPopup = new ListPopupWindow(getContext());
            completionPopup.setAnchorView(tabsScroll);
            completionPopup.setWidth(dp(250));
            completionPopup.setHeight(dp(190));
            completionPopup.setModal(false);
            completionPopup.setBackgroundDrawable(new ColorDrawable(theme.panel));
            completionPopup.setOnItemClickListener((parent, view, position, id) -> {
                Object value = parent.getItemAtPosition(position);
                if (value != null) insertCompletion(value.toString());
            });
        }
        completionPopup.setAdapter(new ArrayAdapter<>(getContext(),
                android.R.layout.simple_list_item_1, suggestions));
        if (!completionPopup.isShowing()) completionPopup.show();
    }

    private void dismissCompletion() {
        if (completionPopup != null && completionPopup.isShowing()) completionPopup.dismiss();
    }

    private void insertCompletion(String value) {
        if (code == null || activeFile == null) return;
        dismissCompletion();
        int cursor = Math.max(0, code.getSelectionStart());
        String source = code.getText().toString();
        String prefix = CodeIntelligence.currentPrefix(source, cursor);
        int start = Math.max(0, cursor - prefix.length());
        code.getText().replace(start, cursor, value);
        code.setSelection(Math.min(code.length(), start + value.length()));
        code.requestFocus();
    }

    private void updateMatchingBrackets() {
        if (code == null) return;
        Editable editable = code.getText();
        for (BackgroundColorSpan span : bracketSpans) editable.removeSpan(span);
        bracketSpans.clear();
        int[] match = CodeIntelligence.findMatchingBracket(editable.toString(), code.getSelectionStart());
        if (match == null) return;
        int color = (theme.accent & 0x00ffffff) | 0x66000000;
        for (int position : match) {
            BackgroundColorSpan span = new BackgroundColorSpan(color);
            editable.setSpan(span, position, position + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            bracketSpans.add(span);
        }
    }

    private boolean isJavaFile(File file) {
        return file != null && file.getName().toLowerCase(java.util.Locale.US).endsWith(".java");
    }

    private void refreshJavaDiagnostics() {
        if (activeFile == null || !isJavaFile(activeFile) || code == null) {
            diagnosticsGeneration++;
            diagnosticsRunning = false;
            javaDiagnostics.clear();
            diagnosticsSummary = "Open a Java file to analyze.";
            updateCaretStatus();
            return;
        }
        final File file = activeFile;
        final String source = code.getText().toString();
        final int generation = ++diagnosticsGeneration;
        diagnosticsRunning = true;
        diagnosticsSummary = "ECJ is compiling the project...";
        updateCaretStatus();
        diagnosticsWorker.execute(() -> {
            JavaDiagnosticsEngine.Result result = diagnosticsEngine.analyze(
                    projects.getActiveProject(), file, source,
                    toolchains == null ? null : toolchains.getActiveToolchain());
            final List<JavaDiagnosticsEngine.Diagnostic> issues = new ArrayList<>(result.diagnostics);
            final String summary = result.summary;
            final boolean available = result.available;
            if (!available) {
                for (CodeIntelligence.Diagnostic item : CodeIntelligence.javaDiagnostics(source)) {
                    issues.add(new JavaDiagnosticsEngine.Diagnostic(file, file.getName(),
                            item.line, item.column, "ERROR", item.message, ""));
                }
            }
            getHandler().post(() -> {
                if (generation != diagnosticsGeneration || activeFile == null
                        || !activeFile.equals(file) || code == null
                        || !source.equals(code.getText().toString())) return;
                diagnosticsRunning = false;
                javaDiagnostics = issues;
                diagnosticsSummary = available ? summary
                        : summary + "\nUsing structural fallback; full Java compiler diagnostics are unavailable.";
                updateCaretStatus();
            });
        });
    }

    private android.os.Handler getHandler() { return handler; }

    private void showDiagnostics() {
        if (activeFile == null || !isJavaFile(activeFile)) {
            toast("Open a Java source file to see compiler diagnostics.");
            return;
        }
        if (diagnosticsRunning) {
            toast("Java compiler is analyzing the project. Open Problems again when it finishes.");
            return;
        }
        if ("Not analyzed".equals(diagnosticsSummary)
                || "Waiting for Java analysis...".equals(diagnosticsSummary)) {
            refreshJavaDiagnostics();
            toast("Java compiler analysis started.");
            return;
        }
        if (javaDiagnostics.isEmpty()) {
            new AlertDialog.Builder(getContext()).setTitle("Java Diagnostics")
                    .setMessage(diagnosticsSummary + "\n\nAnalysis uses Eclipse ECJ with the imported Android SDK and app/libs JAR files. When ECJ is unavailable, KIX falls back to structural checks.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] items = new String[javaDiagnostics.size()];
        for (int i = 0; i < javaDiagnostics.size(); i++) {
            JavaDiagnosticsEngine.Diagnostic issue = javaDiagnostics.get(i);
            items[i] = (issue.severity.equals("ERROR") ? "✖ " : "⚠ ")
                    + issue.displayFile + ":" + issue.line + ":" + issue.column
                    + "  " + issue.message;
        }
        new AlertDialog.Builder(getContext())
                .setTitle("Java Problems (" + javaDiagnostics.size() + ")")
                .setItems(items, (dialog, which) -> {
                    JavaDiagnosticsEngine.Diagnostic issue = javaDiagnostics.get(which);
                    if (issue.file != null && !issue.file.equals(activeFile)) {
                        openFile(issue.file, false);
                    }
                    goToLine(issue.line, issue.column);
                })
                .setPositiveButton("Close", null).show();
    }

    private void showGoToLineDialog() {
        if (code == null || activeFile == null) { toast("Open a source file first."); return; }
        EditText input = new EditText(getContext());
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("Line number");
        input.setTextColor(theme.text);
        input.setHintTextColor(theme.muted);
        new AlertDialog.Builder(getContext()).setTitle("Go to line")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Go", (dialog, which) -> {
                    try { goToLine(Integer.parseInt(input.getText().toString()), 1); }
                    catch (Exception ex) { toast("Enter a valid line number."); }
                }).show();
    }

    private void goToLine(int requestedLine, int requestedColumn) {
        if (code == null) return;
        String source = code.getText().toString();
        int line = Math.max(1, requestedLine);
        int offset = 0;
        for (int i = 1; i < line && offset < source.length(); i++) {
            int next = source.indexOf('\n', offset);
            if (next < 0) { offset = source.length(); break; }
            offset = next + 1;
        }
        int end = source.indexOf('\n', offset);
        if (end < 0) end = source.length();
        offset = Math.min(end, offset + Math.max(0, requestedColumn - 1));
        code.requestFocus();
        code.setSelection(offset);
        updateCaretStatus();
        updateMatchingBrackets();
    }

    private void showFindReplaceDialog() {
        if (code == null || activeFile == null) { toast("Open a source file first."); return; }
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(6), dp(18), dp(6));
        EditText search = new EditText(getContext());
        search.setSingleLine(true);
        search.setHint("Find text");
        search.setTextColor(theme.text);
        search.setHintTextColor(theme.muted);
        EditText replacement = new EditText(getContext());
        replacement.setSingleLine(true);
        replacement.setHint("Replace with");
        replacement.setTextColor(theme.text);
        replacement.setHintTextColor(theme.muted);
        layout.addView(search, new LinearLayout.LayoutParams(-1, dp(48)));
        layout.addView(replacement, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout actions = new LinearLayout(getContext());
        actions.setGravity(Gravity.CENTER);
        TextView next = toolButton("Next");
        TextView replace = toolButton("Replace");
        TextView all = toolButton("Replace all");
        actions.addView(next, new LinearLayout.LayoutParams(0, dp(42), 1));
        actions.addView(replace, new LinearLayout.LayoutParams(0, dp(42), 1));
        actions.addView(all, new LinearLayout.LayoutParams(0, dp(42), 1));
        layout.addView(actions);
        AlertDialog dialog = new AlertDialog.Builder(getContext()).setTitle("Find & Replace")
                .setView(layout).setNegativeButton("Done", null).create();
        next.setOnClickListener(v -> findNext(search.getText().toString()));
        replace.setOnClickListener(v -> {
            String term = search.getText().toString();
            if (term.length() == 0) return;
            int start = code.getSelectionStart(), end = code.getSelectionEnd();
            if (start < 0 || end <= start || !code.getText().subSequence(start, end).toString().equals(term)) {
                if (!findNext(term)) return;
                start = code.getSelectionStart();
                end = code.getSelectionEnd();
            }
            code.getText().replace(start, end, replacement.getText().toString());
        });
        all.setOnClickListener(v -> {
            String term = search.getText().toString();
            if (term.length() == 0) return;
            String source = code.getText().toString();
            String target = replacement.getText().toString();
            StringBuilder changed = new StringBuilder();
            int cursor = 0, count = 0, found;
            while ((found = source.indexOf(term, cursor)) >= 0) {
                changed.append(source, cursor, found).append(target);
                cursor = found + term.length();
                count++;
            }
            if (count == 0) { toast("No matches found."); return; }
            changed.append(source.substring(cursor));
            code.getText().replace(0, code.length(), changed.toString());
            code.setSelection(Math.min(code.length(), changed.length()));
            toast("Replaced " + count + " occurrence(s).");
        });
        dialog.show();
    }

    private boolean findNext(String term) {
        if (term == null || term.length() == 0 || code == null) return false;
        String source = code.getText().toString();
        int found = source.indexOf(term, Math.max(0, code.getSelectionEnd()));
        if (found < 0) found = source.indexOf(term);
        if (found < 0) { toast("No match found."); return false; }
        code.requestFocus();
        code.setSelection(found, found + term.length());
        updateCaretStatus();
        return true;
    }


    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacks(completionTask);
        handler.removeCallbacks(diagnosticsTask);
        handler.removeCallbacks(highlightTask);
        dismissCompletion();
        diagnosticsGeneration++;
    }

    private static final class EditorSnapshot {
        final String text;
        final int selection;
        EditorSnapshot(String text, int selection) { this.text = text; this.selection = selection; }
    }

    private TextView toolButton(String value) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextColor(theme.text);
        view.setTextSize(12);
        view.setTypeface(appearance.getUiTypeface(), Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundColor(theme.panelAlt);
        view.setPadding(dp(5), 0, dp(5), 0);
        return view;
    }

    private TextView drawerAction(String value) {
        TextView view = toolButton(value);
        view.setTextSize(11);
        view.setTextColor(theme.accent);
        return view;
    }

    private String relativeDirectory(File directory) {
        if (directory == null || directory.equals(projects.getActiveProject())) {
            return projects.getActiveProject().getName();
        }
        String relative = projects.getActiveProject().toURI().relativize(directory.toURI()).getPath();
        return projects.getActiveProject().getName() + "/" + relative;
    }

    private File findInitialFile() {
        File preferred = new File(projects.getActiveProject(),
                "app/src/main/java/com/example/starter/MainActivity.java");
        if (preferred.isFile()) return preferred;
        for (ProjectManager.ProjectEntry entry : projects.listEntries()) {
            if (!entry.directory && isTextFile(entry.file)) return entry.file;
        }
        return null;
    }

    private static boolean isTextFile(File file) {
        String ext = extension(file.getName());
        switch (ext) {
            case "java": case "kt": case "kts": case "xml": case "json":
            case "gradle": case "properties": case "md": case "txt":
            case "js": case "ts": case "html": case "htm": case "css":
            case "scss": case "c": case "cc": case "cpp": case "cxx": case "h": case "hh": case "hpp": case "hxx":
            case "py": case "sh": case "bash": case "yml": case "yaml":
            case "sql": case "svg": case "pro": case "toml": case "ini":
            case "gitignore": case "cmake": case "makefile":
                return true;
            default:
                return file.getName().startsWith(".") && !file.getName().equals(".DS_Store");
        }
    }

    private static String fileIcon(File file) {
        String ext = extension(file.getName());
        if ("java".equals(ext) || "kt".equals(ext)) return "J";
        if ("xml".equals(ext) || "html".equals(ext)) return "<>";
        if ("js".equals(ext) || "ts".equals(ext)) return "JS";
        if ("json".equals(ext)) return "{}";
        if ("gradle".equals(ext)) return "G";
        if ("css".equals(ext)) return "#";
        if ("md".equals(ext)) return "M";
        return "·";
    }

    private static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.US);
    }

    private static String key(File file) {
        try { return file.getCanonicalPath(); }
        catch (IOException ex) { return file.getAbsolutePath(); }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            edgeStartX = event.getX();
            edgeStartY = event.getY();
            edgeTracking = edgeStartX <= dp(22);
            edgeConsumed = false;
        } else if (edgeTracking && action == MotionEvent.ACTION_MOVE) {
            float dx = event.getX() - edgeStartX;
            float dy = event.getY() - edgeStartY;
            if (dx >= dp(72) && Math.abs(dy) < dp(130)) {
                edgeConsumed = true;
                openDrawer();
                return true;
            }
        }
        if (edgeConsumed) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                edgeTracking = false;
                edgeConsumed = false;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) edgeTracking = false;
        return super.dispatchTouchEvent(event);
    }
}
