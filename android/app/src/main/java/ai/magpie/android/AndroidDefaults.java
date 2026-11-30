package ai.magpie.android;

import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;

/** Set platform defaults before the child starts; never replace a broken file. */
final class AndroidDefaults {
    static void apply(File directory) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new java.io.IOException("Cannot create the private settings directory");
        }
        File path = new File(directory, "settings.json");
        AtomicFile atomic = new AtomicFile(path);
        String previous;
        try {
            // openRead/readFully recovers AtomicFile's interrupted legacy
            // backup before reading. A missing base alone is not a fresh file.
            previous = new String(atomic.readFully(), StandardCharsets.UTF_8);
        } catch (FileNotFoundException e) {
            if (path.exists() || new File(path.getPath() + ".bak").exists()) throw e;
            previous = "{}";
        }
        JSONObject settings = new JSONObject(previous);
        // Web mode also hides Agents when no agents are installed, even without
        // --gateway. Preserve an explicitly chosen mode, including automatic.
        if (!settings.has("gatewayMode")) settings.put("gatewayMode", "off");
        // An installed APK's native library is read-only. Core self-updates are
        // unsupported here: upgrade the signed APK through Android instead.
        settings.put("noAutoUpdate", true);
        settings.put("noAutoDownload", true);
        settings.put("noUpdatePill", true);
        String next = settings.toString(2) + "\n";
        if (next.equals(previous)) return;
        FileOutputStream output = atomic.startWrite();
        try {
            output.write(next.getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(output);
        } catch (Exception e) {
            atomic.failWrite(output);
            throw e;
        }
    }
}
