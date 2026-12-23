package io.github.khaz.drivescreen;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

/** Native API requests use the same owner allowlist and renewable session as the web player. */
final class AppApi {
    static final class Failure extends IOException {
        final int status;
        Failure(int status, String message) { super(message); this.status = status; }
    }
    private static AppApi instance;
    static synchronized AppApi get(Context context) { if (instance == null) instance = new AppApi(context.getApplicationContext()); return instance; }
    final SessionStore store;
    private volatile String session;
    private String googleToken = "";
    private long googleExpires;
    private final Set<String> knownFiles = new HashSet<>();
    private AppApi(Context context) { store = new SessionStore(context); session = store.get("session"); }
    boolean connected() { return !session.isEmpty(); }
    synchronized void saveSession(String value) throws IOException { store.put("session", value); session = value; googleToken = ""; knownFiles.clear(); }
    synchronized void logout() throws IOException { saveSession(""); store.put("pair", ""); }
    private long expiry() {
        try { return new JSONObject(new String(Base64.getUrlDecoder().decode(session.split("\\.")[1]), StandardCharsets.UTF_8)).getLong("exp") * 1000; }
        catch (Exception error) { return 0; }
    }
    synchronized void renew() throws IOException {
        if (session.isEmpty()) return;
        long remaining = expiry() - System.currentTimeMillis();
        if (remaining <= 0) throw new Failure(401, "앱 연결이 만료됐습니다. Discord로 다시 연결해 주세요.");
        if (remaining > 2 * 3600000L) return;
        try { saveSession(raw("session/renew", "POST", null, session).getString("session")); }
        catch (org.json.JSONException error) { throw new IOException("갱신 응답을 읽지 못했습니다.", error); }
    }
    private JSONObject raw(String path, String method, JSONObject body, String token) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(BuildConfig.API_URL + path).openConnection();
        connection.setConnectTimeout(15000); connection.setReadTimeout(20000); connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true); connection.setRequestProperty("Content-Type", "application/json"); connection.setFixedLengthStreamingMode(data.length);
                try (java.io.OutputStream out = connection.getOutputStream()) { out.write(data); }
            }
            int status = connection.getResponseCode();
            JSONObject value = new JSONObject();
            try (InputStream input = status < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                if (input != null) {
                    byte[] bytes = readBounded(input, 2 * 1024 * 1024);
                    if (bytes.length > 0) value = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                }
            }
            if (status < 200 || status >= 300) throw new Failure(status, value.optString("error", "연결 오류가 발생했습니다 (" + status + ")."));
            return value;
        } catch (org.json.JSONException error) { throw new IOException("서버 응답을 읽지 못했습니다.", error); }
        finally { connection.disconnect(); }
    }
    synchronized JSONObject request(String path, String method, JSONObject body) throws IOException { renew(); return raw(path, method, body, session); }
    synchronized JSONObject redeem(String ticket, String verifier) throws IOException {
        try { return raw("auth/redeem", "POST", new JSONObject().put("ticket", ticket).put("verifier", verifier), ""); }
        catch (org.json.JSONException error) { throw new IOException(error); }
    }
    synchronized JSONObject bootstrap() throws IOException {
        JSONObject result = request("bootstrap", "GET", null);
        JSONArray files = result.optJSONArray("files"); knownFiles.clear();
        if (files != null) for (int i = 0; i < files.length(); i++) knownFiles.add(files.optJSONObject(i).optString("id"));
        JSONObject access = result.optJSONObject("mediaAccess");
        if (access != null) { googleToken = access.optString("token"); googleExpires = access.optLong("expiresAt"); }
        return result;
    }
    synchronized String mediaToken(String id, boolean force) throws IOException {
        if (!NativeRules.fileId(id)) throw new IOException("올바르지 않은 파일입니다.");
        renew();
        if (!force && knownFiles.contains(id) && !googleToken.isEmpty() && googleExpires > System.currentTimeMillis() + 60000) return googleToken;
        JSONObject access = request("media-auth/" + id + (force ? "?refresh=1" : ""), "GET", null);
        if (!id.equals(access.optJSONObject("file").optString("id"))) throw new IOException("재생 인증이 일치하지 않습니다.");
        googleToken = access.optString("token"); googleExpires = access.optLong("expiresAt"); knownFiles.add(id);
        if (googleToken.isEmpty()) throw new IOException("재생 인증이 비어 있습니다.");
        return googleToken;
    }
    synchronized byte[] cover(String id) throws IOException {
        renew();
        HttpURLConnection connection = (HttpURLConnection) new URL(BuildConfig.API_URL + "audio-covers/" + id).openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + session); connection.setConnectTimeout(10000); connection.setReadTimeout(10000); connection.setInstanceFollowRedirects(false);
        try {
            if (connection.getResponseCode() != 200) return null;
            try (InputStream input = connection.getInputStream()) { return readBounded(input, 80 * 1024); }
        } finally { connection.disconnect(); }
    }
    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[8192];
        for (int length; (length = input.read(buffer)) != -1;) { if (out.size() + length > limit) throw new IOException("서버 응답이 너무 큽니다."); out.write(buffer, 0, length); }
        return out.toByteArray();
    }
}
