package ai.magpie.android;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private WebView web;
    private LinearLayout loading;
    private TextView status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile int generation;
    private volatile boolean destroyed;
    private ValueCallback<Uri[]> fileResult;
    private ApkUpdater updater;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.rgb(245,244,239));
        if (Build.VERSION.SDK_INT >= 30) frame.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            // The native host owns safe areas, including the keyboard. Do not
            // apply them again in WebView or CSS env(safe-area-inset-*).
            return WindowInsets.CONSUMED;
        });
        setContentView(frame);
        frame.requestApplyInsets();
        updater = new ApkUpdater(this);
        if (getPackageName().endsWith(".lab")) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(245,244,239));
        web.setVisibility(View.GONE);
        FrameLayout.LayoutParams pageLayout = new FrameLayout.LayoutParams(-1,-1);
        frame.addView(web, pageLayout);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                String path = request.getUrl().getPath();
                if (isLocalPage(request.getUrl()) && "/api/android/dsh-go/status".equals(path)) {
                    String version = CoreService.dshGoVersion();
                    String body = "{\"ready\":" + (version != null) + ",\"version\":" + org.json.JSONObject.quote(version == null ? "" : version) + ",\"error\":" + org.json.JSONObject.quote(CoreService.dshGoProblem() == null ? "" : CoreService.dshGoProblem()) + "}";
                    return new WebResourceResponse("application/json", "UTF-8", 200, "OK", java.util.Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                if (isLocalPage(request.getUrl()) && "/api/android/dsh-go/sync".equals(path)) {
                    int code = 200; String body = "{}";
                    try {
                        if (!"POST".equals(request.getMethod())) throw new IOException("POST required");
                        CoreService.syncDshGo(request.getUrl().getQueryParameter("phase"));
                    } catch (Exception e) {
                        code = 409;
                        body = "{\"error\":" + org.json.JSONObject.quote(e.getMessage()) + "}";
                    }
                    return new WebResourceResponse("application/json", "UTF-8", code, code == 200 ? "OK" : "Conflict", java.util.Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                if (isLocalPage(request.getUrl()) && ("/api/update".equals(path) || "/api/update/check".equals(path) || "/api/update/install".equals(path) || "/api/update/using".equals(path) || "/api/update/quiet".equals(path))) {
                    if ("POST".equals(request.getMethod())) {
                        if ("/api/update/quiet".equals(path)) updater.hideFromPage("1".equals(request.getUrl().getQueryParameter("hidden")));
                        if ("/api/update/check".equals(path)) main.post(() -> { if (!destroyed) updater.checkFromPage(); });
                        if ("/api/update/install".equals(path)) main.post(() -> { if (!destroyed) updater.installFromPage(); });
                    }
                    return new WebResourceResponse("application/json", "UTF-8", new ByteArrayInputStream(("POST".equals(request.getMethod()) && "/api/update/check".equals(path) ? "{\"state\":\"checking\"}" : updater.pageState()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (isLocalPage(uri)) return false;
                if (request.isForMainFrame()) openExternal(uri);
                return true;
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (isLocalPage(Uri.parse(url))) {
                    web.setVisibility(View.VISIBLE); loading.setVisibility(View.GONE);
                    refreshUpdateEntry();
                }
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) showError("连接中断，可重新连接本地服务。");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileResult != null) fileResult.onReceiveValue(null);
                fileResult = callback;
                try {
                    startActivityForResult(params.createIntent(), 10);
                    return true;
                } catch (ActivityNotFoundException e) { fileResult = null; return false; }
            }
            @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean userGesture, Message result) {
                if (!userGesture) return false;
                WebView temporary = new WebView(MainActivity.this);
                temporary.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
                        openExternal(r.getUrl()); w.destroy(); return true;
                    }
                });
                ((WebView.WebViewTransport)result.obj).setWebView(temporary);
                result.sendToTarget(); return true;
            }
        });
        loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        int pad = dp(28); loading.setPadding(pad,pad,pad,pad);
        FrameLayout.LayoutParams loadingLayout = new FrameLayout.LayoutParams(-1,-1);
        frame.addView(loading,loadingLayout);
        ImageView mark = new ImageView(this); mark.setImageResource(R.drawable.ic_magpie);
        loading.addView(mark,new LinearLayout.LayoutParams(dp(88),dp(88)));
        TextView title = new TextView(this); title.setText("Magpie Mobile"); title.setTextSize(27);
        title.setTextColor(Color.rgb(37,60,49)); title.setGravity(Gravity.CENTER); title.setPadding(0,dp(20),0,dp(8));
        loading.addView(title);
        TextView detail = new TextView(this); detail.setText("你的模型，一个入口"); detail.setTextSize(15); detail.setGravity(Gravity.CENTER);
        loading.addView(detail);
        status = new TextView(this); status.setGravity(Gravity.CENTER); status.setTextSize(14); status.setPadding(0,dp(32),0,dp(20));
        loading.addView(status);
        Button retry = new Button(this); retry.setText("启动 / 重新连接"); retry.setOnClickListener(v -> connect()); loading.addView(retry);
        Button logs = new Button(this); logs.setText("查看启动日志"); logs.setOnClickListener(v -> showLogs()); loading.addView(logs);
        TextView foot = new TextView(this); foot.setText("社区适配预览版 · 服务在手机本地运行\n网关地址：127.0.0.1:3425");
        foot.setTextSize(12); foot.setGravity(Gravity.CENTER); foot.setPadding(0,dp(32),0,0); loading.addView(foot);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        updater.setStateListener(this::refreshUpdateEntry);
        connect();
        updater.check(false);
    }

    private void refreshUpdateEntry() {
        if (destroyed) return;
        try (InputStream input = getAssets().open("android-updates.js")) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            String script = output.toString(java.nio.charset.StandardCharsets.UTF_8.name());
            try (InputStream css = getAssets().open("android-layout.css")) {
                output.reset();
                while ((count = css.read(buffer)) != -1) output.write(buffer, 0, count);
                String layout = "(() => { document.documentElement.classList.add('android-host');"
                    + "let style = document.getElementById('android-layout-style');"
                    + "if (!style) { style = document.createElement('style');"
                    + "style.id = 'android-layout-style'; document.head.append(style); }"
                    + "style.textContent = "
                    + org.json.JSONObject.quote(output.toString(java.nio.charset.StandardCharsets.UTF_8.name()))
                    + "; })()";
                web.evaluateJavascript(layout, null);
            }
            String version = org.json.JSONObject.quote(BuildInfo.VERSION_NAME);
            web.evaluateJavascript(script.replace("ANDROID_VERSION", version), null);
            try (InputStream dsh = getAssets().open("android-dsh.js")) {
                output.reset();
                while ((count = dsh.read(buffer)) != -1) output.write(buffer, 0, count);
                web.evaluateJavascript(output.toString(java.nio.charset.StandardCharsets.UTF_8.name()), null);
            }
        } catch (IOException e) { android.util.Log.w("Magpie", "Cannot adapt the page update entry", e); }
    }

    private boolean isLocalPage(Uri uri) {
        return "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()) && uri.getPort() == 3430;
    }

    private void openExternal(Uri uri) {
        String scheme = uri.getScheme();
        if (!"https".equals(scheme) && !"http".equals(scheme) && !"mailto".equals(scheme)) return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)); }
        catch (ActivityNotFoundException e) { Toast.makeText(this,"没有可打开此链接的应用",Toast.LENGTH_SHORT).show(); }
    }

    private void connect() {
        int current = ++generation;
        loading.setVisibility(View.VISIBLE); web.setVisibility(View.GONE);
        status.setText("正在启动本地服务…");
        startForegroundService(new Intent(this,CoreService.class));
        io.execute(() -> {
            String link = CoreService.link(this);
            for (int attempt=0; attempt<45 && !destroyed && current == generation; attempt++) {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection)new URL(link).openConnection();
                    c.setConnectTimeout(900); c.setReadTimeout(900); c.setInstanceFollowRedirects(false);
                    int code = c.getResponseCode();
                    if (code >= 200 && code < 400) {
                        main.post(() -> { if (!destroyed && current == generation) web.loadUrl(link); }); return;
                    }
                } catch (IOException ignored) { }
                finally { if (c != null) c.disconnect(); }
                try { Thread.sleep(650); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            main.post(() -> { if (!destroyed && current == generation) showError("服务暂未就绪。查看日志了解原因，或重新连接。"); });
        });
    }

    private void showError(String message) {
        loading.setVisibility(View.VISIBLE); web.setVisibility(View.GONE); status.setText(message);
    }

    private void showLogs() {
        String text;
        try { text = new String(java.nio.file.Files.readAllBytes(new File(getFilesDir(),"core.log").toPath()),java.nio.charset.StandardCharsets.UTF_8); }
        catch (IOException e) { text = "尚无日志"; }
        TextView view = new TextView(this); view.setText(text); view.setTextIsSelectable(true); view.setTextSize(12); view.setPadding(dp(16),dp(16),dp(16),dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(view);
        new AlertDialog.Builder(this).setTitle("本地服务日志").setView(scroll).setPositiveButton("关闭",null).show();
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) {
        menu.add("重新连接").setOnMenuItemClickListener(i -> { connect(); return true; });
        menu.add("启动日志").setOnMenuItemClickListener(i -> { showLogs(); return true; });
        return true;
    }

    @Override public void onBackPressed() {
        if (web.getVisibility()==View.VISIBLE && web.canGoBack()) web.goBack();
        else new AlertDialog.Builder(this).setTitle("Magpie Mobile").setMessage("返回桌面后，本地网关可继续运行。")
            .setPositiveButton("返回桌面",(d,w)->moveTaskToBack(true))
            .setNegativeButton("停止并退出",(d,w)->{ stopService(new Intent(this,CoreService.class)); finish(); })
            .setNeutralButton("更多",(d,w)->new AlertDialog.Builder(this).setItems(new String[]{"启动日志","关于本版本"},(a,i)->{
                if (i==0) showLogs();
                else new AlertDialog.Builder(this).setTitle("Magpie Mobile · 社区预览版")
                    .setMessage("安卓适配 " + BuildInfo.VERSION_NAME + "\n内置 Magpie " + BuildInfo.CORE_VERSION + "\n\n基于 yetone/magpie，本版本由社区适配，非官方发行。\n\n支持本地网关和 Web 管理界面。依赖外部命令行工具的功能尚未适配。可从页面更新按钮或设置中的版本检查安卓更新。")
                    .setPositiveButton("上游项目",(b,j)->openExternal(Uri.parse("https://github.com/yetone/magpie")))
                    .setNegativeButton("关闭",null).show();
            }).show()).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request == 10 && fileResult != null) { fileResult.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data)); fileResult = null; }
    }

    @Override protected void onDestroy() {
        destroyed = true; generation++; io.shutdownNow(); main.removeCallbacksAndMessages(null);
        if (fileResult != null) fileResult.onReceiveValue(null);
        updater.close(); web.destroy(); super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        if (updater != null) updater.resume();
    }

    private int dp(int n) { return (int)(n*getResources().getDisplayMetrics().density+0.5f); }
}
