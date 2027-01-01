package com.kixide.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline completion, delimiter matching and conservative Java lexical diagnostics. */
final class CodeIntelligence {
    private static final Pattern IDENTIFIERS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private CodeIntelligence() {}

    static List<String> complete(String fileName, String source, String prefix) {
        String ext = extension(fileName);
        String[] common = {"if", "else", "for", "while", "switch", "case", "break", "continue",
                "return", "throw", "try", "catch", "finally", "new", "class", "interface",
                "public", "private", "protected", "static", "final", "void", "true", "false",
                "null", "this", "super", "import", "package", "extends", "implements"};
        String[] java = {"String", "Integer", "Boolean", "Object", "System", "List", "ArrayList",
                "Map", "HashMap", "Set", "HashSet", "Context", "Activity", "Bundle", "Override",
                "Runnable", "Thread", "File", "IOException", "try", "catch", "synchronized"};
        String[] cpp = {"#include", "std", "cout", "cin", "printf", "size_t", "int", "float",
                "double", "char", "bool", "void", "const", "constexpr", "namespace", "using",
                "class", "struct", "public", "private", "protected", "virtual", "override",
                "nullptr", "std::string", "std::vector", "std::unique_ptr", "std::shared_ptr"};
        String[] js = {"const", "let", "var", "function", "async", "await", "Promise", "console",
                "return", "export", "import", "default", "class", "constructor", "this"};
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        candidates.addAll(Arrays.asList(common));
        if ("java".equals(ext)) candidates.addAll(Arrays.asList(java));
        if ("c".equals(ext) || "cc".equals(ext) || "cpp".equals(ext) || "h".equals(ext)
                || "hpp".equals(ext) || "cxx".equals(ext)) candidates.addAll(Arrays.asList(cpp));
        if ("js".equals(ext) || "ts".equals(ext) || "jsx".equals(ext) || "tsx".equals(ext))
            candidates.addAll(Arrays.asList(js));
        if ("py".equals(ext)) candidates.addAll(Arrays.asList("def", "class", "self", "import",
                "from", "return", "None", "True", "False", "with", "lambda", "yield", "async", "await"));
        if (source != null && source.length() < 256 * 1024) {
            Matcher matcher = IDENTIFIERS.matcher(source);
            while (matcher.find()) candidates.add(matcher.group());
        }
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.US);
        List<String> result = new ArrayList<>();
        for (String item : candidates) {
            if (!item.equals(prefix) && item.toLowerCase(Locale.US).startsWith(needle)) {
                result.add(item);
                if (result.size() >= 14) break;
            }
        }
        return result;
    }

    static String currentPrefix(String source, int cursor) {
        if (source == null) return "";
        int end = Math.max(0, Math.min(cursor, source.length()));
        int start = end;
        while (start > 0) {
            char c = source.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$') start--;
            else break;
        }
        return source.substring(start, end);
    }

    static int[] findMatchingBracket(String source, int cursor) {
        if (source == null || source.length() == 0) return null;
        int at = cursor >= 0 && cursor < source.length() && isBracket(source.charAt(cursor))
                ? cursor : (cursor > 0 && cursor - 1 < source.length()
                && isBracket(source.charAt(cursor - 1)) ? cursor - 1 : -1);
        if (at < 0) return null;
        boolean[] codeMask = codePositions(source);
        if (!codeMask[at]) return null;
        char startChar = source.charAt(at);
        char[] expected = new char[source.length()];
        int depth = 0;
        if (isOpening(startChar)) {
            for (int i = at; i < source.length(); i++) {
                if (!codeMask[i]) continue;
                char c = source.charAt(i);
                if (isOpening(c)) {
                    expected[depth++] = matching(c);
                } else if (isClosing(c)) {
                    if (depth == 0 || expected[depth - 1] != c) return null;
                    depth--;
                    if (depth == 0) return new int[]{at, i};
                }
            }
        } else {
            for (int i = at; i >= 0; i--) {
                if (!codeMask[i]) continue;
                char c = source.charAt(i);
                if (isClosing(c)) {
                    expected[depth++] = matching(c);
                } else if (isOpening(c)) {
                    if (depth == 0 || expected[depth - 1] != c) return null;
                    depth--;
                    if (depth == 0) return new int[]{i, at};
                }
            }
        }
        return null;
    }

    private static boolean[] codePositions(String source) {
        boolean[] mask = new boolean[source.length()];
        boolean lineComment = false, blockComment = false, textBlock = false;
        char quote = 0;
        boolean escape = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (lineComment) {
                if (c == '\n') lineComment = false;
                continue;
            }
            if (blockComment) {
                if (c == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                    blockComment = false;
                    i++;
                }
                continue;
            }
            if (textBlock) {
                if (c == '"' && i + 2 < source.length()
                        && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                    textBlock = false;
                    i += 2;
                }
                continue;
            }
            if (quote != 0) {
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '/' && i + 1 < source.length()) {
                char next = source.charAt(i + 1);
                if (next == '/') { lineComment = true; i++; continue; }
                if (next == '*') { blockComment = true; i++; continue; }
            }
            if (c == '"' && i + 2 < source.length()
                    && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                textBlock = true;
                i += 2;
                continue;
            }
            if (c == '"' || c == '\'') { quote = c; continue; }
            mask[i] = true;
        }
        return mask;
    }

    static List<Diagnostic> javaDiagnostics(String source) {
        List<Diagnostic> result = new ArrayList<>();
        if (source == null || source.length() > 512 * 1024) return result;
        List<OpenToken> stack = new ArrayList<>();
        boolean lineComment = false, blockComment = false, textBlock = false;
        char quote = 0;
        boolean escaped = false;
        int quoteLine = 1, line = 1, column = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\n') {
                line++;
                column = 0;
                lineComment = false;
                if (quote != 0) {
                    result.add(new Diagnostic(quoteLine, 1, "Unterminated string or character literal."));
                    quote = 0;
                    escaped = false;
                }
                continue;
            }
            column++;
            if (lineComment) continue;
            if (blockComment) {
                if (c == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                    blockComment = false; i++; column++;
                }
                continue;
            }
            if (textBlock) {
                if (c == '"' && i + 2 < source.length() && source.charAt(i + 1) == '"'
                        && source.charAt(i + 2) == '"') {
                    textBlock = false; i += 2; column += 2;
                }
                continue;
            }
            if (quote == 0 && c == '"' && i + 2 < source.length()
                    && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                textBlock = true; i += 2; column += 2; continue;
            }
            if (quote != 0) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '/' && i + 1 < source.length()) {
                char next = source.charAt(i + 1);
                if (next == '/') { lineComment = true; i++; column++; continue; }
                if (next == '*') { blockComment = true; i++; column++; continue; }
            }
            if (c == '"' || c == '\'') { quote = c; quoteLine = line; escaped = false; continue; }
            if (c == '(' || c == '[' || c == '{') stack.add(new OpenToken(c, line, column));
            else if (c == ')' || c == ']' || c == '}') {
                if (stack.isEmpty()) {
                    result.add(new Diagnostic(line, column, "Unexpected closing '" + c + "'."));
                } else {
                    OpenToken open = stack.get(stack.size() - 1);
                    if (matching(open.value) != c) {
                        result.add(new Diagnostic(line, column, "Closing '" + c
                                + "' does not match '" + open.value + "' opened on line " + open.line + "."));
                    } else stack.remove(stack.size() - 1);
                }
            }
        }
        if (blockComment) result.add(new Diagnostic(line, 1, "Unterminated block comment."));
        if (quote != 0) result.add(new Diagnostic(quoteLine, 1, "Unterminated string or character literal."));
        for (int i = stack.size() - 1; i >= 0; i--) {
            OpenToken item = stack.get(i);
            result.add(new Diagnostic(item.line, item.column, "Unclosed '" + item.value + "'."));
        }
        return result;
    }

    private static boolean isBracket(char c) {
        return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
    }
    private static boolean isOpening(char c) { return c == '(' || c == '[' || c == '{'; }
    private static boolean isClosing(char c) { return c == ')' || c == ']' || c == '}'; }
    private static char matching(char c) {
        switch (c) {
            case '(': return ')'; case ')': return '(';
            case '[': return ']'; case ']': return '[';
            case '{': return '}'; case '}': return '{';
            default: return 0;
        }
    }
    private static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.US);
    }
    static final class Diagnostic {
        final int line, column;
        final String message;
        Diagnostic(int line, int column, String message) {
            this.line = line; this.column = column; this.message = message;
        }
    }
    private static final class OpenToken {
        final char value; final int line, column;
        OpenToken(char value, int line, int column) { this.value = value; this.line = line; this.column = column; }
    }
}
