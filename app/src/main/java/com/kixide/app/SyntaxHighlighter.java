package com.kixide.app;

import android.graphics.Typeface;
import android.text.Editable;
import android.text.Spannable;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Lightweight, offline syntax coloring for the KIX source editor. */
final class SyntaxHighlighter {
    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "abstract", "as", "assert", "async", "await", "break", "case", "catch",
            "class", "const", "continue", "data", "default", "delete", "do", "else",
            "enum", "export", "extends", "extern", "false", "final", "finally", "for",
            "from", "fun", "function", "if", "implements", "import", "in", "instanceof",
            "interface", "is", "let", "native", "new", "null", "of", "open", "override",
            "package", "private", "protected", "public", "return", "sealed", "self",
            "static", "super", "switch", "synchronized", "this", "throw", "throws",
            "trait", "true", "try", "type", "typeof", "undefined", "val", "var", "void",
            "volatile", "when", "while", "with", "yield", "def", "lambda", "pass",
            "raise", "except", "elif", "None", "and", "or", "not", "global",
            "SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "FROM", "WHERE",
            "JOIN", "ON", "AS", "ORDER", "BY", "GROUP", "LIMIT", "PRIMARY", "KEY",
            "auto", "bool", "char", "char16_t", "char32_t", "const", "constexpr", "decltype",
            "double", "dynamic_cast", "explicit", "friend", "inline", "int", "long", "mutable",
            "namespace", "noexcept", "nullptr", "operator", "register", "reinterpret_cast",
            "short", "signed", "sizeof", "static_cast", "struct", "template", "thread_local",
            "typedef", "typename", "union", "unsigned", "using", "virtual", "wchar_t",
            "override", "final", "volatile", "jboolean", "jbyte", "jchar", "jshort", "jint",
            "jlong", "jfloat", "jdouble", "jobject", "jclass", "jstring", "JNIEnv"
    ));

    private SyntaxHighlighter() {}

    static void apply(Editable text, String fileName, AppearanceManager.Theme theme) {
        if (text == null || theme == null) return;
        int length = text.length();
        if (length == 0) return;
        for (ForegroundColorSpan span : text.getSpans(0, length, ForegroundColorSpan.class)) text.removeSpan(span);
        for (StyleSpan span : text.getSpans(0, length, StyleSpan.class)) text.removeSpan(span);

        String source = text.toString();
        String ext = extension(fileName);
        boolean light = "light".equals(theme.id) || "github-light".equals(theme.id)
                || "solarized-light".equals(theme.id);
        int keywordColor = theme.blue;
        int stringColor = light ? 0xffa31515 : 0xffce9178;
        int commentColor = theme.muted;
        int numberColor = light ? 0xff098658 : 0xffb5cea8;
        int typeColor = light ? 0xff267f99 : 0xff4ec9b0;
        int annotationColor = light ? 0xffaf00db : 0xffc586c0;
        int functionColor = light ? 0xff795e26 : 0xffdcdcaa;
        int tagColor = theme.blue;
        int attributeColor = light ? 0xffe36209 : 0xff9cdcfe;

        int i = 0;
        while (i < length) {
            char ch = source.charAt(i);

            if (ch == '#' && isCppLike(ext)) {
                int end = lineEnd(source, i);
                color(text, i, end, annotationColor, Typeface.BOLD);
                i = end;
                continue;
            }
            if (startsWith(source, i, "<!--")) {
                int end = source.indexOf("-->", i + 4);
                end = end < 0 ? length : end + 3;
                color(text, i, end, commentColor, Typeface.ITALIC);
                i = end;
                continue;
            }
            if (startsWith(source, i, "/*")) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                color(text, i, end, commentColor, Typeface.ITALIC);
                i = end;
                continue;
            }
            if (startsWith(source, i, "//")) {
                int end = lineEnd(source, i);
                color(text, i, end, commentColor, Typeface.ITALIC);
                i = end;
                continue;
            }
            if (ch == '#' && isHashComment(ext)) {
                int end = lineEnd(source, i);
                color(text, i, end, commentColor, Typeface.ITALIC);
                i = end;
                continue;
            }
            if (ch == '"' || ch == '\'' || ch == 96) {
                int end = quotedEnd(source, i, ch);
                color(text, i, end, stringColor, Typeface.NORMAL);
                i = end;
                continue;
            }
            if (ch == '<' && isXmlLike(ext) && i + 1 < length
                    && (Character.isLetter(source.charAt(i + 1)) || source.charAt(i + 1) == '/'
                    || source.charAt(i + 1) == '?')) {
                int end = tagEnd(source, i);
                if (end > i) {
                    color(text, i, end, tagColor, Typeface.NORMAL);
                    applyTagAttributes(text, source, i, end, stringColor, attributeColor);
                    i = end;
                    continue;
                }
            }
            if (ch == '@' && i + 1 < length && isIdentifierStart(source.charAt(i + 1))) {
                int end = i + 2;
                while (end < length && (isIdentifierPart(source.charAt(end)) || source.charAt(end) == '.')) end++;
                color(text, i, end, annotationColor, Typeface.NORMAL);
                i = end;
                continue;
            }
            if (Character.isDigit(ch)) {
                int end = numberEnd(source, i);
                color(text, i, end, numberColor, Typeface.NORMAL);
                i = end;
                continue;
            }
            if (isIdentifierStart(ch)) {
                int end = i + 1;
                while (end < length && isIdentifierPart(source.charAt(end))) end++;
                String word = source.substring(i, end);
                if (KEYWORDS.contains(word)) {
                    color(text, i, end, keywordColor, Typeface.BOLD);
                } else if (isUpperType(word)) {
                    color(text, i, end, typeColor, Typeface.NORMAL);
                } else {
                    int next = skipSpaces(source, end);
                    if (next < length && source.charAt(next) == '(') {
                        color(text, i, end, functionColor, Typeface.NORMAL);
                    }
                }
                i = end;
                continue;
            }
            i++;
        }
    }

    private static void applyTagAttributes(Editable text, String source, int start, int end,
                                           int stringColor, int attributeColor) {
        int i = start + 1;
        while (i < end) {
            char c = source.charAt(i);
            if (isIdentifierStart(c) && (i == start + 1 || Character.isWhitespace(source.charAt(i - 1)))) {
                int attrEnd = i + 1;
                while (attrEnd < end && (isIdentifierPart(source.charAt(attrEnd))
                        || source.charAt(attrEnd) == '-' || source.charAt(attrEnd) == ':')) attrEnd++;
                color(text, i, attrEnd, attributeColor, Typeface.NORMAL);
                i = attrEnd;
            } else if (c == '"' || c == '\'') {
                int quoteEnd = quotedEnd(source, i, c);
                color(text, i, quoteEnd, stringColor, Typeface.NORMAL);
                i = quoteEnd;
            } else {
                i++;
            }
        }
    }

    private static void color(Editable text, int start, int end, int color, int style) {
        if (end <= start) return;
        text.setSpan(new ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (style != Typeface.NORMAL) {
            text.setSpan(new StyleSpan(style), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static int quotedEnd(String source, int start, char quote) {
        int i = start + 1;
        while (i < source.length()) {
            char c = source.charAt(i++);
            if (c == '\\' && i < source.length()) {
                i++;
                continue;
            }
            if (c == quote) break;
        }
        return i;
    }

    private static int tagEnd(String source, int start) {
        char quote = 0;
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (quote != 0) {
                if (c == quote && (i == 0 || source.charAt(i - 1) != '\\')) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i + 1;
            } else if (c == '<' && i > start + 1) {
                return i;
            }
        }
        return source.length();
    }

    private static int numberEnd(String source, int start) {
        int i = start + 1;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == 'x' || c == 'X') i++;
            else break;
        }
        return i;
    }

    private static int lineEnd(String source, int start) {
        int end = source.indexOf('\n', start);
        return end < 0 ? source.length() : end;
    }

    private static int skipSpaces(String source, int index) {
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) index++;
        return index;
    }

    private static boolean isUpperType(String word) {
        return word.length() > 0 && Character.isUpperCase(word.charAt(0));
    }

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isCppLike(String ext) {
        return "c".equals(ext) || "cc".equals(ext) || "cpp".equals(ext)
                || "cxx".equals(ext) || "h".equals(ext) || "hh".equals(ext)
                || "hpp".equals(ext) || "hxx".equals(ext);
    }

    private static boolean isHashComment(String ext) {
        return "py".equals(ext) || "sh".equals(ext) || "bash".equals(ext)
                || "yml".equals(ext) || "yaml".equals(ext) || "rb".equals(ext);
    }

    private static boolean isXmlLike(String ext) {
        return "xml".equals(ext) || "html".equals(ext) || "htm".equals(ext)
                || "svg".equals(ext) || "xhtml".equals(ext);
    }

    private static boolean startsWith(String source, int index, String value) {
        return source.regionMatches(index, value, 0, value.length());
    }

    private static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.US);
    }
}
