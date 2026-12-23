package io.github.khaz.drivescreen;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PersistentLoginTest {
    private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    private static String token(long now,String id) throws Exception {
        JSONObject claims=new JSONObject().put("exp",now/1000+8*3600).put("sub","sample-owner");if(id!=null)claims.put("device",id);
        return "fixture."+Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().getBytes(StandardCharsets.UTF_8))+".fixture";
    }
    private static final class Server implements AppApi.JsonTransport {
        final String id="12345678-abcd-4321-abcd-123456789012";
        final AtomicLong clock;
        PublicKey key;String nonce;String access="";
        boolean grant,offline,loseTokenResponse,staleChallenge;
        int registrations,logins;
        Server(AtomicLong clock){this.clock=clock;}
        @Override public JSONObject request(String path,String method,JSONObject body,String bearer) throws IOException {
            if(offline)throw new IOException("temporary offline");
            try{
                if(path.equals("native/devices")){
                    assertFalse("registration requires an existing approved session",bearer.isEmpty());
                    key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getUrlDecoder().decode(body.getString("publicKey"))));
                    registrations++;grant=true;access=token(clock.get(),id);
                    return new JSONObject().put("deviceId",id).put("session",access);
                }
                if(path.equals("native/challenge")){
                    if(!grant)throw new AppApi.Failure(401,"revoked","device_revoked");
                    assertEquals(id,body.getString("deviceId"));assertTrue(bearer.isEmpty());nonce=NativeRules.random();return new JSONObject().put("nonce",nonce);
                }
                if(path.equals("native/token")){
                    assertEquals(id,body.getString("deviceId"));assertEquals(nonce,body.getString("nonce"));assertTrue(bearer.isEmpty());
                    Signature verify=Signature.getInstance("SHA256withRSA");verify.initVerify(key);verify.update(("drive-screen-device-login/v1\n"+id+"\n"+nonce).getBytes(StandardCharsets.UTF_8));
                    assertTrue("Android Keystore proof verifies with standard public-key verification",verify.verify(Base64.getUrlDecoder().decode(body.getString("signature"))));
                    nonce=null;
                    if(staleChallenge){staleChallenge=false;throw new AppApi.Failure(401,"used","challenge_used");}
                    access=token(clock.get(),id);logins++;
                    if(loseTokenResponse){loseTokenResponse=false;throw new IOException("response lost after issuance");}
                    return new JSONObject().put("deviceId",id).put("session",access);
                }
                if(path.equals("me")){assertEquals(access,bearer);return new JSONObject().put("id","sample-owner");}
                if(path.equals("native/devices/"+id)&&method.equals("DELETE")){grant=false;return new JSONObject();}
                throw new IOException("Unexpected API request: "+path);
            }catch(IOException error){throw error;}catch(Exception error){throw new IOException(error);}
        }
    }
    private AppApi legacy(Server server,AtomicLong clock) throws Exception {
        SessionStore store=new SessionStore(context);store.put("native-auth","");store.put("session",token(clock.get(),null));new DeviceIdentity().clear();
        return new AppApi(context,server,clock::get);
    }
    @Test public void upgradeAndReopenAfterLongIdleNeedsNoDiscordLogin() throws Exception {
        AtomicLong clock=new AtomicLong(System.currentTimeMillis());Server server=new Server(clock);AppApi app=legacy(server,clock);
        try{
            app.renew();assertTrue(app.remembered());assertEquals(1,server.registrations);
            clock.addAndGet(400L*86400000);
            AppApi restarted=new AppApi(context,server,clock::get);assertTrue(restarted.connected());
            assertEquals("sample-owner",restarted.request("me","GET",null).getString("id"));
            assertEquals(1,server.registrations);assertEquals(1,server.logins);
            clock.addAndGet(2*86400000L);server.loseTokenResponse=true;
            try{restarted.renew();fail("lost response should surface temporary network failure");}catch(IOException expected){}
            assertTrue(restarted.connected());restarted.renew();assertTrue(restarted.remembered());
            clock.addAndGet(2*86400000L);server.staleChallenge=true;restarted.renew();assertTrue(restarted.connected());
            assertEquals(1,server.registrations);
            System.out.println("DRIVE_SCREEN_VERIFIED persistent-login idleDays=400 restart=true transient-recovery=true browser-login=false");
        }finally{app.logout();}
    }
    @Test public void revocationAndOfflineLogoutReallyForgetTheDevice() throws Exception {
        AtomicLong clock=new AtomicLong(System.currentTimeMillis());Server server=new Server(clock);AppApi app=legacy(server,clock);
        try{
            app.renew();server.grant=false;clock.addAndGet(2*86400000L);
            try{app.renew();fail("revoked device must be rejected");}catch(AppApi.Failure expected){assertEquals("device_revoked",expected.code);}
            assertFalse(app.connected());assertFalse(new AppApi(context,server,clock::get).connected());
            app.saveSession(token(clock.get(),null));app.renew();assertTrue(app.remembered());
            server.offline=true;app.logout();assertFalse(app.connected());assertFalse(new AppApi(context,server,clock::get).connected());
            try{new DeviceIdentity().sign(server.id,NativeRules.random());fail("logout must delete the installation signing key");}catch(DeviceIdentity.MissingKey expected){}
            System.out.println("DRIVE_SCREEN_VERIFIED persistent-login revoked=true offline-logout=true");
        }finally{app.logout();}
    }
}
