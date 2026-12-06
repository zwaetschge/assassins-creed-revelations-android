package ch.plum.acrrecomp;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-screen Nexus Mods Hub &amp; Direct Downloader dialog for Assassin's Creed: Revelations,
 * ported from the established Skyrim SE64 Android Mod Manager.
 *
 * <p>Provides three integrated modes:
 * <ol>
 *   <li><b>Discover:</b> Browse trending/latest Assassin's Creed: Revelations mods on Nexus Mods,
 *       Trending, Updated, New feeds + direct Mod-ID / URL / text lookup.</li>
 *   <li><b>Nexus Browser (WebView):</b> Works for 100% of Free &amp; Premium accounts with zero API key;
 *       automatically catches Slow/Manual downloads and {@code nxm://} links and installs them directly.</li>
 *   <li><b>API Key:</b> Optional personal Nexus API key for 1-tap Premium CDN downloads &amp; live feeds.</li>
 * </ol>
 */
final class AcbNexusModsDialog {

    interface DownloadCompleteCallback {
        void onFileDownloaded(File downloadedFile, String displayName, int nexusModId);
    }

    private static final int COL_BG_PANEL = 0xFF101520;
    private static final int COL_BG_INSET = 0xFF171E2E;
    private static final int COL_BG_BTN = 0xFF1F283C;
    private static final int COL_BG_PRIMARY = 0xFF332910;
    private static final int COL_BORDER = 0xFF35415C;
    private static final int COL_GOLD = 0xFFFFC400;
    private static final int COL_TEXT = 0xFFECF0F6;
    private static final int COL_MUTED = 0xFF96A0B2;
    private static final int COL_OK = 0xFF78E68C;
    private static final int COL_ERR = 0xFFFF6E5A;

    private final Activity activity;
    private final File downloadsDir;
    private final float d;
    private final boolean de;
    private final DownloadCompleteCallback callback;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService netExec = Executors.newFixedThreadPool(3);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private Dialog dlg;
    private int activeMode = 0;
    private final Button[] modeBtns = new Button[3];
    private final View[] modeViews = new View[3];

    private EditText quickLookupEdit;
    private LinearLayout discoverList;
    private TextView discoverStatus;
    private final Button[] feedBtns = new Button[4];

    private WebView webView;
    private EditText urlBar;
    private ProgressBar webProgress;
    private boolean webLoadedOnce;
    private int lastBrowsedModId = -1;

    private EditText apiKeyEdit;
    private TextView accountBadge;

    private LinearLayout downloadOverlay;
    private TextView dlTitle;
    private ProgressBar dlBar;
    private TextView dlMeta;
    private AtomicBoolean dlCancel;

    AcbNexusModsDialog(Activity activity, File downloadsDir, boolean german, DownloadCompleteCallback callback) {
        this.activity = activity;
        this.downloadsDir = downloadsDir;
        this.d = activity.getResources().getDisplayMetrics().density;
        this.de = german;
        this.callback = callback;
    }

    private String tr(String deText, String enText) { return de ? deText : enText; }
    private int dp(int v) { return Math.round(v * d); }

    void show() { showInternal(null, 0); }

    void showModId(int modId) {
        lastBrowsedModId = modId;
        showInternal(AcbNexusModsClient.WEB_BASE + "/mods/" + modId + "?tab=files", 1);
    }

    void showAndHandleNxm(String nxmUri) {
        showInternal(null, 0);
        handleNxmUrl(nxmUri);
    }

    private void showInternal(String initialBrowserUrl, int initialMode) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(true);

        FrameLayout outer = new FrameLayout(activity);
        outer.setBackground(boxBg(COL_BG_PANEL, COL_GOLD, 10, 2));

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("\u2605 NEXUS MODS \u00B7 ACB");
        title.setTextColor(COL_GOLD);
        title.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        title.setLetterSpacing(0.06f);
        hdr.addView(title);

        String[] modeLabels = {
                tr("Entdecken", "Discover"),
                "Nexus Browser",
                tr("API-Key", "API Key")
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = makeBtn(modeLabels[i], false);
            b.setOnClickListener(v -> selectMode(idx));
            hdr.addView(b, wrapLp(i == 0 ? 14 : 6));
            modeBtns[i] = b;
        }
        hdr.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        Button closeBtn = makeBtn(tr("Schlie\u00DFen", "Close"), false);
        closeBtn.setOnClickListener(v -> dismissSafely());
        hdr.addView(closeBtn, wrapLp(6));
        root.addView(hdr);

        View sep = new View(activity);
        sep.setBackgroundColor(0x55FFC400);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        sepLp.topMargin = dp(6);
        sepLp.bottomMargin = dp(6);
        root.addView(sep, sepLp);

        FrameLayout stage = new FrameLayout(activity);
        modeViews[0] = buildDiscoverPage();
        modeViews[1] = buildBrowserPage();
        modeViews[2] = buildAccountPage();
        for (int i = 0; i < 3; i++) {
            stage.addView(modeViews[i], new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        outer.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        downloadOverlay = buildDownloadOverlay();
        outer.addView(downloadOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        dlg.setContentView(outer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setOnDismissListener(dialog -> cleanup());
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0x00000000));
            dlg.getWindow().setLayout(Math.round(dm.widthPixels * 0.95f), Math.round(dm.heightPixels * 0.92f));
        }

        selectMode(initialMode);
        if (initialBrowserUrl != null && webView != null) {
            webLoadedOnce = true;
            webView.loadUrl(initialBrowserUrl);
            if (urlBar != null) urlBar.setText(initialBrowserUrl);
        } else {
            loadDiscoverFeed(0);
        }
    }

    private void selectMode(int idx) {
        activeMode = idx;
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == idx);
            modeViews[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            styleBtn(modeBtns[i], sel);
        }
        if (idx == 1 && !webLoadedOnce && webView != null) {
            webLoadedOnce = true;
            String startUrl = AcbNexusModsClient.WEB_BASE + "/mods/132?tab=description";
            webView.loadUrl(startUrl);
            if (urlBar != null) urlBar.setText(startUrl);
        }
    }

    /* ==================== Mode 0: Discover ==================== */

    private View buildDiscoverPage() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        String[] feeds = {
                tr("\u2605 Empfohlen", "\u2605 Essentials"),
                "Trending",
                tr("Aktualisiert", "Updated"),
                tr("Neu", "New")
        };
        for (int i = 0; i < 4; i++) {
            final int fIdx = i;
            Button fb = makeBtn(feeds[i], i == 0);
            fb.setOnClickListener(v -> loadDiscoverFeed(fIdx));
            top.addView(fb, wrapLp(i == 0 ? 0 : 4));
            feedBtns[i] = fb;
        }

        quickLookupEdit = new EditText(activity);
        quickLookupEdit.setHint(tr("Mod-ID, Nexus-Link oder Suche...",
                "Mod ID, Nexus URL, or search..."));
        quickLookupEdit.setHintTextColor(0xFF707C90);
        quickLookupEdit.setTextColor(COL_TEXT);
        quickLookupEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        quickLookupEdit.setSingleLine(true);
        quickLookupEdit.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        quickLookupEdit.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        qLp.leftMargin = dp(8);
        top.addView(quickLookupEdit, qLp);

        Button goBtn = makeBtn(tr("Suchen", "Go"), true);
        goBtn.setOnClickListener(v -> onQuickLookup());
        top.addView(goBtn, wrapLp(6));
        col.addView(top);

        discoverStatus = new TextView(activity);
        discoverStatus.setTextColor(COL_MUTED);
        discoverStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        discoverStatus.setPadding(dp(2), dp(6), dp(2), dp(6));
        col.addView(discoverStatus);

        ScrollView sv = new ScrollView(activity);
        sv.setFillViewport(true);
        discoverList = new LinearLayout(activity);
        discoverList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(discoverList);
        col.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return col;
    }

    private void onQuickLookup() {
        String q = quickLookupEdit.getText().toString().trim();
        if (q.isEmpty()) return;
        int modId = AcbNexusModsClient.parseModId(q);
        if (modId > 0) {
            openModFilesSheet(modId, "Mod #" + modId);
            return;
        }
        String searchUrl = AcbNexusModsClient.WEB_BASE + "/search/?gsearch="
                + android.net.Uri.encode(q) + "&gsearchtype=mods";
        selectMode(1);
        webLoadedOnce = true;
        if (webView != null) webView.loadUrl(searchUrl);
        if (urlBar != null) urlBar.setText(searchUrl);
    }

    private void loadDiscoverFeed(int feedIdx) {
        for (int i = 0; i < 4; i++) styleBtn(feedBtns[i], i == feedIdx);
        if (feedIdx == 0) {
            discoverStatus.setText(tr(
                    "Empfohlene ACB-Mods — tippe auf einen Mod f\u00FCr Direkt-Download (Premium) oder In-App-Browser-Download (Free).",
                    "Curated ACB essentials — tap any mod for Direct Download (Premium) or In-App Browser Download (Free)."));
            renderModCards(AcbNexusModsClient.curatedEssentials(de));
            return;
        }

        final String apiKey = AcbNexusModsClient.loadApiKey(activity);
        if (apiKey.isEmpty()) {
            discoverStatus.setText(tr(
                    "F\u00FCr Live-Feeds (Trending / Neu / Aktualisiert) bitte deinen kostenlosen Nexus API-Key hinterlegen — oder einfach den Tab \u201ENexus Browser\u201C ohne API-Key nutzen!",
                    "For live Trending/New/Updated feeds, add your free Nexus API Key — or switch to 'Nexus Browser' (no API key needed)!"));
            discoverList.removeAllViews();
            LinearLayout cta = new LinearLayout(activity);
            cta.setOrientation(LinearLayout.HORIZONTAL);
            cta.setPadding(dp(8), dp(12), dp(8), dp(12));
            Button openBrowserBtn = makeBtn(tr("Nexus Browser \u00F6ffnen (ohne API-Key)", "Open Nexus Browser (No Key)"), true);
            openBrowserBtn.setOnClickListener(v -> selectMode(1));
            Button addKeyBtn = makeBtn(tr("API-Key eintragen", "Set API Key"), false);
            addKeyBtn.setOnClickListener(v -> selectMode(2));
            cta.addView(openBrowserBtn, wrapLp(0));
            cta.addView(addKeyBtn, wrapLp(8));
            discoverList.addView(cta);
            return;
        }

        final String endpoint = feedIdx == 1 ? "trending" : (feedIdx == 2 ? "latest_updated" : "latest_added");
        discoverStatus.setText(tr("Lade Nexus Mods (", "Loading Nexus Mods (") + endpoint + ")...");
        discoverList.removeAllViews();
        netExec.execute(() -> {
            try {
                final List<AcbNexusModsClient.ModCard> cards = AcbNexusModsClient.fetchFeed(apiKey, endpoint);
                ui.post(() -> {
                    if (closed.get()) return;
                    discoverStatus.setText(cards.size() + tr(" Mods von Nexus Mods geladen.", " mods loaded from Nexus Mods."));
                    renderModCards(cards);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (closed.get()) return;
                    discoverStatus.setText(tr("Nexus-Fehler: ", "Nexus error: ") + e.getMessage());
                });
            }
        });
    }

    private void renderModCards(List<AcbNexusModsClient.ModCard> cards) {
        discoverList.removeAllViews();
        for (final AcbNexusModsClient.ModCard mc : cards) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(boxBg(COL_BG_INSET, mc.modId == 132 ? COL_GOLD : COL_BORDER, 8, 1));
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setFocusable(true);
            row.setClickable(true);

            if (!mc.pictureUrl.isEmpty()) {
                final ImageView thumb = new ImageView(activity);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackgroundColor(0xFF0C0F14);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(96), dp(54));
                tlp.rightMargin = dp(10);
                row.addView(thumb, tlp);
                netExec.execute(() -> {
                    final Bitmap bmp = AcbNexusModsClient.fetchThumbnail(mc.pictureUrl);
                    if (bmp != null && !closed.get()) ui.post(() -> thumb.setImageBitmap(bmp));
                });
            }

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(activity);
            title.setText(mc.name + (mc.version.isEmpty() ? "" : "  " + mc.version));
            title.setTextColor(COL_TEXT);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(title);

            if (!mc.summary.isEmpty()) {
                TextView sum = new TextView(activity);
                sum.setText(mc.summary);
                sum.setTextColor(COL_MUTED);
                sum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
                sum.setMaxLines(2);
                sum.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(sum);
            }

            StringBuilder metaSb = new StringBuilder("#").append(mc.modId);
            if (!mc.author.isEmpty()) metaSb.append("  \u00B7  ").append(mc.author);
            if (mc.endorsements > 0) metaSb.append("  \u00B7  \u2605 ").append(mc.endorsements);
            if (!mc.tag.isEmpty()) metaSb.append("  \u00B7  [").append(mc.tag).append(']');
            TextView meta = new TextView(activity);
            meta.setText(metaSb.toString());
            meta.setTextColor(COL_GOLD);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
            info.addView(meta);

            row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button filesBtn = makeBtn(tr("Dateien \u25B8", "Files \u25B8"), true);
            filesBtn.setOnClickListener(v -> openModFilesSheet(mc.modId, mc.name));
            row.addView(filesBtn, wrapLp(8));
            row.setOnClickListener(v -> openModFilesSheet(mc.modId, mc.name));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            discoverList.addView(row, rlp);
        }
    }

    private void openModFilesSheet(final int modId, final String fallbackTitle) {
        lastBrowsedModId = modId;
        final String apiKey = AcbNexusModsClient.loadApiKey(activity);
        if (apiKey.isEmpty()) {
            String url = AcbNexusModsClient.WEB_BASE + "/mods/" + modId + "?tab=files";
            selectMode(1);
            webLoadedOnce = true;
            if (webView != null) webView.loadUrl(url);
            if (urlBar != null) urlBar.setText(url);
            return;
        }

        final Dialog fdlg = new Dialog(activity);
        fdlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(boxBg(COL_BG_PANEL, COL_GOLD, 10, 2));
        box.setPadding(dp(12), dp(10), dp(12), dp(10));

        final TextView titleTv = new TextView(activity);
        titleTv.setText(fallbackTitle + "  (#" + modId + ")");
        titleTv.setTextColor(COL_GOLD);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        box.addView(titleTv);

        final TextView statusTv = new TextView(activity);
        statusTv.setText(tr("Lade Dateiliste von Nexus Mods...", "Loading file list from Nexus Mods..."));
        statusTv.setTextColor(COL_MUTED);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        box.addView(statusTv);

        ScrollView sv = new ScrollView(activity);
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = dp(8);
        box.addView(sv, svLp);

        LinearLayout foot = new LinearLayout(activity);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        Button openInBrowser = makeBtn(tr("Im Nexus Browser \u00F6ffnen", "Open in Nexus Browser"), false);
        openInBrowser.setOnClickListener(v -> {
            fdlg.dismiss();
            String url = AcbNexusModsClient.WEB_BASE + "/mods/" + modId + "?tab=files";
            selectMode(1);
            webLoadedOnce = true;
            if (webView != null) webView.loadUrl(url);
            if (urlBar != null) urlBar.setText(url);
        });
        Button close = makeBtn(tr("Schlie\u00DFen", "Close"), false);
        close.setOnClickListener(v -> fdlg.dismiss());
        foot.addView(openInBrowser, wrapLp(0));
        foot.addView(close, wrapLp(6));
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = dp(8);
        box.addView(foot, fLp);

        fdlg.setContentView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fdlg.show();
        if (fdlg.getWindow() != null) {
            fdlg.getWindow().setBackgroundDrawable(new ColorDrawable(0x00000000));
            fdlg.getWindow().setLayout(Math.round(dm.widthPixels * 0.86f), Math.round(dm.heightPixels * 0.82f));
        }

        final boolean isPremium = AcbNexusModsClient.cachedIsPremium(activity);
        netExec.execute(() -> {
            try {
                final AcbNexusModsClient.ModCard info = AcbNexusModsClient.fetchModInfo(apiKey, modId);
                final List<AcbNexusModsClient.ModFile> files = AcbNexusModsClient.fetchModFiles(apiKey, modId);
                ui.post(() -> {
                    if (!fdlg.isShowing()) return;
                    titleTv.setText(info.name + (info.version.isEmpty() ? "" : "  v" + info.version) + "  (#" + modId + ")");
                    statusTv.setText(files.size() + tr(" Dateien verf\u00FCgbar", " files available")
                            + (isPremium ? "  \u00B7  Premium Direkt-Download aktiv"
                                         : tr("  \u00B7  Free-Konto: Download \u00FCber integrierten Nexus Browser",
                                              "  \u00B7  Free account: downloads via built-in Nexus Browser")));
                    list.removeAllViews();
                    for (final AcbNexusModsClient.ModFile mf : files) {
                        LinearLayout r = new LinearLayout(activity);
                        r.setOrientation(LinearLayout.HORIZONTAL);
                        r.setGravity(Gravity.CENTER_VERTICAL);
                        r.setBackground(boxBg(COL_BG_INSET, mf.isPrimary ? COL_GOLD : COL_BORDER, 6, 1));
                        r.setPadding(dp(8), dp(6), dp(8), dp(6));

                        LinearLayout col = new LinearLayout(activity);
                        col.setOrientation(LinearLayout.VERTICAL);
                        TextView fn = new TextView(activity);
                        fn.setText("[" + mf.categoryName + "] " + mf.name);
                        fn.setTextColor(COL_TEXT);
                        fn.setTypeface(Typeface.DEFAULT_BOLD);
                        fn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
                        col.addView(fn);

                        TextView fm = new TextView(activity);
                        fm.setText(mf.fileName + "  \u00B7  " + AcbNexusModsClient.formatSizeKb(mf.sizeKb)
                                + (mf.version.isEmpty() ? "" : "  \u00B7  v" + mf.version));
                        fm.setTextColor(COL_MUTED);
                        fm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
                        col.addView(fm);
                        r.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                        Button dlBtn = makeBtn(isPremium
                                ? tr("\u2B07 Installieren", "\u2B07 Install")
                                : tr("Im Browser laden", "Download in Browser"), true);
                        dlBtn.setOnClickListener(v -> {
                            fdlg.dismiss();
                            if (isPremium) {
                                startApiDownload(modId, mf.fileId, mf.fileName, info.name, null, null);
                            } else {
                                String url = AcbNexusModsClient.WEB_BASE + "/mods/" + modId + "?tab=files&file_id=" + mf.fileId;
                                selectMode(1);
                                webLoadedOnce = true;
                                if (webView != null) webView.loadUrl(url);
                                if (urlBar != null) urlBar.setText(url);
                            }
                        });
                        r.addView(dlBtn, wrapLp(8));
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rlp.bottomMargin = dp(5);
                        list.addView(r, rlp);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (fdlg.isShowing()) {
                        statusTv.setText(tr("Fehler: ", "Error: ") + e.getMessage());
                        statusTv.setTextColor(COL_ERR);
                    }
                });
            }
        });
    }

    /* ==================== Mode 1: Built-in Nexus Browser ==================== */

    @SuppressLint("SetJavaScriptEnabled")
    private View buildBrowserPage() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nav = new LinearLayout(activity);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);

        Button backBtn = makeBtn("\u25C0", false);
        backBtn.setOnClickListener(v -> { if (webView != null && webView.canGoBack()) webView.goBack(); });
        Button fwdBtn = makeBtn("\u25B6", false);
        fwdBtn.setOnClickListener(v -> { if (webView != null && webView.canGoForward()) webView.goForward(); });
        Button homeBtn = makeBtn("ACR", true);
        homeBtn.setOnClickListener(v -> {
            if (webView != null) webView.loadUrl(AcbNexusModsClient.WEB_BASE + "/mods/");
        });
        Button reloadBtn = makeBtn("\u21BB", false);
        reloadBtn.setOnClickListener(v -> { if (webView != null) webView.reload(); });

        urlBar = new EditText(activity);
        urlBar.setHint("nexusmods.com/assassinscreedrevelations/...");
        urlBar.setHintTextColor(0xFF707C90);
        urlBar.setTextColor(COL_TEXT);
        urlBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        urlBar.setSingleLine(true);
        urlBar.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlBar.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        urlBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        Button goUrlBtn = makeBtn(tr("\u00D6ffnen", "Go"), true);
        goUrlBtn.setOnClickListener(v -> {
            String raw = urlBar.getText().toString().trim();
            if (raw.isEmpty() || webView == null) return;
            int id = AcbNexusModsClient.parseModId(raw);
            if (id > 0 && !raw.startsWith("http")) {
                lastBrowsedModId = id;
                webView.loadUrl(AcbNexusModsClient.WEB_BASE + "/mods/" + id + "?tab=files");
            } else if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
                webView.loadUrl(AcbNexusModsClient.WEB_BASE + "/search/?gsearch="
                        + android.net.Uri.encode(raw) + "&gsearchtype=mods");
            } else {
                webView.loadUrl(raw);
            }
        });

        nav.addView(backBtn, wrapLp(0));
        nav.addView(fwdBtn, wrapLp(4));
        nav.addView(homeBtn, wrapLp(4));
        nav.addView(reloadBtn, wrapLp(4));
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        uLp.leftMargin = dp(6);
        nav.addView(urlBar, uLp);
        nav.addView(goUrlBtn, wrapLp(4));
        col.addView(nav);

        TextView browserHint = new TextView(activity);
        browserHint.setText(tr(
                "Tipp: Auf Nexus einloggen und auf \u201EManual Download \u2192 Slow Download\u201C tippen — die App f\u00E4ngt .zip/.ct-Dateien automatisch ab & installiert sie direkt in den Mod Manager!",
                "Tip: Sign in on Nexus and tap 'Manual Download \u2192 Slow Download' — the app automatically catches .zip/.ct files and installs them straight into the Mod Manager!"));
        browserHint.setTextColor(COL_GOLD);
        browserHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.3f);
        browserHint.setPadding(dp(2), dp(4), dp(2), dp(4));
        col.addView(browserHint);

        webProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        webProgress.setMax(100);
        webProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(COL_GOLD));
        webProgress.setVisibility(View.GONE);
        col.addView(webProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        webView = new WebView(activity);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int newProgress) {
                if (webProgress == null) return;
                if (newProgress >= 100) webProgress.setVisibility(View.GONE);
                else { webProgress.setVisibility(View.VISIBLE); webProgress.setProgress(newProgress); }
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                if (u.toLowerCase(Locale.ROOT).startsWith("nxm://")) {
                    handleNxmUrl(u);
                    return true;
                }
                int id = AcbNexusModsClient.parseModId(u);
                if (id > 0) lastBrowsedModId = id;
                return false;
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (urlBar != null && url != null) urlBar.setText(url);
                int id = AcbNexusModsClient.parseModId(url);
                if (id > 0) lastBrowsedModId = id;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            String cookies = CookieManager.getInstance().getCookie(url);
            startDirectUrlDownload(url, cookies, userAgent, null, lastBrowsedModId);
        });

        col.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return col;
    }

    /* ==================== Mode 2: Account & API Key ==================== */

    private View buildAccountPage() {
        ScrollView sv = new ScrollView(activity);
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(8), dp(8), dp(8), dp(8));

        TextView head = new TextView(activity);
        head.setText(tr("Nexus Mods Personal API-Key (optional)", "Nexus Mods Personal API Key (Optional)"));
        head.setTextColor(COL_GOLD);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        col.addView(head);

        TextView explain = new TextView(activity);
        explain.setText(tr(
                "\u2022 Kostenloses Konto: Du brauchst KEINEN API-Key f\u00FCr den integrierten Nexus Browser (Manual/Slow Download wird automatisch installiert). Mit API-Key funktionieren zus\u00E4tzlich Trending-/Update-Feeds & nxm:// Links.\n"
                + "\u2022 Premium-Konto: Mit API-Key laden Mods per 1-Klick direkt aus der App.\n"
                + "\u2022 Dein Schl\u00FCssel bleibt lokal auf deinem Ger\u00E4t gespeichert.",
                "\u2022 Free account: No API key needed for the built-in Nexus Browser (Manual/Slow Download auto-installs). A free key unlocks live feeds & nxm:// links.\n"
                + "\u2022 Premium account: Enables 1-tap full-speed direct downloads.\n"
                + "\u2022 Your key stays strictly local on your device."));
        explain.setTextColor(COL_MUTED);
        explain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        explain.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = dp(6);
        col.addView(explain, eLp);

        accountBadge = new TextView(activity);
        accountBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        accountBadge.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(10);
        col.addView(accountBadge, bLp);
        refreshAccountBadge();

        apiKeyEdit = new EditText(activity);
        apiKeyEdit.setHint(tr("Nexus Personal API Key hier einf\u00FCgen...", "Paste your Nexus Personal API Key here..."));
        apiKeyEdit.setHintTextColor(0xFF707C90);
        apiKeyEdit.setTextColor(COL_TEXT);
        apiKeyEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        apiKeyEdit.setSingleLine(true);
        apiKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        apiKeyEdit.setText(AcbNexusModsClient.loadApiKey(activity));
        apiKeyEdit.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        apiKeyEdit.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kLp.topMargin = dp(10);
        col.addView(apiKeyEdit, kLp);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button saveBtn = makeBtn(tr("Pr\u00FCfen & Speichern", "Verify & Save"), true);
        saveBtn.setOnClickListener(v -> verifyAndSaveApiKey());
        Button openKeyPageBtn = makeBtn(tr("API-Key-Seite im Browser", "Open API-Key Page"), false);
        openKeyPageBtn.setOnClickListener(v -> {
            selectMode(1);
            webLoadedOnce = true;
            if (webView != null) webView.loadUrl(AcbNexusModsClient.API_KEY_HELP_URL);
            if (urlBar != null) urlBar.setText(AcbNexusModsClient.API_KEY_HELP_URL);
        });
        Button clearBtn = makeBtn(tr("Entfernen", "Clear"), false);
        clearBtn.setOnClickListener(v -> {
            apiKeyEdit.setText("");
            AcbNexusModsClient.saveApiKey(activity, "", null);
            refreshAccountBadge();
        });
        row.addView(saveBtn, wrapLp(0));
        row.addView(openKeyPageBtn, wrapLp(8));
        row.addView(clearBtn, wrapLp(8));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(10);
        col.addView(row, rLp);

        sv.addView(col);
        return sv;
    }

    private void refreshAccountBadge() {
        if (accountBadge == null) return;
        String k = AcbNexusModsClient.loadApiKey(activity);
        String u = AcbNexusModsClient.cachedUserName(activity);
        boolean prem = AcbNexusModsClient.cachedIsPremium(activity);
        if (k.isEmpty()) {
            accountBadge.setText(tr("Kein API-Key hinterlegt (Nexus Browser funktioniert trotzdem direkt!)",
                    "No API key configured (built-in Nexus Browser works right away!)"));
            accountBadge.setTextColor(COL_MUTED);
            accountBadge.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        } else {
            accountBadge.setText(tr("\u2713 Verbunden als ", "\u2713 Connected as ")
                    + (u.isEmpty() ? "Nexus User" : u)
                    + (prem ? "  \u00B7  PREMIUM" : "  \u00B7  FREE"));
            accountBadge.setTextColor(COL_OK);
            accountBadge.setBackground(boxBg(0xFF132219, COL_OK, 6, 1));
        }
    }

    private void verifyAndSaveApiKey() {
        final String key = apiKeyEdit.getText().toString().trim();
        if (key.isEmpty()) {
            AcbNexusModsClient.saveApiKey(activity, "", null);
            refreshAccountBadge();
            return;
        }
        accountBadge.setText(tr("Pr\u00FCfe API-Key...", "Validating API key..."));
        accountBadge.setTextColor(COL_GOLD);
        netExec.execute(() -> {
            try {
                final AcbNexusModsClient.UserInfo u = AcbNexusModsClient.validateKey(key);
                AcbNexusModsClient.saveApiKey(activity, key, u);
                ui.post(() -> { if (!closed.get()) refreshAccountBadge(); });
            } catch (Exception e) {
                ui.post(() -> {
                    if (closed.get()) return;
                    accountBadge.setText(tr("Ung\u00FCltig: ", "Invalid: ") + e.getMessage());
                    accountBadge.setTextColor(COL_ERR);
                });
            }
        });
    }

    /* ==================== Download Execution ==================== */

    private LinearLayout buildDownloadOverlay() {
        LinearLayout ov = new LinearLayout(activity);
        ov.setOrientation(LinearLayout.VERTICAL);
        ov.setGravity(Gravity.CENTER);
        ov.setBackgroundColor(0xDC080A0F);
        ov.setVisibility(View.GONE);
        ov.setClickable(true);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(boxBg(COL_BG_PANEL, COL_GOLD, 10, 2));
        card.setPadding(dp(20), dp(16), dp(20), dp(16));

        dlTitle = new TextView(activity);
        dlTitle.setTextColor(COL_GOLD);
        dlTitle.setTypeface(Typeface.DEFAULT_BOLD);
        dlTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        card.addView(dlTitle);

        dlBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        dlBar.setMax(1000);
        dlBar.setProgressTintList(android.content.res.ColorStateList.valueOf(COL_GOLD));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(320), dp(10));
        bp.topMargin = dp(10);
        bp.bottomMargin = dp(8);
        card.addView(dlBar, bp);

        dlMeta = new TextView(activity);
        dlMeta.setTextColor(COL_TEXT);
        dlMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        card.addView(dlMeta);

        Button cancelBtn = makeBtn(tr("Abbrechen", "Cancel"), false);
        cancelBtn.setOnClickListener(v -> { if (dlCancel != null) dlCancel.set(true); });
        LinearLayout.LayoutParams cp = wrapLp(0);
        cp.topMargin = dp(10);
        card.addView(cancelBtn, cp);

        ov.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return ov;
    }

    private void handleNxmUrl(String raw) {
        final AcbNexusModsClient.NxmLink link = AcbNexusModsClient.parseNxmUri(raw);
        if (link == null) return;
        String apiKey = AcbNexusModsClient.loadApiKey(activity);
        if (apiKey.isEmpty()) {
            Toast.makeText(activity,
                    tr("nxm:// ben\u00F6tigt einen kostenlosen Nexus API-Key (oder nutze Manual/Slow Download im Browser).",
                       "nxm:// requires a free Nexus API key (or use Manual/Slow Download in the browser)."),
                    Toast.LENGTH_LONG).show();
            selectMode(2);
            return;
        }
        startApiDownload(link.modId, link.fileId, "nexus-" + link.modId + "-" + link.fileId + ".zip",
                null, link.key, link.expires);
    }

    private void startApiDownload(int modId, int fileId, String suggestedName, String displayName,
                                  String nxmKey, String nxmExpires) {
        final String apiKey = AcbNexusModsClient.loadApiKey(activity);
        showDownloadOverlay(tr("Lade von Nexus Mods...", "Downloading from Nexus Mods..."));
        dlCancel = new AtomicBoolean(false);
        netExec.execute(() -> {
            try {
                String cdnUrl = AcbNexusModsClient.fetchDownloadUrl(apiKey, modId, fileId, nxmKey, nxmExpires);
                File f = AcbNexusModsClient.downloadArchive(cdnUrl, null, null, downloadsDir, suggestedName, dlCancel,
                        (done, total, bps) -> ui.post(() -> updateDownloadProgress(done, total, bps)));
                ui.post(() -> finishDownloadSuccess(f, displayName != null ? displayName : f.getName(), modId));
            } catch (Exception e) {
                ui.post(() -> finishDownloadError(e.getMessage()));
            }
        });
    }

    private void startDirectUrlDownload(String url, String cookies, String userAgent, String suggestedName, int modId) {
        showDownloadOverlay(tr("Lade Mod-Datei...", "Downloading mod file..."));
        dlCancel = new AtomicBoolean(false);
        netExec.execute(() -> {
            try {
                File f = AcbNexusModsClient.downloadArchive(url, cookies, userAgent, downloadsDir, suggestedName, dlCancel,
                        (done, total, bps) -> ui.post(() -> updateDownloadProgress(done, total, bps)));
                ui.post(() -> finishDownloadSuccess(f, f.getName(), modId));
            } catch (Exception e) {
                ui.post(() -> finishDownloadError(e.getMessage()));
            }
        });
    }

    private void showDownloadOverlay(String title) {
        if (downloadOverlay == null) return;
        dlTitle.setText(title);
        dlBar.setIndeterminate(true);
        dlBar.setProgress(0);
        dlMeta.setText(tr("Verbinde...", "Connecting..."));
        downloadOverlay.setVisibility(View.VISIBLE);
    }

    private void updateDownloadProgress(long done, long total, long bps) {
        if (closed.get() || downloadOverlay == null) return;
        if (total > 0) {
            dlBar.setIndeterminate(false);
            dlBar.setProgress((int) Math.min(1000L, (done * 1000L) / total));
            dlMeta.setText(String.format(Locale.US, "%s / %s  \u00B7  %s/s",
                    AcbModCatalog.formatBytes(done), AcbModCatalog.formatBytes(total), AcbModCatalog.formatBytes(bps)));
        } else {
            dlBar.setIndeterminate(true);
            dlMeta.setText(String.format(Locale.US, "%s  \u00B7  %s/s",
                    AcbModCatalog.formatBytes(done), AcbModCatalog.formatBytes(bps)));
        }
    }

    private void finishDownloadSuccess(File file, String displayName, int modId) {
        if (downloadOverlay != null) downloadOverlay.setVisibility(View.GONE);
        dismissSafely();
        if (callback != null) callback.onFileDownloaded(file, displayName, modId);
    }

    private void finishDownloadError(String msg) {
        if (downloadOverlay != null) downloadOverlay.setVisibility(View.GONE);
        Toast.makeText(activity, tr("Download fehlgeschlagen: ", "Download failed: ") + msg, Toast.LENGTH_LONG).show();
    }

    private void dismissSafely() {
        if (dlg != null && dlg.isShowing()) dlg.dismiss();
    }

    private void cleanup() {
        closed.set(true);
        if (dlCancel != null) dlCancel.set(true);
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.destroy();
            } catch (Throwable ignored) {}
            webView = null;
        }
        netExec.shutdownNow();
    }

    /* ==================== Styling Helpers ==================== */

    private Button makeBtn(String text, boolean accent) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(12), dp(5), dp(12), dp(5));
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        styleBtn(b, accent);
        return b;
    }

    private void styleBtn(Button b, boolean accent) {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, boxBg(COL_GOLD, COL_GOLD, 6, 1));
        sl.addState(new int[]{android.R.attr.state_pressed}, boxBg(0xFF4A3B14, COL_GOLD, 6, 1));
        sl.addState(new int[]{}, boxBg(accent ? COL_BG_PRIMARY : COL_BG_BTN, accent ? COL_GOLD : COL_BORDER, 6, 1));
        b.setBackground(sl);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{}
                },
                new int[]{0xFF101218, accent ? COL_GOLD : COL_TEXT}));
    }

    private GradientDrawable boxBg(int fill, int stroke, int radDp, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private LinearLayout.LayoutParams wrapLp(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (leftMarginDp > 0) lp.leftMargin = dp(leftMarginDp);
        return lp;
    }
}
