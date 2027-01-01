package com.kixide.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;

import java.io.File;

/** Persisted workbench themes, UI fonts and editor fonts. */
final class AppearanceManager {
    private static final String PREFS = "kix_appearance";
    private static final String KEY_THEME = "theme";
    private static final String KEY_FONT = "font";
    private static final String KEY_EDITOR_FONT = "editor_font";
    private static final String KEY_SIZE = "font_size";

    static final class Theme {
        final String id;
        final String title;
        final int background, panel, panelAlt, text, muted, accent, blue, red;
        Theme(String id, String title, int background, int panel, int panelAlt,
              int text, int muted, int accent, int blue, int red) {
            this.id = id; this.title = title; this.background = background;
            this.panel = panel; this.panelAlt = panelAlt; this.text = text;
            this.muted = muted; this.accent = accent; this.blue = blue; this.red = red;
        }
    }

    private static final Theme[] THEMES = {
        new Theme("midnight", "Midnight", 0xff0b1020, 0xff141d30, 0xff1b2940, 0xffedf4ff, 0xff96a7c2, 0xff65e6bd, 0xff7da8ff, 0xffff8b8b),
        new Theme("amoled", "AMOLED Black", 0xff000000, 0xff090909, 0xff171717, 0xfff5f5f5, 0xffa3a3a3, 0xff00e5a8, 0xff64b5ff, 0xffff6b6b),
        new Theme("dracula", "Dracula", 0xff282a36, 0xff343746, 0xff44475a, 0xfff8f8f2, 0xffb8b8c8, 0xffff79c6, 0xff8be9fd, 0xffff5555),
        new Theme("nord", "Nord", 0xff2e3440, 0xff3b4252, 0xff434c5e, 0xffeceff4, 0xffaab4c4, 0xffa3be8c, 0xff88c0d0, 0xffbf616a),
        new Theme("monokai", "Monokai", 0xff272822, 0xff33342c, 0xff414238, 0xfff8f8f2, 0xffb5b5a8, 0xffa6e22e, 0xff66d9ef, 0xfff92672),
        new Theme("solarized", "Solarized Dark", 0xff002b36, 0xff073642, 0xff0b4654, 0xffeee8d5, 0xff93a1a1, 0xffb58900, 0xff268bd2, 0xffdc322f),
        new Theme("solarized-light", "Solarized Light", 0xfffdf6e3, 0xffeee8d5, 0xffe5dfcb, 0xff586e75, 0xff839496, 0xff268bd2, 0xff2aa198, 0xffdc322f),
        new Theme("ocean", "Ocean", 0xff071b2b, 0xff0b2a40, 0xff123c59, 0xffe7f5ff, 0xff91b5cc, 0xff43d9ff, 0xff77aaff, 0xffff7b8b),
        new Theme("forest", "Forest", 0xff102019, 0xff1a3025, 0xff254333, 0xffe8f5ec, 0xffa3c2ae, 0xff88d498, 0xff8ac6ff, 0xffff8c69),
        new Theme("light", "Light", 0xfff2f5f9, 0xffffffff, 0xffe7edf5, 0xff182333, 0xff637386, 0xff087f68, 0xff2868c7, 0xffc43e4b),
        new Theme("github-dark", "GitHub Dark", 0xff0d1117, 0xff161b22, 0xff21262d, 0xffe6edf3, 0xff8b949e, 0xff3fb950, 0xff58a6ff, 0xfff85149),
        new Theme("github-light", "GitHub Light", 0xfff6f8fa, 0xffffffff, 0xffeaeef2, 0xff24292f, 0xff57606a, 0xff1a7f37, 0xff0969da, 0xffcf222e),
        new Theme("one-dark", "One Dark", 0xff282c34, 0xff21252b, 0xff343b46, 0xffabb2bf, 0xff7f848e, 0xff98c379, 0xff61afef, 0xffe06c75),
        new Theme("tokyo-night", "Tokyo Night", 0xff1a1b26, 0xff202233, 0xff292e42, 0xffc0caf5, 0xff7982a9, 0xff9ece6a, 0xff7aa2f7, 0xfff7768e),
        new Theme("night-owl", "Night Owl", 0xff011627, 0xff0b2942, 0xff123b5d, 0xffd6deeb, 0xff7e9ab5, 0xffaddb67, 0xff82aaff, 0xffef5350),
        new Theme("rose", "Rose", 0xff241923, 0xff352532, 0xff493247, 0xfffff0f6, 0xffc8aab9, 0xffff8fb1, 0xff9bcaff, 0xffff6961),
        new Theme("coffee", "Coffee", 0xff211b18, 0xff302722, 0xff44372f, 0xfff7eee7, 0xffc2aea0, 0xffe2a96b, 0xff9cc7e8, 0xffe47d73),
        new Theme("terminal", "Terminal Green", 0xff07110a, 0xff0d1d10, 0xff16311c, 0xffd8f8dc, 0xff85b88d, 0xff5cff7a, 0xff77d7ff, 0xffff7373)
    };

    private static final String[] UI_FONTS = {
        "Default", "Roboto", "Roboto Medium", "Sans", "Sans Light",
        "Sans Thin", "Sans Condensed", "Serif", "Serif Bold",
        "Rounded", "Casual", "Cursive", "Custom"
    };

    private static final String[] EDITOR_FONTS = {
        "Monospace", "Roboto Mono", "Roboto", "Sans", "Sans Condensed",
        "Serif", "Casual", "Cursive", "Custom"
    };

    private final Context context;
    private final SharedPreferences preferences;

    AppearanceManager(Context context) {
        this.context = context.getApplicationContext();
        this.preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    Theme getTheme() {
        String id = preferences.getString(KEY_THEME, "midnight");
        for (Theme theme : THEMES) if (theme.id.equals(id)) return theme;
        return THEMES[0];
    }

    Theme[] getThemes() { return THEMES.clone(); }
    String[] getFonts() { return UI_FONTS.clone(); }
    String[] getEditorFonts() { return EDITOR_FONTS.clone(); }

    void setTheme(String id) { preferences.edit().putString(KEY_THEME, id).apply(); }
    String getFont() { return preferences.getString(KEY_FONT, "Default"); }
    void setFont(String font) { preferences.edit().putString(KEY_FONT, font).apply(); }
    String getEditorFont() { return preferences.getString(KEY_EDITOR_FONT, "Monospace"); }
    void setEditorFont(String font) { preferences.edit().putString(KEY_EDITOR_FONT, font).apply(); }

    int getFontSize() { return preferences.getInt(KEY_SIZE, 14); }
    void setFontSize(int size) { preferences.edit().putInt(KEY_SIZE, Math.max(10, Math.min(28, size))).apply(); }

    Typeface getUiTypeface() { return resolveTypeface(getFont()); }
    Typeface getEditorTypeface() { return resolveTypeface(getEditorFont()); }

    private Typeface resolveTypeface(String font) {
        if ("Custom".equals(font)) {
            File custom = new File(context.getFilesDir(), "fonts/kix-custom.ttf");
            if (custom.isFile()) {
                try { return Typeface.createFromFile(custom); } catch (RuntimeException ignored) {}
            }
            return Typeface.MONOSPACE;
        }
        if ("Roboto".equals(font)) return Typeface.create("sans-serif", Typeface.NORMAL);
        if ("Roboto Medium".equals(font)) return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        if ("Sans".equals(font)) return Typeface.create("sans-serif", Typeface.NORMAL);
        if ("Sans Light".equals(font)) return Typeface.create("sans-serif-light", Typeface.NORMAL);
        if ("Sans Thin".equals(font)) return Typeface.create("sans-serif-thin", Typeface.NORMAL);
        if ("Sans Condensed".equals(font)) return Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        if ("Serif".equals(font)) return Typeface.create("serif", Typeface.NORMAL);
        if ("Serif Bold".equals(font)) return Typeface.create("serif", Typeface.BOLD);
        if ("Rounded".equals(font)) return Typeface.create("sans-serif-rounded", Typeface.NORMAL);
        if ("Casual".equals(font)) return Typeface.create("casual", Typeface.NORMAL);
        if ("Cursive".equals(font)) return Typeface.create("cursive", Typeface.NORMAL);
        if ("Roboto Mono".equals(font) || "Monospace".equals(font)) return Typeface.create("monospace", Typeface.NORMAL);
        return Typeface.DEFAULT;
    }
}
