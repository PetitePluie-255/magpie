package ai.magpie.android;

import android.app.*;
import android.content.*;
import android.os.IBinder;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;

/** Owns the bundled upstream executable; no Termux, shell, or remote server. */
public final class CoreService extends Service {
    static final String ORIGIN = "http://127.0.0.1:3430";
    static final String STOP = "ai.magpie.android.STOP";
    private volatile Process child;
    private volatile boolean stopping;
    private Thread worker;
    private volatile LoopbackProxy proxy;
    private static final java.util.concurrent.atomic.AtomicReference<DshGoBridge> dshGo = new java.util.concurrent.atomic.AtomicReference<>();
    private volatile DshGoBridge ownDshGo;

    static String dshGoProblem() { DshGoBridge bridge = dshGo.get(); return bridge == null ? null : bridge.problem(); }

    static String dshGoVersion() { DshGoBridge bridge = dshGo.get(); return bridge == null ? null : bridge.version(); }

    static void syncDshGo(String phase) throws Exception {
        DshGoBridge bridge = dshGo.get();
        if (bridge == null) throw new IOException("DSH Go 配置桥接未就绪，请检查 root 授权后重新连接服务。");
        if ("before".equals(phase)) bridge.beginAction();
        else if ("after".equals(phase)) bridge.finishAction(true);
        else if ("cancel".equals(phase)) bridge.finishAction(false);
        else throw new IOException("DSH Go 同步阶段无效");
    }

    static synchronized String key(Context context) {
        var prefs = context.getSharedPreferences("private", MODE_PRIVATE);
        String key = prefs.getString("web_key", null);
        if (key == null) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            if (!prefs.edit().putString("web_key", key).commit()) throw new IllegalStateException("无法保存本地访问密钥");
        }
        return key;
    }

    static String link(Context context) { return ORIGIN + "/?k=" + key(context); }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("gateway", "本地网关服务", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        startForeground(1, notification("正在启动本地服务…"));
        if (worker == null || !worker.isAlive()) {
            stopping = false;
            worker = new Thread(this::runCore, "magpie-core");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, CoreService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "gateway").setSmallIcon(ai.magpie.android.R.drawable.ic_magpie)
            .setContentTitle("Magpie Mobile").setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "停止服务", stop).build()).build();
    }

    private void runCore() {
        File log = new File(getFilesDir(), "core.log");
        try (PrintWriter out = new PrintWriter(new OutputStreamWriter(new FileOutputStream(log), java.nio.charset.StandardCharsets.UTF_8))) {
            File home = new File(getFilesDir(), "home");
            File config = new File(home, ".config");
            File cache = new File(getCacheDir(), "core");
            home.mkdirs(); config.mkdirs(); cache.mkdirs();
            String binary = new File(getApplicationInfo().nativeLibraryDir, "libmagpie.so").getPath();
            File bun = new File(getApplicationInfo().nativeLibraryDir, "libbun.so");
            if (!bun.isFile() || !bun.canExecute()) {
                throw new IOException("APK 缺少可执行的 Bun 运行时，请重新安装完整 APK");
            }
            AndroidDefaults.apply(new File(config, "magpie"));
            ProcessBuilder builder = new ProcessBuilder(binary, "web", "--addr", "127.0.0.1:3430", "--no-open");
            builder.directory(home).redirectErrorStream(true);
            Map<String,String> env = builder.environment();
            env.put("HOME", home.getPath());
            env.put("XDG_CONFIG_HOME", config.getPath());
            env.put("XDG_CACHE_HOME", cache.getPath());
            env.put("TMPDIR", getCacheDir().getPath());
            env.put("MAGPIE_BUN", bun.getPath());
            env.put("MAGPIE_WEB_KEY", key(this));
            env.put("DO_NOT_TRACK", "1");
            env.put("MAGPIE_NO_ACCOUNTS", "1");
            env.put("NO_COLOR", "1");
            try {
                getPackageManager().getApplicationInfo(DshGoBridge.PACKAGE, 0);
                env.put("DSH_HOME", new File(getFilesDir(), "dsh-go-unavailable").getPath());
                DshGoBridge bridge = new DshGoBridge(this);
                try {
                    bridge.prepare();
                    ownDshGo = bridge;
                    dshGo.set(bridge);
                    env.put("DSH_HOME", bridge.directory().getPath());
                    out.println("已识别 DSH Go 的 web profile（root 配置桥接）"); out.flush();
                } catch (Exception e) {
                    bridge.close();
                    out.println("DSH Go 扫描未完成：" + e.getMessage()); out.flush();
                }
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
            synchronized (this) {
                if (stopping) return;
                proxy = new LoopbackProxy(key(this));
                env.put("HTTP_PROXY", proxy.address(key(this)));
                env.put("HTTPS_PROXY", proxy.address(key(this)));
                env.put("NO_PROXY", "127.0.0.1,localhost,::1");
                child = builder.start();
                if (ownDshGo != null) ownDshGo.watch();
            }
            getSystemService(NotificationManager.class).notify(1, notification("本地网关运行中 · 127.0.0.1:3425"));
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                String line;
                long written = 0;
                while ((line = reader.readLine()) != null) {
                    if (written < 512_000) {
                        String clean = line.replace(key(this), "[本地密钥已隐藏]");
                        out.println(clean); out.flush(); written += clean.length();
                    }
                }
            }
            int code = child.waitFor();
            out.println("服务已退出（" + code + "）");
        } catch (Exception e) {
            try (PrintWriter out = new PrintWriter(new FileWriter(log, true))) { out.println("启动失败：" + e); }
            catch (IOException ignored) { }
        } finally {
            DshGoBridge bridge = ownDshGo; ownDshGo = null;
            if (bridge != null) { dshGo.compareAndSet(bridge, null); bridge.close(); }
            if (proxy != null) { proxy.close(); proxy = null; }
            child = null;
            if (!stopping) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        }
    }

    @Override public void onDestroy() {
        stopping = true;
        DshGoBridge bridge = ownDshGo;
        if (bridge != null) bridge.close();
        Process process;
        synchronized (this) { process = child; }
        if (process != null) {
            process.destroy();
            new Thread(() -> {
                try { if (!process.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }, "magpie-stop").start();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
