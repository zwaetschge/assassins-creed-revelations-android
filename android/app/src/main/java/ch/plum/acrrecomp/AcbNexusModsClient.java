package ch.plum.acrrecomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Nexus Mods API v1 + HTTPS archive download client for Assassin's Creed: Revelations.
 * Ported from the established Skyrim SE64 Android Mod Manager.
 *
 * <p>Supports:
 * <ul>
 *   <li>User's own Personal API Key validation, trending/latest/updated feeds, mod metadata &amp; file lists</li>
 *   <li>Direct CDN downloads for Premium accounts (API v1) AND Free accounts (via {@code nxm://}
 *       signed key/expires OR built-in Nexus Browser WebView download interception)</li>
 *   <li>Browse &amp; search Assassin's Creed: Revelations mods directly on Nexus Mods</li>
 * </ul>
 */
final class AcbNexusModsClient {
    static final String GAME_DOMAIN = "assassinscreedrevelations";
    static final String API_BASE = "https://api.nexusmods.com/v1";
    static final String WEB_BASE = "https://www.nexusmods.com/" + GAME_DOMAIN;
    static final String API_KEY_HELP_URL = "https://next.nexusmods.com/settings/api-keys";
    private static final String USER_AGENT = "ACRRecompAndroid/0.1.0 (Android; DirectModManager)";
    private static final String PREFS = "acr_nexus_prefs";
    private static final String KEY_API = "api_key";
    private static final String KEY_USER = "user_name";
    private static final String KEY_PREMIUM = "is_premium";

    private static final Pattern MOD_URL_ID = Pattern.compile(
            "(?:nexusmods\\.com/assassinscreedrevelations/mods/|nxm://assassinscreedrevelations/mods/)(\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PURE_DIGITS = Pattern.compile("^\\s*#?(\\d{1,8})\\s*$");
    private static final Pattern CD_FILENAME = Pattern.compile(
            "filename\\*?=(?:UTF-8''|\"?)([^\";]+)", Pattern.CASE_INSENSITIVE);

    private static final LruCache<String, Bitmap> THUMB_CACHE = new LruCache<String, Bitmap>(24) {
        @Override protected int sizeOf(String key, Bitmap value) { return 1; }
    };

    static final class UserInfo {
        final String name;
        final boolean isPremium;
        final boolean isSupporter;
        final String profileUrl;

        UserInfo(String name, boolean isPremium, boolean isSupporter, String profileUrl) {
            this.name = name;
            this.isPremium = isPremium;
            this.isSupporter = isSupporter;
            this.profileUrl = profileUrl;
        }
    }

    static final class ModCard {
        final int modId;
        final String name;
        final String summary;
        final String author;
        final String version;
        final String pictureUrl;
        final int endorsements;
        final String tag;

        ModCard(int modId, String name, String summary, String author, String version,
                String pictureUrl, int endorsements, String tag) {
            this.modId = modId;
            this.name = name;
            this.summary = summary;
            this.author = author;
            this.version = version;
            this.pictureUrl = pictureUrl;
            this.endorsements = endorsements;
            this.tag = tag;
        }
    }

    static final class ModFile {
        final int fileId;
        final String name;
        final String fileName;
        final String version;
        final String categoryName;
        final int categoryId;
        final long sizeKb;
        final String description;
        final boolean isPrimary;

        ModFile(int fileId, String name, String fileName, String version, String categoryName,
                int categoryId, long sizeKb, String description, boolean isPrimary) {
            this.fileId = fileId;
            this.name = name;
            this.fileName = fileName;
            this.version = version;
            this.categoryName = categoryName;
            this.categoryId = categoryId;
            this.sizeKb = sizeKb;
            this.description = description;
            this.isPrimary = isPrimary;
        }
    }

    static final class NxmLink {
        final String gameDomain;
        final int modId;
        final int fileId;
        final String key;
        final String expires;

        NxmLink(String gameDomain, int modId, int fileId, String key, String expires) {
            this.gameDomain = gameDomain;
            this.modId = modId;
            this.fileId = fileId;
            this.key = key;
            this.expires = expires;
        }
    }

    interface DownloadProgress {
        void onProgress(long downloadedBytes, long totalBytes, long bytesPerSec);
    }

    private AcbNexusModsClient() {}

    /* ==================== Local Preferences ==================== */

    static String loadApiKey(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.getString(KEY_API, "").trim();
    }

    static void saveApiKey(Context ctx, String apiKey, UserInfo user) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        ed.putString(KEY_API, apiKey == null ? "" : apiKey.trim());
        if (user != null) {
            ed.putString(KEY_USER, user.name);
            ed.putBoolean(KEY_PREMIUM, user.isPremium);
        } else {
            ed.remove(KEY_USER);
            ed.remove(KEY_PREMIUM);
        }
        ed.apply();
    }

    static String cachedUserName(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_USER, "");
    }

    static boolean cachedIsPremium(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PREMIUM, false);
    }

    /* ==================== URL / NXM Parsing ==================== */

    static int parseModId(String input) {
        if (input == null) return -1;
        Matcher m1 = PURE_DIGITS.matcher(input);
        if (m1.find()) {
            try { return Integer.parseInt(m1.group(1)); } catch (NumberFormatException ignored) {}
        }
        Matcher m2 = MOD_URL_ID.matcher(input);
        if (m2.find()) {
            try { return Integer.parseInt(m2.group(1)); } catch (NumberFormatException ignored) {}
        }
        return -1;
    }

    /** Parses {@code nxm://assassinscreedrevelations/mods/<modId>/files/<fileId>?key=...&expires=...}. */
    static NxmLink parseNxmUri(String raw) {
        if (raw == null || !raw.toLowerCase(Locale.ROOT).startsWith("nxm://")) return null;
        try {
            Uri u = Uri.parse(raw);
            String domain = u.getHost();
            if (domain == null || domain.isEmpty()) return null;
            List<String> segs = u.getPathSegments();
            if (segs == null || segs.size() < 4) return null;
            if (!"mods".equalsIgnoreCase(segs.get(0)) || !"files".equalsIgnoreCase(segs.get(2))) return null;
            int modId = Integer.parseInt(segs.get(1));
            int fileId = Integer.parseInt(segs.get(3));
            String key = u.getQueryParameter("key");
            String expires = u.getQueryParameter("expires");
            return new NxmLink(domain.toLowerCase(Locale.ROOT), modId, fileId,
                    key == null ? "" : key, expires == null ? "" : expires);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Curated ACR essentials for quick lookup on Nexus Mods. */
    static List<ModCard> curatedEssentials(boolean de) {
        return Collections.emptyList();
    }

    /* ==================== REST API v1 Calls ==================== */

    static UserInfo validateKey(String apiKey) throws IOException {
        String body = httpGetJson(API_BASE + "/users/validate.json", apiKey);
        try {
            JSONObject o = new JSONObject(body);
            return new UserInfo(
                    o.optString("name", "Nexus User"),
                    o.optBoolean("is_premium", false),
                    o.optBoolean("is_supporter", false),
                    o.optString("profile_url", ""));
        } catch (Exception e) {
            throw new IOException("Invalid Nexus response: " + e.getMessage(), e);
        }
    }

    static List<ModCard> fetchFeed(String apiKey, String feedName) throws IOException {
        String body = httpGetJson(API_BASE + "/games/" + GAME_DOMAIN + "/mods/" + feedName + ".json", apiKey);
        List<ModCard> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                ModCard mc = parseModCardJson(arr.getJSONObject(i), "");
                if (mc != null) out.add(mc);
            }
            return out;
        } catch (Exception e) {
            throw new IOException("Failed to parse Nexus feed: " + e.getMessage(), e);
        }
    }

    static ModCard fetchModInfo(String apiKey, int modId) throws IOException {
        String body = httpGetJson(API_BASE + "/games/" + GAME_DOMAIN + "/mods/" + modId + ".json", apiKey);
        try {
            ModCard mc = parseModCardJson(new JSONObject(body), "");
            if (mc == null) throw new IOException("Empty mod response for #" + modId);
            return mc;
        } catch (Exception e) {
            throw new IOException("Failed to load mod #" + modId + ": " + e.getMessage(), e);
        }
    }

    static List<ModFile> fetchModFiles(String apiKey, int modId) throws IOException {
        String body = httpGetJson(
                API_BASE + "/games/" + GAME_DOMAIN + "/mods/" + modId + "/files.json?category=main,update,optional,miscellaneous",
                apiKey);
        List<ModFile> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("files");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    int fid = o.optInt("file_id", -1);
                    if (fid <= 0) continue;
                    String name = o.optString("name", o.optString("file_name", "File #" + fid));
                    String fname = o.optString("file_name", "mod-" + modId + "-" + fid + ".zip");
                    String ver = o.optString("version", "");
                    String catName = o.optString("category_name", "MAIN");
                    int catId = o.optInt("category_id", 1);
                    long sizeKb = o.optLong("size_kb", o.optLong("size", 0L));
                    String desc = stripHtml(o.optString("description", ""));
                    boolean primary = o.optBoolean("is_primary", false);
                    out.add(new ModFile(fid, name, fname, ver, catName, catId, sizeKb, desc, primary));
                }
            }
            Collections.sort(out, (a, b) -> {
                if (a.isPrimary != b.isPrimary) return a.isPrimary ? -1 : 1;
                int ra = categoryRank(a.categoryId);
                int rb = categoryRank(b.categoryId);
                if (ra != rb) return Integer.compare(ra, rb);
                return Integer.compare(b.fileId, a.fileId);
            });
            return out;
        } catch (Exception e) {
            throw new IOException("Failed to parse files for mod #" + modId + ": " + e.getMessage(), e);
        }
    }

    private static int categoryRank(int catId) {
        if (catId == 1) return 0;
        if (catId == 2) return 1;
        if (catId == 3) return 2;
        return 3;
    }

    static String fetchDownloadUrl(String apiKey, int modId, int fileId,
                                   String nxmKey, String nxmExpires) throws IOException {
        StringBuilder url = new StringBuilder();
        url.append(API_BASE).append("/games/").append(GAME_DOMAIN)
           .append("/mods/").append(modId).append("/files/").append(fileId).append("/download_link.json");
        if (nxmKey != null && !nxmKey.isEmpty() && nxmExpires != null && !nxmExpires.isEmpty()) {
            url.append("?key=").append(Uri.encode(nxmKey)).append("&expires=").append(Uri.encode(nxmExpires));
        }
        String body = httpGetJson(url.toString(), apiKey);
        try {
            JSONArray arr = new JSONArray(body);
            if (arr.length() == 0) throw new IOException("No CDN mirror returned by Nexus Mods.");
            return arr.getJSONObject(0).getString("URI");
        } catch (Exception e) {
            throw new IOException("Cannot parse download link: " + e.getMessage(), e);
        }
    }

    static Bitmap fetchThumbnail(String urlStr) {
        if (urlStr == null || urlStr.isEmpty()) return null;
        Bitmap cached = THUMB_CACHE.get(urlStr);
        if (cached != null && !cached.isRecycled()) return cached;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 2;
                Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
                if (bmp != null) THUMB_CACHE.put(urlStr, bmp);
                return bmp;
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /* ==================== Direct Archive Downloader ==================== */

    static File downloadArchive(
            String urlStr,
            String cookies,
            String userAgent,
            File destDir,
            String suggestedFileName,
            AtomicBoolean cancelFlag,
            DownloadProgress progress) throws IOException {
        if (!destDir.isDirectory() && !destDir.mkdirs()) {
            throw new IOException("Cannot create download directory: " + destDir);
        }
        HttpURLConnection conn = null;
        String currentUrl = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent",
                    (userAgent != null && !userAgent.isEmpty()) ? userAgent : USER_AGENT);
            if (cookies != null && !cookies.isEmpty()) {
                conn.setRequestProperty("Cookie", cookies);
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Empty redirect location");
                currentUrl = new URL(new URL(currentUrl), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + code + " downloading mod file");
            }
            break;
        }
        if (conn == null) throw new IOException("Connection failed");

        try {
            String fileName = resolveFileName(suggestedFileName, conn.getHeaderField("Content-Disposition"), currentUrl);
            File part = new File(destDir, fileName + ".part");
            File dest = new File(destDir, fileName);
            long total = conn.getContentLengthLong();
            long done = 0L;
            long startMs = System.currentTimeMillis();
            long lastCbMs = 0L;

            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536);
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelFlag != null && cancelFlag.get()) {
                        out.close();
                        part.delete();
                        throw new IOException("Download cancelled");
                    }
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastCbMs >= 160L || (total > 0 && done >= total))) {
                        lastCbMs = now;
                        long elapsed = Math.max(1L, now - startMs);
                        long bps = (done * 1000L) / elapsed;
                        progress.onProgress(done, total, bps);
                    }
                }
            }
            if (dest.exists()) dest.delete();
            if (!part.renameTo(dest)) {
                throw new IOException("Failed to finalize downloaded file: " + dest.getName());
            }
            return dest;
        } finally {
            conn.disconnect();
        }
    }

    private static String resolveFileName(String suggested, String contentDisposition, String urlStr) {
        String name = null;
        if (contentDisposition != null) {
            Matcher m = CD_FILENAME.matcher(contentDisposition);
            if (m.find()) name = m.group(1).replace("\"", "").trim();
        }
        if ((name == null || name.isEmpty()) && suggested != null && !suggested.isEmpty()) name = suggested;
        if (name == null || name.isEmpty()) {
            try {
                String path = Uri.parse(urlStr).getLastPathSegment();
                if (path != null && !path.isEmpty()) name = path;
            } catch (Throwable ignored) {}
        }
        if (name == null || name.isEmpty()) name = "ac2-mod-" + System.currentTimeMillis() + ".zip";
        try { name = URLDecoder.decode(name, "UTF-8"); } catch (Throwable ignored) {}
        name = name.replaceAll("[/\\\\:*?\"<>|]", "_").trim();
        if (name.length() > 140) name = name.substring(name.length() - 140);
        return name;
    }

    private static String httpGetJson(String urlStr, String apiKey) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        if (apiKey != null && !apiKey.isEmpty()) conn.setRequestProperty("apikey", apiKey);
        try {
            int code = conn.getResponseCode();
            InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = stream != null ? readAllUtf8(stream) : "";
            if (code == 401) throw new IOException("HTTP 401: Invalid or missing Nexus API Key.");
            if (code == 403) throw new IOException("HTTP 403: Direct API download requires Nexus Premium (or use the built-in Nexus Browser Slow Download).");
            if (code == 404) throw new IOException("HTTP 404: Mod or file not found on Nexus Mods.");
            if (code == 429) throw new IOException("HTTP 429: Nexus API rate limit reached — please wait a moment.");
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + (body.isEmpty() ? "" : ": " + body.substring(0, Math.min(180, body.length()))));
            }
            return body;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) baos.write(buf, 0, n);
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static ModCard parseModCardJson(JSONObject o, String tag) {
        int id = o.optInt("mod_id", -1);
        if (id <= 0) return null;
        String name = o.optString("name", "Mod #" + id);
        if (name == null || name.isEmpty() || "null".equals(name)) name = "Mod #" + id;
        String summary = stripHtml(o.optString("summary", ""));
        String author = o.optString("author", o.optString("uploaded_by", ""));
        String ver = o.optString("version", "");
        String pic = o.optString("picture_url", "");
        if ("null".equals(pic)) pic = "";
        int end = o.optInt("endorsement_count", 0);
        return new ModCard(id, name, summary, author, ver, pic, end, tag);
    }

    private static String stripHtml(String s) {
        if (s == null || s.isEmpty() || "null".equals(s)) return "";
        return s.replaceAll("<br\\s*/?>", " ")
                .replaceAll("<[^>]+>", "")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replaceAll("\\s+", " ")
                .trim();
    }

    static String formatSizeKb(long kb) {
        if (kb >= 1024L * 1024L) return String.format(Locale.US, "%.2f GB", kb / (1024.0 * 1024.0));
        if (kb >= 1024L) return String.format(Locale.US, "%.1f MB", kb / 1024.0);
        return kb + " KB";
    }
}
