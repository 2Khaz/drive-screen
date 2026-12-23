package io.github.khaz.drivescreen;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;

/** The installation proves possession of a key kept inside Android Keystore. */
final class DeviceIdentity {
    static final class MissingKey extends IOException { MissingKey() { super("저장한 기기 연결이 없습니다. Discord로 다시 연결해 주세요."); } }
    private static final String ALIAS = "drive-screen-device-v1";
    private KeyStore store() throws Exception { KeyStore value=KeyStore.getInstance("AndroidKeyStore");value.load(null);return value; }
    synchronized String publicKey() throws IOException {
        try {
            KeyStore keys=store();
            if(!keys.containsAlias(ALIAS)){
                KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore");
                generator.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN).setKeySize(3072).setDigests(KeyProperties.DIGEST_SHA256).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build());
                generator.generateKeyPair();keys=store();
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(keys.getCertificate(ALIAS).getPublicKey().getEncoded());
        }catch(Exception error){throw new IOException("기기 연결 정보를 만들지 못했습니다.",error);}
    }
    synchronized String sign(String deviceId,String nonce) throws IOException {
        if(deviceId==null||!deviceId.matches("[\\da-f-]{36}")||nonce==null||!nonce.matches("[\\w-]{43}"))throw new IOException("기기 인증 응답이 올바르지 않습니다.");
        try {
            KeyStore keys=store();if(!keys.containsAlias(ALIAS))throw new MissingKey();
            Signature signer=Signature.getInstance("SHA256withRSA");signer.initSign((PrivateKey)keys.getKey(ALIAS,null));
            signer.update(("drive-screen-device-login/v1\n"+deviceId+"\n"+nonce).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        }catch(MissingKey error){throw error;}catch(Exception error){throw new IOException("저장한 기기를 인증하지 못했습니다.",error);}
    }
    synchronized void clear() throws IOException { try{store().deleteEntry(ALIAS);}catch(Exception error){throw new IOException("기기 연결 정보를 지우지 못했습니다.",error);} }
}
