package ch.plum.acrrecomp;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Persistent Vortex-style Mod Catalog, Profile Store, Conflict Analyzer, and Deployer
 * for Assassin's Creed: Revelations Recomp (Lazy JIT).
 *
 * <p>Storage layout under {@code <userDir>/mods/}:
 * <ul>
 *   <li>{@code catalog.json} — installed mods, profiles, priority order, per-mod CT options</li>
 *   <li>{@code staging/<modId>/} — extracted files for each installed mod (non-destructive)</li>
 *   <li>{@code deployed/} — active VFS overlay read by {@code runtime/src/k32_file.c} before base game files</li>
 *   <li>{@code active_ct.json} — manifest of active Cheat Engine {@code .CT} tables + options read by {@code jit/src/ce_table.rs}</li>
 * </ul>
 */
final class AcbModCatalog {

    static final class CtScriptMeta {
        final String id;
        final String description;
        final String varType;
        final String address;
        final boolean isScript;
        final int depth;

        CtScriptMeta(String id, String description, String varType, String address, boolean isScript, int depth) {
            this.id = id;
            this.description = description;
            this.varType = varType;
            this.address = address;
            this.isScript = isScript;
            this.depth = depth;
        }
    }

    static final class ModEntry {
        String id;
        String name;
        String version = "";
        String author = "";
        String sourceFile = "";
        int nexusModId = -1;
        boolean enabled = true;
        long totalBytes;
        long installedAtMs;
        final List<String> files = new ArrayList<>();         // relative paths inside staging/<id>/
        final List<String> ctFiles = new ArrayList<>();       // relative paths to .ct files
        final Set<String> disabledCtEntries = new LinkedHashSet<>();
        final Map<String, Double> ctOptionValues = new LinkedHashMap<>();

        boolean hasCt() { return !ctFiles.isEmpty(); }
        boolean hasForge() {
            for (String f : files) if (f.toLowerCase(Locale.ROOT).endsWith(".forge")) return true;
            return false;
        }
        boolean hasAsi() {
            for (String f : files) if (f.toLowerCase(Locale.ROOT).endsWith(".asi")) return true;
            return false;
        }
        int nonCtFileCount() { return Math.max(0, files.size() - ctFiles.size()); }
    }

    static final class ModProfile {
        String id;
        String name;
        final List<String> modOrder = new ArrayList<>();
        final Set<String> enabledMods = new LinkedHashSet<>();

        ModProfile(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static final class ConflictItem {
        final String relativePath;
        final String winnerModName;
        final List<String> loserModNames = new ArrayList<>();

        ConflictItem(String relativePath, String winnerModName) {
            this.relativePath = relativePath;
            this.winnerModName = winnerModName;
        }
    }

    static final class DeploySummary {
        int activeMods;
        int deployedFiles;
        int activeCtTables;
        int activeCtScripts;
        boolean dirty;
        final List<ConflictItem> conflicts = new ArrayList<>();
        final Map<String, String> deployedSources = new LinkedHashMap<>(); // relPath -> modName
    }

    private final File modsRoot;
    private final File stagingRoot;
    private final File deployedRoot;
    private final File catalogFile;
    private final File activeCtFile;

    final List<ModEntry> mods = new ArrayList<>();
    final List<ModProfile> profiles = new ArrayList<>();
    String activeProfileId = "default";
    String deployedFingerprint = "";

    AcbModCatalog(File userDir) {
        this.modsRoot = new File(userDir, "mods");
        this.stagingRoot = new File(modsRoot, "staging");
        this.deployedRoot = new File(modsRoot, "deployed");
        this.catalogFile = new File(modsRoot, "catalog.json");
        this.activeCtFile = new File(modsRoot, "active_ct.json");
        load();
    }

    File getModsRoot() { return modsRoot; }
    File getDownloadsDir() { return new File(modsRoot, "downloads"); }
    File getStagingDir(ModEntry m) { return new File(stagingRoot, m.id); }

    /* ==================== Load / Save ==================== */

    void load() {
        mods.clear();
        profiles.clear();
        activeProfileId = "default";
        deployedFingerprint = "";

        if (catalogFile.isFile()) {
            try {
                String raw = readText(catalogFile);
                JSONObject root = new JSONObject(raw);
                activeProfileId = root.optString("activeProfileId", "default");
                deployedFingerprint = root.optString("deployedFingerprint", "");

                JSONArray mArr = root.optJSONArray("mods");
                if (mArr != null) {
                    for (int i = 0; i < mArr.length(); i++) {
                        JSONObject o = mArr.getJSONObject(i);
                        ModEntry m = new ModEntry();
                        m.id = o.optString("id", "mod_" + i);
                        m.name = o.optString("name", m.id);
                        m.version = o.optString("version", "");
                        m.author = o.optString("author", "");
                        m.sourceFile = o.optString("sourceFile", "");
                        m.nexusModId = o.optInt("nexusModId", -1);
                        m.enabled = o.optBoolean("enabled", true);
                        m.totalBytes = o.optLong("totalBytes", 0L);
                        m.installedAtMs = o.optLong("installedAtMs", 0L);
                        JSONArray fa = o.optJSONArray("files");
                        if (fa != null) for (int k = 0; k < fa.length(); k++) m.files.add(fa.getString(k));
                        JSONArray cta = o.optJSONArray("ctFiles");
                        if (cta != null) for (int k = 0; k < cta.length(); k++) m.ctFiles.add(cta.getString(k));
                        JSONArray da = o.optJSONArray("disabledCtEntries");
                        if (da != null) for (int k = 0; k < da.length(); k++) m.disabledCtEntries.add(da.getString(k));
                        JSONObject vo = o.optJSONObject("ctOptionValues");
                        if (vo != null) {
                            Iterator<String> it = vo.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                m.ctOptionValues.put(k, vo.optDouble(k, 0.0));
                            }
                        }
                        if (getStagingDir(m).isDirectory()) {
                            mods.add(m);
                        }
                    }
                }

                JSONArray pArr = root.optJSONArray("profiles");
                if (pArr != null) {
                    for (int i = 0; i < pArr.length(); i++) {
                        JSONObject o = pArr.getJSONObject(i);
                        ModProfile p = new ModProfile(o.optString("id", "p" + i), o.optString("name", "Profile"));
                        JSONArray oa = o.optJSONArray("modOrder");
                        if (oa != null) for (int k = 0; k < oa.length(); k++) p.modOrder.add(oa.getString(k));
                        JSONArray ea = o.optJSONArray("enabledMods");
                        if (ea != null) for (int k = 0; k < ea.length(); k++) p.enabledMods.add(ea.getString(k));
                        profiles.add(p);
                    }
                }
            } catch (Throwable ignored) { }
        }

        if (profiles.isEmpty()) {
            ModProfile def = new ModProfile("default", "Standard");
            for (ModEntry m : mods) {
                def.modOrder.add(m.id);
                if (m.enabled) def.enabledMods.add(m.id);
            }
            profiles.add(def);
            activeProfileId = "default";
        }
        syncActiveProfileToState();
    }

    void save() {
        syncStateToActiveProfile();
        try {
            modsRoot.mkdirs();
            JSONObject root = new JSONObject();
            root.put("activeProfileId", activeProfileId);
            root.put("deployedFingerprint", deployedFingerprint);

            JSONArray mArr = new JSONArray();
            for (ModEntry m : mods) {
                JSONObject o = new JSONObject();
                o.put("id", m.id);
                o.put("name", m.name);
                o.put("version", m.version);
                o.put("author", m.author);
                o.put("sourceFile", m.sourceFile);
                o.put("nexusModId", m.nexusModId);
                o.put("enabled", m.enabled);
                o.put("totalBytes", m.totalBytes);
                o.put("installedAtMs", m.installedAtMs);
                o.put("files", new JSONArray(m.files));
                o.put("ctFiles", new JSONArray(m.ctFiles));
                o.put("disabledCtEntries", new JSONArray(m.disabledCtEntries));
                JSONObject vo = new JSONObject();
                for (Map.Entry<String, Double> e : m.ctOptionValues.entrySet()) vo.put(e.getKey(), e.getValue());
                o.put("ctOptionValues", vo);
                mArr.put(o);
            }
            root.put("mods", mArr);

            JSONArray pArr = new JSONArray();
            for (ModProfile p : profiles) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("modOrder", new JSONArray(p.modOrder));
                o.put("enabledMods", new JSONArray(p.enabledMods));
                pArr.put(o);
            }
            root.put("profiles", pArr);
            writeText(catalogFile, root.toString(2));
        } catch (Throwable ignored) { }
    }

    ModProfile activeProfile() {
        for (ModProfile p : profiles) if (p.id.equals(activeProfileId)) return p;
        if (!profiles.isEmpty()) {
            activeProfileId = profiles.get(0).id;
            return profiles.get(0);
        }
        ModProfile def = new ModProfile("default", "Standard");
        profiles.add(def);
        activeProfileId = "default";
        return def;
    }

    void syncStateToActiveProfile() {
        ModProfile p = activeProfile();
        p.modOrder.clear();
        p.enabledMods.clear();
        for (ModEntry m : mods) {
            p.modOrder.add(m.id);
            if (m.enabled) p.enabledMods.add(m.id);
        }
    }

    void syncActiveProfileToState() {
        ModProfile p = activeProfile();
        Map<String, ModEntry> byId = new HashMap<>();
        for (ModEntry m : mods) byId.put(m.id, m);
        List<ModEntry> ordered = new ArrayList<>();
        for (String id : p.modOrder) {
            ModEntry m = byId.remove(id);
            if (m != null) ordered.add(m);
        }
        ordered.addAll(byId.values());
        mods.clear();
        mods.addAll(ordered);
        for (ModEntry m : mods) {
            m.enabled = p.enabledMods.contains(m.id);
        }
    }

    void switchProfile(String profileId) {
        syncStateToActiveProfile();
        activeProfileId = profileId;
        syncActiveProfileToState();
        save();
    }

    ModProfile createProfile(String name, boolean cloneCurrent) {
        syncStateToActiveProfile();
        String id = "prof_" + System.currentTimeMillis();
        ModProfile p = new ModProfile(id, name);
        if (cloneCurrent) {
            ModProfile cur = activeProfile();
            p.modOrder.addAll(cur.modOrder);
            p.enabledMods.addAll(cur.enabledMods);
        } else {
            for (ModEntry m : mods) p.modOrder.add(m.id);
        }
        profiles.add(p);
        activeProfileId = id;
        syncActiveProfileToState();
        save();
        return p;
    }

    boolean deleteProfile(String profileId) {
        if (profiles.size() <= 1) return false;
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id.equals(profileId)) {
                profiles.remove(i);
                if (activeProfileId.equals(profileId)) {
                    activeProfileId = profiles.get(0).id;
                    syncActiveProfileToState();
                }
                save();
                return true;
            }
        }
        return false;
    }

    /* ==================== Import (.CT / .ZIP / .FORGE / .ASI / Folder) ==================== */

    ModEntry importLocalFile(File src, String displayName, int nexusModId) throws IOException {
        if (src == null || !src.isFile()) throw new IOException("File not found");
        String fname = src.getName();
        String low = fname.toLowerCase(Locale.ROOT);
        String cleanName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim() : stripExt(fname);
        String id = makeModId(cleanName);
        File stage = new File(stagingRoot, id);
        if (!stage.mkdirs() && !stage.isDirectory()) throw new IOException("Cannot create staging dir");

        try {
            if (low.endsWith(".zip")) {
                extractZip(src, stage);
            } else {
                copyFile(src, new File(stage, fname));
            }
            return finalizeImportedMod(id, cleanName, fname, nexusModId, stage);
        } catch (IOException e) {
            deleteTree(stage);
            throw e;
        }
    }

    ModEntry importFromUri(Context ctx, Uri uri) throws IOException {
        String fname = queryDisplayName(ctx, uri);
        if (fname == null || fname.isEmpty()) fname = "imported_mod.zip";
        File tmpDir = new File(modsRoot, "tmp");
        tmpDir.mkdirs();
        File tmp = new File(tmpDir, fname.replaceAll("[/\\\\:*?\"<>|]", "_"));
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("Cannot open selected file");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
        try {
            return importLocalFile(tmp, stripExt(fname), inferNexusId(fname));
        } finally {
            tmp.delete();
        }
    }

    ModEntry importFromTreeUri(Context ctx, Uri treeUri) throws IOException {
        String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        String folderName = rootDocId;
        int sep = Math.max(folderName.lastIndexOf('/'), folderName.lastIndexOf(':'));
        if (sep >= 0 && sep + 1 < folderName.length()) folderName = folderName.substring(sep + 1);
        if (folderName == null || folderName.isEmpty()) folderName = "Imported Mod";

        String id = makeModId(folderName);
        File stage = new File(stagingRoot, id);
        if (!stage.mkdirs() && !stage.isDirectory()) throw new IOException("Cannot create staging dir");
        try {
            copyDocumentTree(ctx, treeUri, rootDocId, stage);
            return finalizeImportedMod(id, folderName, folderName, inferNexusId(folderName), stage);
        } catch (IOException e) {
            deleteTree(stage);
            throw e;
        }
    }

    private ModEntry finalizeImportedMod(String id, String name, String sourceFile, int nexusModId, File stage) throws IOException {
        flattenSingleTopDir(stage);
        List<String> files = new ArrayList<>();
        List<String> ctFiles = new ArrayList<>();
        long[] bytes = new long[1];
        scanStage(stage, "", files, ctFiles, bytes);
        if (files.isEmpty()) {
            deleteTree(stage);
            throw new IOException("Archive/folder contains no usable mod files");
        }
        Collections.sort(files);
        Collections.sort(ctFiles);

        // If archive contains both a primary .CT and an "_Alt.CT" / "_Merged.CT", prefer the
        // primary matching .CT (e.g. Definitive_ACB_v10.CT) and keep only non-Alt primary by default
        // if multiple ACB variants are shipped in one archive.
        ModEntry m = new ModEntry();
        m.id = id;
        m.name = name;
        m.sourceFile = sourceFile;
        m.nexusModId = nexusModId > 0 ? nexusModId : inferNexusId(sourceFile);
        m.enabled = true;
        m.totalBytes = bytes[0];
        m.installedAtMs = System.currentTimeMillis();
        m.files.addAll(files);
        m.ctFiles.addAll(ctFiles);

        mods.add(m);
        activeProfile().modOrder.add(m.id);
        activeProfile().enabledMods.add(m.id);
        save();
        return m;
    }

    void removeMod(ModEntry m) {
        mods.remove(m);
        for (ModProfile p : profiles) {
            p.modOrder.remove(m.id);
            p.enabledMods.remove(m.id);
        }
        deleteTree(getStagingDir(m));
        save();
    }

    void moveMod(int fromIdx, int toIdx) {
        if (fromIdx < 0 || fromIdx >= mods.size() || toIdx < 0 || toIdx >= mods.size() || fromIdx == toIdx) return;
        ModEntry m = mods.remove(fromIdx);
        mods.add(toIdx, m);
        save();
    }

    /* ==================== Analysis, Deploy & Purge ==================== */

    String computeDesiredFingerprint() {
        StringBuilder sb = new StringBuilder();
        for (ModEntry m : mods) {
            if (!m.enabled) continue;
            sb.append(m.id).append('|').append(m.files.size()).append('|');
            List<String> dis = new ArrayList<>(m.disabledCtEntries);
            Collections.sort(dis);
            for (String d : dis) sb.append('D').append(d).append(',');
            for (Map.Entry<String, Double> e : m.ctOptionValues.entrySet()) {
                sb.append('V').append(e.getKey()).append('=').append(e.getValue()).append(',');
            }
            sb.append(';');
        }
        return Integer.toHexString(sb.toString().hashCode());
    }

    DeploySummary analyzePlan() {
        DeploySummary sum = new DeploySummary();
        Map<String, List<String>> owners = new LinkedHashMap<>(); // lowerRelPath -> list of mod names (low->high priority)
        Map<String, String> canonicalPath = new HashMap<>();

        for (ModEntry m : mods) {
            if (!m.enabled) continue;
            sum.activeMods++;
            for (String rel : m.files) {
                String low = rel.toLowerCase(Locale.ROOT);
                if (low.endsWith(".ct")) {
                    if (isPrimaryCt(m, rel)) {
                        sum.activeCtTables++;
                        List<CtScriptMeta> entries = parseCtMetadata(new File(getStagingDir(m), rel));
                        for (CtScriptMeta cm : entries) {
                            if (cm.isScript && !m.disabledCtEntries.contains(cm.description)) {
                                sum.activeCtScripts++;
                            }
                        }
                    }
                    continue;
                }
                if (isDocNoise(low)) continue;
                canonicalPath.put(low, rel);
                owners.computeIfAbsent(low, k -> new ArrayList<>()).add(m.name);
            }
        }

        for (Map.Entry<String, List<String>> e : owners.entrySet()) {
            List<String> list = e.getValue();
            String winner = list.get(list.size() - 1);
            String rel = canonicalPath.get(e.getKey());
            sum.deployedSources.put(rel, winner);
            sum.deployedFiles++;
            if (list.size() > 1) {
                ConflictItem ci = new ConflictItem(rel, winner);
                for (int i = 0; i < list.size() - 1; i++) ci.loserModNames.add(list.get(i));
                sum.conflicts.add(ci);
            }
        }
        sum.dirty = !computeDesiredFingerprint().equals(deployedFingerprint);
        return sum;
    }

    DeploySummary deploy() throws IOException {
        deleteTree(deployedRoot);
        deployedRoot.mkdirs();

        JSONArray ctTables = new JSONArray();
        for (ModEntry m : mods) {
            if (!m.enabled) continue;
            File stage = getStagingDir(m);
            for (String rel : m.files) {
                String low = rel.toLowerCase(Locale.ROOT);
                File src = new File(stage, rel);
                if (!src.isFile()) continue;
                if (low.endsWith(".ct")) {
                    if (!isPrimaryCt(m, rel)) continue;
                    JSONObject tb = new JSONObject();
                    try {
                        tb.put("path", src.getAbsolutePath());
                        tb.put("modName", m.name);
                        tb.put("disabled", new JSONArray(m.disabledCtEntries));
                        JSONObject vals = new JSONObject();
                        for (Map.Entry<String, Double> ve : m.ctOptionValues.entrySet()) {
                            vals.put(ve.getKey(), ve.getValue());
                        }
                        tb.put("values", vals);
                        ctTables.put(tb);
                    } catch (Throwable ignored) { }
                    continue;
                }
                if (isDocNoise(low)) continue;
                File dst = new File(deployedRoot, rel);
                if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
                copyFile(src, dst);
            }
        }

        try {
            JSONObject manifest = new JSONObject();
            manifest.put("tables", ctTables);
            writeText(activeCtFile, manifest.toString(2));
        } catch (Throwable t) {
            throw new IOException("Failed writing active_ct.json: " + t.getMessage(), t);
        }

        deployedFingerprint = computeDesiredFingerprint();
        save();
        return analyzePlan();
    }

    void purge() {
        deleteTree(deployedRoot);
        if (activeCtFile.exists()) activeCtFile.delete();
        deployedFingerprint = "";
        save();
    }

    /** Ensure deployed state matches active mods right before launching the game. */
    void ensureDeployedQuiet() {
        if (!computeDesiredFingerprint().equals(deployedFingerprint)) {
            try { deploy(); } catch (Throwable ignored) { }
        }
    }

    int activeModCount() {
        int n = 0;
        for (ModEntry m : mods) if (m.enabled) n++;
        return n;
    }

    /* ==================== Cheat Engine .CT Metadata Parser ==================== */

    /** If a mod archive ships both primary and `_Alt.CT` / `_Merged.CT` variants, pick primary by default. */
    static boolean isPrimaryCt(ModEntry m, String ctRel) {
        if (m.ctFiles.size() <= 1) return true;
        String low = ctRel.toLowerCase(Locale.ROOT);
        boolean hasNormal = false;
        for (String c : m.ctFiles) {
            String cl = c.toLowerCase(Locale.ROOT);
            if (!cl.contains("_alt") && !cl.contains("_merged") && !cl.contains("alt.")) {
                hasNormal = true;
                break;
            }
        }
        if (hasNormal && (low.contains("_alt") || low.contains("_merged") || low.contains("alt."))) {
            return false;
        }
        return true;
    }

    private static final Pattern TAG_ID = Pattern.compile("<ID>\\s*([^<]*)\\s*</ID>");
    private static final Pattern TAG_DESC = Pattern.compile("<Description>\\s*([^<]*)\\s*</Description>");
    private static final Pattern TAG_VT = Pattern.compile("<VariableType>\\s*([^<]*)\\s*</VariableType>");
    private static final Pattern TAG_ADDR = Pattern.compile("<Address>\\s*([^<]*)\\s*</Address>");

    static List<CtScriptMeta> parseCtMetadata(File ctFile) {
        List<CtScriptMeta> out = new ArrayList<>();
        if (ctFile == null || !ctFile.isFile()) return out;
        try {
            String xml = readText(ctFile);
            int idx = xml.indexOf("<CheatEntries");
            if (idx < 0) return out;
            int gt = xml.indexOf('>', idx);
            if (gt < 0) return out;
            parseCtEntriesRecursive(xml, gt + 1, xml.length(), 0, out);
        } catch (Throwable ignored) { }
        return out;
    }

    private static void parseCtEntriesRecursive(String xml, int start, int end, int depth, List<CtScriptMeta> out) {
        int pos = start;
        while (pos < end) {
            int open = xml.indexOf("<CheatEntry", pos);
            if (open < 0 || open >= end) break;
            int tagEnd = xml.indexOf('>', open);
            if (tagEnd < 0 || tagEnd >= end) break;
            int close = findMatchingClose(xml, "CheatEntry", tagEnd + 1, end);
            if (close < 0) break;

            int subEntries = xml.indexOf("<CheatEntries", tagEnd + 1);
            int headerEnd = (subEntries >= 0 && subEntries < close) ? subEntries : close;
            String header = xml.substring(tagEnd + 1, headerEnd);

            String id = matchGroup(TAG_ID, header);
            String desc = unescapeXml(matchGroup(TAG_DESC, header)).trim();
            if (desc.startsWith("\"") && desc.endsWith("\"") && desc.length() >= 2) {
                desc = desc.substring(1, desc.length() - 1).trim();
            }
            String vt = matchGroup(TAG_VT, header);
            String addr = matchGroup(TAG_ADDR, header);
            boolean isScript = header.contains("<AssemblerScript");

            if (!desc.isEmpty() && !desc.replace("-", "").trim().isEmpty()) {
                if (isScript || (!addr.isEmpty() && (vt.equalsIgnoreCase("Byte") || vt.equalsIgnoreCase("4 Bytes") || vt.equalsIgnoreCase("Float")))) {
                    out.add(new CtScriptMeta(id, desc, vt, addr, isScript, depth));
                }
            }

            if (subEntries >= 0 && subEntries < close) {
                int subGt = xml.indexOf('>', subEntries);
                int subClose = findMatchingClose(xml, "CheatEntries", subGt + 1, close);
                if (subGt > 0 && subClose > subGt) {
                    parseCtEntriesRecursive(xml, subGt + 1, subClose, depth + 1, out);
                }
            }
            pos = close + "</CheatEntry>".length();
        }
    }

    private static int findMatchingClose(String xml, String tag, int afterOpen, int limit) {
        String openPat = "<" + tag;
        String closePat = "</" + tag + ">";
        int depth = 1;
        int pos = afterOpen;
        while (pos < limit) {
            int lt = xml.indexOf('<', pos);
            if (lt < 0 || lt >= limit) return -1;
            if (xml.startsWith(closePat, lt)) {
                depth--;
                if (depth == 0) return lt;
                pos = lt + closePat.length();
            } else if (xml.startsWith(openPat, lt)) {
                int an = lt + openPat.length();
                if (an < limit && (xml.charAt(an) == '>' || xml.charAt(an) == ' ' || xml.charAt(an) == '/')) {
                    int gt = xml.indexOf('>', lt);
                    if (gt < 0 || gt >= limit) return -1;
                    if (xml.charAt(gt - 1) != '/') depth++;
                    pos = gt + 1;
                } else {
                    pos = lt + 1;
                }
            } else {
                pos = lt + 1;
            }
        }
        return -1;
    }

    private static String matchGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String unescapeXml(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">");
    }

    /* ==================== Utilities ==================== */

    private static boolean isDocNoise(String low) {
        return low.endsWith(".txt") || low.endsWith(".md") || low.endsWith(".pdf")
                || low.endsWith(".url") || low.endsWith(".jpg") || low.endsWith(".png")
                || low.endsWith(".gif") || low.startsWith("__macosx/");
    }

    private static int inferNexusId(String name) {
        if (name == null) return -1;
        // Standard Nexus archive naming: "<ModName>-<modId>-<ver>-<ts>.zip"
        Matcher m = Pattern.compile("-(\\d{1,7})-[0-9A-Za-z._-]+-\\d{8,}\\.").matcher(name);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) { }
        }
        if (name.toLowerCase(Locale.ROOT).contains("definitive_ac2")
                || name.toLowerCase(Locale.ROOT).contains("parkour")) {
            return 132;
        }
        return -1;
    }

    private static String stripExt(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private String makeModId(String base) {
        String slug = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        if (slug.isEmpty()) slug = "mod";
        if (slug.length() > 32) slug = slug.substring(0, 32);
        String cand = slug;
        int i = 2;
        while (new File(stagingRoot, cand).exists()) cand = slug + "_" + (i++);
        return cand;
    }

    private static void extractZip(File zipFile, File destDir) throws IOException {
        String destCanon = destDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry ze;
            byte[] buf = new byte[65536];
            while ((ze = zis.getNextEntry()) != null) {
                String name = ze.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) continue;
                if (name.toLowerCase(Locale.ROOT).startsWith("__macosx/")) continue;
                File out = new File(destDir, name);
                if (!out.getCanonicalPath().startsWith(destCanon)) continue;
                if (ze.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(out))) {
                        int n;
                        while ((n = zis.read(buf)) != -1) bos.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static void copyDocumentTree(Context ctx, Uri treeUri, String docId, File destDir) throws IOException {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        String[] proj = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor c = ctx.getContentResolver().query(childrenUri, proj, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (name == null || name.isEmpty() || name.startsWith(".")) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    File sub = new File(destDir, name);
                    sub.mkdirs();
                    copyDocumentTree(ctx, treeUri, childId, sub);
                } else {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    File out = new File(destDir, name);
                    try (InputStream in = ctx.getContentResolver().openInputStream(fileUri);
                         FileOutputStream fos = new FileOutputStream(out)) {
                        if (in == null) continue;
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static void flattenSingleTopDir(File stage) {
        // Unwrap a single outer wrapper directory (e.g., "Definitive ACB Parkour Mod/") unless it is a game subdir
        for (int depth = 0; depth < 3; depth++) {
            File[] kids = stage.listFiles();
            if (kids == null || kids.length != 1 || !kids[0].isDirectory()) break;
            String nm = kids[0].getName().toLowerCase(Locale.ROOT);
            if (nm.equals("videos") || nm.equals("sounddata") || nm.equals("resources") || nm.equals("scripts")) break;
            File inner = kids[0];
            File[] innerKids = inner.listFiles();
            if (innerKids == null) break;
            for (File ik : innerKids) {
                ik.renameTo(new File(stage, ik.getName()));
            }
            inner.delete();
        }
    }

    private static void scanStage(File dir, String prefix, List<String> files, List<String> ctFiles, long[] bytes) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String rel = prefix.isEmpty() ? f.getName() : (prefix + "/" + f.getName());
            if (f.isDirectory()) {
                scanStage(f, rel, files, ctFiles, bytes);
            } else if (f.isFile()) {
                files.add(rel);
                bytes[0] += f.length();
                if (rel.toLowerCase(Locale.ROOT).endsWith(".ct")) ctFiles.add(rel);
            }
        }
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Throwable ignored) { }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : "mod.zip";
    }

    static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 65536);
             BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(dst), 65536)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    static String readText(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static void writeText(File f, String content) throws IOException {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    static String formatBytes(long b) {
        if (b >= 1024L * 1024L * 1024L) return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
        if (b >= 1024L * 1024L) return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
        if (b >= 1024L) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        return b + " B";
    }
}
