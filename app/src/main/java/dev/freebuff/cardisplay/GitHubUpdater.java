package dev.freebuff.cardisplay;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Reads the latest GitHub release and downloads its APK. */
public final class GitHubUpdater {
    private static final String TAG = "GitHubUpdater";
    private static final String LATEST_RELEASE =
            "https://api.github.com/repos/jameslovallo/RoadTrip/releases/latest";
    private static final String USER_AGENT = "RoadTrip-Android";
    private static final int TIMEOUT_MS = 20000;

    public static final class Release {
        public final String version;
        public final String apkName;
        public final String downloadUrl;
        public final long size;

        Release(String version, String apkName, String downloadUrl, long size) {
            this.version = version;
            this.apkName = apkName;
            this.downloadUrl = downloadUrl;
            this.size = size;
        }
    }

    private GitHubUpdater() {
    }

    public static Release fetchLatest() throws Exception {
        HttpURLConnection connection = open(LATEST_RELEASE);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub HTTP " + code);
            }
            String body;
            try (InputStream in = connection.getInputStream()) {
                body = readText(in);
            }
            JSONObject json = new JSONObject(body);
            String tag = json.optString("tag_name", "");
            if (tag.isEmpty()) {
                tag = json.optString("name", "");
            }
            String version = tag.startsWith("v") || tag.startsWith("V")
                    ? tag.substring(1) : tag;

            String name = null;
            String url = null;
            long size = 0L;
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String candidate = asset.optString("name", "");
                    if (!candidate.endsWith(".apk")) {
                        continue;
                    }
                    boolean preferred = candidate.startsWith("RoadTrip-");
                    if (name == null || preferred) {
                        name = candidate;
                        url = asset.optString("browser_download_url", "");
                        size = asset.optLong("size", 0L);
                        if (preferred) {
                            break;
                        }
                    }
                }
            }
            if (version.isEmpty() || name == null || url == null || url.isEmpty()) {
                throw new IOException("No APK in latest release");
            }
            return new Release(version, name, url, size);
        } finally {
            connection.disconnect();
        }
    }

    public static boolean isNewer(String latest, String current) {
        int[] left = parseVersion(latest);
        int[] right = parseVersion(current);
        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) {
                return left[i] > right[i];
            }
        }
        return false;
    }

    private static int[] parseVersion(String value) {
        int[] parts = new int[3];
        if (value == null) {
            return parts;
        }
        String cleaned = value.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1);
        }
        String[] pieces = cleaned.split("[^0-9]+");
        int index = 0;
        for (String piece : pieces) {
            if (piece.isEmpty()) {
                continue;
            }
            try {
                parts[index++] = Integer.parseInt(piece);
            } catch (NumberFormatException ignored) {
            }
            if (index == parts.length) {
                break;
            }
        }
        return parts;
    }

    public static File downloadApk(Context context, Release release) throws Exception {
        File dir = ApkInstaller.updateDir(context);
        String safeName = release.apkName.replaceAll("[^A-Za-z0-9._-]", "_");
        File target = new File(dir, safeName);
        File temp = new File(dir, safeName + ".part");
        HttpURLConnection connection = open(release.downloadUrl);
        connection.setRequestProperty("Accept", "application/octet-stream");
        try {
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("Download HTTP " + code);
            }
            long total = 0L;
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    total += read;
                }
            }
            if (release.size > 0 && total != release.size) {
                throw new IOException("Incomplete download");
            }
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            if (!temp.renameTo(target)) {
                throw new IOException("Could not store update");
            }
            Log.i(TAG, "Downloaded " + target.getName() + " (" + total + " bytes)");
            return target;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            throw e;
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        return connection;
    }

    private static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toString("UTF-8");
    }
}
