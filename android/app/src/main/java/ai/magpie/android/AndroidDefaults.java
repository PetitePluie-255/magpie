package ai.magpie.android;

import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Set platform defaults before the child starts; never replace a broken file. */
final class AndroidDefaults {
    static void apply(File directory) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new java.io.IOException("Cannot create the private settings directory");
        }
        File path = new File(directory, "settings.json");
        String previous;
        try {
            previous = new String(java.nio.file.Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8);
        } catch (java.nio.file.NoSuchFileException e) {
            // The core keeps a permanent last-good .bak. It is a fallback only
            // when the base is absent, never an Android AtomicFile transaction.
            File backup = new File(path.getPath() + ".bak");
            previous = backup.exists() ? new String(java.nio.file.Files.readAllBytes(backup.toPath()), StandardCharsets.UTF_8) : "{}";
        }
        JSONObject settings = new JSONObject(previous);
        // Web mode also hides Agents when no agents are installed, even without
        // --gateway. Preserve an explicitly chosen mode, including automatic.
        if (!settings.has("gatewayMode")) settings.put("gatewayMode", "off");
        // An installed APK's native library is read-only. Core self-updates are
        // unsupported here: upgrade the signed APK through Android instead.
        settings.put("noAutoUpdate", true);
        settings.put("noAutoDownload", true);
        // Older APKs forced the desktop pill off on every launch. Restore it
        // once for the APK-backed page entry, then honor the user's choice.
        File pillMigration = new File(directory, ".android-update-pill-v1");
        if (!pillMigration.exists()) settings.put("noUpdatePill", false);
        String next = settings.toString(2) + "\n";
        if (!next.equals(previous) || !path.exists()) {
            File staged = new File(directory, ".android-settings.tmp");
            try {
                try (FileOutputStream output = new FileOutputStream(staged)) {
                    output.write(next.getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
                java.nio.file.Files.move(staged.toPath(), path.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { if (staged.exists()) staged.delete(); }
        }
        if (!pillMigration.exists()) write(new AtomicFile(pillMigration), "1\n");
    }

    private static void write(AtomicFile atomic, String value) throws Exception {
        FileOutputStream output = atomic.startWrite();
        try {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(output);
        } catch (Exception e) {
            atomic.failWrite(output);
            throw e;
        }
    }
}
