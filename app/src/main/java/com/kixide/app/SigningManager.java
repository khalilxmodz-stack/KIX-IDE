package com.kixide.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Keeps a user-selected PKCS12/JKS signing keystore inside private app storage. */
final class SigningManager {
    private static final String PREFS = "kix_signing";
    private static final String KEYSTORE_PATH = "keystore_path";
    private static final String KEY_ALIAS = "key_alias";
    static final String DEBUG_ALIAS = "kixdebug";
    static final String DEBUG_PASSWORD = "kixdebug";
    private final Context context;
    private final SharedPreferences preferences;

    SigningManager(Context context) {
        this.context = context.getApplicationContext();
        this.preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    synchronized File importKeystore(Uri uri) throws IOException {
        File folder = new File(context.getFilesDir(), "signing");
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("Cannot create signing folder.");
        File target = new File(folder, "user-signing-key.store");
        File temporary = new File(folder, "keystore.tmp");
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open selected keystore.");
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                long total = 0;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > 16L * 1024L * 1024L) throw new IOException("Keystore exceeds 16 MB.");
                    out.write(buffer, 0, read);
                }
                out.flush();
            }
        } catch (IOException ex) {
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            throw ex;
        }
        if (target.exists() && !target.delete()) throw new IOException("Cannot replace existing keystore.");
        if (!temporary.renameTo(target)) throw new IOException("Cannot save imported keystore.");
        preferences.edit().putString(KEYSTORE_PATH, target.getAbsolutePath()).apply();
        return target;
    }

    /** Bundled development-only key. Release builds must use the user's own private key. */
    synchronized File getDebugKeystore() throws IOException {
        File folder = new File(context.getFilesDir(), "signing");
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("Cannot create signing folder.");
        File target = new File(folder, "kix-debug.p12");
        if (!target.isFile()) {
            try (InputStream in = context.getAssets().open("kix-debug.p12");
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                out.flush();
            } catch (IOException ex) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                throw new IOException("Built-in debug keystore is unavailable.", ex);
            }
            //noinspection ResultOfMethodCallIgnored
            target.setReadable(false, false);
            //noinspection ResultOfMethodCallIgnored
            target.setReadable(true, true);
        }
        return target;
    }

    synchronized File getKeystore() {
        String path = preferences.getString(KEYSTORE_PATH, null);
        if (path == null) return null;
        File file = new File(path);
        return file.isFile() ? file : null;
    }

    synchronized String getAlias() {
        return preferences.getString(KEY_ALIAS, "");
    }

    synchronized void setAlias(String alias) {
        preferences.edit().putString(KEY_ALIAS, alias == null ? "" : alias.trim()).apply();
    }

    synchronized void clear() {
        File file = getKeystore();
        if (file != null) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
        preferences.edit().remove(KEYSTORE_PATH).remove(KEY_ALIAS).apply();
    }
}
