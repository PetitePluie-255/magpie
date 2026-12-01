package ai.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** APK releases have their own version, hash, signer and Android consent. */
final class ApkUpdater implements AutoCloseable {
    private static final String REPO = BuildInfo.UPDATE_REPOSITORY;
    private final Activity activity;
    private final DownloadManager downloads;
    private final SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean closed;
    private boolean awaitingPermission;
    private volatile JSONObject available;
    private volatile String pageStatus = "{\"state\":\"\"}";
    private volatile Runnable stateListener = () -> {};

    void setStateListener(Runnable listener) { stateListener = listener; }
    String pageState() {
        try { return new JSONObject(pageStatus).put("quiet", prefs.getLong("quietUntil", 0) > System.currentTimeMillis()).toString(); }
        catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }
    void hideFromPage(boolean hide) {
        prefs.edit().putLong("quietUntil", hide ? System.currentTimeMillis() + 3 * 24 * 60 * 60 * 1000L : 0).apply();
        ui(stateListener);
    }
    void checkFromPage() { check(true, false); }
    void installFromPage() {
        if (prefs.getLong("download", -1) != -1) { showDownload(); return; }
        JSONObject update = available;
        if (update != null) offer(update); else check(true);
    }

    private void publish(String state, JSONObject update, String error) {
        try {
            JSONObject value = new JSONObject().put("state", state);
            // current is intentionally absent: the web shell compares it to
            // the core version and would keep reloading for an APK version.
            if (update != null) value.put("latest", update.getString("versionName"))
                .put("size", update.getLong("size")).put("url", "https://github.com/" + REPO + "/releases/latest");
            if (error != null) value.put("error", error);
            pageStatus = value.toString();
            ui(stateListener);
        } catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
    }

    ApkUpdater(Activity activity) {
        this.activity = activity;
        downloads = activity.getSystemService(DownloadManager.class);
        prefs = activity.getSharedPreferences("apk_updates", Activity.MODE_PRIVATE);
        try {
            JSONObject cached = new JSONObject(prefs.getString("release", "{}"));
            validate(cached);
            available = cached.getLong("versionCode") > installedVersion() ? cached : null;
            publish(available == null ? "latest" : "found", cached, null);
        } catch (Exception ignored) { /* Unknown is checked again, never called latest. */ }
    }

    private long installedVersion() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionCode;
    }

    void check(boolean manual) { check(manual, manual); }

    private void check(boolean manual, boolean showOffer) {
        if (prefs.getLong("download", -1) != -1) {
            if (manual) showDownload(); else resume();
            return;
        }
        if (!manual && !pageStatus.equals("{\"state\":\"\"}") && System.currentTimeMillis() - prefs.getLong("checked", 0) < 6 * 60 * 60 * 1000L) return;
        if (!busy.compareAndSet(false, true)) { if (manual) toast("正在检查或下载更新…"); return; }
        if (manual) toast("正在检查安卓 APK 更新…");
        publish("checking", available, null);
        io.execute(() -> {
            JSONObject found = null;
            String notice = null;
            try {
                JSONObject release = readJson("https://api.github.com/repos/" + REPO + "/releases/latest");
                if (release.optBoolean("draft") || release.optBoolean("prerelease")) throw new Exception("没有可用的正式 APK 发布");
                JSONArray assets = release.getJSONArray("assets");
                String body = release.optString("body");
                String marker = "<!-- magpie-android-update\n";
                int start = body.indexOf(marker), end = start == -1 ? -1 : body.indexOf("\n-->", start);
                if (start == -1 || end == -1) throw new Exception("发布中缺少安卓更新信息");
                JSONObject update = new JSONObject(body.substring(start + marker.length(), end));
                validate(update);
                boolean matchingAsset = false;
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (update.getString("apkUrl").equals(asset.optString("browser_download_url")) &&
                        update.getLong("size") == asset.optLong("size") &&
                        ("sha256:" + update.getString("sha256")).equals(asset.optString("digest"))) matchingAsset = true;
                }
                if (!matchingAsset) throw new Exception("APK 与发布校验信息不一致");
                prefs.edit().putLong("checked", System.currentTimeMillis()).putString("release", update.toString()).apply();
                if (update.getLong("versionCode") <= installedVersion()) {
                    if (manual) notice = "当前已是最新安卓版本：" + BuildInfo.VERSION_NAME;
                } else found = update;
                available = found;
                publish(found == null ? "latest" : "found", update, null);
            } catch (Exception e) {
                publish("error", available, message(e));
                if (manual) notice = "检查失败：" + message(e);
            }
            finally { busy.set(false); }
            JSONObject result = found;
            if (result != null && showOffer) ui(() -> offer(result));
            else if (notice != null) toast(notice);
        });
    }

    private void validate(JSONObject update) throws Exception {
        long code = update.getLong("versionCode");
        if (update.getInt("schemaVersion") != 1 || !activity.getPackageName().equals(update.getString("packageName")) ||
            !"arm64-v8a".equals(update.getString("abi")) || update.getInt("minSdk") > android.os.Build.VERSION.SDK_INT ||
            code < 1 || code >= Integer.MAX_VALUE || !update.getString("sha256").matches("[a-f0-9]{64}") ||
            update.getLong("size") < 1 || update.getLong("size") > 300_000_000) throw new Exception("安卓更新信息不兼容或不完整");
        requireReleaseUrl(update.getString("apkUrl"));
    }

    private static void requireReleaseUrl(String url) throws Exception {
        if (!url.startsWith("https://github.com/" + REPO + "/releases/download/") || url.contains("?") || url.contains("#"))
            throw new Exception("更新文件不属于本应用的发布仓库");
    }

    private static JSONObject readJson(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL(url).openConnection();
        connection.setConnectTimeout(15000); connection.setReadTimeout(20000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "Magpie-Android-" + BuildInfo.VERSION_NAME);
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new Exception("GitHub HTTP " + code);
            try (InputStream source = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = source.read(buffer)) != -1) {
                    if (output.size() + count > 1_000_000) throw new Exception("更新信息过大");
                    output.write(buffer, 0, count);
                }
                return new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
            }
        } finally { connection.disconnect(); }
    }

    private void offer(JSONObject update) {
        String name = update.optString("versionName"), core = update.optString("coreVersion");
        new AlertDialog.Builder(activity).setTitle("发现安卓新版本 " + name)
            .setMessage("当前：" + BuildInfo.VERSION_NAME + "\n新版本：" + name + "\nMagpie 核心：" + core +
                "\n下载大小：" + (update.optLong("size") / 1_000_000) + " MB\n\n下载后校验文件和签名，由安卓系统确认安装。")
            .setPositiveButton("下载更新", (d, w) -> download(update, false))
            .setNeutralButton("备用下载", (d, w) -> download(update, true)).setNegativeButton("稍后", null).show();
    }

    private File apkFile(JSONObject update) {
        return new File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "magpie-" + update.optLong("versionCode") + ".apk");
    }

    private void download(JSONObject update, boolean mirror) {
        try {
            validate(update);
            long prior = prefs.getLong("download", -1);
            if (prior != -1) {
                JSONObject old = new JSONObject(prefs.getString("metadata", "{}"));
                if (old.optLong("versionCode") == update.getLong("versionCode")) { resume(); return; }
                downloads.remove(prior);
            }
            File destination = apkFile(update);
            if (destination.exists() && !destination.delete()) throw new Exception("无法替换旧的下载文件");
            // Only the public APK uses a mirror, and only on the user's choice.
            // Release metadata, digest, package and signer checks stay unchanged.
            String url = update.getString("apkUrl");
            if (mirror) url = "https://gh-proxy.com/" + url;
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
                .setTitle("Magpie Mobile " + update.getString("versionName"))
                .setDescription(mirror ? "安卓应用更新 · 备用线路 gh-proxy.com" : "安卓应用更新")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, destination.getName());
            long id = downloads.enqueue(request);
            prefs.edit().putLong("download", id).putString("metadata", update.toString()).apply();
            toast("已开始下载，可在通知栏查看进度");
            resume();
        } catch (Exception e) { toast("下载失败：" + message(e)); }
    }

    private void showDownload() {
        long id = prefs.getLong("download", -1);
        try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) { clearDownload(); check(true); return; }
            int state = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            if (state == DownloadManager.STATUS_SUCCESSFUL) { resume(); return; }
            long done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            JSONObject metadata = new JSONObject(prefs.getString("metadata", "{}"));
            new AlertDialog.Builder(activity).setTitle("安卓更新下载中")
                .setMessage((state == DownloadManager.STATUS_PAUSED ? "等待网络重试" : "下载进行中") + "\n已下载 " + done / 1_000_000 + (total > 0 ? " / " + total / 1_000_000 : "") + " MB\n\n备用线路通过 gh-proxy.com 下载公开 APK，文件与签名仍须校验一致。")
                .setPositiveButton("改用备用线路", (d, w) -> cancelThen(() -> download(metadata, true)))
                .setNegativeButton("取消下载", (d, w) -> cancelThen(() -> toast("已取消下载")))
                .setNeutralButton("继续等待", null).show();
        } catch (Exception e) { toast("读取下载状态失败：" + message(e)); }
    }

    private void cancelThen(Runnable next) {
        long id = prefs.getLong("download", -1);
        if (id != -1) downloads.remove(id);
        clearDownload();
        // The single executor first lets the old monitor finish. Its cleanup
        // cannot erase a replacement download's metadata or open a stale APK.
        io.execute(() -> ui(next));
    }

    void resume() {
        if (awaitingPermission && activity.getPackageManager().canRequestPackageInstalls()) {
            awaitingPermission = false;
            install();
            return;
        }
        long id = prefs.getLong("download", -1);
        if (id == -1 || !busy.compareAndSet(false, true)) return;
        io.execute(() -> {
            JSONObject ready = null;
            try {
                JSONObject update = new JSONObject(prefs.getString("metadata", "{}"));
                validate(update);
                if (update.getLong("versionCode") <= installedVersion()) { downloads.remove(id); clearDownload(); return; }
                while (!closed && prefs.getLong("download", -1) == id) {
                    try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(id))) {
                        if (cursor == null || !cursor.moveToFirst()) throw new Exception("下载记录已移除，请重新检查更新");
                        int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        if (status == DownloadManager.STATUS_FAILED) throw new Exception("系统下载失败，原因 " + cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)));
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            verify(update, id);
                            ready = update;
                            break;
                        }
                    }
                    Thread.sleep(1000);
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (Exception e) {
                if (prefs.getLong("download", -1) == id) { downloads.remove(id); clearDownload(); toast("更新未安装：" + message(e)); }
            }
            finally { busy.set(false); }
            JSONObject completed = ready;
            if (completed != null) ui(() -> {
                if (prefs.getLong("download", -1) == id) new AlertDialog.Builder(activity).setTitle("安卓更新已就绪")
                    .setMessage(completed.optString("versionName") + " 已完成文件和签名校验。")
                    .setPositiveButton("安装", (d, w) -> install()).setNegativeButton("稍后", null).show();
            });
        });
    }

    private void verify(JSONObject update, long id) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long size = 0;
        try (ParcelFileDescriptor descriptor = downloads.openDownloadedFile(id);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            byte[] buffer = new byte[65536]; int count;
            while ((count = input.read(buffer)) != -1) { digest.update(buffer, 0, count); size += count; }
        }
        StringBuilder hash = new StringBuilder();
        for (byte b : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        if (size != update.getLong("size") || !hash.toString().equals(update.getString("sha256"))) throw new Exception("APK 文件校验失败");
        PackageManager manager = activity.getPackageManager();
        PackageInfo candidate = manager.getPackageArchiveInfo(apkFile(update).getPath(), PackageManager.GET_SIGNATURES);
        PackageInfo current = manager.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
        if (candidate == null || !activity.getPackageName().equals(candidate.packageName) || candidate.versionCode != update.getLong("versionCode") ||
            !Arrays.equals(signers(candidate.signatures), signers(current.signatures))) throw new Exception("APK 包名、版本号或签名不匹配");
    }

    private static String[] signers(Signature[] signatures) throws Exception {
        if (signatures == null || signatures.length == 0) throw new Exception("APK 没有可验证的签名");
        String[] result = new String[signatures.length];
        for (int i = 0; i < signatures.length; i++) result[i] = signatures[i].toCharsString();
        Arrays.sort(result); return result;
    }

    private void install() {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            awaitingPermission = true;
            new AlertDialog.Builder(activity).setTitle("允许安装应用更新")
                .setMessage("请允许 Magpie Mobile 安装应用，然后返回这里继续。")
                .setPositiveButton("打开设置", (d, w) -> activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()))))
                .setNegativeButton("取消", (d, w) -> awaitingPermission = false).show();
            return;
        }
        long id = prefs.getLong("download", -1);
        // Re-verify immediately before handing the APK to Android; the
        // external file may have changed since the download finished.
        if (!busy.compareAndSet(false, true)) return;
        io.execute(() -> {
            try {
                JSONObject update = new JSONObject(prefs.getString("metadata", "{}"));
                validate(update); verify(update, id);
                Uri uri = downloads.getUriForDownloadedFile(id);
                if (uri == null) throw new Exception("找不到已校验的安装文件");
                ui(() -> activity.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)));
            } catch (Exception e) { downloads.remove(id); clearDownload(); toast("安装失败：" + message(e)); }
            finally { busy.set(false); }
        });
    }

    private void clearDownload() { prefs.edit().remove("download").remove("metadata").apply(); }
    private String message(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private void ui(Runnable task) { activity.runOnUiThread(() -> { if (!closed && !activity.isFinishing() && !activity.isDestroyed()) task.run(); }); }
    private void toast(String text) { ui(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show()); }
    @Override public void close() { closed = true; io.shutdownNow(); }
}
