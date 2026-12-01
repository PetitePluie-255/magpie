package ai.magpie.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** No activity, service, network permission or real application data. */
public final class DefaultsTest extends Instrumentation {
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            File directory = new File(getTargetContext().getFilesDir(), "fixture");
            directory.mkdirs();
            File path = new File(directory, "settings.json");
            AndroidDefaults.apply(directory);
            JSONObject actual = read(path);
            require("off".equals(actual.getString("gatewayMode")), "Fresh Agents entry was hidden");
            require(actual.getBoolean("noAutoUpdate") && actual.getBoolean("noAutoDownload") && !actual.getBoolean("noUpdatePill"), "Core updater was enabled");
            actual.put("noUpdatePill", true);
            Files.write(path.toPath(), actual.toString().getBytes(StandardCharsets.UTF_8));
            AndroidDefaults.apply(directory);
            require(read(path).getBoolean("noUpdatePill"), "User-hidden page update pill was re-enabled on restart");
            File legacy = new File(getTargetContext().getFilesDir(), "old-preview");
            legacy.mkdirs();
            File legacySettings = new File(legacy, "settings.json");
            Files.write(legacySettings.toPath(), "{\"noUpdatePill\":true,\"gatewayMode\":\"on\"}".getBytes(StandardCharsets.UTF_8));
            AndroidDefaults.apply(legacy);
            require(!read(legacySettings).getBoolean("noUpdatePill") && "on".equals(read(legacySettings).getString("gatewayMode")), "Old preview did not migrate to the page update entry");
            String saved = "{\"gatewayMode\":\"on\",\"theme\":\"dark\",\"fixture\":{\"keep\":true}}";
            Files.write(path.toPath(), saved.getBytes(StandardCharsets.UTF_8));
            AndroidDefaults.apply(directory);
            actual = read(path);
            require("on".equals(actual.getString("gatewayMode")) && actual.getJSONObject("fixture").getBoolean("keep"), "Explicit or unknown settings were discarded");
            Files.write(path.toPath(), saved.getBytes(StandardCharsets.UTF_8));
            File backup = new File(directory, "settings.json.bak");
            Files.write(backup.toPath(), "{\"gatewayMode\":\"off\",\"theme\":\"light\"}".getBytes(StandardCharsets.UTF_8));
            AndroidDefaults.apply(directory);
            require("on".equals(read(path).getString("gatewayMode")) && read(path).getJSONObject("fixture").getBoolean("keep"), "Stale core backup overwrote current user settings");
            require(path.renameTo(backup), "Could not create missing-base recovery fixture");
            AndroidDefaults.apply(directory);
            actual = read(path);
            require("on".equals(actual.getString("gatewayMode")) && actual.getJSONObject("fixture").getBoolean("keep"), "Interrupted settings backup was replaced with fresh defaults");
            byte[] bad = "{corrupted-settings".getBytes(StandardCharsets.UTF_8);
            Files.write(path.toPath(), bad);
            boolean refused = false;
            try { AndroidDefaults.apply(directory); } catch (Exception expected) { refused = true; }
            require(refused && java.util.Arrays.equals(bad, Files.readAllBytes(path.toPath())), "Corrupt settings were overwritten");
            result.putString("result", "PASS: fresh defaults, explicit values, interrupted backup recovery, corrupt-file preservation");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("result", "FAIL: " + error.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
    private static JSONObject read(File path) throws Exception { return new JSONObject(new String(Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8)); }
    private static void require(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }
}
