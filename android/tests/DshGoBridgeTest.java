package ai.magpie.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Runs the production bridge against an emulator-only disposable DSH home. */
public final class DshGoBridgeTest {
    private static String adb, serial, source;
    private static boolean truncate, race, readFailure;
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    private static byte[] remote(String script, byte[] input) throws Exception {
        Process process = new ProcessBuilder(adb, "-s", serial, "shell", "sh", "-c", quote(script)).redirectErrorStream(true).start();
        try (OutputStream stream = process.getOutputStream()) { if (input != null) stream.write(input); }
        byte[] result = process.getInputStream().readAllBytes();
        int code = process.waitFor();
        if (code != 0) throw new IOException("Fixture command failed: " + code);
        return result;
    }

    private static byte[] transport(String script, byte[] input) throws Exception {
        if (readFailure) script = script.replace("base64 \"$f\"", "false");
        if (input != null && race) {
            race = false;
            put("profiles/web/cordis.patch.yml", "external-during-transfer");
        }
        if (input != null && truncate) input = Arrays.copyOf(input, input.length - 1);
        return remote(script, input);
    }

    private static void put(String path, String value) throws Exception {
        remote("printf '%s' " + quote(value) + " > " + quote(source + "/" + path), null);
    }

    private static String read(String path) throws Exception {
        return new String(remote("cat " + quote(source + "/" + path), null), StandardCharsets.UTF_8);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        adb = args[0]; serial = args[1];
        if (!serial.startsWith("emulator-")) throw new IllegalArgumentException("Emulator fixture only");
        String base = "/data/local/tmp/magpie-dsh-bridge-" + UUID.randomUUID();
        source = base + "/root/.dsh";
        Path local = Files.createTempDirectory("dsh-bridge-host-");
        Path mirror = local.resolve("mirror");
        DshGoBridge bridge = new DshGoBridge(mirror.toFile(), new File(base, "backups"), source, DshGoBridgeTest::transport);
        String patch = "profiles/web/cordis.patch.yml";
        try {
            remote("mkdir -p " + quote(source + "/profiles/web") + " " + quote(source + "/sessions"), null);
            remote("mkdir -p " + quote(base + "/opt/dsh/node_modules/@deepseek-ai/dsh") + "; printf '%s' '{\"version\":\"0.2.2-rc.1\"}' > " + quote(base + "/opt/dsh/node_modules/@deepseek-ai/dsh/package.json"), null);
            put(patch, "- id: agent-default-model\n  config:\n    provider: native\n");
            put(".credentials.yaml", "version: 1\nrefs:\n  PERSONAL: fixture-only\n");
            put(".env", "ORIGINAL=fixture-only\n");
            put("sessions/do-not-copy", "private fixture session");
            remote("chmod 600 " + quote(source + "/" + patch) + "; chown 2000:2000 " + quote(source + "/" + patch), null);
            String metadata = new String(remote("stat -c '%u:%g:%a:%C' " + quote(source + "/" + patch), null), StandardCharsets.UTF_8);
            bridge.prepare();
            require("0.2.2-rc.1".equals(bridge.version()), "Actual engine manifest version was not detected");
            require(Files.readString(mirror.resolve(patch)).equals(read(patch)), "Real profile was not imported");
            require(!Files.exists(mirror.resolve("sessions")), "Session database escaped the config allowlist");

            Files.writeString(mirror.resolve(patch), "unsolicited-catalog-rewrite");
            bridge.refresh();
            require(Files.readString(mirror.resolve(patch)).equals(read(patch)), "Read-only scanning committed an unsolicited catalog rewrite");
            bridge.beginAction();
            Files.writeString(mirror.resolve(patch), "user-action");
            bridge.refresh();
            require(Files.readString(mirror.resolve(patch)).equals("user-action"), "Background refresh interrupted an explicit action");
            bridge.finishAction(false);
            require(Files.readString(mirror.resolve(patch)).equals(read(patch)), "Cancelled action left pending source changes");
            bridge.beginAction();
            Files.writeString(mirror.resolve(patch), "explicit-commit");
            bridge.finishAction(true);
            require(read(patch).equals("explicit-commit"), "Explicit action did not reach the original source");
            readFailure = true;
            boolean readRefused = false;
            try { bridge.synchronize(); } catch (IOException expected) { readRefused = true; }
            readFailure = false;
            require(readRefused && Files.readString(mirror.resolve(patch)).equals(read(patch)), "Failed source read was treated as an empty config");
            Files.writeString(mirror.resolve(patch), "local-model-pick");
            bridge.synchronize();
            require(read(patch).equals("local-model-pick"), "Model pick did not reach the source profile");
            require(metadata.equals(new String(remote("stat -c '%u:%g:%a:%C' " + quote(source + "/" + patch), null), StandardCharsets.UTF_8)), "Owner, permissions or SELinux context changed");

            put(patch, "external-model-pick");
            bridge.synchronize();
            require(Files.readString(mirror.resolve(patch)).equals("external-model-pick"), "DSH-side change did not refresh the mirror");

            Files.writeString(mirror.resolve(patch), "pending-local-pick");
            put(patch, "concurrent-external-pick");
            boolean failed = false;
            try { bridge.synchronize(); } catch (IOException expected) { failed = true; }
            require(failed && read(patch).equals("concurrent-external-pick") && Files.readString(mirror.resolve(patch)).equals(read(patch)), "Conflicting edit was overwritten or reported successful");

            Files.writeString(mirror.resolve(patch), "complete-transfer-only");
            truncate = true;
            failed = false;
            try { bridge.synchronize(); } catch (IOException expected) { failed = true; }
            truncate = false;
            require(failed && read(patch).equals("concurrent-external-pick"), "Partial transfer replaced a real config");
            bridge.synchronize();
            require(read(patch).equals("complete-transfer-only"), "Retry did not complete a verified transfer");

            Files.writeString(mirror.resolve(patch), "outdated-read");
            race = true;
            failed = false;
            try { bridge.synchronize(); } catch (IOException expected) { failed = true; }
            require(failed && read(patch).equals("external-during-transfer"), "A source edited after the snapshot was overwritten");
            try { bridge.synchronize(); } catch (IOException expected) { }
            require(Files.readString(mirror.resolve(patch)).equals("external-during-transfer"), "Retry did not reconcile the source conflict");

            Files.delete(mirror.resolve(".env"));
            bridge.synchronize();
            require(new String(remote("[ ! -e " + quote(source + "/.env") + " ] && echo removed", null), StandardCharsets.UTF_8).contains("removed"), "Disconnect deletion did not reach the source");
            require(read(".credentials.yaml").contains("PERSONAL: fixture-only"), "Unrelated credential was changed");
            System.out.println("PASS: real root scripts, detection, bounded import, source writeback, owner/mode/SELinux preservation, external refresh, conflict protection, truncated transfer, retry and deletion");
        } finally {
            bridge.close();
            remote("rm -rf " + quote(base), null);
            try (java.util.stream.Stream<Path> files = Files.walk(local)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
