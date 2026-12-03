package ai.magpie.android;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** A bounded root file bridge. The gateway itself keeps its ordinary app UID. */
final class DshGoBridge implements AutoCloseable {
    static final String PACKAGE = "io.github.ccch1mneyyy.dsh_app";
    private static final String SOURCE = "/data/user/0/" + PACKAGE + "/files/runtime/rootfs/root/.dsh";
    private static final List<String> HOME_FILES = Arrays.asList(".env", ".credentials.yaml", "settings.yaml", "config.yaml", "cordis.patch.yml");
    interface RootCommand { byte[] run(String script, byte[] input) throws Exception; }
    private final String source;
    private final RootCommand command;
    private final File mirror;
    private final File backups;
    private Map<String, byte[]> baseline = new TreeMap<>();
    private volatile boolean closed;
    private volatile String problem;
    private String version;
    private long actionDeadline;
    private Thread watcher;

    DshGoBridge(Context context) {
        this(new File(context.getFilesDir(), "dsh-go-agent"), new File(context.getFilesDir(), "dsh-go-backups"), SOURCE, DshGoBridge::root);
    }

    DshGoBridge(File mirror, File backups, String source, RootCommand command) {
        this.mirror = mirror;
        this.backups = backups;
        this.source = source;
        this.command = command;
    }

    File directory() { return mirror; }
    String problem() { return problem; }
    String version() { return version; }

    synchronized void prepare() throws Exception {
        File rootfs = new File(source).getParentFile().getParentFile();
        File manifest = new File(rootfs, "opt/dsh/node_modules/@deepseek-ai/dsh/package.json");
        String metadata = new String(command.run("cat " + quote(manifest.getPath()), null), StandardCharsets.UTF_8);
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("\"version\"\\s*:\\s*\"([A-Za-z0-9.+_-]{1,80})\"").matcher(metadata);
        if (!match.find()) throw new IOException("DSH Go 引擎版本不符合预期");
        version = match.group(1);
        Map<String, byte[]> remote = snapshot();
        if (remote.keySet().stream().noneMatch(p -> p.endsWith("/cordis.patch.yml"))) {
            throw new IOException("DSH Go 尚未生成可识别的 profile");
        }
        importSnapshot(remote);
    }

    private void importSnapshot(Map<String, byte[]> remote) throws IOException {
        for (String path : localFiles()) if (!remote.containsKey(path)) replaceLocal(path, null);
        for (Map.Entry<String, byte[]> file : remote.entrySet()) {
            if (!Arrays.equals(readLocal(file.getKey()), file.getValue())) replaceLocal(file.getKey(), file.getValue());
        }
        baseline = remote;
    }

    synchronized void refresh() throws Exception {
        if (closed) throw new IOException("DSH Go 配置桥接已停止");
        if (actionDeadline > System.nanoTime()) return;
        actionDeadline = 0;
        importSnapshot(snapshot());
        problem = null;
    }

    synchronized void beginAction() throws Exception {
        if (closed) throw new IOException("DSH Go 配置桥接已停止");
        importSnapshot(snapshot());
        actionDeadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
    }

    synchronized void finishAction(boolean commit) throws Exception {
        try {
            if (actionDeadline == 0 || System.nanoTime() > actionDeadline) throw new IOException("DSH Go 操作已过期，请重试");
            if (commit) synchronize(); else importSnapshot(snapshot());
        } finally { actionDeadline = 0; }
    }

    void watch() {
        watcher = new Thread(() -> {
            while (!closed) {
                try { Thread.sleep(5000); refresh(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                catch (Exception e) { problem = e.getMessage(); }
            }
        }, "dsh-go-config");
        watcher.start();
    }

    /** Preflight every file before writing any. A conflicting edit wins over the mirror. */
    synchronized void synchronize() throws Exception {
        if (closed) throw new IOException("DSH Go 配置桥接已停止");
        Map<String, byte[]> remote = snapshot();
        Set<String> paths = new TreeSet<>(baseline.keySet());
        paths.addAll(remote.keySet()); paths.addAll(localFiles());
        Map<String, byte[]> local = new TreeMap<>();
        boolean conflict = false;
        for (String path : paths) {
            byte[] current = readLocal(path);
            local.put(path, current);
            if (!Arrays.equals(current, baseline.get(path)) && !Arrays.equals(remote.get(path), baseline.get(path)) && !Arrays.equals(current, remote.get(path))) conflict = true;
        }
        if (conflict) {
            for (String path : paths) replaceLocal(path, remote.get(path));
            baseline = remote;
            problem = "DSH Go 同时修改了配置，已重新读取。请重新选择模型。";
            throw new IOException(problem);
        }
        for (String path : paths) {
            byte[] current = local.get(path), original = remote.get(path);
            if (Arrays.equals(current, original)) continue;
            if (!writable(path) || Arrays.equals(current, baseline.get(path))) {
                replaceLocal(path, original);
            } else {
                if (closed) throw new IOException("DSH Go bridge stopped");
                writeRemote(path, original, current);
                if (current == null) remote.remove(path); else remote.put(path, current);
            }
        }
        baseline = remote;
        problem = null;
    }

    private static boolean allowed(String path) {
        return HOME_FILES.contains(path) || path.matches("profiles/[A-Za-z0-9_.-]+/cordis(?:\\.patch)?\\.yml");
    }

    private static boolean writable(String path) {
        return HOME_FILES.contains(path) || path.matches("profiles/[A-Za-z0-9_.-]+/cordis\\.patch\\.yml");
    }

    private Set<String> localFiles() throws IOException {
        Set<String> result = new TreeSet<>();
        if (!mirror.exists()) return result;
        try (java.util.stream.Stream<Path> files = Files.walk(mirror.toPath(), 3)) {
            files.filter(Files::isRegularFile).forEach(file -> {
                String path = mirror.toPath().relativize(file).toString();
                if (allowed(path)) result.add(path);
            });
        }
        return result;
    }

    private byte[] readLocal(String path) throws IOException {
        Path file = new File(mirror, path).toPath();
        if (Files.isSymbolicLink(file)) throw new IOException("DSH Go 配置副本包含符号链接");
        if (!Files.exists(file)) return null;
        if (Files.size(file) > 1_000_000) throw new IOException("DSH Go 配置文件过大");
        return Files.readAllBytes(file);
    }

    private void replaceLocal(String path, byte[] data) throws IOException {
        File file = new File(mirror, path);
        if (data == null) { Files.deleteIfExists(file.toPath()); return; }
        if (!file.getParentFile().isDirectory() && !file.getParentFile().mkdirs()) throw new IOException("建立 DSH Go 配置副本失败");
        Path staged = Files.createTempFile(file.getParentFile().toPath(), ".dsh-go-", ".tmp");
        try {
            Files.write(staged, data);
            Files.move(staged, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staged); }
    }

    private Map<String, byte[]> snapshot() throws Exception {
        String script = "set -e\ncd " + quote(source) + "\n" +
            "for f in .env .credentials.yaml settings.yaml config.yaml cordis.patch.yml profiles/*/cordis.patch.yml profiles/*/cordis.yml; do\n" +
            "[ -e \"$f\" ] || continue\n[ -f \"$f\" ] && [ ! -L \"$f\" ] && [ ! -L \"$(dirname \"$f\")\" ] || exit 70\n" +
            "[ \"$(stat -c %s \"$f\")\" -le 1000000 ] || exit 71\nencoded=$(base64 \"$f\") || exit 72\nprintf '%s\\n' \"$f\"\nprintf '%s' \"$encoded\" | tr -d '\\n'\nprintf '\\n'\ndone\n";
        String[] lines = new String(command.run(script, null), StandardCharsets.UTF_8).split("\\n", -1);
        Map<String, byte[]> result = new TreeMap<>();
        for (int i = 0; i + 1 < lines.length; i += 2) {
            if (lines[i].isEmpty()) break;
            if (!allowed(lines[i]) || result.size() >= 32) throw new IOException("DSH Go 配置列表不符合预期");
            result.put(lines[i], Base64.getDecoder().decode(lines[i + 1]));
        }
        return result;
    }

    private void writeRemote(String path, byte[] expected, byte[] replacement) throws Exception {
        if (!allowed(path) || !writable(path)) throw new IOException("DSH Go 配置路径不符合预期");
        File target = new File(source, path);
        File backup = new File(backups, UUID.randomUUID() + "/" + path);
        String check = expected == null ? "[ ! -e \"$f\" ]" : "[ -f \"$f\" ] && [ \"$(sha256sum \"$f\" | cut -d ' ' -f 1)\" = " + quote(hash(expected)) + " ]";
        String script = "set -e\nf=" + quote(target.getPath()) + "\nb=" + quote(backup.getPath()) + "\n" +
            "[ ! -L \"$f\" ] && [ ! -L \"$(dirname \"$f\")\" ] || exit 70\n" + check + " || exit 73\n" +
            "mkdir -p \"$(dirname \"$b\")\"\nchmod 700 \"$(dirname \"$b\")\"\n" +
            "if [ -f \"$f\" ]; then cp -p \"$f\" \"$b\"; fi\n";
        if (replacement == null) {
            script += check + " || exit 73\nrm -f \"$f\"\n";
        } else {
            script += "t=\"$f.magpie-android-" + UUID.randomUUID() + ".tmp\"\ntrap 'rm -f \"$t\"' EXIT\n" +
                "if [ -f \"$f\" ]; then ref=\"$f\"; mode=$(stat -c %a \"$f\"); else ref=" + quote(source) + "; mode=600; fi\n" +
                "cat > \"$t\"\n[ \"$(sha256sum \"$t\" | cut -d ' ' -f 1)\" = " + quote(hash(replacement)) + " ] || exit 74\n" +
                "chown \"$(stat -c %u:%g \"$ref\")\" \"$t\"\nchmod \"$mode\" \"$t\"\nchcon \"$(stat -c %C \"$ref\")\" \"$t\"\n" +
                check + " || exit 73\nmv -f \"$t\" \"$f\"\n";
        }
        command.run(script, replacement);
    }

    private static String hash(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    private static byte[] root(String script, byte[] input) throws Exception {
        Process process = new ProcessBuilder("su", "-M", "-c", script).start();
        ExecutorService reader = Executors.newFixedThreadPool(2);
        Future<byte[]> output = reader.submit(() -> {
            try (InputStream stream = process.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (bytes.size() + count > 4_000_000) throw new IOException("DSH Go 配置总量过大");
                    bytes.write(buffer, 0, count);
                }
                return bytes.toByteArray();
            }
        });
        Future<?> writer = reader.submit(() -> {
            try (OutputStream stream = process.getOutputStream()) { if (input != null) stream.write(input); }
            return null;
        });
        try {
            if (!process.waitFor(12, TimeUnit.SECONDS)) throw new IOException("DSH Go root 访问超时，请检查 root 授权");
            if (process.exitValue() != 0) throw new IOException(process.exitValue() == 73 ? "DSH Go 配置已在别处更新，请重新扫描后再试" : "DSH Go root 配置访问失败（" + process.exitValue() + "）");
            writer.get(2, TimeUnit.SECONDS);
            return output.get(2, TimeUnit.SECONDS);
        } finally {
            process.destroy(); reader.shutdownNow();
        }
    }

    @Override public void close() { closed = true; if (watcher != null) watcher.interrupt(); }
}
