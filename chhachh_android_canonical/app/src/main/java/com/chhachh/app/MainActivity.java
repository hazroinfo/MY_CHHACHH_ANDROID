package com.chhachh.app;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.NotificationManager;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;
import android.app.AlertDialog;
import android.location.LocationManager;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.service.chooser.ChooserAction;
import android.content.res.ColorStateList;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.util.Base64;
import android.media.MediaScannerConnection;
import org.json.JSONObject;
import org.json.JSONArray;
import android.content.ComponentName;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.io.InputStream;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.net.http.SslError;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private static final String HOME = "https://chhachh.com/";
    private static final int REQUEST_FILES = 401;
    private static final int REQUEST_MEDIA_PERMISSION = 402;
    private static final int REQUEST_LEGACY_STORAGE = 403;
    private static final int REQUEST_GEOLOCATION_PERMISSION = 404;
    private static final int REQUEST_CAMERA_CAPTURE_PERMISSION = 405;
    private static final int REQUEST_NOTIFICATION_PERMISSION = 406;
    private WebView web;
    private long navigationToken = 0;
    private float refreshGestureStartY = -1;
    private FrameLayout root, offline;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ValueCallback<Uri[]> fileCallback;
    private final ArrayList<Uri> cameraFiles = new ArrayList<>();
    private boolean pickerLaunched = false;
    private WebChromeClient.FileChooserParams pendingChooserParams;
    private PermissionRequest pendingPermission;
    private String[] pendingResources;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private volatile String nativeDownloadToken = UUID.randomUUID().toString();
    private final NativeDownloads nativeDownloads = new NativeDownloads();
    private final NativeShare nativeShare = new NativeShare();
    private final java.util.Map<String, ComponentName> nativeShareApps = new ConcurrentHashMap<>();
    private final NativePush nativePush = new NativePush();
    private final NativeNotifications nativeNotifications = new NativeNotifications();
    private ChhachhAdManager adManager;
    private volatile boolean firebaseConfigLoading = false;
    private static final String INTERNAL_SHARE_REPOST = "com.chhachh.app.SHARE_REPOST";
    private static final String INTERNAL_SHARE_RECIPIENTS = "com.chhachh.app.SHARE_RECIPIENTS";
    // A one-time nonce binds Android's chooser actions to the active WebView.
    // The exported activity cannot accept an arbitrary app-supplied repost intent.
    private String pendingChooserNonce = "";
    private boolean returningFromLocationSettings = false;
    private volatile boolean trustedDocument = false;
    private boolean navigationFailed = false, notificationPromptInFlight = false, foreground = false;
    private String lastTrustedUrl = HOME;
    private boolean webEngineSupported = false;
    private Object systemBackCallback;
    private boolean backPending;

    // Keep Android 13+ API types isolated from older Android class loading.
    @android.annotation.TargetApi(33)
    private static final class ModernBack {
        static Object register(MainActivity activity) {
            android.window.OnBackInvokedCallback callback = activity::handleAppBack;
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return callback;
        }
        static void unregister(MainActivity activity, Object callback) {
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (android.window.OnBackInvokedCallback) callback);
        }
    }
    private FrameLayout engineNotice;
    private boolean bridgeAllowed(String token) {
        return trustedDocument && token != null && token.equals(nativeDownloadToken);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null || web == null) return;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && isTrusted(intent.getData())) {
            if (webEngineSupported) web.loadUrl(intent.getData().toString());
            else lastTrustedUrl = intent.getData().toString();
            return;
        }
        final String action = intent.getAction();
        if (!INTERNAL_SHARE_REPOST.equals(action) && !INTERNAL_SHARE_RECIPIENTS.equals(action)) return;
        final String nonce = intent.getStringExtra("ch_share_nonce");
        if (nonce == null || nonce.isEmpty() || !nonce.equals(pendingChooserNonce)) return;
        pendingChooserNonce = ""; // Consume once, including on repeated broadcasts/intents.
        final String kind = intent.getStringExtra("ch_share_kind");
        final int id = intent.getIntExtra("ch_share_id", 0);
        if (!("post".equals(kind) || "shop".equals(kind) || "vote".equals(kind) ||
                "announcement".equals(kind)) || id < 1) return;
        if (web.getUrl() == null || !isTrusted(Uri.parse(web.getUrl()))) return;
        final String method = INTERNAL_SHARE_REPOST.equals(action) ? "nativeRepost" : "nativeRecipients";
        // kind is from an explicit whitelist and id is an integer: no string interpolation of user input.
        web.post(() -> web.evaluateJavascript(
                "(window.ChhachhShare&&window.ChhachhShare." + method +
                "('" + kind + "'," + id + "))", null));
    }

    // The JavaScript interface is callable only with the current trusted
    // navigation token. The returned FCM token belongs to the signed-in user
    // only after the web page posts it to the authenticated backend.
    public final class NativeNotifications {
        @JavascriptInterface public boolean getAlarmEnabled(String token) {
            if (!bridgeAllowed(token)) return true;
            return getSharedPreferences("chhachh_notifications", MODE_PRIVATE)
                    .getBoolean("live_announcement_alarm", true);
        }
        @JavascriptInterface public boolean setAlarmEnabled(String token, boolean enabled) {
            if (!bridgeAllowed(token)) return false;
            return getSharedPreferences("chhachh_notifications", MODE_PRIVATE).edit()
                    .putBoolean("live_announcement_alarm", enabled).commit();
        }
    }

    public final class NativePush {
        @JavascriptInterface public String getToken(String token) {
            if (!bridgeAllowed(token)) return "";
            return getSharedPreferences("chhachh_push", MODE_PRIVATE)
                    .getString("current_fcm_token", "");
        }
    }

    private void fetchNativeFcmToken() {
        if (!ChhachhApplication.ready(this)) return;
        try {
            FirebaseMessaging.getInstance().getToken()
                .addOnSuccessListener(fcm -> {
                    if (fcm != null && !fcm.isEmpty()) {
                        getSharedPreferences("chhachh_push", MODE_PRIVATE).edit()
                                .putString("current_fcm_token", fcm).apply();
                        signalNativeFcmToken();
                    }
                });
        } catch (Exception ignored) { /* Missing Google Play services. */ }
    }

    private void signalNativeFcmToken() {
        if (web == null) return;
        web.post(() -> {
            if (web != null && web.getUrl() != null && isTrusted(Uri.parse(web.getUrl())))
                web.evaluateJavascript("window.dispatchEvent(new Event('chhachh:native-fcm-token'))", null);
        });
    }

    private void refreshFirebaseClientConfig() {
        if (firebaseConfigLoading) return;
        firebaseConfigLoading = true;
        new Thread(() -> {
            HttpURLConnection conn = null;
            boolean configured = false;
            try {
                // Public Firebase Android client identifiers only.
                // No HTTP redirects, untrusted hosts, private keys or credentials.
                URL address = new URL("https://chhachh.com/api/android/firebase-client");
                conn = (HttpURLConnection) address.openConnection();
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setRequestProperty("Accept", "application/json");
                if (conn.getResponseCode() == 200) {
                    try (InputStream input = conn.getInputStream()) {
                        byte[] bytes = new byte[12000];
                        int used = 0;
                        while (used < bytes.length) {
                            int got = input.read(bytes, used, bytes.length-used);
                            if (got < 0) break;
                            used += got;
                        }
                        if (used > 0 && used < bytes.length) {
                            JSONObject data = new JSONObject(
                                    new String(bytes, 0, used, StandardCharsets.UTF_8));
                            configured = ChhachhApplication.initializeFromOptions(
                                    getApplicationContext(), data);
                        }
                    }
                }
            } catch (Exception ignored) { /* Offline or config not saved yet. */ }
            finally {
                if (conn != null) conn.disconnect();
                firebaseConfigLoading = false;
            }
            if (configured) runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) fetchNativeFcmToken();
            });
        }, "chhachh-firebase-config").start();
    }

    private void requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33 || !foreground || !trustedDocument ||
                notificationPromptInFlight || isFinishing() || isDestroyed() ||
                pendingPermission != null || pendingGeoCallback != null || fileCallback != null ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences prefs = getSharedPreferences("chhachh_permissions", MODE_PRIVATE);
        if (prefs.getBoolean("notification_prompt_launched_v16", false) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) return;
        notificationPromptInFlight = true;
        try {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATION_PERMISSION);
            prefs.edit().putBoolean("notification_prompt_launched_v16", true).apply();
        } catch (RuntimeException error) { notificationPromptInFlight = false; }
    }

    private boolean isTrusted(Uri uri) {
        String host = uri == null ? null : uri.getHost();
        return uri != null && "https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443) &&
                host != null && (host.equalsIgnoreCase("chhachh.com") ||
                host.equalsIgnoreCase("www.chhachh.com"));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 33) systemBackCallback = ModernBack.register(this);
        ChhachhFirebaseMessagingService.ensureChannels(this);
        // Native Firebase initializes from the owner's saved client configuration,
        // fetched from Chhachh after install. Server credentials are NEVER in this app.
        if (ChhachhApplication.ready(this)) fetchNativeFcmToken();
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 27 ? Color.WHITE : Color.BLACK);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        setContentView(root);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        web = new WebView(this);
        web.setBackgroundColor(Color.WHITE);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        adManager = new ChhachhAdManager(this, root, web);
        // The website owns the only cyan loading indicator.
        // No second Android loading ring or blue progress bar is overlaid.
        enableSafeHomeRefresh();
        configureWindowInsets();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(true);
        // Keep image/video cache for performance; clear only for a new release.
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // Respect the site's device-width viewport and prevent WebView-only desktop scaling.
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true); // Android document picker content URIs
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) s.setSafeBrowsingEnabled(true);
        s.setUserAgentString(s.getUserAgentString() + " ChhachhNativeAndroid/1.0");
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                if (isTrusted(uri)) return false;
                openOutside(uri);
                return true;
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) {
                    navigationFailed = true;
                    trustedDocument = false;
                    showOffline();
                }
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel(); // Never ignore invalid certificates.
                if (error != null && java.util.Objects.equals(error.getUrl(), view.getUrl())) {
                    navigationFailed = true;
                    trustedDocument = false;
                    showOffline();
                }
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                trustedDocument = false;
                navigationFailed = false;
                pendingChooserNonce = "";
                if (url != null && isTrusted(Uri.parse(url))) lastTrustedUrl = url;
                if (adManager != null) adManager.reset();
                nativeDownloadToken = UUID.randomUUID().toString();
                nativeShareApps.clear();
                ++navigationToken;
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (view != web || navigationFailed || url == null || !isTrusted(Uri.parse(url)) ||
                        view.getUrl() == null || !isTrusted(Uri.parse(view.getUrl()))) return;
                trustedDocument = true;
                final String token = nativeDownloadToken;
                hideOffline();
                view.evaluateJavascript("(function(){Object.defineProperty(window,'__chhachhNativeToken',{value:'"
                        + token + "',configurable:true});"
                        + "window.dispatchEvent(new Event('chhachh:native-share-ready'));"
                        + "window.dispatchEvent(new Event('chhachh:native-fcm-token'));})()", result -> {
                    if (view != web || !bridgeAllowed(token)) return;
                    requestNotificationPermissionOnce();
                    if (!notificationPromptInFlight && adManager != null) adManager.pageReady();
                    refreshFirebaseClientConfig();
                    fetchNativeFcmToken();
                });
            }
            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                recreate();
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                clearUnusedCameraFiles(null);
                fileCallback = callback;
                // A live camera request is the only upload action that asks for CAMERA.
                if (params.isCaptureEnabled()
                        && getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                        && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    pendingChooserParams = params;
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA_CAPTURE_PERMISSION);
                    return true;
                }
                boolean needsLegacyPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                        && getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                        && (accepts(params.getAcceptTypes(), "image") || accepts(params.getAcceptTypes(), "video"))
                        && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
                if (needsLegacyPermission) {
                    pendingChooserParams = params;
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_LEGACY_STORAGE);
                } else {
                    launchFileChooser(params, true);
                }
                return true;
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                runOnUiThread(() -> handleGeolocationRequest(origin, callback));
            }
            @Override public void onPermissionRequest(PermissionRequest req) {
                runOnUiThread(() -> handleMediaRequest(req));
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest req) {
                runOnUiThread(() -> {
                    if (pendingPermission == req) {
                        pendingPermission = null;
                        pendingResources = null;
                    }
                });
            }
            @Override public void onShowCustomView(View view, CustomViewCallback cb) {
                // Chhachh owns inline/fullscreen video UI, never Android native chrome.
                if (web != null && isTrusted(Uri.parse(String.valueOf(web.getUrl())))) {
                    cb.onCustomViewHidden(); return;
                }
                if (fullscreenView != null) { cb.onCustomViewHidden(); return; }
                fullscreenView = view;
                fullscreenCallback = cb;
                web.setVisibility(View.GONE);
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
                root.requestApplyInsets();
                getWindow().getDecorView().setSystemUiVisibility(5894 | 1024 | 512);
            }
            @Override public void onHideCustomView() { exitVideoFullscreen(); }
        });
        web.addJavascriptInterface(nativeDownloads, "ChhachhNativeDownloads");
        web.addJavascriptInterface(nativeShare, "ChhachhNativeShare");
        web.addJavascriptInterface(nativePush, "ChhachhNativePush");
        adManager.installBridge();
        web.addJavascriptInterface(nativeNotifications, "ChhachhNativeNotifications");
        web.setDownloadListener((url, ua, disposition, mime, len) -> download(url, ua, disposition, mime));
        Uri launch = getIntent() == null ? null : getIntent().getData();
        lastTrustedUrl = isTrusted(launch) ? launch.toString() : HOME;
        startWithCompatibleWebView();
    }


    // The production JavaScript uses Object.hasOwn and modern language syntax.
    // Detect those capabilities before navigating; an obsolete engine must not
    // render a blank website or a permanently spinning header.
    private void startWithCompatibleWebView() {
        if (web == null || isFinishing() || isDestroyed()) return;
        final WebView candidate = web;
        final String probe = "(function(){try{var f=new Function('var x={a:1};var y=x?.a??0;y||=2;return y===1;');"
                + "return f()&&typeof Object.hasOwn==='function'&&typeof Promise==='function'"
                + "&&typeof AbortController==='function'&&typeof ResizeObserver==='function';}"
                + "catch(e){return false;}})()";
        candidate.evaluateJavascript(probe, result -> {
            if (candidate != web || isFinishing() || isDestroyed()) return;
            webEngineSupported = "true".equals(result);
            if (!webEngineSupported) { showEngineNotice(); return; }
            if (engineNotice != null) { root.removeView(engineNotice); engineNotice = null; }
            candidate.setVisibility(View.VISIBLE);
            candidate.loadUrl(lastTrustedUrl);
        });
    }

    private void showEngineNotice() {
        if (engineNotice != null) return;
        web.setVisibility(View.GONE);
        trustedDocument = false;
        engineNotice = new FrameLayout(this);
        engineNotice.setBackgroundColor(Color.WHITE);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        int pad = (int)(28 * getResources().getDisplayMetrics().density);
        content.setPadding(pad,pad,pad,pad);
        TextView title = new TextView(this);
        title.setText("WebView update required");
        title.setTextSize(22);
        title.setTextColor(0xff111827);
        title.setGravity(Gravity.CENTER);
        TextView detail = new TextView(this);
        detail.setText("Update Android System WebView or Google Chrome in Google Play, then reopen Chhachh. Your account and data will be kept.");
        detail.setTextSize(15);
        detail.setTextColor(0xff475569);
        detail.setGravity(Gravity.CENTER);
        Button update = new Button(this);
        update.setText("Update WebView");
        update.setOnClickListener(v -> {
            String packageName = "com.google.android.webview";
            android.content.pm.PackageInfo provider = androidx.webkit.WebViewCompat.getCurrentWebViewPackage(this);
            if (provider != null && "com.android.chrome".equals(provider.packageName)) packageName = provider.packageName;
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id="+packageName))); }
            catch (ActivityNotFoundException e) { openOutside(Uri.parse("https://play.google.com/store/apps/details?id="+packageName)); }
        });
        Button retry = new Button(this);
        retry.setText("Check again");
        retry.setOnClickListener(v -> startWithCompatibleWebView());
        content.addView(title);
        content.addView(detail);
        content.addView(update);
        content.addView(retry);
        engineNotice.addView(content,new FrameLayout.LayoutParams(-1,-1));
        root.addView(engineNotice,new FrameLayout.LayoutParams(-1,-1));
    }

    // Android 15+ enforces edge-to-edge windows for target SDK 35+. The WebView
    // must start *below* the system status bar and end above system navigation.
    // This is owned by the Android activity, never by website CSS/header patches.
    private void configureWindowInsets() {
        if (Build.VERSION.SDK_INT < 35) return; // Earlier Android fits the decor already.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            if (fullscreenView != null) {
                view.setPadding(0, 0, 0, 0);
            } else {
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    // Restore pull-to-refresh on the Home feed only. The user's finger can
    // scroll a chat or a nested message list without ever reloading the WebView.
    private void enableSafeHomeRefresh() {
        web.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    refreshGestureStartY = event.getY();
                    break;
                case MotionEvent.ACTION_UP:
                    if (refreshGestureStartY >= 0 &&
                            event.getY() - refreshGestureStartY >
                                145 * getResources().getDisplayMetrics().density &&
                            web.getScrollY() <= 1) {
                        // Check the actual SPA route and scroll owner; Android
                        // cannot infer it from WebView.getScrollY alone.
                        web.evaluateJavascript(
                          "(function(){var p=document.querySelector('main#app');" +
                          "return !!(p&&p.querySelector('.home-page-shell')&&" +
                          "!p.querySelector('.message-page-frame,.message-chat-page')&&" +
                          "!document.documentElement.classList.contains('mc-chat-active')&&" +
                          "!(document.scrollingElement&&document.scrollingElement.scrollTop>2)&&" +
                          "!document.querySelector('[role=dialog]:not([hidden]),.mc-media-viewer:not([hidden])'))})()",
                          allowed -> {
                              if ("true".equals(allowed) && web != null) web.reload();
                          });
                    }
                    refreshGestureStartY = -1;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    refreshGestureStartY = -1;
                    break;
            }
            return false; // Keep native scroll, tap, media and gesture handling intact.
        });
    }

    private boolean accepts(String[] types, String category) {
        if (types == null || types.length == 0) return true;
        for (String type : types) {
            if (type == null || type.isEmpty() || type.equals("*/*") || type.contains(category)) return true;
        }
        return false;
    }

    // The file picker has a single entry point for gallery, camera and video capture.
    private void launchFileChooser(WebChromeClient.FileChooserParams params, boolean allowCamera) {
        pendingChooserParams = null;
        try {
            Intent picker = params.createIntent();
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            ArrayList<Intent> cameraChoices = new ArrayList<>();
            if (allowCamera && getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                    && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                boolean images = accepts(params.getAcceptTypes(), "image");
                boolean videos = accepts(params.getAcceptTypes(), "video");
                if (images) {
                    Intent capture = captureIntent(false);
                    if (capture != null) cameraChoices.add(capture);
                }
                if (videos) {
                    Intent capture = captureIntent(true);
                    if (capture != null) cameraChoices.add(capture);
                }
            }
            if (params.isCaptureEnabled() && !cameraChoices.isEmpty()) {
                startActivityForResult(cameraChoices.get(0), REQUEST_FILES);
            } else {
                Intent chooser = Intent.createChooser(picker, "Choose media");
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,
                        cameraChoices.toArray(new Intent[0]));
                startActivityForResult(chooser, REQUEST_FILES);
            }
            pickerLaunched = true;
        } catch (Exception error) {
            clearUnusedCameraFiles(null);
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = null;
            pickerLaunched = false;
        }
    }

    private Intent captureIntent(boolean video) {
        String mime = video ? "video/mp4" : "image/jpeg";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                "chhachh_" + System.currentTimeMillis() + (video ? ".mp4" : ".jpg"));
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri uri = getContentResolver().insert(collection, values);
        if (uri == null) return null;
        cameraFiles.add(uri);
        Intent intent = new Intent(video ? MediaStore.ACTION_VIDEO_CAPTURE : MediaStore.ACTION_IMAGE_CAPTURE);
        intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
        intent.setClipData(ClipData.newUri(getContentResolver(), "Chhachh media capture", uri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        return intent;
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_FILES || fileCallback == null) return;
        Uri[] output = null;
        if (result == RESULT_OK) {
            if (data != null && data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                output = new Uri[n];
                for (int i = 0; i < n; i++) output[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) {
                output = new Uri[] { data.getData() };
            } else {
                Uri captured = findRecordedCameraFile();
                if (captured != null) output = new Uri[] { captured };
            }
        }
        clearUnusedCameraFiles(output);
        fileCallback.onReceiveValue(output);
        fileCallback = null;
        pickerLaunched = false;
    }

    private boolean contains(Uri[] list, Uri item) {
        if (list == null) return false;
        for (Uri uri : list) if (item.equals(uri)) return true;
        return false;
    }

    // Separate photo/video output placeholders; only return a nonempty capture.
    private Uri findRecordedCameraFile() {
        for (Uri uri : cameraFiles) {
            try (android.os.ParcelFileDescriptor fd =
                         getContentResolver().openFileDescriptor(uri, "r")) {
                if (fd != null && fd.getStatSize() > 0) return uri;
            } catch (Exception ignored) { }
        }
        return null;
    }

    private void clearUnusedCameraFiles(Uri[] selected) {
        for (Uri uri : cameraFiles) {
            if (!contains(selected, uri)) {
                try { getContentResolver().delete(uri, null, null); }
                catch (Exception ignored) { }
            }
        }
        cameraFiles.clear();
    }

    // A user-initiated At... action requests device location through the trusted WebView origin.
    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
               checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isDeviceLocationOn() {
        try {
            LocationManager manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (manager == null) return false;
            if (Build.VERSION.SDK_INT >= 28) return manager.isLocationEnabled();
            return manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                   manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (RuntimeException ex) { return false; }
    }

    private void finishGeolocation(boolean allowed) {
        GeolocationPermissions.Callback cb = pendingGeoCallback;
        String origin = pendingGeoOrigin;
        pendingGeoCallback = null;
        pendingGeoOrigin = null;
        returningFromLocationSettings = false;
        if (cb != null) cb.invoke(origin, allowed && trustedDocument && isTrusted(Uri.parse(origin)), false);
    }

    private void afterLocationPermission() {
        if (pendingGeoCallback == null) return;
        if (!hasLocationPermission()) { finishGeolocation(false); return; }
        if (isDeviceLocationOn()) { finishGeolocation(true); return; }
        // System-wide Location can only be enabled by the user.
        new AlertDialog.Builder(this)
            .setTitle("Turn on Location")
            .setMessage("Turn on your phone's Location to add a place to this post.")
            .setPositiveButton("Location settings", (dialog, which) -> {
                try {
                    returningFromLocationSettings = true;
                    startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                } catch (Exception error) { finishGeolocation(false); }
            })
            .setNegativeButton("Cancel", (dialog, which) -> finishGeolocation(false))
            .setOnCancelListener(dialog -> finishGeolocation(false))
            .show();
    }

    private void handleGeolocationRequest(String origin, GeolocationPermissions.Callback callback) {
        if (!trustedDocument || origin == null || !isTrusted(Uri.parse(origin)) || isFinishing()) {
            callback.invoke(origin, false, false);
            return;
        }
        if (pendingGeoCallback != null) finishGeolocation(false);
        pendingGeoCallback = callback;
        pendingGeoOrigin = origin;
        if (hasLocationPermission()) afterLocationPermission();
        else requestPermissions(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
        }, REQUEST_GEOLOCATION_PERMISSION);
    }

    // Only trusted HTTPS pages may receive Android microphone/camera access.
    private void handleMediaRequest(PermissionRequest req) {
        if (!trustedDocument || !isTrusted(req.getOrigin())) {
            req.deny();
            return;
        }
        if (pendingPermission != null && pendingPermission != req) {
            pendingPermission.deny();
            pendingPermission = null;
            pendingResources = null;
        }
        ArrayList<String> resources = new ArrayList<>();
        ArrayList<String> permissions = new ArrayList<>();
        for (String resource : req.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                resources.add(resource);
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        && !permissions.contains(Manifest.permission.RECORD_AUDIO))
                    permissions.add(Manifest.permission.RECORD_AUDIO);
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                resources.add(resource);
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                        && !permissions.contains(Manifest.permission.CAMERA))
                    permissions.add(Manifest.permission.CAMERA);
            }
        }
        if (resources.isEmpty()) { req.deny(); return; }
        if (permissions.isEmpty()) {
            req.grant(resources.toArray(new String[0]));
            return;
        }
        pendingPermission = req;
        pendingResources = resources.toArray(new String[0]);
        requestPermissions(permissions.toArray(new String[0]), REQUEST_MEDIA_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int request, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(request, perms, grants);
        if (request == REQUEST_NOTIFICATION_PERMISSION) {
            notificationPromptInFlight = false;
            signalNativeFcmToken();
            if (trustedDocument && adManager != null) adManager.pageReady();
            return;
        }
        if (request == REQUEST_GEOLOCATION_PERMISSION) {
            afterLocationPermission();
            return;
        }
        if (request == REQUEST_CAMERA_CAPTURE_PERMISSION) {
            WebChromeClient.FileChooserParams queued = pendingChooserParams;
            pendingChooserParams = null;
            if (queued != null)
                launchFileChooser(queued, grants.length > 0 &&
                        grants[0] == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (request == REQUEST_LEGACY_STORAGE) {
            WebChromeClient.FileChooserParams queued = pendingChooserParams;
            pendingChooserParams = null;
            if (queued != null)
                launchFileChooser(queued, grants.length > 0 &&
                        grants[0] == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (request != REQUEST_MEDIA_PERMISSION || pendingPermission == null) return;
        PermissionRequest waiting = pendingPermission;
        String[] resources = pendingResources;
        pendingPermission = null;
        pendingResources = null;
        boolean granted = grants.length > 0 && grants.length == perms.length;
        for (int result : grants)
            if (result != PackageManager.PERMISSION_GRANTED) granted = false;
        boolean microphoneDenied = false;
        if (resources != null) {
            for (String resource : resources) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        microphoneDenied = true;
                        granted = false;
                    }
                } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource) &&
                           checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    granted = false;
                }
            }
        } else {
            granted = false;
        }
        if (granted) waiting.grant(resources);
        else {
            waiting.deny();
            showMediaPermissionHelp(microphoneDenied);
        }
    }

    private void showMediaPermissionHelp(boolean microphone) {
        if (isFinishing() || isDestroyed()) return;
        String feature = microphone ? "Microphone" : "Camera";
        new AlertDialog.Builder(this)
            .setTitle(feature + " permission required")
            .setMessage("To use " + (microphone ? "voice recording" : "the camera") +
                " in chhachh, enable " + feature.toLowerCase() +
                " in Android Settings > Apps > chhachh > Permissions. Then return and try again.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Open settings", (dialog, which) -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
                try { startActivity(intent); }
                catch (ActivityNotFoundException ignored) { }
            })
            .show();
    }

    // Android's own Sharesheet displays real installed-app icons. Android 14+
    // supports Chhachh's Repost and Send to buttons as native chooser actions.
    // There are no hard-coded or duplicated WhatsApp/Facebook/Messenger tiles.
    private Icon shareChooserIcon(boolean repost) {
        final Bitmap bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bitmap);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.rgb(0, 242, 255));
        c.drawCircle(48, 48, 46, p);
        p.setColor(Color.rgb(8, 56, 66));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(7f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        if (repost) {
            c.drawLine(23, 35, 70, 35, p);
            c.drawLine(23, 35, 35, 23, p);
            c.drawLine(23, 35, 35, 47, p);
            c.drawLine(73, 61, 26, 61, p);
            c.drawLine(73, 61, 61, 49, p);
            c.drawLine(73, 61, 61, 73, p);
        } else {
            c.drawCircle(34, 34, 8, p);
            c.drawCircle(64, 34, 8, p);
            c.drawArc(19, 50, 49, 83, 195f, 150f, false, p);
            c.drawArc(49, 50, 79, 83, 195f, 150f, false, p);
        }
        return Icon.createWithBitmap(bitmap);
    }

    private PendingIntent sharePendingIntent(String action, String nonce, String kind, int id) {
        final Intent intent = new Intent(this, MainActivity.class)
                .setAction(action)
                .setData(Uri.parse("chhah-native-share://action/" +
                        (INTERNAL_SHARE_REPOST.equals(action) ? "repost/" : "send/") + nonce))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("ch_share_nonce", nonce)
                .putExtra("ch_share_kind", kind)
                .putExtra("ch_share_id", id);
        return PendingIntent.getActivity(this, INTERNAL_SHARE_REPOST.equals(action) ? 7101 : 7102,
                intent, PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // The navigation token exists only in a trusted top-level Chhachh document.
    public final class NativeShare {
        private boolean valid(String token) {
            return bridgeAllowed(token);
        }

        private int rankApp(String pkg) {
            if ("com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)) return 0;
            if ("com.facebook.orca".equals(pkg)) return 1;
            if ("org.telegram.messenger".equals(pkg)) return 2;
            if ("com.facebook.katana".equals(pkg)) return 3;
            if ("com.instagram.android".equals(pkg)) return 4;
            if ("com.google.android.gm".equals(pkg)) return 5;
            if ("com.twitter.android".equals(pkg)) return 6;
            if ("com.snapchat.android".equals(pkg)) return 7;
            if ("com.zhiliaoapp.musically".equals(pkg)) return 8;
            return 100;
        }

        // The snapshot is scoped to a trusted document and rebuilt only when
        // a new sheet opens. Return small pages so icons do not block the WebView.
        private final ArrayList<ResolveInfo> shareTargets = new ArrayList<>();
        private String shareSnapshotToken = "";
        private void rebuildShareTargets(String token) {
            shareTargets.clear();
            nativeShareApps.clear();
            shareSnapshotToken = token;
            PackageManager pm = getPackageManager();
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain");
            java.util.List<ResolveInfo> candidates = new ArrayList<>(
                    pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY));
            candidates.sort((a,b) -> {
                String ap = a.activityInfo == null ? "" : a.activityInfo.packageName;
                String bp = b.activityInfo == null ? "" : b.activityInfo.packageName;
                int rank = Integer.compare(rankApp(ap),rankApp(bp));
                if (rank != 0) return rank;
                return String.valueOf(a.loadLabel(pm)).compareToIgnoreCase(String.valueOf(b.loadLabel(pm)));
            });
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (ResolveInfo item : candidates) {
                if (item.activityInfo == null || !item.activityInfo.exported || !item.activityInfo.enabled) continue;
                String pkg = item.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                shareTargets.add(item);
            }
        }

        private JSONObject shareTile(ResolveInfo item,int index) throws Exception {
            PackageManager pm = getPackageManager();
            String pkg = item.activityInfo.packageName;
            android.content.pm.ApplicationInfo info = pm.getApplicationInfo(pkg,0);
            Drawable drawable = pm.getApplicationIcon(info);
            if (drawable == null) return null;
            int px = Math.max(48, Math.min(Math.round(48 * getResources().getDisplayMetrics().density),96));
            Bitmap bitmap = Bitmap.createBitmap(px,px,Bitmap.Config.ARGB_8888);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            boolean encoded;
            try {
                Canvas canvas = new Canvas(bitmap);
                drawable.setBounds(0,0,px,px);
                drawable.draw(canvas);
                encoded = bitmap.compress(Bitmap.CompressFormat.PNG,100,output);
            } finally { bitmap.recycle(); }
            if (!encoded) return null;
            String icon = "data:image/png;base64," + Base64.encodeToString(output.toByteArray(),Base64.NO_WRAP);
            if (icon.length()>95000) return null;
            String label = String.valueOf(pm.getApplicationLabel(info));
            if (label.length()>80) label=label.substring(0,80);
            String id = "app"+index;
            nativeShareApps.put(id,new ComponentName(pkg,item.activityInfo.name));
            JSONObject row=new JSONObject();
            row.put("id",id); row.put("label",label); row.put("icon",icon);
            return row;
        }

        private synchronized JSONObject sharePage(String token,int offset,int count) {
            JSONObject response=new JSONObject();
            JSONArray items=new JSONArray();
            int next=-1;
            try {
                if (valid(token) && offset>=0) {
                    if(offset==0) rebuildShareTargets(token);
                    if(token.equals(shareSnapshotToken) && offset<=shareTargets.size()) {
                        int i=offset;
                        while(i<shareTargets.size() && items.length()<count) {
                            int index=i++;
                            try {
                                JSONObject tile=shareTile(shareTargets.get(index),index);
                                if(tile!=null)items.put(tile);
                            } catch(Exception ignored) { /* Broken icon: keep other apps available. */ }
                        }
                        if(i<shareTargets.size())next=i;
                    }
                }
                response.put("items",items);
                response.put("next",next);
                response.put("total",valid(token)&&token.equals(shareSnapshotToken)?shareTargets.size():0);
            } catch(Exception ignored) {
                return new JSONObject();
            }
            return response;
        }

        @JavascriptInterface public String listShareApps(String token) {
            JSONArray items=sharePage(token,0,16).optJSONArray("items");
            return items==null?"[]":items.toString();
        }

        @JavascriptInterface public String listShareAppsPage(String token,int offset) {
            return sharePage(token,offset,12).toString();
        }

        @JavascriptInterface public boolean sendToShareApp(String token, String url, String id) {
            if (!valid(token) || url == null || url.length() > 2048 ||
                    id == null || !id.matches("app[0-9]{1,6}")) return false;
            ComponentName component = nativeShareApps.get(id);
            Uri uri;
            try { uri = Uri.parse(url); } catch (Exception ignored) {return false;}
            if (component == null || !isTrusted(uri)) return false;
            try {
                if (!getPackageManager().getActivityInfo(component,0).exported) return false;
            } catch (Exception ignored) {return false;}
            final String shareUrl = uri.toString();
            runOnUiThread(() -> {
                if (!bridgeAllowed(token) || isFinishing() || isDestroyed()) return;
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.setComponent(component);
                send.putExtra(Intent.EXTRA_TEXT,shareUrl);
                send.putExtra(Intent.EXTRA_SUBJECT,"Chhachh");
                try {startActivity(send);}
                catch (ActivityNotFoundException | SecurityException unavailable) {
                    send.setComponent(null);
                    try { startActivity(Intent.createChooser(send, "Share")); }
                    catch (ActivityNotFoundException ignored) { }
                }
            });
            return true;
        }
        @JavascriptInterface public boolean openPost(String token, String url, String title,
                                                     String kind, int id) {
            if (!bridgeAllowed(token) ||
                    url == null || url.length() > 2048 || id < 1 ||
                    !("post".equals(kind) || "shop".equals(kind) || "vote".equals(kind)
                      || "announcement".equals(kind))) return false;
            Uri uri;
            try { uri = Uri.parse(url); } catch (Exception ignored) { return false; }
            if (!isTrusted(uri)) return false;
            final String target = uri.toString();
            final String label = title != null && title.length() <= 100 && !title.trim().isEmpty()
                    ? title.trim() : "Chhachh";
            runOnUiThread(() -> {
                if (!bridgeAllowed(token) || isFinishing() || isDestroyed()) return;
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, target);
                send.putExtra(Intent.EXTRA_SUBJECT, label);
                Intent chooser = Intent.createChooser(send, "Share");
                pendingChooserNonce = "";
                if (Build.VERSION.SDK_INT >= 34) {
                    String nonce = UUID.randomUUID().toString();
                    pendingChooserNonce = nonce;
                    PendingIntent repost = sharePendingIntent(INTERNAL_SHARE_REPOST, nonce, kind, id);
                    PendingIntent recipients = sharePendingIntent(INTERNAL_SHARE_RECIPIENTS, nonce, kind, id);
                    ChooserAction[] actions = new ChooserAction[] {
                        new ChooserAction.Builder(shareChooserIcon(true), "Repost", repost).build(),
                        new ChooserAction.Builder(shareChooserIcon(false), "Send to", recipients).build()
                    };
                    chooser.putExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS, actions);
                }
                try { startActivity(chooser); }
                catch (ActivityNotFoundException ignored) { pendingChooserNonce = ""; }
            });
            return true;
        }

        @JavascriptInterface public boolean open(String token, String url, String title) {
            if (!bridgeAllowed(token) ||
                    url == null || url.length() > 2048) return false;
            Uri uri;
            try { uri = Uri.parse(url); }
            catch (Exception ignored) { return false; }
            if (!isTrusted(uri)) return false;
            final String target = uri.toString();
            final String label = title != null && title.length() <= 100 && !title.trim().isEmpty()
                    ? title.trim() : "Chhachh";
            runOnUiThread(() -> {
                if (!bridgeAllowed(token) || isFinishing() || isDestroyed()) return;
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, target);
                send.putExtra(Intent.EXTRA_SUBJECT, label);
                try { startActivity(Intent.createChooser(send, "Share")); }
                catch (ActivityNotFoundException ignored) { }
            });
            return true;
        }
    }

    // Canonical Android Download handler for completed video blobs from chhachh.com.
    // A per-navigation secret avoids exposing file writes to third-party iframes.
    public final class NativeDownloads {
        private OutputStream output;
        private Uri destination;
        private File legacyFile;
        private long expectedBytes, writtenBytes;
        private int activeId, serial;
        private boolean valid(String token) {
            return bridgeAllowed(token);
        }
        private void clear(boolean keep) {
            try { if (output != null) output.close(); } catch (Exception ignored) { }
            output = null;
            if (!keep) {
                if (destination != null) try { getContentResolver().delete(destination, null, null); }
                    catch (Exception ignored) { }
                if (legacyFile != null) legacyFile.delete();
            }
            destination = null; legacyFile = null; expectedBytes = 0;
            writtenBytes = 0; activeId = 0;
        }
        @JavascriptInterface public synchronized int begin(String token, String filename,
                String mime, double size) {
            if (!valid(token) || activeId != 0 || filename == null ||
                    filename.length() > 100 || !filename.matches("[A-Za-z0-9_.-]+") ||
                    !(filename.endsWith(".mp4") || filename.endsWith(".webm")) ||
                    !("video/mp4".equals(mime) || "video/webm".equals(mime)) ||
                    !Double.isFinite(size) || size <= 0 || size > 250L*1024*1024) return 0;
            try {
                expectedBytes = (long)size;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                    cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/chhachh");
                    cv.put(MediaStore.Downloads.IS_PENDING, 1);
                    destination = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (destination == null) throw new IOException("No destination");
                    output = getContentResolver().openOutputStream(destination, "w");
                } else {
                    if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            != PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread(() -> requestPermissions(new String[] {
                            Manifest.permission.WRITE_EXTERNAL_STORAGE }, REQUEST_LEGACY_STORAGE));
                        clear(false); return 0;
                    }
                    File folder = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), "chhachh");
                    if (!folder.exists() && !folder.mkdirs())
                        throw new IOException("Cannot create Downloads folder");
                    legacyFile = new File(folder, filename);
                    output = new FileOutputStream(legacyFile);
                }
                if (output == null) throw new IOException("No output stream");
                activeId = ++serial; if (activeId == 0) activeId = ++serial;
                writtenBytes = 0;
                return activeId;
            } catch (Exception e) { clear(false); return 0; }
        }
        @JavascriptInterface public synchronized boolean append(String token, int id, String base64) {
            if (!valid(token) || id == 0 || id != activeId || output == null ||
                    base64 == null || base64.length() > 100000) return false;
            try {
                byte[] b = Base64.decode(base64, Base64.DEFAULT);
                if (b.length == 0 || writtenBytes + b.length > expectedBytes) return false;
                output.write(b); writtenBytes += b.length; return true;
            } catch (Exception e) { clear(false); return false; }
        }
        @JavascriptInterface public synchronized boolean finish(String token, int id) {
            if (!valid(token) || id == 0 || id != activeId || output == null ||
                    writtenBytes != expectedBytes) { clear(false); return false; }
            try {
                output.flush(); output.close(); output = null;
                if (destination != null && Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.IS_PENDING, 0);
                    if (getContentResolver().update(destination, cv, null, null) < 1)
                        throw new IOException("Finalizing download failed");
                } else if (legacyFile != null) {
                    MediaScannerConnection.scanFile(MainActivity.this,
                        new String[] { legacyFile.getAbsolutePath() }, null, null);
                }
                clear(true); return true;
            } catch (Exception e) { clear(false); return false; }
        }
        @JavascriptInterface public synchronized void abort(String token, int id) {
            if (valid(token) && id == activeId) clear(false);
        }
    }

    private void download(String url, String userAgent, String disposition, String type) {
        try {
            Uri uri = Uri.parse(url);
            if (!isTrusted(uri)) { openOutside(uri); return; }
            DownloadManager manager = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request request = new DownloadManager.Request(uri);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setMimeType(type);
            request.addRequestHeader("User-Agent", userAgent);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) request.addRequestHeader("Cookie", cookies);
            String filename = URLUtil.guessFileName(url, disposition, type);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename);
            manager.enqueue(request);
        } catch (Exception err) { openOutside(Uri.parse(url)); }
    }

    private void openOutside(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException ignored) { }
    }

    private void showOffline() {
        if (offline != null) return;
        offline = new FrameLayout(this);
        offline.setBackgroundColor(Color.WHITE);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        int pad = (int)(28 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("Connection unavailable");
        title.setTextSize(22);
        title.setTextColor(0xff111827);
        title.setGravity(Gravity.CENTER);
        TextView subtitle = new TextView(this);
        subtitle.setText("Check your internet connection and try again.");
        subtitle.setTextSize(15);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setTextColor(0xff475569);
        Button retry = new Button(this);
        retry.setText("Try again");
        retry.setOnClickListener(v -> { hideOffline(); if (web != null) web.loadUrl(lastTrustedUrl); });
        content.addView(title);
        content.addView(subtitle);
        content.addView(retry);
        offline.addView(content, new FrameLayout.LayoutParams(-1, -1));
        root.addView(offline, new FrameLayout.LayoutParams(-1, -1));
    }

    private void hideOffline() {
        if (offline == null) return;
        root.removeView(offline);
        offline = null;
    }

    private void exitVideoFullscreen() {
        if (fullscreenView == null) return;
        root.removeView(fullscreenView);
        fullscreenView = null;
        web.setVisibility(View.VISIBLE);
        root.requestApplyInsets();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        if (fullscreenCallback != null) fullscreenCallback.onCustomViewHidden();
        fullscreenCallback = null;
    }

    @Override public void onBackPressed() {
        handleAppBack();
    }

    private void finishBackNavigation() {
        if (Build.VERSION.SDK_INT < 33) {
            super.onBackPressed();
        } else if (!isTaskRoot() || !moveTaskToBack(false)) {
            finishAfterTransition();
        }
    }

    private void handleAppBack() {
        if (isFinishing() || isDestroyed() || backPending) return;
        if (fullscreenView != null) { exitVideoFullscreen(); return; }
        final WebView current = web;
        if (current == null || !isTrusted(Uri.parse(String.valueOf(current.getUrl())))) {
            finishBackNavigation(); return;
        }
        final long page = navigationToken;
        backPending = true;
        // One navigation owner for hardware Back and Android 13+ predictive Back.
        current.evaluateJavascript("(function(){try{var share=document.querySelector('.mc-share-overlay');"
            + "if(share&&typeof share.__closeShare==='function'){share.__closeShare();return true;}"
            + "if(typeof FEED_VIDEO_EXPANDED!=='undefined'"
            + "&&FEED_VIDEO_EXPANDED&&typeof closeExpandedFeedVideo==='function'){"
            + "closeExpandedFeedVideo();return true;}"
            + "if(document.querySelector('.post-photo-expanded-layer')"
            + "&&typeof closeExpandedPostPhoto==='function'){closeExpandedPostPhoto();return true;}"
            + "}catch(e){}return false;})()", result -> {
            backPending = false;
            if (isFinishing() || isDestroyed() || web != current || navigationToken != page) return;
            if ("true".equals(result)) return;
            if (current.canGoBack()) current.goBack();
            else finishBackNavigation();
        });
    }
    @Override protected void onPause() {
        foreground = false;
        if (adManager != null) adManager.pause();
        if (web != null) {
            web.onPause();
            // Persist the WebView cookie jar before the activity can be stopped or killed.
            // The server remains authoritative for session expiry and revocation.
            CookieManager.getInstance().flush();
        }
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
        if (returningFromLocationSettings) {
            returningFromLocationSettings = false;
            if (pendingGeoCallback != null) finishGeolocation(
                    hasLocationPermission() && isDeviceLocationOn());
        }
        foreground = true;
        requestNotificationPermissionOnce();
        if (trustedDocument) {
            signalNativeFcmToken();
            if (!notificationPromptInFlight && adManager != null) adManager.pageReady();
        }
        if (adManager != null) adManager.resume();
        if (ChhachhApplication.ready(this)) fetchNativeFcmToken();
    }
    @Override protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && systemBackCallback != null) {
            ModernBack.unregister(this, systemBackCallback);
            systemBackCallback = null;
        }
        foreground = false;
        trustedDocument = false;
        pendingChooserNonce = "";
        if (pendingGeoCallback != null) finishGeolocation(false);
        if (pendingPermission != null) {
            pendingPermission.deny();
            pendingPermission = null;
            pendingResources = null;
        }
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        clearUnusedCameraFiles(null);
        pendingChooserParams = null;
        if (web != null) {
            if (adManager != null) {
                adManager.destroy();
                adManager = null;
            } else root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}