package ch.plum.acrrecomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-screen Vortex-style Mod Manager dialog for Assassin's Creed: Revelations Recomp,
 * ported from the established Skyrim SE64 Android Mod Manager.
 *
 * <p>Features:
 * <ul>
 *   <li>Top toolbar: {@code ★ Nexus Mods}, {@code + Import ▾} (.CT / .zip / .forge / Folder),
 *       {@code Deploy / Deployed ✓}, {@code Purge}, Profile selector &amp; manager</li>
 *   <li>Sub-tabs: {@code Mods}, {@code Scripts (.CT)}, {@code Conflicts}, {@code Deployed (VFS)}</li>
 *   <li>Per-mod enable/disable, load-order priority ▲/▼, Details sheet with interactive
 *       Cheat Engine {@code .CT} script &amp; option toggles (e.g. Parkour Mode, Hud Hide Option,
 *       Ledge Drop Option, Disable Snap Option), Nexus link, and Uninstall</li>
 * </ul>
 */
final class AcbModManagerDialog {

    interface Host {
        void onPickModFile();
        void onPickModFolder();
        void onModsChanged();
    }

    private static final int COL_BG_PANEL = 0xFF101520;
    private static final int COL_BG_INSET = 0xFF171E2E;
    private static final int COL_BG_BTN = 0xFF1F283C;
    private static final int COL_BG_PRIMARY = 0xFF332910;
    private static final int COL_BG_OK = 0xFF142A1C;
    private static final int COL_BG_WARN = 0xFF352610;
    private static final int COL_BG_ERR = 0xFF351717;
    private static final int COL_BORDER = 0xFF35415C;
    private static final int COL_GOLD = 0xFFFFC400;
    private static final int COL_TEXT = 0xFFECF0F6;
    private static final int COL_MUTED = 0xFF96A0B2;
    private static final int COL_OK = 0xFF78E68C;
    private static final int COL_WARN = 0xFFFFCA58;
    private static final int COL_ERR = 0xFFFF6E5A;

    private final Activity activity;
    private final AcbModCatalog catalog;
    private final Host host;
    private final float d;
    private final boolean de;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Dialog dlg;
    private Button deployBtn;
    private Spinner profileSpinner;
    private final Button[] subTabBtns = new Button[4];
    private EditText searchEdit;
    private Spinner filterSpinner;
    private TextView summaryBanner;
    private LinearLayout listContainer;

    private int activeSubTab = 0; // 0=Mods, 1=Scripts (.CT), 2=Conflicts, 3=Deployed (VFS)
    private int statusFilter = 0; // 0=All, 1=Active, 2=Inactive, 3=.CT, 4=Files
    private String searchQuery = "";
    private boolean suppressEvents;
    private volatile boolean busy;
    private AcbModCatalog.DeploySummary plan = new AcbModCatalog.DeploySummary();

    AcbModManagerDialog(Activity activity, AcbModCatalog catalog, boolean german, Host host) {
        this.activity = activity;
        this.catalog = catalog;
        this.host = host;
        this.d = activity.getResources().getDisplayMetrics().density;
        this.de = german;
    }

    private String tr(String deText, String enText) { return de ? deText : enText; }
    private int dp(int v) { return Math.round(v * d); }

    boolean isShowing() { return dlg != null && dlg.isShowing(); }

    void show() {
        showInternal(null);
    }

    void showWithNxm(String nxmUri) {
        showInternal(nxmUri);
    }

    private void showInternal(String pendingNxm) {
        if (dlg != null && dlg.isShowing()) {
            refreshAll();
            if (pendingNxm != null) openNexusWithNxm(pendingNxm);
            return;
        }
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(boxBg(COL_BG_PANEL, COL_GOLD, 10, 2));
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        /* Header Bar */
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("ACB RECOMP  \u00B7  " + tr("MOD MANAGER", "MOD MANAGER"));
        title.setTextColor(COL_GOLD);
        title.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        title.setLetterSpacing(0.05f);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button closeBtn = makeBtn(tr("Schlie\u00DFen", "Close"), COL_BG_BTN, COL_BORDER, COL_TEXT);
        closeBtn.setOnClickListener(v -> dlg.dismiss());
        header.addView(closeBtn, wrapLp(8));
        root.addView(header);

        View sep = new View(activity);
        sep.setBackgroundColor(0x55FFC400);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        sepLp.topMargin = dp(6);
        sepLp.bottomMargin = dp(6);
        root.addView(sep, sepLp);

        /* Row 1: Skyrim-style Vortex Toolbar */
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button nexusBtn = makeBtn("\u2605 Nexus Mods", COL_BG_PRIMARY, COL_GOLD, COL_GOLD);
        nexusBtn.setPadding(dp(15), dp(5), dp(15), dp(5));
        nexusBtn.setOnClickListener(v -> openNexusHub());

        Button importBtn = makeBtn("+ Import \u25BE", COL_BG_BTN, COL_GOLD, COL_TEXT);
        importBtn.setOnClickListener(this::showImportMenu);

        deployBtn = makeBtn("Deploy", COL_BG_BTN, COL_BORDER, COL_TEXT);
        deployBtn.setOnClickListener(v -> runDeployAsync());

        Button purgeBtn = makeBtn("Purge", COL_BG_BTN, COL_BORDER, COL_TEXT);
        purgeBtn.setOnClickListener(v -> confirmPurge());

        profileSpinner = makeSpinner();
        profileSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (suppressEvents || pos < 0 || pos >= catalog.profiles.size()) return;
                String targetId = catalog.profiles.get(pos).id;
                if (!targetId.equals(catalog.activeProfileId)) {
                    catalog.switchProfile(targetId);
                    refreshAll();
                    host.onModsChanged();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });

        Button profilesBtn = makeBtn(tr("Profile", "Profiles"), COL_BG_BTN, COL_BORDER, COL_TEXT);
        profilesBtn.setOnClickListener(v -> showProfilesDialog());

        topBar.addView(nexusBtn, wrapLp(0));
        topBar.addView(importBtn, wrapLp(6));
        topBar.addView(deployBtn, wrapLp(6));
        topBar.addView(purgeBtn, wrapLp(6));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(150), dp(35));
        spLp.leftMargin = dp(8);
        topBar.addView(profileSpinner, spLp);
        topBar.addView(profilesBtn, wrapLp(6));

        HorizontalScrollView topScroll = new HorizontalScrollView(activity);
        topScroll.setHorizontalScrollBarEnabled(false);
        topScroll.setFillViewport(true);
        topScroll.addView(topBar, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(topScroll);

        /* Row 2: Sub-tabs + Search + Filter */
        LinearLayout subRow = new LinearLayout(activity);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(6);

        String[] tabNames = {
                "Mods",
                tr("Skripte (.CT)", "Scripts (.CT)"),
                tr("Konflikte", "Conflicts"),
                tr("Aktiv (VFS)", "Deployed (VFS)")
        };
        for (int i = 0; i < subTabBtns.length; i++) {
            final int idx = i;
            Button sb = makeBtn(tabNames[i], COL_BG_BTN, COL_BORDER, COL_TEXT);
            sb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            sb.setOnClickListener(v -> selectSubTab(idx));
            subRow.addView(sb, wrapLp(i == 0 ? 0 : 4));
            subTabBtns[i] = sb;
        }

        searchEdit = new EditText(activity);
        searchEdit.setHint(tr("Suche...", "Search..."));
        searchEdit.setHintTextColor(0xFF707C90);
        searchEdit.setTextColor(COL_TEXT);
        searchEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        searchEdit.setSingleLine(true);
        searchEdit.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        searchEdit.setPadding(dp(8), dp(4), dp(8), dp(4));
        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                renderActiveSubTab();
            }
        });
        LinearLayout.LayoutParams seLp = new LinearLayout.LayoutParams(0, dp(35), 1f);
        seLp.leftMargin = dp(8);
        searchEdit.setMinimumWidth(dp(110));
        subRow.addView(searchEdit, seLp);

        filterSpinner = makeSpinner();
        String[] filterLabels = {
                tr("Alle Typen", "All Types"),
                tr("Aktiv", "Active"),
                tr("Inaktiv", "Inactive"),
                "Cheat Tables (.CT)",
                tr("Dateien / .forge", "Files / .forge")
        };
        ArrayAdapter<String> fa = makeSpinnerAdapter(filterLabels);
        filterSpinner.setAdapter(fa);
        filterSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (suppressEvents) return;
                statusFilter = pos;
                renderActiveSubTab();
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(dp(138), dp(35));
        fLp.leftMargin = dp(6);
        subRow.addView(filterSpinner, fLp);
        root.addView(subRow, srLp);

        /* Summary Banner */
        summaryBanner = new TextView(activity);
        summaryBanner.setTextColor(COL_MUTED);
        summaryBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        summaryBanner.setPadding(dp(2), dp(6), dp(2), dp(6));
        root.addView(summaryBanner);

        /* Main Scrollable List */
        ScrollView sv = new ScrollView(activity);
        sv.setFillViewport(true);
        listContainer = new LinearLayout(activity);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listContainer);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dlg.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0x00000000));
            dlg.getWindow().setLayout(Math.round(dm.widthPixels * 0.95f), Math.round(dm.heightPixels * 0.92f));
        }

        refreshAll();
        if (pendingNxm != null) openNexusWithNxm(pendingNxm);
    }

    /* ==================== Import Entrypoints ==================== */

    void handlePickedFileUri(Uri uri) {
        if (uri == null || busy) return;
        busy = true;
        toast(tr("Importiere Mod...", "Importing mod..."));
        new Thread(() -> {
            try {
                AcbModCatalog.ModEntry m = catalog.importFromUri(activity, uri);
                catalog.deploy();
                ui.post(() -> {
                    busy = false;
                    refreshAll();
                    host.onModsChanged();
                    toast(tr("Installiert & aktiviert: ", "Installed & deployed: ") + m.name);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    busy = false;
                    toast(tr("Import fehlgeschlagen: ", "Import failed: ") + e.getMessage());
                });
            }
        }, "ac2-mod-import").start();
    }

    void handlePickedFolderUri(Uri treeUri) {
        if (treeUri == null || busy) return;
        busy = true;
        toast(tr("Importiere Mod-Ordner...", "Importing mod folder..."));
        new Thread(() -> {
            try {
                AcbModCatalog.ModEntry m = catalog.importFromTreeUri(activity, treeUri);
                catalog.deploy();
                ui.post(() -> {
                    busy = false;
                    refreshAll();
                    host.onModsChanged();
                    toast(tr("Installiert & aktiviert: ", "Installed & deployed: ") + m.name);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    busy = false;
                    toast(tr("Import fehlgeschlagen: ", "Import failed: ") + e.getMessage());
                });
            }
        }, "ac2-mod-import").start();
    }

    private void importDownloadedFile(File file, String displayName, int nexusModId) {
        busy = true;
        toast(tr("Installiere ", "Installing ") + displayName + "...");
        new Thread(() -> {
            try {
                AcbModCatalog.ModEntry m = catalog.importLocalFile(file, displayName, nexusModId);
                catalog.deploy();
                ui.post(() -> {
                    busy = false;
                    refreshAll();
                    host.onModsChanged();
                    toast(tr("Installiert & bereit: ", "Installed & ready: ") + m.name);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    busy = false;
                    toast(tr("Installation fehlgeschlagen: ", "Install failed: ") + e.getMessage());
                });
            }
        }, "ac2-mod-install").start();
    }

    private void showImportMenu(View anchor) {
        PopupMenu pm = new PopupMenu(activity, anchor);
        pm.getMenu().add(0, 1, 0, tr("Datei / Archiv (.ct, .zip, .forge, .asi)", "File / Archive (.ct, .zip, .forge, .asi)"));
        pm.getMenu().add(0, 2, 1, tr("Mod-Ordner importieren", "Import Mod Folder"));
        pm.getMenu().add(0, 3, 2, "\u2605 " + tr("Von Nexus Mods laden", "Download from Nexus Mods"));
        pm.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) { host.onPickModFile(); return true; }
            if (item.getItemId() == 2) { host.onPickModFolder(); return true; }
            if (item.getItemId() == 3) { openNexusHub(); return true; }
            return false;
        });
        pm.show();
    }

    private void openNexusHub() {
        new AcbNexusModsDialog(activity, catalog.getDownloadsDir(), de, this::importDownloadedFile).show();
    }

    private void openNexusModId(int modId) {
        new AcbNexusModsDialog(activity, catalog.getDownloadsDir(), de, this::importDownloadedFile).showModId(modId);
    }

    private void openNexusWithNxm(String nxmUri) {
        new AcbNexusModsDialog(activity, catalog.getDownloadsDir(), de, this::importDownloadedFile).showAndHandleNxm(nxmUri);
    }

    /* ==================== Actions ==================== */

    private void runDeployAsync() {
        if (busy) return;
        busy = true;
        deployBtn.setText(tr("Deploy...", "Deploying..."));
        new Thread(() -> {
            try {
                catalog.deploy();
                ui.post(() -> {
                    busy = false;
                    refreshAll();
                    host.onModsChanged();
                    toast(tr("Mods erfolgreich deployed.", "Mods deployed cleanly."));
                });
            } catch (Exception e) {
                ui.post(() -> {
                    busy = false;
                    refreshAll();
                    toast(tr("Deploy-Fehler: ", "Deploy error: ") + e.getMessage());
                });
            }
        }, "ac2-mod-deploy").start();
    }

    private void confirmPurge() {
        new AlertDialog.Builder(activity)
                .setTitle(tr("Deployed-Overlay leeren?", "Purge Deployed Mods?"))
                .setMessage(tr("Entfernt alle aktiven Mod-Overlays und deaktiviert .CT-Skripte beim n\u00E4chsten Start. Installierte Mods bleiben im Staging erhalten.",
                        "Clears deployed overlay files and active .CT manifest. Installed mods stay safely in staging."))
                .setPositiveButton("Purge", (d, w) -> {
                    catalog.purge();
                    refreshAll();
                    host.onModsChanged();
                    toast(tr("Mod-Overlay geleert.", "Deployed overlay purged."));
                })
                .setNegativeButton(tr("Abbrechen", "Cancel"), null)
                .show();
    }

    /* ==================== Rendering ==================== */

    void refreshAll() {
        if (dlg == null || !dlg.isShowing()) return;
        plan = catalog.analyzePlan();

        /* Profile spinner */
        suppressEvents = true;
        String[] pNames = new String[catalog.profiles.size()];
        int selIdx = 0;
        for (int i = 0; i < catalog.profiles.size(); i++) {
            AcbModCatalog.ModProfile p = catalog.profiles.get(i);
            pNames[i] = tr("Profil: ", "Profile: ") + p.name;
            if (p.id.equals(catalog.activeProfileId)) selIdx = i;
        }
        profileSpinner.setAdapter(makeSpinnerAdapter(pNames));
        profileSpinner.setSelection(selIdx, false);
        suppressEvents = false;

        /* Deploy button state */
        if (plan.dirty) {
            deployBtn.setText("Deploy *");
            deployBtn.setBackground(btnDrawable(COL_BG_WARN, COL_WARN));
            deployBtn.setTextColor(btnTextColors(COL_WARN));
        } else {
            deployBtn.setText(tr("Deployed \u2713", "Deployed \u2713"));
            deployBtn.setBackground(btnDrawable(COL_BG_OK, COL_OK));
            deployBtn.setTextColor(btnTextColors(COL_OK));
        }

        /* Sub-tab badges */
        subTabBtns[0].setText("Mods (" + catalog.mods.size() + ")");
        subTabBtns[1].setText(tr("Skripte .CT (", "Scripts .CT (") + plan.activeCtScripts + ")");
        subTabBtns[2].setText(tr("Konflikte (", "Conflicts (") + plan.conflicts.size() + ")");
        subTabBtns[3].setText(tr("VFS (", "VFS (") + plan.deployedFiles + ")");
        selectSubTab(activeSubTab);

        /* Summary bar */
        summaryBanner.setText(String.format(Locale.US,
                tr("Mods: %d aktiv / %d gesamt  \u00B7  .CT-Tabellen: %d (%d Skripte)  \u00B7  VFS-Dateien: %d  \u00B7  Konflikte: %d",
                   "Mods: %d active / %d total  \u00B7  .CT tables: %d (%d scripts)  \u00B7  VFS files: %d  \u00B7  Conflicts: %d"),
                plan.activeMods, catalog.mods.size(), plan.activeCtTables, plan.activeCtScripts,
                plan.deployedFiles, plan.conflicts.size()));
    }

    private void selectSubTab(int idx) {
        activeSubTab = idx;
        for (int i = 0; i < subTabBtns.length; i++) {
            boolean sel = (i == idx);
            subTabBtns[i].setBackground(btnDrawable(sel ? COL_BG_PRIMARY : COL_BG_BTN, sel ? COL_GOLD : COL_BORDER));
            subTabBtns[i].setTextColor(btnTextColors(sel ? COL_GOLD : COL_TEXT));
        }
        renderActiveSubTab();
    }

    private void renderActiveSubTab() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        switch (activeSubTab) {
            case 0: renderModsTab(); break;
            case 1: renderCtScriptsTab(); break;
            case 2: renderConflictsTab(); break;
            default: renderDeployedVfsTab(); break;
        }
    }

    private void renderModsTab() {
        if (catalog.mods.isEmpty()) {
            LinearLayout empty = new LinearLayout(activity);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 8, 1));
            empty.setPadding(dp(20), dp(24), dp(20), dp(24));

            TextView t = new TextView(activity);
            t.setText(tr("Noch keine Mods installiert", "No Mods Installed Yet"));
            t.setTextColor(COL_GOLD);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            empty.addView(t);

            TextView sub = new TextView(activity);
            sub.setText(tr(
                    "Lade Mods direkt \u00FCber \u2605 Nexus Mods herunter oder importiere eine lokale .CT- / .zip- / .forge-Datei.",
                    "Download mods directly via \u2605 Nexus Mods or import a local .CT / .zip / .forge file."));
            sub.setTextColor(COL_MUTED);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(6), 0, dp(14));
            empty.addView(sub);

            LinearLayout btns = new LinearLayout(activity);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            Button b1 = makeBtn("\u2605 " + tr("Nexus Mods durchsuchen", "Browse Nexus Mods"),
                    COL_BG_PRIMARY, COL_GOLD, COL_GOLD);
            b1.setOnClickListener(v -> openNexusHub());
            Button b2 = makeBtn(tr("+ Lokale .CT / .zip w\u00E4hlen", "+ Pick Local .CT / .zip"),
                    COL_BG_BTN, COL_BORDER, COL_TEXT);
            b2.setOnClickListener(v -> host.onPickModFile());
            btns.addView(b1, wrapLp(0));
            btns.addView(b2, wrapLp(8));
            empty.addView(btns);
            listContainer.addView(empty);
            return;
        }

        for (int i = 0; i < catalog.mods.size(); i++) {
            final int idx = i;
            final AcbModCatalog.ModEntry m = catalog.mods.get(i);
            if (!matchesFilter(m)) continue;

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(boxBg(COL_BG_INSET, m.enabled ? COL_GOLD : COL_BORDER, 7, 1));
            row.setPadding(dp(8), dp(7), dp(8), dp(7));

            CheckBox cb = new CheckBox(activity);
            cb.setChecked(m.enabled);
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(COL_GOLD));
            cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                m.enabled = isChecked;
                catalog.save();
                refreshAll();
                host.onModsChanged();
            });
            row.addView(cb);

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(6), 0, dp(6), 0);

            TextView title = new TextView(activity);
            title.setText("#" + (i + 1) + "  " + m.name);
            title.setTextColor(m.enabled ? COL_TEXT : COL_MUTED);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.4f);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(title);

            StringBuilder meta = new StringBuilder();
            if (m.hasCt()) meta.append("[.CT Nativ] ");
            if (m.hasForge()) meta.append("[.FORGE] ");
            if (m.hasAsi()) meta.append("[.ASI] ");
            if (m.nexusModId > 0) meta.append("Nexus #").append(m.nexusModId).append("  \u00B7  ");
            meta.append(m.files.size()).append(tr(" Dateien", " files"))
                .append(" (").append(AcbModCatalog.formatBytes(m.totalBytes)).append(")");
            TextView sub = new TextView(activity);
            sub.setText(meta.toString());
            sub.setTextColor(m.hasCt() ? COL_GOLD : COL_MUTED);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
            info.addView(sub);

            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button up = makeBtn("\u25B2", COL_BG_BTN, COL_BORDER, COL_TEXT);
            up.setEnabled(i > 0);
            up.setAlpha(i > 0 ? 1f : 0.35f);
            up.setOnClickListener(v -> { catalog.moveMod(idx, idx - 1); refreshAll(); });

            Button dn = makeBtn("\u25BC", COL_BG_BTN, COL_BORDER, COL_TEXT);
            dn.setEnabled(i < catalog.mods.size() - 1);
            dn.setAlpha(i < catalog.mods.size() - 1 ? 1f : 0.35f);
            dn.setOnClickListener(v -> { catalog.moveMod(idx, idx + 1); refreshAll(); });

            Button det = makeBtn(tr("Details", "Details"), COL_BG_BTN, COL_BORDER, COL_TEXT);
            det.setOnClickListener(v -> showModDetailsDialog(m));

            Button del = makeBtn("\u2715", COL_BG_ERR, COL_ERR, COL_ERR);
            del.setOnClickListener(v -> confirmDeleteMod(m));

            row.addView(up, wrapLp(4));
            row.addView(dn, wrapLp(4));
            row.addView(det, wrapLp(4));
            row.addView(del, wrapLp(4));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(5);
            listContainer.addView(row, rlp);
        }
    }

    private void renderCtScriptsTab() {
        boolean any = false;
        for (final AcbModCatalog.ModEntry m : catalog.mods) {
            if (!m.enabled || !m.hasCt()) continue;
            for (final String ctRel : m.ctFiles) {
                if (!AcbModCatalog.isPrimaryCt(m, ctRel)) continue;
                any = true;
                File ctFile = new File(catalog.getStagingDir(m), ctRel);
                List<AcbModCatalog.CtScriptMeta> metas = AcbModCatalog.parseCtMetadata(ctFile);

                TextView hdr = new TextView(activity);
                hdr.setText("\u26A1 " + m.name + "  (" + ctRel + ")");
                hdr.setTextColor(COL_GOLD);
                hdr.setTypeface(Typeface.DEFAULT_BOLD);
                hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                hdr.setPadding(dp(4), dp(6), dp(4), dp(4));
                listContainer.addView(hdr);

                if (ctRel.toLowerCase(Locale.ROOT).contains("definitive_ac2")) {
                    TextView tip = new TextView(activity);
                    tip.setText(tr(
                            "Controller-Steuerung (Definitive ACB Parkour): RS = Parkour Mode halten/toggeln, X = Vault, LB = Parkour Down, LT/RT = High Profile & Sprung-Modifikatoren. EaglePatch-Bridge & XInput-Sync laufen automatisch im Lazy JIT.",
                            "Controller Binds (Definitive ACB Parkour): RS = Parkour Mode, X = Vault, LB = Parkour Down, LT/RT = High Profile & jump modifiers. Built-in EaglePatch bridge & live XInput sync activate automatically in Lazy JIT."));
                    tip.setTextColor(COL_OK);
                    tip.setBackground(boxBg(COL_BG_OK, COL_OK, 6, 1));
                    tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
                    tip.setPadding(dp(10), dp(7), dp(10), dp(7));
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tlp.bottomMargin = dp(6);
                    listContainer.addView(tip, tlp);
                }

                for (final AcbModCatalog.CtScriptMeta cm : metas) {
                    if (!searchQuery.isEmpty() && !cm.description.toLowerCase(Locale.ROOT).contains(searchQuery)) continue;
                    LinearLayout r = new LinearLayout(activity);
                    r.setOrientation(LinearLayout.HORIZONTAL);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
                    r.setPadding(dp(8 + Math.min(cm.depth, 3) * 10), dp(5), dp(8), dp(5));

                    if (cm.isScript) {
                        CheckBox cb = new CheckBox(activity);
                        cb.setChecked(!m.disabledCtEntries.contains(cm.description));
                        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(COL_GOLD));
                        cb.setOnCheckedChangeListener((bv, checked) -> {
                            if (checked) m.disabledCtEntries.remove(cm.description);
                            else m.disabledCtEntries.add(cm.description);
                            catalog.save();
                            refreshAll();
                        });
                        r.addView(cb);
                        TextView tv = new TextView(activity);
                        tv.setText(cm.description);
                        tv.setTextColor(COL_TEXT);
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
                        r.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView tag = new TextView(activity);
                        tag.setText("AA");
                        tag.setTextColor(COL_GOLD);
                        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
                        r.addView(tag);
                    } else if (cm.varType.equalsIgnoreCase("Byte")) {
                        TextView tv = new TextView(activity);
                        tv.setText(cm.description + "  [" + cm.address + "]");
                        tv.setTextColor(COL_TEXT);
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
                        r.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        int curVal = m.ctOptionValues.containsKey(cm.description)
                                ? m.ctOptionValues.get(cm.description).intValue() : 0;
                        Button valBtn = makeBtn(curVal != 0 ? "ON (1)" : "OFF (0)",
                                curVal != 0 ? COL_BG_OK : COL_BG_BTN,
                                curVal != 0 ? COL_OK : COL_BORDER,
                                curVal != 0 ? COL_OK : COL_MUTED);
                        valBtn.setOnClickListener(v -> {
                            int next = (m.ctOptionValues.containsKey(cm.description)
                                    && m.ctOptionValues.get(cm.description).intValue() != 0) ? 0 : 1;
                            m.ctOptionValues.put(cm.description, (double) next);
                            catalog.save();
                            refreshAll();
                        });
                        r.addView(valBtn, wrapLp(6));
                    } else {
                        continue;
                    }

                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = dp(4);
                    listContainer.addView(r, lp);
                }
            }
        }
        if (!any) {
            TextView tv = new TextView(activity);
            tv.setText(tr("Keine aktiven .CT-Skripte. Installiere eine .CT-Datei \u00FCber \u2605 Nexus Mods oder + Import.",
                    "No active .CT scripts. Install a .CT file via \u2605 Nexus Mods or + Import."));
            tv.setTextColor(COL_MUTED);
            tv.setPadding(dp(12), dp(16), dp(12), dp(16));
            listContainer.addView(tv);
        }
    }

    private void renderConflictsTab() {
        if (plan.conflicts.isEmpty()) {
            TextView tv = new TextView(activity);
            tv.setText(tr("\u2713 Keine Dateikonflikte zwischen aktiven Mods.", "\u2713 No file conflicts between active mods."));
            tv.setTextColor(COL_OK);
            tv.setPadding(dp(12), dp(16), dp(12), dp(16));
            listContainer.addView(tv);
            return;
        }
        for (AcbModCatalog.ConflictItem ci : plan.conflicts) {
            LinearLayout r = new LinearLayout(activity);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setBackground(boxBg(COL_BG_WARN, COL_WARN, 6, 1));
            r.setPadding(dp(10), dp(7), dp(10), dp(7));
            TextView p = new TextView(activity);
            p.setText(ci.relativePath);
            p.setTextColor(COL_TEXT);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
            r.addView(p);
            TextView w = new TextView(activity);
            w.setText(tr("Gewinner (h\u00F6here Priorit\u00E4t): ", "Winner (higher priority): ") + ci.winnerModName
                    + "  \u00B7  " + tr("\u00DCberschreibt: ", "Overrides: ") + TextUtils.join(", ", ci.loserModNames));
            w.setTextColor(COL_WARN);
            w.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.4f);
            r.addView(w);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(5);
            listContainer.addView(r, lp);
        }
    }

    private void renderDeployedVfsTab() {
        if (plan.deployedSources.isEmpty()) {
            TextView tv = new TextView(activity);
            tv.setText(tr("Keine VFS-Datei-Overlays aktiv (reine .CT-Mods patchen direkt im Speicher ohne Spieldateien zu \u00FCberschreiben).",
                    "No VFS file overrides active (pure .CT mods patch guest memory directly without modifying game files)."));
            tv.setTextColor(COL_MUTED);
            tv.setPadding(dp(12), dp(16), dp(12), dp(16));
            listContainer.addView(tv);
            return;
        }
        for (Map.Entry<String, String> e : plan.deployedSources.entrySet()) {
            if (!searchQuery.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(searchQuery)) continue;
            TextView row = new TextView(activity);
            row.setText(e.getKey() + "   \u2190   " + e.getValue());
            row.setTextColor(COL_TEXT);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            row.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 5, 1));
            row.setPadding(dp(8), dp(6), dp(8), dp(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(4);
            listContainer.addView(row, lp);
        }
    }

    /* ==================== Mod Details & Profiles Dialogs ==================== */

    private void showModDetailsDialog(final AcbModCatalog.ModEntry m) {
        StringBuilder info = new StringBuilder();
        info.append(tr("Quelle: ", "Source: ")).append(m.sourceFile).append('\n');
        info.append(tr("Gr\u00F6\u00DFe: ", "Size: ")).append(AcbModCatalog.formatBytes(m.totalBytes))
            .append("  (").append(m.files.size()).append(tr(" Dateien)", " files)")).append('\n');
        if (m.nexusModId > 0) info.append("Nexus Mod ID: #").append(m.nexusModId).append('\n');
        info.append('\n').append(tr("Dateien:", "Files:")).append('\n');
        int lim = Math.min(m.files.size(), 40);
        for (int i = 0; i < lim; i++) info.append(" \u2022 ").append(m.files.get(i)).append('\n');
        if (m.files.size() > lim) info.append(" ... +").append(m.files.size() - lim).append(" more");

        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle(m.name)
                .setMessage(info.toString())
                .setPositiveButton(tr("Schlie\u00DFen", "Close"), null);
        if (m.hasCt()) {
            b.setNeutralButton(tr("Skripte (.CT) konfigurieren", "Configure .CT Scripts"), (d, w) -> selectSubTab(1));
        }
        if (m.nexusModId > 0) {
            b.setNegativeButton(tr("Auf Nexus \u00F6ffnen", "Open on Nexus"), (d, w) -> openNexusModId(m.nexusModId));
        }
        b.show();
    }

    private void confirmDeleteMod(final AcbModCatalog.ModEntry m) {
        new AlertDialog.Builder(activity)
                .setTitle(tr("Mod entfernen?", "Remove Mod?"))
                .setMessage(m.name)
                .setPositiveButton(tr("Entfernen", "Remove"), (d, w) -> {
                    catalog.removeMod(m);
                    refreshAll();
                    host.onModsChanged();
                })
                .setNegativeButton(tr("Abbrechen", "Cancel"), null)
                .show();
    }

    private void showProfilesDialog() {
        String[] actions = {
                tr("Neues Profil (leer)", "New Empty Profile"),
                tr("Aktuelles Profil klonen", "Clone Current Profile"),
                tr("Aktuelles Profil l\u00F6schen", "Delete Current Profile")
        };
        new AlertDialog.Builder(activity)
                .setTitle(tr("Mod-Profile", "Mod Profiles"))
                .setItems(actions, (d, which) -> {
                    if (which == 0 || which == 1) {
                        EditText ed = new EditText(activity);
                        ed.setHint(tr("Profilname...", "Profile name..."));
                        new AlertDialog.Builder(activity)
                                .setTitle(actions[which])
                                .setView(ed)
                                .setPositiveButton("OK", (d2, w2) -> {
                                    String nm = ed.getText().toString().trim();
                                    if (!nm.isEmpty()) {
                                        catalog.createProfile(nm, which == 1);
                                        refreshAll();
                                        host.onModsChanged();
                                    }
                                })
                                .setNegativeButton(tr("Abbrechen", "Cancel"), null)
                                .show();
                    } else if (which == 2) {
                        if (!catalog.deleteProfile(catalog.activeProfileId)) {
                            toast(tr("Letztes Profil kann nicht gel\u00F6scht werden.", "Cannot delete the last profile."));
                        } else {
                            refreshAll();
                            host.onModsChanged();
                        }
                    }
                })
                .show();
    }

    /* ==================== Helpers ==================== */

    private boolean matchesFilter(AcbModCatalog.ModEntry m) {
        if (!searchQuery.isEmpty() && !m.name.toLowerCase(Locale.ROOT).contains(searchQuery)
                && !m.sourceFile.toLowerCase(Locale.ROOT).contains(searchQuery)) return false;
        switch (statusFilter) {
            case 1: return m.enabled;
            case 2: return !m.enabled;
            case 3: return m.hasCt();
            case 4: return m.nonCtFileCount() > 0;
            default: return true;
        }
    }

    private void toast(String msg) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
    }

    private Button makeBtn(String text, int bg, int border, int textColor) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(btnTextColors(textColor));
        b.setPadding(dp(11), dp(5), dp(11), dp(5));
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setBackground(btnDrawable(bg, border));
        return b;
    }

    private android.content.res.ColorStateList btnTextColors(int normalColor) {
        return new android.content.res.ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{}
                },
                new int[]{0xFF101218, normalColor});
    }

    private StateListDrawable btnDrawable(int bg, int border) {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, boxBg(COL_GOLD, COL_GOLD, 6, 1));
        sl.addState(new int[]{android.R.attr.state_pressed}, boxBg(0xFF4A3B14, COL_GOLD, 6, 1));
        sl.addState(new int[]{}, boxBg(bg, border, 6, 1));
        return sl;
    }

    private Spinner makeSpinner() {
        Spinner s = new Spinner(activity);
        s.setBackground(boxBg(COL_BG_INSET, COL_BORDER, 6, 1));
        s.setPadding(dp(6), dp(2), dp(6), dp(2));
        return s;
    }

    private ArrayAdapter<String> makeSpinnerAdapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, items) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(COL_TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
                return tv;
            }
            @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextColor(COL_TEXT);
                tv.setBackgroundColor(COL_BG_PANEL);
                tv.setPadding(dp(10), dp(8), dp(10), dp(8));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                return tv;
            }
        };
        return a;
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
