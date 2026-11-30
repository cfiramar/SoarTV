package io.soartv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified SoarTV Liquid Glass setup activity for connecting dedicated TV Instagram / TikTok
 * (and future plugin) accounts, selecting couple or 3+ family group chats, and naming every member.
 *
 * <p><b>Why:</b> Solves every Android TV WebView friction point:
 * <ul>
 *   <li>Strict single-focus Liquid Glass styling matching {@code settings.webp} (ONLY the single
 *       focused pill renders pure white {@code #FFFFFF}; unfocused pills stay calm frosted glass).</li>
 *   <li>Zero-trap WebView sign-in: pressing {@code Back} or {@code Menu} ALWAYS opens SoarTV's
 *       native Liquid Glass control sheet above the webpage; opening an Instagram chat
 *       ({@code /direct/t/<id>/}) auto-detects the thread and prompts cleanly to connect it.</li>
 *   <li>Live Companion Remote Login Helper: pairs with {@link RemoteControlServer} ({@code /api/reels})
 *       so the user can type credentials, advance fields, view discovered chats, pick a group chat
 *       in 1 tap on their phone, and rename family members using their phone keyboard.</li>
 * </ul>
 */
public class ReelsConnectActivity extends Activity {
    public static final String EXTRA_AUTO_SOURCE = "io.soartv.REELS_AUTO_SOURCE";
    public static final String ACTION_LOGIN_HELPER_CMD = "io.soartv.REELS_LOGIN_HELPER_CMD";
    public static final String EXTRA_HELPER_ACTION = "action";
    public static final String EXTRA_HELPER_TEXT = "text";
    public static final String EXTRA_HELPER_SUBMIT = "submit";
    public static final String EXTRA_HELPER_SOURCE = "sourceId";
    public static final String EXTRA_HELPER_THREAD_ID = "threadId";
    public static final String EXTRA_HELPER_THREAD_TITLE = "threadTitle";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ReelsWebBridgeHost bridgeHost;
    private ReelsRepository repo;

    private FrameLayout root;
    private LinearLayout sourcesColumn;
    private LinearLayout sendersColumn;
    private TextView headerWatchPill;

    // Visible WebView Sign-In overlay + Zero-Trap SoarTV Control Sheet
    private FrameLayout webOverlay;
    private WebView loginWebView;
    private TextView webBannerText;
    private FrameLayout webMenuOverlay;
    private LinearLayout webMenuButtonsBox;
    private TextView webMenuTitle;
    private TextView webMenuSub;

    private ReelsSourcePlugin activeLoginPlugin;
    private String currentWebUrl = "";
    private String detectedOpenThreadId = "";
    private String lastPromptedThreadId = "";
    private String detectedSelfSenderId = "";
    private boolean detectedLoggedIn = false;
    private List<ReelsModels.ChatThreadInfo> discoveredThreads = Collections.emptyList();
    private boolean autoFetchTriggeredForSession = false;

    private final BroadcastReceiver loginHelperReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getStringExtra(EXTRA_HELPER_ACTION);
            if (action == null) return;
            handlePhoneHelperCommand(action, intent);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ReelsWebBridgeHost.ensureProcessWebViewDir();
        Ui.request4kDisplayMode(getWindow());
        Ui.init(this);
        repo = ReelsRepository.get(this);
        bridgeHost = new ReelsWebBridgeHost(this);

        buildUi();
        registerHelperReceiver();
        renderAll(true);

        String autoSource = getIntent().getStringExtra(EXTRA_AUTO_SOURCE);
        if (autoSource != null && !autoSource.isEmpty()) {
            ReelsSourcePlugin p = ReelsSourceRegistry.getDefault().find(autoSource);
            if (p != null && p.supportsChatBridge()) {
                openSignInOverlay(p);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(loginHelperReceiver);
        } catch (RuntimeException ignored) {
        }
        repo.clearLiveLoginState();
        if (loginWebView != null) {
            try {
                loginWebView.stopLoading();
                loginWebView.destroy();
            } catch (RuntimeException ignored) {
            }
            loginWebView = null;
        }
        if (bridgeHost != null) bridgeHost.destroy();
    }

    private void registerHelperReceiver() {
        IntentFilter filter = new IntentFilter(ACTION_LOGIN_HELPER_CMD);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(loginHelperReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(loginHelperReceiver, filter);
        }
    }

    @SuppressLint("JavascriptInterface")
    private void buildUi() {
        root = new FrameLayout(this);
        // Exact Twilight Aurora backdrop matching Settings & Smart-Home (memory/design_system.md)
        GradientDrawable aurora = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { 0xFF4A2370, 0xFF1E2246, 0xFF0C4072, 0xFF143C42 });
        root.setBackground(aurora);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(44), dp(30), dp(44), dp(28));
        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Clean Header Bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        shell.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        header.addView(titleWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(this);
        title.setText(Ui.tr("Reels Accounts & Family Chats"));
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleWrap.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(Ui.tr("Connect your TV Instagram / TikTok chat, then use the Phone Remote's Reels tab to sign in and pick chats effortlessly."));
        subtitle.setTextColor(0xFFD1D1D6);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        subtitle.setPadding(0, dp(4), dp(20), 0);
        titleWrap.addView(subtitle);

        headerWatchPill = makeGlassPill(Ui.tr("Open Reels Feed"), () -> {
            startActivity(new Intent(this, ReelsPlayerActivity.class));
            finish();
        });
        header.addView(headerWatchPill);

        // Two-Panel Liquid Glass Split (matches settings.webp 48% / 52% clean glass panels)
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = dp(20);
        shell.addView(body, bodyLp);

        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setBackground(glassPanelDrawable(0x18FFFFFF, 0x29FFFFFF, dp(24)));
        leftScroll.setPadding(dp(22), dp(20), dp(22), dp(20));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.54f);
        leftLp.rightMargin = dp(18);
        body.addView(leftScroll, leftLp);

        sourcesColumn = new LinearLayout(this);
        sourcesColumn.setOrientation(LinearLayout.VERTICAL);
        leftScroll.addView(sourcesColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView rightScroll = new ScrollView(this);
        rightScroll.setBackground(glassPanelDrawable(0x11FFFFFF, 0x21FFFFFF, dp(24)));
        rightScroll.setPadding(dp(22), dp(20), dp(22), dp(20));
        body.addView(rightScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.46f));

        sendersColumn = new LinearLayout(this);
        sendersColumn.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(sendersColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Full-Screen WebView Sign-In Overlay (Zero-Trap: Back ALWAYS opens SoarTV Control Sheet!)
        webOverlay = new FrameLayout(this);
        webOverlay.setBackgroundColor(0xFF0E1222);
        webOverlay.setVisibility(View.GONE);
        root.addView(webOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout webShell = new LinearLayout(this);
        webShell.setOrientation(LinearLayout.VERTICAL);
        webOverlay.addView(webShell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Non-focusable info banner at top (controls live cleanly in Back-key SoarTV Sheet & Phone Remote!)
        LinearLayout webTop = new LinearLayout(this);
        webTop.setOrientation(LinearLayout.HORIZONTAL);
        webTop.setGravity(Gravity.CENTER_VERTICAL);
        webTop.setPadding(dp(24), dp(12), dp(24), dp(12));
        webTop.setBackgroundColor(0xFF14192E);
        webShell.addView(webTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webBannerText = new TextView(this);
        webBannerText.setTextColor(Color.WHITE);
        webBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        webBannerText.setTypeface(Typeface.DEFAULT_BOLD);
        webTop.addView(webBannerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView backHintPill = new TextView(this);
        backHintPill.setText(Ui.tr("Press Back for TV Options  |  Use Phone Remote to Type & Pick Chat"));
        backHintPill.setTextColor(0xFF93C5FD);
        backHintPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        webTop.addView(backHintPill);

        loginWebView = new WebView(this);
        ReelsWebBridgeHost.configureWebView(loginWebView);
        loginWebView.addJavascriptInterface(new LoginWebJsReceiver(), "SoarTvBridge");
        loginWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                onLoginWebLocationChanged(url);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                onLoginWebLocationChanged(url);
            }
        });
        webShell.addView(loginWebView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Native SoarTV Liquid Glass Action Sheet ABOVE the WebView (takes full D-Pad focus!)
        webMenuOverlay = new FrameLayout(this);
        webMenuOverlay.setBackgroundColor(0xD80A0E1C);
        webMenuOverlay.setVisibility(View.GONE);
        webOverlay.addView(webMenuOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout menuCard = new LinearLayout(this);
        menuCard.setOrientation(LinearLayout.VERTICAL);
        menuCard.setBackground(glassPanelDrawable(0x22FFFFFF, 0x42FFFFFF, dp(26)));
        menuCard.setPadding(dp(34), dp(28), dp(34), dp(28));
        webMenuOverlay.addView(menuCard, new FrameLayout.LayoutParams(
                dp(580), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        webMenuTitle = new TextView(this);
        webMenuTitle.setTextColor(Color.WHITE);
        webMenuTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        webMenuTitle.setTypeface(Typeface.DEFAULT_BOLD);
        menuCard.addView(webMenuTitle);

        webMenuSub = new TextView(this);
        webMenuSub.setTextColor(0xFFD1D1D6);
        webMenuSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        webMenuSub.setPadding(0, dp(6), 0, dp(18));
        menuCard.addView(webMenuSub);

        webMenuButtonsBox = new LinearLayout(this);
        webMenuButtonsBox.setOrientation(LinearLayout.VERTICAL);
        menuCard.addView(webMenuButtonsBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private void renderAll(boolean requestInitialFocus) {
        View firstFocus = renderSourcesColumn();
        renderSendersColumn();
        headerWatchPill.setVisibility(repo.getConnectedSourceIds().isEmpty() ? View.GONE : View.VISIBLE);
        if (requestInitialFocus && firstFocus != null) {
            firstFocus.requestFocus();
        }
    }

    private View renderSourcesColumn() {
        sourcesColumn.removeAllViews();
        addSectionLabel(sourcesColumn, Ui.tr("SOCIAL CHAT PLUGINS"));

        Map<String, ReelsModels.SourceWatermark> watermarks = repo.loadWatermarks();
        View firstFocusable = null;

        for (final ReelsSourcePlugin plugin : ReelsSourceRegistry.getDefault().chatPlugins()) {
            ReelsModels.SourceWatermark wm = watermarks.get(plugin.sourceId());
            boolean connected = wm != null && wm.isConfigured();

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(glassPanelDrawable(0x12FFFFFF, connected ? 0x4D34D399 : 0x22FFFFFF, dp(20)));
            card.setPadding(dp(18), dp(16), dp(18), dp(16));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = dp(14);
            sourcesColumn.addView(card, cLp);

            LinearLayout rowTop = new LinearLayout(this);
            rowTop.setOrientation(LinearLayout.HORIZONTAL);
            rowTop.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(rowTop);

            ImageView icon = makeSymbolView(plugin.iconName(), Color.WHITE);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(22), dp(22));
            icLp.rightMargin = dp(12);
            rowTop.addView(icon, icLp);

            TextView name = new TextView(this);
            name.setText(plugin.displayName());
            name.setTextColor(Color.WHITE);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            rowTop.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // 7dp semantic status dot + concise label (strict design_system.md match)
            View dot = new View(this);
            GradientDrawable dotDrawable = new GradientDrawable();
            dotDrawable.setShape(GradientDrawable.OVAL);
            dotDrawable.setColor(connected ? 0xFF34D399 : 0xFFFBBF24);
            dot.setBackground(dotDrawable);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(8), dp(8));
            dLp.rightMargin = dp(8);
            rowTop.addView(dot, dLp);

            TextView status = new TextView(this);
            status.setText(connected
                    ? (wm.threadTitle.isEmpty() ? Ui.tr("Connected") : wm.threadTitle)
                    : Ui.tr("Not Connected"));
            status.setTextColor(connected ? 0xFF34D399 : 0xFFFBBF24);
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            status.setTypeface(Typeface.DEFAULT_BOLD);
            rowTop.addView(status);

            TextView hint = new TextView(this);
            hint.setText(connected
                    ? Ui.tr("Ready for full-screen feed & eye-emoji Done Watching reactions.")
                    : plugin.accountCreationHint());
            hint.setTextColor(0xFFC7C7CC);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            hint.setPadding(0, dp(8), 0, dp(14));
            card.addView(hint);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            card.addView(actions);

            TextView signInPill = makeGlassPill(
                    connected ? Ui.tr("Re-Sign In") : Ui.tr("Connect & Pick Chat"),
                    () -> openSignInOverlay(plugin));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.rightMargin = dp(10);
            actions.addView(signInPill, pLp);
            if (firstFocusable == null) firstFocusable = signInPill;

            if (connected) {
                TextView changePill = makeGlassPill(Ui.tr("Change Chat"), () -> pickChatViaBridgeHost(plugin));
                actions.addView(changePill, pLp);

                TextView discPill = makeGlassPill(Ui.tr("Disconnect"), () -> {
                    repo.disconnectSource(plugin.sourceId());
                    Toast.makeText(this, plugin.displayName() + " disconnected", Toast.LENGTH_SHORT).show();
                    renderAll(true);
                });
                actions.addView(discPill);
            }
        }

        // Compact phone-assisted tip box below plugins
        LinearLayout tip = new LinearLayout(this);
        tip.setOrientation(LinearLayout.VERTICAL);
        tip.setBackground(glassPanelDrawable(0x102563EB, 0x3360A5FA, dp(16)));
        tip.setPadding(dp(16), dp(13), dp(16), dp(13));
        sourcesColumn.addView(tip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tipTitle = new TextView(this);
        tipTitle.setText(Ui.tr("Tip: Faster Sign-In With Phone Remote"));
        tipTitle.setTextColor(Color.WHITE);
        tipTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tipTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tip.addView(tipTitle);

        TextView tipBody = new TextView(this);
        tipBody.setText(Ui.tr("Open the Reels tab in SoarTV Remote on your phone while signing in: you can type usernames/passwords directly into the TV, tap 'Use Current Chat', or pick your group chat straight from your phone."));
        tipBody.setTextColor(0xFFD1D1D6);
        tipBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tipBody.setPadding(0, dp(4), 0, 0);
        tip.addView(tipBody);

        return firstFocusable;
    }

    private void renderSendersColumn() {
        sendersColumn.removeAllViews();
        addSectionLabel(sendersColumn, Ui.tr("FAMILY & GROUP MEMBER NAMES"));

        TextView desc = new TextView(this);
        desc.setText(Ui.tr("Give each account a friendly name to display in the corner of every video (also editable from your Phone Remote)."));
        desc.setTextColor(0xFFD1D1D6);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        desc.setPadding(0, 0, 0, dp(14));
        sendersColumn.addView(desc);

        Map<String, ReelsModels.SenderAlias> aliases = repo.loadSenderAliases();
        if (aliases.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(Ui.tr("Group members appear automatically once you pick an Instagram or TikTok chat."));
            empty.setTextColor(0xFF9CA3AF);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            sendersColumn.addView(empty);
            return;
        }

        for (final ReelsModels.SenderAlias alias : aliases.values()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(glassPanelDrawable(0x14FFFFFF, 0x24FFFFFF, dp(16)));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setFocusable(true);
            row.setClickable(true);

            ImageView icon = makeSymbolView(
                    ReelsSourceRegistry.getDefault().iconNameFor(alias.sourceId), Color.WHITE);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            icLp.rightMargin = dp(10);
            row.addView(icon, icLp);

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nameTv = new TextView(this);
            nameTv.setText(alias.effectiveName());
            nameTv.setTextColor(Color.WHITE);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            textCol.addView(nameTv);

            TextView subTv = new TextView(this);
            subTv.setText(ReelsSourceRegistry.getDefault().displayNameFor(alias.sourceId)
                    + (alias.rawUsername.isEmpty() ? "" : (" · @" + alias.rawUsername)));
            subTv.setTextColor(0xFFB0B8C8);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            textCol.addView(subTv);

            TextView editHint = new TextView(this);
            editHint.setText(Ui.tr("Rename"));
            editHint.setTextColor(0xFF93C5FD);
            editHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            editHint.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(editHint);

            row.setOnFocusChangeListener((v, hasFocus) -> {
                v.setBackground(glassPanelDrawable(
                        hasFocus ? 0xFFFFFFFF : 0x14FFFFFF,
                        hasFocus ? 0xFFFFFFFF : 0x24FFFFFF,
                        dp(16)));
                v.animate().scaleX(hasFocus ? 1.02f : 1.0f).scaleY(hasFocus ? 1.02f : 1.0f).setDuration(120).start();
                nameTv.setTextColor(hasFocus ? 0xFF121622 : Color.WHITE);
                subTv.setTextColor(hasFocus ? 0xFF475569 : 0xFFB0B8C8);
                editHint.setTextColor(hasFocus ? 0xFF2563EB : 0xFF93C5FD);
                icon.setColorFilter(hasFocus ? 0xFF121622 : Color.WHITE);
            });
            row.setOnClickListener(v -> promptRenameSender(alias));

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(10);
            sendersColumn.addView(row, rLp);
        }
    }

    // MARK: - Zero-Trap WebView Sign-In & Auto Chat Detection

    private void openSignInOverlay(ReelsSourcePlugin plugin) {
        activeLoginPlugin = plugin;
        currentWebUrl = plugin.loginUrl();
        detectedOpenThreadId = "";
        lastPromptedThreadId = "";
        detectedSelfSenderId = "";
        detectedLoggedIn = false;
        discoveredThreads = Collections.emptyList();
        autoFetchTriggeredForSession = false;

        webBannerText.setText(plugin.displayName() + " — " + Ui.tr("Sign In"));
        webMenuOverlay.setVisibility(View.GONE);
        webOverlay.setVisibility(View.VISIBLE);
        publishLiveLoginState();

        // Check if already signed in via cookies: jump straight to inbox instead of login page!
        String startUrl = hasSessionCookiesFor(plugin) ? plugin.inboxUrl() : plugin.loginUrl();
        loginWebView.loadUrl(startUrl);
        loginWebView.requestFocus();
    }

    private void closeSignInOverlay() {
        webMenuOverlay.setVisibility(View.GONE);
        webOverlay.setVisibility(View.GONE);
        activeLoginPlugin = null;
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {
        }
        repo.clearLiveLoginState();
        renderAll(true);
    }

    private boolean hasSessionCookiesFor(ReelsSourcePlugin plugin) {
        try {
            String cookies = CookieManager.getInstance().getCookie(plugin.inboxUrl());
            if (cookies == null) return false;
            if (ReelsSourceRegistry.SOURCE_INSTAGRAM.equals(plugin.sourceId())) {
                return cookies.contains("ds_user_id=");
            }
            if (ReelsSourceRegistry.SOURCE_TIKTOK.equals(plugin.sourceId())) {
                return cookies.contains("sessionid=") || cookies.contains("sid_tt=");
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private void onLoginWebLocationChanged(String url) {
        if (activeLoginPlugin == null || url == null) return;
        currentWebUrl = url;
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {
        }
        boolean nowLoggedIn = hasSessionCookiesFor(activeLoginPlugin);
        detectedLoggedIn = nowLoggedIn;

        if (ReelsSourceRegistry.SOURCE_INSTAGRAM.equals(activeLoginPlugin.sourceId())) {
            String tid = ReelsFeedEngine.extractInstagramThreadIdFromUrl(url);
            if (!tid.isEmpty()) {
                detectedOpenThreadId = tid;
                webBannerText.setText(Ui.tr("Instagram Chat Detected! Press Back or use Phone Remote to connect it."));
                publishLiveLoginState();
                // Automatically prompt the user cleanly on SoarTV the first time they enter a chat!
                if (!tid.equals(lastPromptedThreadId) && webMenuOverlay.getVisibility() != View.VISIBLE) {
                    lastPromptedThreadId = tid;
                    fetchThreadsOnLoginWebView(false);
                    mainHandler.postDelayed(() -> {
                        if (activeLoginPlugin != null && webOverlay.getVisibility() == View.VISIBLE
                                && tid.equals(detectedOpenThreadId)) {
                            showWebControlSheet();
                        }
                    }, 500L);
                }
                return;
            }
        }

        if (nowLoggedIn) {
            webBannerText.setText(activeLoginPlugin.displayName() + " — " + Ui.tr("Signed In! Open your chat or press Back to pick from list."));
            if (!autoFetchTriggeredForSession) {
                autoFetchTriggeredForSession = true;
                mainHandler.postDelayed(() -> fetchThreadsOnLoginWebView(false), 1200L);
            }
        } else {
            webBannerText.setText(activeLoginPlugin.displayName() + " — " + Ui.tr("Sign In (use Phone Remote Reels tab to type easily)"));
        }
        publishLiveLoginState();
    }

    /** Opens the native SoarTV Liquid Glass Control Sheet ABOVE the WebView so TV D-pad always controls SoarTV. */
    private void showWebControlSheet() {
        if (activeLoginPlugin == null) return;
        final ReelsSourcePlugin plugin = activeLoginPlugin;
        webMenuButtonsBox.removeAllViews();

        boolean hasOpenChat = !detectedOpenThreadId.isEmpty();
        webMenuTitle.setText(hasOpenChat
                ? Ui.tr("Connect This Chat to SoarTV?")
                : (plugin.displayName() + " — " + Ui.tr("SoarTV Controls")));
        webMenuSub.setText(hasOpenChat
                ? Ui.tr("You opened a chat inside Instagram. Select 'Use Current Open Chat' below to connect it immediately.")
                : Ui.tr("Pick a chat once signed in, jump to Inbox, or return to the webpage."));

        View firstBtn = null;

        if (hasOpenChat) {
            TextView useOpen = makeSheetMenuItem(
                    Ui.tr("Use Current Open Chat"),
                    Ui.tr("Save this chat directly to SoarTV Reels"),
                    () -> connectDetectedOpenChat(plugin, detectedOpenThreadId));
            webMenuButtonsBox.addView(useOpen, sheetBtnLp());
            firstBtn = useOpen;
        }

        if (!discoveredThreads.isEmpty()) {
            for (final ReelsModels.ChatThreadInfo t : discoveredThreads) {
                TextView tBtn = makeSheetMenuItem(
                        (t.isGroup ? "[Group] " : "[Chat] ") + t.title,
                        Ui.tr("Connect this ") + plugin.displayName() + Ui.tr(" chat"),
                        () -> bindChatThread(plugin, t.threadId, t.title, detectedSelfSenderId, t.participants));
                webMenuButtonsBox.addView(tBtn, sheetBtnLp());
                if (firstBtn == null) firstBtn = tBtn;
            }
        }

        TextView pickAll = makeSheetMenuItem(
                Ui.tr("Load / Refresh All Chats"),
                Ui.tr("Fetch your group & 1-on-1 chats from ") + plugin.displayName(),
                () -> {
                    webMenuOverlay.setVisibility(View.GONE);
                    fetchThreadsOnLoginWebView(true);
                });
        webMenuButtonsBox.addView(pickAll, sheetBtnLp());
        if (firstBtn == null) firstBtn = pickAll;

        TextView openInbox = makeSheetMenuItem(
                Ui.tr("Go to ") + plugin.displayName() + Ui.tr(" Inbox"),
                Ui.tr("Open your messages list in the browser"),
                () -> {
                    webMenuOverlay.setVisibility(View.GONE);
                    loginWebView.loadUrl(plugin.inboxUrl());
                    loginWebView.requestFocus();
                });
        webMenuButtonsBox.addView(openInbox, sheetBtnLp());

        TextView keepBrowsing = makeSheetMenuItem(
                Ui.tr("Return to Webpage"),
                Ui.tr("Continue interacting with ") + plugin.displayName(),
                () -> {
                    webMenuOverlay.setVisibility(View.GONE);
                    loginWebView.requestFocus();
                });
        webMenuButtonsBox.addView(keepBrowsing, sheetBtnLp());

        TextView closeBtn = makeSheetMenuItem(
                Ui.tr("Close Sign-In"),
                Ui.tr("Return to Reels Accounts setup screen"),
                this::closeSignInOverlay);
        webMenuButtonsBox.addView(closeBtn, sheetBtnLp());

        webMenuOverlay.setVisibility(View.VISIBLE);
        if (firstBtn != null) {
            final View focusTarget = firstBtn;
            mainHandler.post(focusTarget::requestFocus);
        }
    }

    private void connectDetectedOpenChat(ReelsSourcePlugin plugin, String threadId) {
        if (threadId == null || threadId.isEmpty()) return;
        for (ReelsModels.ChatThreadInfo t : discoveredThreads) {
            if (threadId.equals(t.threadId)) {
                bindChatThread(plugin, t.threadId, t.title, detectedSelfSenderId, t.participants);
                return;
            }
        }
        // Fallback: save immediately by detected URL thread ID even if inbox metadata is still loading
        String title = plugin.displayName() + " Chat";
        bindChatThread(plugin, threadId, title, detectedSelfSenderId, Collections.<ReelsModels.SenderAlias>emptyList());
    }

    private void bindChatThread(
            ReelsSourcePlugin plugin,
            String threadId,
            String title,
            String selfSenderId,
            List<ReelsModels.SenderAlias> participants) {
        if (plugin == null || threadId == null || threadId.isEmpty()) return;
        Map<String, ReelsModels.SourceWatermark> existing = repo.loadWatermarks();
        ReelsModels.SourceWatermark prev = existing.get(plugin.sourceId());
        String keepMsgId = (prev != null && threadId.equals(prev.threadId)) ? prev.lastWatchedMessageId : "";
        long keepTs = (prev != null && threadId.equals(prev.threadId)) ? prev.lastWatchedSentAtMs : 0L;
        repo.saveWatermark(new ReelsModels.SourceWatermark(
                plugin.sourceId(), threadId, title, selfSenderId == null ? "" : selfSenderId, keepMsgId, keepTs, ""));
        if (participants != null && !participants.isEmpty()) {
            repo.discoverSenders(participants);
        }
        Toast.makeText(this, Ui.tr("Connected ") + plugin.displayName() + ": " + title, Toast.LENGTH_SHORT).show();
        closeSignInOverlay();
    }

    private void fetchThreadsOnLoginWebView(boolean openSheetWhenDone) {
        if (activeLoginPlugin == null || loginWebView == null) return;
        final ReelsSourcePlugin plugin = activeLoginPlugin;
        String script = loadAssetUtf8(plugin.bridgeAssetPath());
        String bridgeVar = ReelsSourceRegistry.SOURCE_INSTAGRAM.equals(plugin.sourceId())
                ? "__SoarTvIgBridge" : "__SoarTvTtBridge";
        String cbTag = openSheetWhenDone ? "list_and_show" : "list_silent";
        String js = script + "\n"
                + "try { if (window." + bridgeVar + " && window." + bridgeVar + ".listThreads) {"
                + "  window." + bridgeVar + ".listThreads('" + cbTag + "');"
                + "} else { window.SoarTvBridge.onBridgeResult('" + cbTag + "', '{\"ok\":false,\"error\":\"bridge_not_ready\"}'); }"
                + "} catch (e) { window.SoarTvBridge.onBridgeResult('" + cbTag + "', JSON.stringify({ok:false,error:String(e)})); }";
        loginWebView.evaluateJavascript(js, null);
    }

    private final class LoginWebJsReceiver {
        @JavascriptInterface
        public void onBridgeResult(final String callbackId, final String payloadJson) {
            mainHandler.post(() -> {
                if (activeLoginPlugin == null) return;
                try {
                    Map<String, Object> env = CloudVaultCrypto.JsonCodec.parseJsonObject(payloadJson);
                    boolean ok = CloudVaultCrypto.JsonCodec.optBoolean(env, "ok", false);
                    String err = CloudVaultCrypto.JsonCodec.optString(env, "error", "");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> data = (env.get("data") instanceof Map)
                            ? (Map<String, Object>) env.get("data") : null;
                    if (ok && data != null) {
                        detectedSelfSenderId = CloudVaultCrypto.JsonCodec.optString(data, "self_sender_id", detectedSelfSenderId);
                        discoveredThreads = parseThreads(activeLoginPlugin, data);
                        detectedLoggedIn = true;
                        publishLiveLoginState();
                        if ("list_and_show".equals(callbackId)) {
                            if (discoveredThreads.isEmpty() && detectedOpenThreadId.isEmpty()) {
                                Toast.makeText(ReelsConnectActivity.this,
                                        Ui.tr("No chats loaded yet — open your chat on screen or sign in first."),
                                        Toast.LENGTH_LONG).show();
                            }
                            showWebControlSheet();
                        }
                    } else if ("list_and_show".equals(callbackId)) {
                        Toast.makeText(ReelsConnectActivity.this,
                                activeLoginPlugin.displayName() + ": " + (err.isEmpty() ? Ui.tr("Sign in first") : err),
                                Toast.LENGTH_LONG).show();
                        showWebControlSheet();
                    }
                } catch (RuntimeException ignored) {
                }
            });
        }
    }

    // MARK: - Live Companion Remote Login Helper (Phone -> TV WebView)

    private void handlePhoneHelperCommand(String action, Intent intent) {
        if ("login_open".equals(action)) {
            String src = intent.getStringExtra(EXTRA_HELPER_SOURCE);
            ReelsSourcePlugin p = ReelsSourceRegistry.getDefault().find(src);
            if (p != null && p.supportsChatBridge()) openSignInOverlay(p);
            return;
        }
        if ("login_select_thread".equals(action)) {
            String src = intent.getStringExtra(EXTRA_HELPER_SOURCE);
            String tid = intent.getStringExtra(EXTRA_HELPER_THREAD_ID);
            String ttitle = intent.getStringExtra(EXTRA_HELPER_THREAD_TITLE);
            ReelsSourcePlugin p = ReelsSourceRegistry.getDefault().find(src);
            if (p != null && tid != null && !tid.isEmpty()) {
                for (ReelsModels.ChatThreadInfo t : discoveredThreads) {
                    if (tid.equals(t.threadId)) {
                        bindChatThread(p, t.threadId, t.title, detectedSelfSenderId, t.participants);
                        return;
                    }
                }
                bindChatThread(p, tid, (ttitle == null || ttitle.isEmpty()) ? (p.displayName() + " Chat") : ttitle,
                        detectedSelfSenderId, Collections.<ReelsModels.SenderAlias>emptyList());
            }
            return;
        }
        if (webOverlay.getVisibility() != View.VISIBLE || loginWebView == null) return;

        if ("login_type".equals(action)) {
            String text = intent.getStringExtra(EXTRA_HELPER_TEXT);
            boolean submit = intent.getBooleanExtra(EXTRA_HELPER_SUBMIT, false);
            injectTextIntoWebViewInput(text == null ? "" : text, submit);
        } else if ("login_next_field".equals(action)) {
            focusNextWebViewInput();
        } else if ("login_submit".equals(action)) {
            submitActiveWebViewForm();
        } else if ("login_open_inbox".equals(action) && activeLoginPlugin != null) {
            webMenuOverlay.setVisibility(View.GONE);
            loginWebView.loadUrl(activeLoginPlugin.inboxUrl());
        } else if ("login_fetch_threads".equals(action)) {
            fetchThreadsOnLoginWebView(false);
        } else if ("login_pick_current".equals(action) && activeLoginPlugin != null) {
            if (!detectedOpenThreadId.isEmpty()) {
                connectDetectedOpenChat(activeLoginPlugin, detectedOpenThreadId);
            } else {
                showWebControlSheet();
            }
        } else if ("login_close".equals(action)) {
            closeSignInOverlay();
        }
    }

    /** Injects text from the Phone Remote directly into Instagram/TikTok React input fields without storing it. */
    private void injectTextIntoWebViewInput(String text, boolean submitAfter) {
        String escaped = jsString(text);
        String js = "(function(){"
                + "var el = document.activeElement;"
                + "var isEditable = el && (el.tagName==='INPUT' || el.tagName==='TEXTAREA' || el.isContentEditable);"
                + "if (!isEditable) {"
                + "  var inputs = Array.prototype.slice.call(document.querySelectorAll('input:not([type=hidden]):not([type=checkbox]):not([type=submit]), textarea'));"
                + "  for (var i=0;i<inputs.length;i++){ if (inputs[i].offsetParent !== null && !inputs[i].value) { el = inputs[i]; break; } }"
                + "  if (!el && inputs.length > 0) el = inputs[0];"
                + "}"
                + "if (!el) return;"
                + "el.focus();"
                + "if (el.tagName==='INPUT' || el.tagName==='TEXTAREA') {"
                + "  var proto = el.tagName==='TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;"
                + "  var desc = Object.getOwnPropertyDescriptor(proto, 'value');"
                + "  if (desc && desc.set) desc.set.call(el, " + escaped + "); else el.value = " + escaped + ";"
                + "  el.dispatchEvent(new Event('input', {bubbles:true}));"
                + "  el.dispatchEvent(new Event('change', {bubbles:true}));"
                + "} else if (el.isContentEditable) {"
                + "  el.textContent = " + escaped + ";"
                + "  el.dispatchEvent(new Event('input', {bubbles:true}));"
                + "}"
                + (submitAfter
                    ? "setTimeout(function(){ var btn = document.querySelector('button[type=submit], form button:not([disabled])'); if (btn) btn.click(); }, 180);"
                    : "")
                + "})();";
        loginWebView.evaluateJavascript(js, null);
    }

    private void focusNextWebViewInput() {
        String js = "(function(){"
                + "var inputs = Array.prototype.slice.call(document.querySelectorAll('input:not([type=hidden]):not([type=checkbox]):not([type=submit]), textarea')).filter(function(x){ return x.offsetParent !== null; });"
                + "if (!inputs.length) return;"
                + "var idx = inputs.indexOf(document.activeElement);"
                + "var next = inputs[(idx + 1) % inputs.length];"
                + "next.focus(); next.click();"
                + "})();";
        loginWebView.evaluateJavascript(js, null);
    }

    private void submitActiveWebViewForm() {
        String js = "(function(){"
                + "var btn = document.querySelector('button[type=submit]:not([disabled]), form button[type=submit], button[data-e2e=\"login-button\"]');"
                + "if (btn) { btn.click(); return; }"
                + "var el = document.activeElement;"
                + "if (el && el.form && el.form.requestSubmit) { el.form.requestSubmit(); return; }"
                + "if (el) el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));"
                + "})();";
        loginWebView.evaluateJavascript(js, null);
    }

    private void publishLiveLoginState() {
        Map<String, Object> st = new LinkedHashMap<>();
        boolean active = activeLoginPlugin != null && webOverlay.getVisibility() == View.VISIBLE;
        st.put("active", active);
        st.put("sourceId", activeLoginPlugin != null ? activeLoginPlugin.sourceId() : "");
        st.put("sourceName", activeLoginPlugin != null ? activeLoginPlugin.displayName() : "");
        st.put("loggedIn", detectedLoggedIn);
        st.put("detectedThreadId", detectedOpenThreadId);
        st.put("updatedAtMs", System.currentTimeMillis());
        List<Object> tList = new ArrayList<>();
        for (ReelsModels.ChatThreadInfo t : discoveredThreads) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sourceId", t.sourceId);
            m.put("threadId", t.threadId);
            m.put("title", t.title);
            m.put("isGroup", t.isGroup);
            tList.add(m);
        }
        st.put("threads", tList);
        repo.saveLiveLoginStateJson(CloudVaultCrypto.JsonCodec.toJsonObjectString(st));
    }

    private void pickChatViaBridgeHost(final ReelsSourcePlugin plugin) {
        Toast.makeText(this, Ui.tr("Loading chats from ") + plugin.displayName() + "...", Toast.LENGTH_SHORT).show();
        bridgeHost.listThreads(plugin, (ok, data, err) -> {
            if (!ok || data == null) {
                Toast.makeText(this, plugin.displayName() + ": " + Ui.tr("Opening sign-in..."), Toast.LENGTH_SHORT).show();
                openSignInOverlay(plugin);
                return;
            }
            String selfId = CloudVaultCrypto.JsonCodec.optString(data, "self_sender_id", "");
            final List<ReelsModels.ChatThreadInfo> threads = parseThreads(plugin, data);
            if (threads.isEmpty()) {
                openSignInOverlay(plugin);
                return;
            }
            CharSequence[] labels = new CharSequence[threads.size()];
            for (int i = 0; i < threads.size(); i++) {
                ReelsModels.ChatThreadInfo t = threads.get(i);
                labels[i] = (t.isGroup ? "[Group] " : "[Chat] ") + t.title;
            }
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(plugin.displayName() + " — " + Ui.tr("Choose Group or Chat"))
                    .setItems(labels, (d, which) -> {
                        ReelsModels.ChatThreadInfo chosen = threads.get(which);
                        bindChatThread(plugin, chosen.threadId, chosen.title, selfId, chosen.participants);
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
        });
    }

    @SuppressWarnings("unchecked")
    private static List<ReelsModels.ChatThreadInfo> parseThreads(ReelsSourcePlugin plugin, Map<String, Object> data) {
        List<ReelsModels.ChatThreadInfo> threads = new ArrayList<>();
        Object rawThreads = data.get("threads");
        if (!(rawThreads instanceof List)) return threads;
        for (Object o : (List<?>) rawThreads) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            String tid = CloudVaultCrypto.JsonCodec.optString(m, "thread_id", "");
            if (tid.isEmpty()) continue;
            String title = CloudVaultCrypto.JsonCodec.optString(m, "title", plugin.displayName() + " Chat");
            boolean isGroup = CloudVaultCrypto.JsonCodec.optBoolean(m, "is_group", false);
            List<ReelsModels.SenderAlias> parts = new ArrayList<>();
            Object rawParts = m.get("participants");
            if (rawParts instanceof List) {
                for (Object po : (List<?>) rawParts) {
                    if (!(po instanceof Map)) continue;
                    Map<String, Object> pm = (Map<String, Object>) po;
                    parts.add(new ReelsModels.SenderAlias(
                            plugin.sourceId(),
                            CloudVaultCrypto.JsonCodec.optString(pm, "sender_id", ""),
                            CloudVaultCrypto.JsonCodec.optString(pm, "raw_username", ""),
                            CloudVaultCrypto.JsonCodec.optString(pm, "display_name", ""),
                            0));
                }
            }
            threads.add(new ReelsModels.ChatThreadInfo(plugin.sourceId(), tid, title, isGroup, parts));
        }
        return threads;
    }

    private void promptRenameSender(final ReelsModels.SenderAlias alias) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(alias.effectiveName());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Ui.tr("Name Account") + " (" + ReelsSourceRegistry.getDefault().displayNameFor(alias.sourceId) + ")")
                .setView(input)
                .setPositiveButton(Ui.tr("Save"), (d, w) -> {
                    String next = input.getText().toString().trim();
                    if (!next.isEmpty()) {
                        repo.saveSenderAlias(alias.sourceId, alias.senderId, alias.rawUsername, next);
                        renderSendersColumn();
                    }
                })
                .setNegativeButton(Ui.tr("Cancel"), null)
                .show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (webOverlay.getVisibility() == View.VISIBLE) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                    if (webMenuOverlay.getVisibility() == View.VISIBLE) {
                        // Pressing Back while SoarTV sheet is already open closes Sign-In cleanly
                        closeSignInOverlay();
                    } else {
                        // Pressing Back from inside Instagram/TikTok ALWAYS hands focus to SoarTV Control Sheet!
                        showWebControlSheet();
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // MARK: - Strict Single-Focus Liquid Glass Widgets (Zero Android Button Chrome)

    private TextView makeGlassPill(String label, final Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(18), dp(10), dp(18), dp(10));
        tv.setFocusable(true);
        tv.setClickable(true);
        applyGlassPillStyle(tv, false);
        tv.setOnFocusChangeListener((v, hasFocus) -> {
            applyGlassPillStyle(tv, hasFocus);
            v.animate().scaleX(hasFocus ? 1.04f : 1.0f).scaleY(hasFocus ? 1.04f : 1.0f).setDuration(120).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private void applyGlassPillStyle(TextView tv, boolean focused) {
        tv.setBackground(glassPanelDrawable(
                focused ? 0xFFFFFFFF : 0x1AFFFFFF,
                focused ? 0xFFFFFFFF : 0x33FFFFFF,
                dp(20)));
        tv.setTextColor(focused ? 0xFF121622 : Color.WHITE);
    }

    private TextView makeSheetMenuItem(String title, String sub, final Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(title + "\n" + sub);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(18), dp(12), dp(18), dp(12));
        tv.setFocusable(true);
        tv.setClickable(true);
        applyGlassPillStyle(tv, false);
        tv.setOnFocusChangeListener((v, hasFocus) -> {
            applyGlassPillStyle(tv, hasFocus);
            v.animate().scaleX(hasFocus ? 1.02f : 1.0f).scaleY(hasFocus ? 1.02f : 1.0f).setDuration(110).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private LinearLayout.LayoutParams sheetBtnLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private void addSectionLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0x78FFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.08f);
        tv.setPadding(0, 0, 0, dp(12));
        parent.addView(tv);
    }

    private ImageView makeSymbolView(String iconName, int tint) {
        ImageView iv = new ImageView(this);
        Bitmap bmp = Symbols.get(this, iconName);
        if (bmp != null) {
            iv.setImageBitmap(bmp);
            iv.setColorFilter(tint);
        }
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    private GradientDrawable glassPanelDrawable(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private String loadAssetUtf8(String path) {
        if (path == null || path.isEmpty()) return "";
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = in.read(tmp)) != -1) buf.write(tmp, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static String jsString(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
