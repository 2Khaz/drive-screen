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
        final String code;
        Failure(int status, String message) { this(status,message,""); }
        Failure(int status, String message, String code) { super(message); this.status = status; this.code=code; }
    }
    interface JsonTransport { JSONObject request(String path,String method,JSONObject body,String token) throws IOException; }
    private static AppApi instance;
    static synchronized AppApi get(Context context) { if (instance == null) instance = new AppApi(context.getApplicationContext()); return instance; }
    final SessionStore store;
    private final DeviceIdentity identity = new DeviceIdentity();
    private final JsonTransport transport;
    private final java.util.function.LongSupplier clock;
    private volatile String session;
    private volatile String deviceId = "";
    private long registrationRetryAfter;
    private String googleToken = "";
    private long googleExpires;
    private final Set<String> knownFiles = new HashSet<>();
    private AppApi(Context context) { this(context,null,System::currentTimeMillis); }
    AppApi(Context context,JsonTransport transport,java.util.function.LongSupplier clock) {
        this.transport=transport;this.clock=clock;store=new SessionStore(context);
        String saved=store.get("native-auth");
        if(saved.isEmpty())session=store.get("session");
        else try{JSONObject auth=new JSONObject(saved);session=auth.optString("session");deviceId=auth.optString("deviceId");}catch(Exception error){session="";}
    }
    boolean connected() { return !session.isEmpty() || !deviceId.isEmpty(); }
    boolean remembered() { return !deviceId.isEmpty(); }
    private void persist(String token,String device) throws IOException {
        try{store.put("native-auth",new JSONObject().put("session",token).put("deviceId",device).toString());}
        catch(org.json.JSONException error){throw new IOException(error);}
        session=token;deviceId=device;googleToken="";knownFiles.clear();
        // The atomic native-auth record takes precedence even when it is empty.
        try{store.put("session","");}catch(IOException ignored){}
    }
    synchronized void saveSession(String value) throws IOException { persist(value,"");registrationRetryAfter=0; }
    private void forget() throws IOException { persist("","");store.put("pair","");identity.clear(); }
    synchronized void logout() throws IOException {
        try{if(!deviceId.isEmpty()){renew();raw("native/devices/"+deviceId,"DELETE",null,session);}}catch(IOException ignored){}
        finally{forget();}
    }
    private long expiry() {
        try { return new JSONObject(new String(Base64.getUrlDecoder().decode(session.split("\\.")[1]), StandardCharsets.UTF_8)).getLong("exp") * 1000; }
        catch (Exception error) { return 0; }
    }
    synchronized void renew() throws IOException {
        long remaining=expiry()-clock.getAsLong();
        if(!deviceId.isEmpty()){if(remaining<=2*3600000L)loginWithDevice();return;}
        if(session.isEmpty())return;
        if(remaining<=0){forget();throw new Failure(401,"Discord로 한 번 연결해 주시면 이후에는 자동으로 유지됩니다.");}
        if(clock.getAsLong()>=registrationRetryAfter){
            try{
                JSONObject body=new JSONObject().put("publicKey",identity.publicKey()).put("label",android.os.Build.MODEL);
                JSONObject registered=raw("native/devices","POST",body,session);
                String id=registered.getString("deviceId");if(!id.matches("[\\da-f-]{36}"))throw new IOException("기기 연결 응답이 올바르지 않습니다.");
                persist(registered.getString("session"),id);return;
            }catch(Failure error){if(error.status==401){forget();throw error;}registrationRetryAfter=clock.getAsLong()+60000;}
            catch(IOException error){registrationRetryAfter=clock.getAsLong()+60000;}
            catch(org.json.JSONException error){throw new IOException("기기 연결 응답을 읽지 못했습니다.",error);}
        }
        if(remaining<=2*3600000L)try{persist(raw("session/renew","POST",null,session).getString("session"),"");}catch(org.json.JSONException error){throw new IOException(error);}
    }
    private void loginWithDevice() throws IOException {
        for(int attempt=0;attempt<2;attempt++)try{
            String id=deviceId;
            JSONObject challenge=raw("native/challenge","POST",new JSONObject().put("deviceId",id),"");
            String nonce=challenge.getString("nonce");
            JSONObject login=raw("native/token","POST",new JSONObject().put("deviceId",id).put("nonce",nonce).put("signature",identity.sign(id,nonce)),"");
            if(!id.equals(login.getString("deviceId")))throw new IOException("기기 인증 응답이 일치하지 않습니다.");
            persist(login.getString("session"),id);return;
        }catch(DeviceIdentity.MissingKey error){forget();throw error;}
        catch(Failure error){
            if(attempt==0&&(error.code.equals("challenge_expired")||error.code.equals("challenge_used")))continue;
            if(error.code.equals("device_revoked")||error.code.equals("device_proof_invalid"))forget();
            throw error;
        }catch(org.json.JSONException error){throw new IOException("기기 인증 응답을 읽지 못했습니다.",error);}
    }
    private JSONObject raw(String path, String method, JSONObject body, String token) throws IOException {
        if(transport!=null)return transport.request(path,method,body,token);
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
            if (status < 200 || status >= 300) throw new Failure(status, value.optString("error", "연결 오류가 발생했습니다 (" + status + ")."),value.optString("code"));
            return value;
        } catch (org.json.JSONException error) { throw new IOException("서버 응답을 읽지 못했습니다.", error); }
        finally { connection.disconnect(); }
    }
    synchronized JSONObject request(String path, String method, JSONObject body) throws IOException {
        renew();
        try{return raw(path,method,body,session);}
        catch(Failure error){
            if(error.status==401&&!deviceId.isEmpty()){loginWithDevice();return raw(path,method,body,session);}
            if(error.status==401)forget();
            throw error;
        }
    }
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
