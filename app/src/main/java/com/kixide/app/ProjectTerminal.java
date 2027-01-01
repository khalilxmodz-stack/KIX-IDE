package com.kixide.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Safe project-scoped terminal. It never evaluates arbitrary shell text. */
final class ProjectTerminal {
    private ProjectTerminal() {}

    static void show(Context context, File root, AppearanceManager.Theme theme) {
        if (root == null || !root.isDirectory()) {
            new AlertDialog.Builder(context).setMessage("Open a project before using the terminal.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        Session session = new Session(root);
        Dialog dialog = new Dialog(context);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        box.setBackgroundColor(theme.background);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText("KIX TERMINAL");
        title.setTextColor(theme.accent);
        title.setTextSize(12);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(context, 36), 1));
        TextView clear = new TextView(context);
        clear.setText("Clear");
        clear.setTextColor(theme.text);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(dp(context, 10), 0, dp(context, 10), 0);
        header.addView(clear);
        box.addView(header);

        ScrollView scroll = new ScrollView(context);
        TextView output = new TextView(context);
        output.setTextColor(theme.text);
        output.setTextSize(11);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        output.setPadding(dp(context, 7), dp(context, 8), dp(context, 7), dp(context, 8));
        scroll.addView(output, new ScrollView.LayoutParams(-1, -2));
        box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout prompt = new LinearLayout(context);
        prompt.setGravity(Gravity.CENTER_VERTICAL);
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setTextSize(12);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextColor(theme.text);
        input.setHintTextColor(theme.muted);
        input.setHint("help");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(theme.accent));
        prompt.addView(input, new LinearLayout.LayoutParams(0, dp(context, 46), 1));
        TextView run = new TextView(context);
        run.setText("Run");
        run.setTextColor(theme.background);
        run.setTypeface(Typeface.DEFAULT_BOLD);
        run.setGravity(Gravity.CENTER);
        run.setBackgroundColor(theme.accent);
        run.setPadding(dp(context, 14), 0, dp(context, 14), 0);
        LinearLayout.LayoutParams runParams = new LinearLayout.LayoutParams(-2, dp(context, 40));
        runParams.leftMargin = dp(context, 6);
        prompt.addView(run, runParams);
        box.addView(prompt);

        Runnable execute = () -> {
            String command = input.getText().toString().trim();
            if (command.length() == 0) return;
            if ("clear".equals(command)) {
                output.setText("");
                input.setText("");
                input.requestFocus();
                return;
            }
            String result = session.execute(command);
            output.append(session.cwd.getName() + "$ " + command + "\n");
            if (result.length() > 0) output.append(result + "\n");
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
            input.setText("");
            input.requestFocus();
        };
        run.setOnClickListener(v -> execute.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                execute.run();
                return true;
            }
            return false;
        });
        clear.setOnClickListener(v -> output.setText(""));
        output.setText("Project terminal ready. Type help for supported commands.\n");
        dialog.setContentView(box);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dialog.show();
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    (int) (context.getResources().getDisplayMetrics().heightPixels * 0.82f));
        }
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class Session {
        final File root;
        File cwd;
        Session(File root) {
            this.root = canonical(root);
            this.cwd = this.root;
        }

        String execute(String raw) {
            List<String> args;
            try { args = tokenize(raw); }
            catch (IllegalArgumentException ex) { return "Parse error: " + ex.getMessage(); }
            if (args.isEmpty()) return "";
            String command = args.get(0);
            try {
                if ("help".equals(command)) return "Commands: help, pwd, ls [path], cd [path], cat <file>, mkdir <name>, touch <file>, rm <file>, find <name>, grep <text> <file>, echo <text>, clear";
                if ("pwd".equals(command)) return relative(cwd);
                if ("clear".equals(command)) return "";
                if ("echo".equals(command)) return join(args, 1);
                if ("ls".equals(command)) return list(args.size() > 1 ? resolve(args.get(1)) : cwd);
                if ("cd".equals(command)) {
                    File next = args.size() > 1 ? resolve(args.get(1)) : root;
                    if (!next.isDirectory()) return "Not a directory.";
                    cwd = next;
                    return relative(cwd);
                }
                if ("cat".equals(command)) {
                    require(args, 2);
                    File file = resolve(args.get(1));
                    if (!file.isFile()) return "File not found.";
                    if (file.length() > 128 * 1024) return "File is larger than 128 KB.";
                    return read(file);
                }
                if ("mkdir".equals(command)) {
                    require(args, 2);
                    File dir = resolve(args.get(1));
                    if (dir.exists()) return "Already exists.";
                    return dir.mkdirs() ? "Directory created." : "Cannot create directory.";
                }
                if ("touch".equals(command)) {
                    require(args, 2);
                    File file = resolve(args.get(1));
                    File parent = file.getParentFile();
                    if (parent == null || !parent.isDirectory()) return "Parent folder does not exist.";
                    return file.createNewFile() ? "File created." : (file.isFile() ? "File already exists." : "Cannot create file.");
                }
                if ("rm".equals(command)) {
                    require(args, 2);
                    File file = resolve(args.get(1));
                    if (file.isDirectory()) return "Directory deletion is disabled in the project terminal.";
                    return file.isFile() && file.delete() ? "File deleted." : "File not found.";
                }
                if ("find".equals(command)) {
                    require(args, 2);
                    List<String> found = new ArrayList<>();
                    find(cwd, args.get(1), found, 0);
                    return found.isEmpty() ? "No matching paths." : join(found);
                }
                if ("grep".equals(command)) {
                    require(args, 3);
                    File file = resolve(args.get(2));
                    if (!file.isFile() || file.length() > 128 * 1024) return "File is missing or larger than 128 KB.";
                    StringBuilder matches = new StringBuilder();
                    try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                        String line; int number = 0;
                        while ((line = reader.readLine()) != null) {
                            number++;
                            if (line.contains(args.get(1))) matches.append(number).append(": ").append(line).append('\n');
                        }
                    }
                    return matches.length() == 0 ? "No matches." : matches.toString();
                }
                return "Unknown command. Type help. External shell commands are intentionally disabled.";
            } catch (Exception ex) {
                return "Error: " + ex.getMessage();
            }
        }

        private File resolve(String path) throws IOException {
            File value = new File(path);
            File candidate = value.isAbsolute() ? value : new File(cwd, path);
            File safe = candidate.getCanonicalFile();
            String base = root.getPath() + File.separator;
            if (!safe.equals(root) && !safe.getPath().startsWith(base))
                throw new IOException("Path escapes the active project.");
            return safe;
        }

        private String list(File folder) {
            if (!folder.isDirectory()) return "Not a directory.";
            File[] children = folder.listFiles();
            if (children == null) return "Cannot read directory.";
            Arrays.sort(children, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            StringBuilder result = new StringBuilder();
            for (File file : children) {
                result.append(file.isDirectory() ? "[DIR] " : "      ")
                        .append(file.getName()).append(file.isDirectory() ? "/" : "").append('\n');
            }
            return result.length() == 0 ? "(empty)" : result.toString();
        }

        private void find(File folder, String needle, List<String> found, int depth) {
            if (depth > 12 || found.size() >= 100) return;
            File[] children = folder.listFiles();
            if (children == null) return;
            for (File child : children) {
                if (child.getName().equalsIgnoreCase(needle)
                        || child.getName().toLowerCase().contains(needle.toLowerCase())) found.add(relative(child));
                if (child.isDirectory()) find(child, needle, found, depth + 1);
            }
        }

        private String relative(File file) {
            String path = root.toURI().relativize(file.toURI()).getPath();
            return path.length() == 0 ? "/" : "/" + path;
        }
        private static File canonical(File file) {
            try { return file.getCanonicalFile(); } catch (IOException ex) { return file.getAbsoluteFile(); }
        }
        private static String read(File file) throws IOException {
            StringBuilder value = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                String line;
                while ((line = reader.readLine()) != null) value.append(line).append('\n');
            }
            return value.toString();
        }
        private static void require(List<String> args, int count) {
            if (args.size() < count) throw new IllegalArgumentException("Missing command argument.");
        }
        private static String join(List<String> args, int start) {
            StringBuilder value = new StringBuilder();
            for (int i = start; i < args.size(); i++) {
                if (i > start) value.append(' ');
                value.append(args.get(i));
            }
            return value.toString();
        }
        private static String join(List<String> args) {
            StringBuilder value = new StringBuilder();
            for (String item : args) value.append(item).append('\n');
            return value.toString();
        }
        private static List<String> tokenize(String command) {
            List<String> result = new ArrayList<>();
            StringBuilder word = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < command.length(); i++) {
                char c = command.charAt(i);
                if (c == '"') quoted = !quoted;
                else if (Character.isWhitespace(c) && !quoted) {
                    if (word.length() > 0) { result.add(word.toString()); word.setLength(0); }
                } else word.append(c);
            }
            if (quoted) throw new IllegalArgumentException("Unclosed quote.");
            if (word.length() > 0) result.add(word.toString());
            return result;
        }
    }
}
